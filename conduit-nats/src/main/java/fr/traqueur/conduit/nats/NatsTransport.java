package fr.traqueur.conduit.nats;

import fr.traqueur.conduit.transport.NoRouteException;
import fr.traqueur.conduit.transport.Transport;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.JetStreamStatusException;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.support.NatsRequestCompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * NATS Core transport (jnats).
 *
 * <p>Broadcast publishes on the subject {@code <prefix><channel>}, unicast on
 * {@code <prefix><channel>.<instanceId>}: an instance id is its own subject token, so a NATS
 * permission can name it, and a prefix ending with a dot (such as {@code "prod."}) makes the
 * whole environment {@code prod.>}. One jnats {@code Dispatcher} delivers every subscription,
 * in order, on one thread.</p>
 *
 * <pre>
 * new NatsTransport(NatsConfig.of("localhost", 4222));                 // its own connection
 * new NatsTransport(new Options.Builder().server("tls://nats:4443")...build()); // TLS, NKeys, cluster...
 * new NatsTransport(applicationConnection);                            // the application's connection
 * NatsTransport.builder().connection(applicationConnection).channelPrefix("prod.").build();
 * </pre>
 *
 * <p>NATS Core confirms nothing on its own, so this transport asks:</p>
 * <ul>
 *   <li>a publish is followed by a {@code PING}; its future completes on the {@code PONG}, and
 *   fails with a {@link NatsPermissionException} if the server refused the subject in between;</li>
 *   <li>a unicast is a request: the recipient's transport answers it as soon as the message
 *   arrives (a delivery receipt, not an ACK), and when nobody listens the server answers
 *   {@code no responders}, which fails the future with a {@link NoRouteException};</li>
 *   <li>a subscription is confirmed the same way as a publish.</li>
 * </ul>
 * <p>All of this happens on one thread of the transport, {@code conduit-nats-io}, so that
 * {@code broadcast} and {@code sendTo} never block their caller. Consecutive publishes on one
 * subject share a single round trip.</p>
 *
 * <p>The connection this transport opens from a {@link NatsConfig} reconnects forever, and puts
 * its reply inboxes under the prefix ({@code <prefix>_INBOX.}), so that a user allowed
 * {@code prod.>} needs no other permission. With {@link Options} or a provided connection, the
 * inbox prefix is the application's: the recipients of a unicast must be allowed to publish
 * on it.</p>
 *
 * <p>A connection passed in is never closed by {@link #close()}: only the dispatcher this
 * transport created is.</p>
 *
 * @author Traqueur
 */
public class NatsTransport implements Transport {

    private static final Logger LOGGER = LoggerFactory.getLogger(NatsTransport.class);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_BATCH = 256;
    private static final byte[] RECEIPT = new byte[0];

    private final Options options;
    private final Connection providedConnection;
    private final String channelPrefix;
    private final Duration timeout;
    private final String description;

    private volatile Connection connection;
    private volatile Dispatcher dispatcher;
    private volatile Thread io;
    private volatile boolean closed = true;

    private final BlockingQueue<Op> queue = new LinkedBlockingQueue<>();
    private final Map<String, Route> routes = new ConcurrentHashMap<>();

    /**
     * A transport that opens its own connection.
     *
     * @param config the connection settings
     */
    public NatsTransport(NatsConfig config) {
        this(optionsOf(config, ""), null, "", config.timeout(), describe(config));
    }

    /**
     * A transport that opens its own connection from jnats options (TLS, NKeys, cluster...).
     *
     * @param options the options
     */
    public NatsTransport(Options options) {
        this(Objects.requireNonNull(options, "options"), null, "", null, "the given options");
    }

    /**
     * A transport on a connection the application owns, which this transport never closes.
     *
     * @param connection the connection
     */
    public NatsTransport(Connection connection) {
        this(null, Objects.requireNonNull(connection, "connection"), "", null, "the provided connection");
    }

    private NatsTransport(Options options, Connection providedConnection, String channelPrefix, Duration timeout,
                          String description) {
        this.options = options;
        this.providedConnection = providedConnection;
        this.channelPrefix = channelPrefix == null ? "" : channelPrefix;
        this.timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        this.description = description;
    }

    /**
     * Starts building a transport.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * The options a config describes. Package-private so a test can assert what this transport
     * will actually dial.
     */
    static Options optionsOf(NatsConfig config, String channelPrefix) {
        Options.Builder builder = new Options.Builder()
                .server("nats://" + config.host() + ":" + config.port())
                .connectionName("conduit")
                .maxReconnects(-1)
                .inboxPrefix(channelPrefix + "_INBOX");
        if (config.username() != null && !config.username().isEmpty()) {
            builder.userInfo(config.username(), config.password() == null ? "" : config.password());
        }
        return builder.build();
    }

    private static String describe(NatsConfig config) {
        return config.host() + ":" + config.port();
    }

    /**
     * Opens the connection (unless one was provided) and the dispatcher. If that fails, whatever
     * was opened is closed again, so that a failed attempt leaks no thread and {@code connect()}
     * can be retried.
     */
    @Override
    public synchronized void connect() throws Exception {
        if (!closed) {
            return;
        }
        try {
            Connection c = providedConnection != null ? providedConnection : Nats.connect(options);
            connection = c;
            dispatcher = c.createDispatcher(this::deliver);
            queue.clear();
            closed = false;
            Thread thread = new Thread(this::runIo, "conduit-nats-io");
            thread.setDaemon(true);
            io = thread;
            thread.start();
        } catch (Exception e) {
            close();
            throw e;
        }
        LOGGER.info("Connected to NATS through {}, channel prefix '{}'", description, channelPrefix);
    }

    @Override
    public CompletableFuture<Void> broadcast(String channel, byte[] data) {
        return enqueue(channelPrefix + channel, future -> new Publish(channelPrefix + channel, data, future));
    }

    /**
     * Sends a request on {@code <prefix><channel>.<targetId>}; fails with a
     * {@link NoRouteException} when the server reports no responder on it.
     */
    @Override
    public CompletableFuture<Void> sendTo(String channel, String targetId, byte[] data) {
        String subject = unicastSubject(channel, targetId);
        return enqueue(subject, future -> new Request(subject, channel, targetId, data, future));
    }

    @Override
    public CompletableFuture<Void> subscribe(String channel, BiConsumer<String, byte[]> handler) {
        String subject = channelPrefix + channel;
        return enqueue(subject, future -> new Subscribe(subject, new Route(channel, handler), future));
    }

    @Override
    public CompletableFuture<Void> subscribeUnicast(String channel, String instanceId, BiConsumer<String, byte[]> handler) {
        String subject = unicastSubject(channel, instanceId);
        return enqueue(subject, future -> new Subscribe(subject, new Route(channel, handler), future));
    }

    @Override
    public CompletableFuture<Void> unsubscribe(String channel) {
        return unsubscribeSubject(channelPrefix + channel);
    }

    @Override
    public CompletableFuture<Void> unsubscribeUnicast(String channel, String instanceId) {
        return unsubscribeSubject(unicastSubject(channel, instanceId));
    }

    @Override
    public boolean isConnected() {
        Connection c = connection;
        return !closed && c != null && c.getStatus() == Connection.Status.CONNECTED;
    }

    @Override
    public String channelPrefix() {
        return channelPrefix;
    }

    @Override
    public String getType() {
        return "nats";
    }

    /**
     * Stops publishing (what was already accepted is still sent, for up to the timeout), closes
     * the dispatcher, and the connection only if this transport opened it.
     */
    @Override
    public synchronized void close() {
        closed = true;
        Thread thread = io;
        io = null;
        if (thread != null) {
            queue.add(Stop.INSTANCE);
            try {
                thread.join(timeout.toMillis() + 1_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                LOGGER.warn("NATS publisher did not finish in time; failing what is left");
                thread.interrupt();
            }
        }
        for (Op op; (op = queue.poll()) != null; ) {
            op.fail(new IllegalStateException("NATS transport is closed"));
        }
        routes.clear();
        Connection c = connection;
        Dispatcher d = dispatcher;
        connection = null;
        dispatcher = null;
        if (c != null) {
            try {
                if (providedConnection == null) {
                    c.close();
                } else if (d != null && c.getStatus() != Connection.Status.CLOSED) {
                    c.closeDispatcher(d);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                LOGGER.warn("Error while closing the NATS connection", e);
            }
        }
        LOGGER.info("NATS transport closed");
    }

    private String unicastSubject(String channel, String instanceId) {
        return channelPrefix + channel + "." + instanceId;
    }

    private CompletableFuture<Void> unsubscribeSubject(String subject) {
        routes.remove(subject);
        if (closed) {
            return CompletableFuture.completedFuture(null); // Nothing is subscribed on a closed transport.
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        offer(new Unsubscribe(subject, future));
        return future;
    }

    private CompletableFuture<Void> enqueue(String subject, java.util.function.Function<CompletableFuture<Void>, Op> op) {
        String invalid = invalidSubject(subject);
        if (invalid != null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid NATS subject '" + subject + "': " + invalid));
        }
        if (!isConnected()) {
            return CompletableFuture.failedFuture(new IllegalStateException("NATS transport is not connected"));
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        offer(op.apply(future));
        return future;
    }

    private void offer(Op op) {
        queue.add(op);
        if (closed) {
            // close() may have drained the queue between the check and the add: never leave a future pending.
            if (queue.remove(op)) {
                op.fail(new IllegalStateException("NATS transport is closed"));
            }
        }
    }

    /**
     * Why a subject is not one NATS accepts, or null. Wildcards are refused: a channel or an
     * instance id must never widen what is published or listened to.
     */
    static String invalidSubject(String subject) {
        if (subject.isEmpty()) {
            return "empty";
        }
        for (int i = 0; i < subject.length(); i++) {
            char ch = subject.charAt(i);
            if (Character.isWhitespace(ch)) {
                return "whitespace";
            }
            if (ch == '*' || ch == '>') {
                return "wildcard '" + ch + "'";
            }
        }
        if (subject.startsWith(".") || subject.endsWith(".") || subject.contains("..")) {
            return "empty token";
        }
        return null;
    }

    /** The dispatcher's only handler: answers a unicast's receipt, then routes by subject. */
    private void deliver(Message message) {
        Route route = routes.get(message.getSubject());
        if (route == null) {
            return; // Unsubscribed while the message was in flight; the sender's request times out.
        }
        String replyTo = message.getReplyTo();
        if (replyTo != null) {
            try {
                connection.publish(replyTo, RECEIPT);
            } catch (RuntimeException e) {
                LOGGER.warn("Could not send the delivery receipt for {}", message.getSubject(), e);
            }
        }
        try {
            route.handler.accept(route.logical, message.getData() == null ? RECEIPT : message.getData());
        } catch (RuntimeException e) {
            // Never let a handler break the dispatcher's thread.
            LOGGER.error("Handler of NATS subject {} threw", message.getSubject(), e);
        }
    }

    // ---- The I/O thread -------------------------------------------------------------------------

    private void runIo() {
        try {
            while (true) {
                Op op = queue.take();
                if (op == Stop.INSTANCE) {
                    return;
                }
                Connection c = connection;
                if (c == null || c.getStatus() != Connection.Status.CONNECTED) {
                    op.fail(new IllegalStateException("NATS transport is not connected"));
                    continue;
                }
                try {
                    switch (op) {
                        case Publish p -> publish(c, p);
                        case Request r -> request(c, r);
                        case Subscribe s -> subscribeNow(c, s);
                        case Unsubscribe u -> {
                            Dispatcher d = dispatcher;
                            if (d != null && !routes.containsKey(u.subject)) {
                                d.unsubscribe(u.subject);
                            }
                            u.future.complete(null);
                        }
                        case Stop ignored -> { }
                    }
                } catch (InterruptedException e) {
                    op.fail(e);
                    return;
                } catch (Exception e) {
                    op.fail(e);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void publish(Connection c, Publish first) throws Exception {
        List<Publish> batch = new ArrayList<>();
        batch.add(first);
        while (batch.size() < MAX_BATCH && queue.peek() instanceof Publish next && next.subject.equals(first.subject)) {
            batch.add((Publish) queue.poll());
        }
        String before = c.getLastError();
        try {
            for (Publish p : batch) {
                c.publish(p.subject, p.data);
            }
            c.flush(timeout);
            refusal(c, before, "Publish", first.subject);
        } catch (Exception e) {
            batch.forEach(p -> p.future.completeExceptionally(e));
            if (e instanceof InterruptedException) {
                throw e;
            }
            return;
        }
        batch.forEach(p -> p.future.complete(null));
    }

    private void request(Connection c, Request r) throws Exception {
        String before = c.getLastError();
        CompletableFuture<Message> reply = c.requestWithTimeout(r.subject, r.data, timeout);
        c.flush(timeout);
        refusal(c, before, "Publish", r.subject);
        reply.whenComplete((message, error) -> {
            if (error == null) {
                if (message.isStatusMessage() && message.getStatus().getCode() == 503) {
                    r.future.completeExceptionally(new NoRouteException(r.channel, r.targetId));
                } else {
                    r.future.complete(null);
                }
                return;
            }
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (noResponders(reply, cause)) {
                r.future.completeExceptionally(new NoRouteException(r.channel, r.targetId));
            } else if (cause instanceof CancellationException) {
                r.future.completeExceptionally(new IllegalStateException(
                        "No delivery receipt for " + r.subject + " within " + timeout + ": " + cause.getMessage(), cause));
            } else {
                r.future.completeExceptionally(cause);
            }
        });
    }

    private static boolean noResponders(CompletableFuture<Message> reply, Throwable cause) {
        if (cause instanceof JetStreamStatusException status) {
            return status.getStatus().getCode() == 503;
        }
        if (cause instanceof CancellationException && reply instanceof NatsRequestCompletableFuture nats) {
            // jnats cancels the future on "no responders", and also on a timeout or while closing.
            return !nats.wasCancelledTimedOut() && !nats.wasCancelledClosing();
        }
        return false;
    }

    private void subscribeNow(Connection c, Subscribe s) throws Exception {
        Dispatcher d = dispatcher;
        String before = c.getLastError();
        Route previous = routes.put(s.subject, s.route);
        try {
            d.subscribe(s.subject);
            c.flush(timeout);
            refusal(c, before, "Subscription", s.subject);
        } catch (Exception e) {
            if (previous == null) {
                routes.remove(s.subject, s.route);
                d.unsubscribe(s.subject);
            } else {
                routes.replace(s.subject, s.route, previous);
            }
            throw e;
        }
        LOGGER.debug("Subscribed to {}", s.subject);
        s.future.complete(null);
    }

    /**
     * Throws if the server reported, since {@code before}, a permission violation on that
     * subject. The server sends its {@code -ERR} before the {@code PONG} of the flush that follows,
     * and jnats records it on its reader thread before it reads the {@code PONG}.
     */
    private static void refusal(Connection c, String before, String kind, String subject) {
        String now = c.getLastError();
        if (now != null && now != before && now.contains("Permissions Violation for " + kind)
                && now.contains("\"" + subject + "\"")) {
            throw new NatsPermissionException(now);
        }
    }

    private sealed interface Op permits Publish, Request, Subscribe, Unsubscribe, Stop {
        default void fail(Throwable error) {
            switch (this) {
                case Publish p -> p.future.completeExceptionally(error);
                case Request r -> r.future.completeExceptionally(error);
                case Subscribe s -> s.future.completeExceptionally(error);
                case Unsubscribe u -> u.future.completeExceptionally(error);
                case Stop ignored -> { }
            }
        }
    }

    private record Publish(String subject, byte[] data, CompletableFuture<Void> future) implements Op {}

    private record Request(String subject, String channel, String targetId, byte[] data,
                           CompletableFuture<Void> future) implements Op {}

    private record Subscribe(String subject, Route route, CompletableFuture<Void> future) implements Op {}

    private record Unsubscribe(String subject, CompletableFuture<Void> future) implements Op {}

    private enum Stop implements Op { INSTANCE }

    private record Route(String logical, BiConsumer<String, byte[]> handler) {}

    /**
     * Builder of {@link NatsTransport}: exactly one of {@link #config}, {@link #options} or
     * {@link #connection}.
     */
    public static final class Builder {
        private NatsConfig config;
        private Options options;
        private Connection connection;
        private String channelPrefix = "";
        private Duration timeout;

        private Builder() {
        }

        /**
         * Lets the transport open and own its connection, from a configuration.
         *
         * @param config settings of a connection the transport opens and owns
         * @return this builder
         */
        public Builder config(NatsConfig config) {
            this.config = config;
            return this;
        }

        /**
         * Lets the transport open and own its connection, from NATS options.
         *
         * @param options options of a connection the transport opens and owns
         * @return this builder
         */
        public Builder options(Options options) {
            this.options = options;
            return this;
        }

        /**
         * Uses a connection the application already opened.
         *
         * @param connection a connection the application owns; never closed by the transport
         * @return this builder
         */
        public Builder connection(Connection connection) {
            this.connection = connection;
            return this;
        }

        /**
         * A prefix for every subject (broadcast, unicast, ACK), so that environments sharing one
         * NATS do not see each other. Signed into every envelope. End it with a dot to make it a
         * subject token, which permissions can name: {@code "prod."} gives {@code prod.>}.
         *
         * @param channelPrefix the prefix, e.g. {@code "prod."}
         * @return this builder
         */
        public Builder channelPrefix(String channelPrefix) {
            this.channelPrefix = channelPrefix;
            return this;
        }

        /**
         * How long a publish waits for the server to confirm it, and a unicast for its
         * recipient's receipt. Overrides the config's. Default 10 seconds.
         *
         * @param timeout the timeout
         * @return this builder
         */
        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /**
         * Builds the transport.
         *
         * @return the transport
         * @throws IllegalStateException unless exactly one of config, options or connection was given
         */
        public NatsTransport build() {
            int given = (config != null ? 1 : 0) + (options != null ? 1 : 0) + (connection != null ? 1 : 0);
            if (given != 1) {
                throw new IllegalStateException("Give exactly one of config(), options() or connection()");
            }
            String prefix = channelPrefix == null ? "" : channelPrefix;
            if (config != null) {
                return new NatsTransport(optionsOf(config, prefix), null, prefix,
                        timeout != null ? timeout : config.timeout(), describe(config));
            }
            if (options != null) {
                return new NatsTransport(options, null, prefix, timeout, "the given options");
            }
            return new NatsTransport(null, connection, prefix, timeout, "the provided connection");
        }
    }
}
