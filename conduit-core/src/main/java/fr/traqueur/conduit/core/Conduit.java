package fr.traqueur.conduit.core;

import fr.traqueur.conduit.compression.Compressor;
import fr.traqueur.conduit.compression.NoOpCompressor;
import fr.traqueur.conduit.handler.AckHandler;
import fr.traqueur.conduit.handler.PacketHandler;
import fr.traqueur.conduit.handler.Reply;
import fr.traqueur.conduit.internal.HandlerRegistry;
import fr.traqueur.conduit.internal.PacketEnvelope;
import fr.traqueur.conduit.internal.PacketRegistry;
import fr.traqueur.conduit.internal.PacketRegistry.Registration;
import fr.traqueur.conduit.internal.ReplyTypes;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.Packet;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.packet.TargetablePacket;
import fr.traqueur.conduit.security.EnvelopeSigner;
import fr.traqueur.conduit.security.EnvelopeVerifier;
import fr.traqueur.conduit.security.EnvelopeVerifier.Verdict;
import fr.traqueur.conduit.serialization.JsonSerializer;
import fr.traqueur.conduit.serialization.Serializer;
import fr.traqueur.conduit.transport.Transport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Type;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Main entry point of Conduit: registers packet types and handlers, sends packets, receives them,
 * and routes acknowledgments.
 *
 * <p>Instances built normally are kept in a static registry: the first becomes the default one
 * ({@link #getInstance()}), used by the default methods of {@link Packet}, and each can be found
 * by name ({@link #getInstance(String)}). An instance built
 * {@linkplain Builder#unregistered() unregistered} stays out of that registry.</p>
 *
 * <p>Packet types and handlers may be registered and removed at any time, before or after
 * {@link #start()}, concurrently with reception. Channels are reference-counted: a custom channel
 * is subscribed while at least one registered type uses it.</p>
 *
 * <p>Acknowledgments travel back on a reply channel per instance,
 * {@code <defaultChannel>:ack}, unicast to the requester: it is subscribed once at start, and an
 * ACK request costs a single publish. A broadcast is answered only by instances whose handler
 * ran: one that does not know the type, has no handler or cannot decode the packet stays silent,
 * so it can never answer before the instance that does the work.</p>
 *
 * <p>Threads: handlers run on the {@linkplain Builder#handlerExecutor(Executor) handler
 * executor}, by default a single thread owned by this instance, never the transport's I/O
 * thread. The futures returned by {@code send*} complete on a transport thread (or, for an ACK
 * timeout, on the JDK's delay thread): continue on your own thread with
 * {@code thenAcceptAsync(callback, executor)}, e.g. the server's main thread.</p>
 *
 * <p>Limits: an envelope larger than {@linkplain Builder#maxEnvelopeBytes(int) maxEnvelopeBytes}
 * (1 MiB by default) is neither sent nor read, and at most
 * {@linkplain Builder#maxPendingHandlers(int) maxPendingHandlers} packets (10,000 by default) wait
 * for their handler: beyond, a packet is rejected rather than queued, so that a flood or a slow
 * handler cannot exhaust the memory. Reception never blocks the transport.</p>
 *
 * @author Traqueur
 */
public class Conduit {

    private static final Logger LOGGER = LoggerFactory.getLogger(Conduit.class);

    /** The default {@linkplain Builder#maxEnvelopeBytes(int) envelope size limit}: 1 MiB. */
    public static final int DEFAULT_MAX_ENVELOPE_BYTES = 1024 * 1024;

    /** The default {@linkplain Builder#maxPendingHandlers(int) limit of packets waiting for their handler}. */
    public static final int DEFAULT_MAX_PENDING_HANDLERS = 10_000;

    private static final Map<String, Conduit> instances = new ConcurrentHashMap<>();
    private static volatile Conduit defaultInstance;

    private static final Duration START_TIMEOUT = Duration.ofSeconds(30);
    private static final long REFUSAL_LOG_INTERVAL_MS = 60_000L;
    private static final int LOG_KEYS_CAP = 4096;

    private final Transport transport;
    private final Serializer serializer;
    private final Compressor compressor;
    private final String defaultChannel;
    private final String ackChannel;
    private final String instanceId;
    private final String registryKey;
    private final boolean requireWireNames;
    private final Executor handlerExecutor;
    private final ExecutorService ownedHandlerExecutor;
    private final EnvelopeSigner signer;
    private final EnvelopeVerifier verifier;
    private final Duration maxClockSkew;
    private final int maxEnvelopeBytes;
    private final int maxPendingHandlers;
    private final Clock clock;

    private final PacketRegistry packetRegistry = new PacketRegistry();
    private final HandlerRegistry handlerRegistry = new HandlerRegistry();
    private final ConduitMetrics metrics = new ConduitMetrics();

    // Guards channel reference counts and the started/shutdown transitions.
    private final Object lifecycleLock = new Object();
    private final Map<String, ChannelState> channels = new HashMap<>();
    private volatile boolean started;
    private volatile boolean shutdown;

    private final Map<String, PendingAck> pendingAcks = new ConcurrentHashMap<>();
    private final ReplayGuard replayGuard = new ReplayGuard();
    private final Map<String, Long> lastRefusalLog = new ConcurrentHashMap<>();
    private final Set<String> loggedUnknownTypes = ConcurrentHashMap.newKeySet();

    private final BiConsumer<String, byte[]> broadcastHandler = (ch, data) -> handleIncoming(ch, data, true);
    private final BiConsumer<String, byte[]> unicastHandler = (ch, data) -> handleIncoming(ch, data, false);

    private Conduit(Builder b, String registryKey) {
        this.transport = b.transport;
        this.serializer = b.serializer;
        this.compressor = b.compressor;
        this.defaultChannel = b.defaultChannel;
        this.ackChannel = b.defaultChannel + ":ack";
        this.instanceId = b.instanceId;
        this.registryKey = registryKey;
        this.requireWireNames = b.requireWireNames;
        if (b.handlerExecutor != null) {
            this.handlerExecutor = b.handlerExecutor;
            this.ownedHandlerExecutor = null;
        } else {
            String threadName = "conduit-handler-" + (registryKey != null ? registryKey : b.instanceId);
            this.ownedHandlerExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, threadName);
                t.setDaemon(true);
                return t;
            });
            this.handlerExecutor = ownedHandlerExecutor;
        }
        this.signer = b.signer;
        this.verifier = b.verifier;
        this.maxClockSkew = b.maxClockSkew;
        this.maxEnvelopeBytes = b.maxEnvelopeBytes;
        this.maxPendingHandlers = b.maxPendingHandlers;
        this.clock = b.clock;

        LOGGER.info("Conduit initialized with transport: {}, serializer: {}, compressor: {}, signed: {}, verified: {}",
                transport.type(), serializer.type(), compressor.type(), signer != null, verifier != null);
    }

    /**
     * Gets the default instance: the first one built without {@link Builder#unregistered()}.
     *
     * @return the default instance
     * @throws IllegalStateException if there is none
     */
    public static Conduit getInstance() {
        Conduit instance = defaultInstance;
        if (instance == null) {
            throw new IllegalStateException("No default Conduit instance: build one with Conduit.builder()...build() "
                    + "(an instance built with .unregistered() never becomes the default), "
                    + "or send through the instance itself with conduit.send(packet)");
        }
        return instance;
    }

    /**
     * Gets a named instance.
     *
     * @param name the name given with {@link Builder#name(String)}, or else the instance id
     * @return the instance
     * @throws IllegalArgumentException if no instance has that name
     */
    public static Conduit getInstance(String name) {
        Conduit conduit = instances.get(name);
        if (conduit == null) {
            throw new IllegalArgumentException("No Conduit instance named: " + name);
        }
        return conduit;
    }

    // ===== Registration =====

    /**
     * Registers a packet type under its {@link PacketMeta#wire() wire name}, or its simple class
     * name when it has none. After {@link #start()}, subscribes its channel if no other type uses
     * it yet.
     *
     * @param packetClass the packet class
     * @return a future that completes once the type's channel is subscribed (immediately before
     *         start, or when the channel already was). If it fails, registering the type again
     *         retries the subscription
     * @throws IllegalArgumentException if wire names are required and the class has none
     * @throws IllegalStateException    if the wire name belongs to another class, or the class is
     *                                  already registered under another name
     */
    public CompletableFuture<Void> registerPacket(Class<? extends Packet> packetClass) {
        Objects.requireNonNull(packetClass, "packetClass");
        PacketMeta meta = packetClass.getAnnotation(PacketMeta.class);
        String wire;
        if (meta != null && !meta.wire().isEmpty()) {
            wire = meta.wire();
        } else if (requireWireNames) {
            throw new IllegalArgumentException("Packet " + packetClass.getName() + " has no wire name, and this Conduit "
                    + "requires one: annotate it with @PacketMeta(wire = \"...\") or use registerPacket(wireName, class)");
        } else {
            wire = packetClass.getSimpleName();
        }
        return registerPacket(wire, packetClass);
    }

    /**
     * Registers a packet type under an explicit wire name (which takes precedence over
     * {@link PacketMeta#wire()}). Registering the same class under the same name again does nothing.
     *
     * @param wireName    the wire name
     * @param packetClass the packet class
     * @return a future, as for {@link #registerPacket(Class)}
     * @throws IllegalArgumentException if the wire name is blank
     * @throws IllegalStateException    if the wire name belongs to another class, or the class is
     *                                  already registered under another name
     */
    public CompletableFuture<Void> registerPacket(String wireName, Class<? extends Packet> packetClass) {
        Objects.requireNonNull(packetClass, "packetClass");
        if (wireName == null || wireName.isBlank()) {
            throw new IllegalArgumentException("Wire name of " + packetClass.getName() + " must not be blank");
        }
        String channel = channelOf(packetClass);
        if (channel.equals(ackChannel)) {
            throw new IllegalArgumentException("Channel " + ackChannel + " is reserved for acknowledgments");
        }
        synchronized (lifecycleLock) {
            boolean added = packetRegistry.register(wireName, packetClass, channel);
            metrics.track(wireName);
            if (channel.equals(defaultChannel)) {
                return CompletableFuture.completedFuture(null);
            }
            ChannelState state = channels.computeIfAbsent(channel, c -> new ChannelState());
            if (added) {
                state.refs++;
            }
            // Subscribe the first user of the channel, or retry a subscription that failed (e.g.
            // during a reconnection): registering the type again is how a caller retries.
            if (started && ((added && state.refs == 1) || state.subscribed.isCompletedExceptionally())) {
                state.subscribed = subscribeChannel(channel);
            }
            LOGGER.debug("Registered packet {} as '{}' on channel {}", packetClass.getName(), wireName, channel);
            return state.subscribed;
        }
    }

    /**
     * Removes a packet type and its handler. Its channel is unsubscribed when no other registered
     * type uses it; the default channel never is. A packet of this type received afterwards is
     * handled as an unknown type.
     *
     * @param packetClass the packet class
     * @return a future that completes once the channel is unsubscribed (immediately if it is kept)
     */
    public CompletableFuture<Void> unregisterPacket(Class<? extends Packet> packetClass) {
        synchronized (lifecycleLock) {
            handlerRegistry.unregisterHandler(packetClass);
            Registration registration = packetRegistry.unregister(packetClass);
            if (registration == null || registration.channel().equals(defaultChannel)) {
                return CompletableFuture.completedFuture(null);
            }
            String channel = registration.channel();
            ChannelState state = channels.get(channel);
            if (--state.refs > 0) {
                return CompletableFuture.completedFuture(null);
            }
            channels.remove(channel);
            LOGGER.debug("Channel {} no longer used, unsubscribing", channel);
            return started ? unsubscribeChannel(channel) : CompletableFuture.completedFuture(null);
        }
    }

    /**
     * Registers the handler of a packet type, replacing any previous one.
     *
     * <p>For an {@link AcknowledgeablePacket} that declares {@code Void} as reply type, the
     * acknowledgment is sent when the handler returns normally. An acknowledgeable packet with any
     * other reply type needs an {@link AckHandler}, registered with
     * {@link #registerHandler(Class, AckHandler)}.</p>
     *
     * @param <T>         the packet type
     * @param packetClass the packet class
     * @param handler     the handler
     * @throws IllegalArgumentException for an acknowledgeable packet whose reply type is not
     *                                  {@code Void}
     */
    public <T extends Packet> void registerHandler(Class<T> packetClass, PacketHandler<T> handler) {
        Objects.requireNonNull(handler, "handler");
        Type replyType = ReplyTypes.of(packetClass);
        if (replyType != null && replyType != Void.class) {
            throw new IllegalArgumentException(packetClass.getSimpleName() + " replies with "
                    + replyType.getTypeName() + ": register a handler that takes (packet, reply)");
        }
        boolean acknowledged = replyType != null;
        handlerRegistry.register(packetClass, (packet, reply) -> {
            handler.handle(packetClass.cast(packet));
            if (acknowledged) {
                reply.ok(null);
            }
        });
        LOGGER.debug("Registered handler for: {}", packetClass.getName());
    }

    /**
     * Registers the handler of an acknowledgeable packet type, which answers through a
     * {@link Reply}, replacing any previous one.
     *
     * @param <T>         the packet type
     * @param <R>         the reply type
     * @param packetClass the packet class
     * @param handler     the handler
     * @throws IllegalArgumentException if the packet declares no concrete reply type
     */
    @SuppressWarnings("unchecked")
    public <T extends AcknowledgeablePacket<R>, R> void registerHandler(Class<T> packetClass, AckHandler<T, R> handler) {
        Objects.requireNonNull(handler, "handler");
        ReplyTypes.of(packetClass); // fails fast on a packet without a concrete reply type
        handlerRegistry.register(packetClass, (packet, reply) -> handler.handle(packetClass.cast(packet), (Reply<R>) reply));
        LOGGER.debug("Registered handler for: {}", packetClass.getName());
    }

    /**
     * Removes the handler of a packet type. The type stays registered: its unicast packets are
     * then answered with {@link AckException.Reason#NO_HANDLER} when they require an ACK (broadcasts are not
     * answered, see the class documentation).
     *
     * @param packetClass the packet class
     * @return whether a handler was removed
     */
    public boolean unregisterHandler(Class<? extends Packet> packetClass) {
        return handlerRegistry.unregisterHandler(packetClass);
    }

    // ===== Sending =====

    /**
     * Broadcasts a packet to every instance listening on its channel.
     *
     * <p>Each method accepts exactly the packets whose interface offers it, as the default
     * methods of the packet interfaces do:</p>
     * <ul>
     *   <li>{@link Packet}: {@code send};</li>
     *   <li>{@link TargetablePacket}: {@code sendTo};</li>
     *   <li>{@link AcknowledgeablePacket}: {@code sendWithAck(packet, timeout)};</li>
     *   <li>{@link TargetableAcknowledgeablePacket}: {@code sendWithAck(packet, targetId, timeout)}
     *       only: a targetable packet is never broadcast.</li>
     * </ul>
     * <p>Any other call throws an {@link UnsupportedOperationException} naming the right method.</p>
     *
     * @param packet the packet
     * @return a future that completes once the transport published it, and fails if the type is
     *         not registered, serialization failed, this instance is shut down, the transport is
     *         disconnected, or the backend refused the publication
     */
    public CompletableFuture<Void> send(Packet packet) {
        Objects.requireNonNull(packet, "packet");
        if (packet instanceof TargetablePacket && packet instanceof AcknowledgeablePacket) {
            throw unsupported(packet, "send()", "sendWithAck(packet, targetId, timeout)");
        }
        if (packet instanceof TargetablePacket) {
            throw unsupported(packet, "send()", "sendTo(packet, targetId)");
        }
        if (packet instanceof AcknowledgeablePacket) {
            throw unsupported(packet, "send()", "sendWithAck(packet, timeout)");
        }
        return publish(packet, null, null);
    }

    /**
     * Sends a packet to one instance.
     *
     * @param packet   the packet
     * @param targetId the target instance id
     * @return a future, as for {@link #send(Packet)}; it also fails with a
     *         {@link fr.traqueur.conduit.transport.NoRouteException} when no instance with that
     *         id listens on the packet's channel
     * @throws UnsupportedOperationException unless the packet is a {@link TargetablePacket}
     *                                       without acknowledgment
     */
    public CompletableFuture<Void> sendTo(TargetablePacket packet, String targetId) {
        Objects.requireNonNull(packet, "packet");
        Objects.requireNonNull(targetId, "targetId");
        if (packet instanceof AcknowledgeablePacket) {
            throw unsupported(packet, "sendTo()", "sendWithAck(packet, targetId, timeout)");
        }
        return publish(packet, targetId, null);
    }

    /**
     * Broadcasts a packet and waits for the first reply.
     *
     * @param <R>     the reply type
     * @param packet  the packet
     * @param timeout how long to wait for the reply, strictly positive
     * @return a future of the reply; fails as {@link #send(Packet)} does, with a
     *         {@link TimeoutException} if no reply arrived in time, or with an
     *         {@link AckException} if the receiver answered without a value
     * @throws UnsupportedOperationException for a {@link TargetableAcknowledgeablePacket}, which is
     *                                       never broadcast
     * @throws IllegalArgumentException      if the timeout is zero or negative
     */
    public <R> CompletableFuture<R> sendWithAck(AcknowledgeablePacket<R> packet, Duration timeout) {
        Objects.requireNonNull(packet, "packet");
        requirePositive(timeout);
        if (packet instanceof TargetablePacket) {
            throw unsupported(packet, "a broadcast sendWithAck()", "sendWithAck(packet, targetId, timeout)");
        }
        return publishWithAck(packet, null, timeout);
    }

    /**
     * Sends a packet to one instance and waits for its reply.
     *
     * @param <R>       the reply type
     * @param packet    the packet
     * @param targetId  the target instance id
     * @param timeout   how long to wait for the reply, strictly positive
     * @return a future, as for {@link #sendWithAck(AcknowledgeablePacket, Duration)}
     * @throws IllegalArgumentException if the timeout is zero or negative
     */
    public <R> CompletableFuture<R> sendWithAck(TargetableAcknowledgeablePacket<R> packet, String targetId, Duration timeout) {
        Objects.requireNonNull(packet, "packet");
        Objects.requireNonNull(targetId, "targetId");
        requirePositive(timeout);
        return publishWithAck(packet, targetId, timeout);
    }

    private static void requirePositive(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
        }
    }

    private static UnsupportedOperationException unsupported(Packet packet, String method, String instead) {
        return new UnsupportedOperationException(packet.getClass().getSimpleName() + " does not support " + method
                + ": use " + instead);
    }

    private CompletableFuture<Void> publish(Packet packet, String targetId, String packetId) {
        Registration registration = packetRegistry.byClass(packet.getClass());
        if (registration == null) {
            metrics.recordSendFailure(null);
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Packet " + packet.getClass().getName() + " is not registered"));
        }
        String wire = registration.wireName();
        CompletableFuture<Void> published;
        try {
            if (shutdown) {
                throw new IllegalStateException("Conduit " + instanceId + " is shut down");
            }
            if (!transport.isConnected()) {
                throw new IllegalStateException("Transport " + transport.type() + " is not connected");
            }
            byte[] data = wrapPacket(packet, registration, targetId,
                    packetId != null ? packetId : UUID.randomUUID().toString(),
                    packetId != null ? ackChannel : null);
            published = targetId == null
                    ? transport.broadcast(registration.channel(), data)
                    : transport.sendTo(registration.channel(), targetId, data);
        } catch (Exception e) {
            published = CompletableFuture.failedFuture(e);
        }
        CompletableFuture<Void> result = new CompletableFuture<>();
        published.whenComplete((v, error) -> {
            if (error == null) {
                metrics.recordSent(wire);
                result.complete(null);
            } else {
                Throwable cause = unwrap(error);
                metrics.recordSendFailure(wire);
                LOGGER.debug("Failed to send packet {} on {}", wire, registration.channel(), cause);
                result.completeExceptionally(cause);
            }
        });
        return result;
    }

    @SuppressWarnings("unchecked")
    private <R> CompletableFuture<R> publishWithAck(Packet packet, String targetId, Duration timeout) {
        String packetId = UUID.randomUUID().toString();
        Registration registration = packetRegistry.byClass(packet.getClass());
        String wire = registration != null ? registration.wireName() : null;
        PendingAck pending = new PendingAck(new CompletableFuture<>(), targetId, wire,
                registration != null ? registration.replyType() : null);
        pendingAcks.put(packetId, pending);
        CompletableFuture<R> future = (CompletableFuture<R>) pending.future;
        future.whenComplete((ack, error) -> {
            pendingAcks.remove(packetId);
            if (error instanceof TimeoutException) {
                metrics.recordAckTimeout(wire);
                LOGGER.debug("ACK for {} ({}) timed out after {}", wire, packetId, timeout);
            }
        });
        long nanos;
        try {
            nanos = timeout.toNanos();
        } catch (ArithmeticException tooLong) { // beyond ~292 years: as good as never
            nanos = Long.MAX_VALUE;
        }
        future.orTimeout(nanos, TimeUnit.NANOSECONDS);
        publish(packet, targetId, packetId).whenComplete((v, error) -> {
            if (error != null) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    // ===== Lifecycle =====

    /**
     * Connects the transport and subscribes the default channel, the reply channel and the
     * channel of every registered type. Returns once every subscription is active.
     *
     * <p>If a subscription fails or times out, the transport is closed again and this instance
     * is left not started, so that {@code start()} can be called again.</p>
     *
     * @throws Exception if the connection or a subscription fails
     */
    public void start() throws Exception {
        List<CompletableFuture<Void>> subscriptions = new ArrayList<>();
        synchronized (lifecycleLock) {
            if (shutdown) {
                throw new IllegalStateException("Conduit was shut down");
            }
            if (started) {
                throw new IllegalStateException("Conduit already started");
            }
            transport.connect();
            subscriptions.add(subscribeChannel(defaultChannel));
            subscriptions.add(safely(() -> transport.subscribeUnicast(ackChannel, instanceId, unicastHandler)));
            for (Map.Entry<String, ChannelState> entry : channels.entrySet()) {
                entry.getValue().subscribed = subscribeChannel(entry.getKey());
                subscriptions.add(entry.getValue().subscribed);
            }
            started = true;
        }
        try {
            CompletableFuture.allOf(subscriptions.toArray(new CompletableFuture[0]))
                    .get(START_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            Exception failure = e instanceof ExecutionException && e.getCause() instanceof Exception cause ? cause : e;
            abortStart(failure);
            throw failure;
        }
        LOGGER.info("Conduit started on {} channel(s) with instanceId: {}", channels.size() + 1, instanceId);
    }

    /** Undoes a start whose subscriptions failed, so that it can be retried. */
    private void abortStart(Exception failure) {
        synchronized (lifecycleLock) {
            started = false;
        }
        LOGGER.error("Conduit {} failed to start, closing the transport so that start() can be retried", instanceId, failure);
        try {
            transport.close();
        } catch (Exception closeError) {
            failure.addSuppressed(closeError);
        }
    }

    /**
     * Shuts down: leaves the registry, fails the pending acknowledgments, closes the transport,
     * then stops the handler thread if this instance owns it (handlers already queued still run).
     * Packets that arrive meanwhile are dropped, and sending fails from now on.
     */
    public void shutdown() {
        synchronized (lifecycleLock) {
            if (shutdown) {
                return;
            }
            shutdown = true;
            started = false;
        }
        LOGGER.info("Shutting down Conduit {}...", instanceId);
        if (registryKey != null) {
            synchronized (Conduit.class) {
                instances.remove(registryKey, this);
                if (defaultInstance == this) {
                    defaultInstance = null;
                }
            }
        }
        IllegalStateException closed = new IllegalStateException("Conduit shut down");
        pendingAcks.values().forEach(p -> p.future.completeExceptionally(closed));
        pendingAcks.clear();
        try {
            transport.close();
        } catch (Exception e) {
            LOGGER.error("Error while closing transport {}", transport.type(), e);
        }
        if (ownedHandlerExecutor != null) {
            ownedHandlerExecutor.shutdown();
        }
        LOGGER.info("Conduit shutdown complete");
    }

    /**
     * Shuts down every registered instance and clears the registry. Package-private: for tests.
     */
    static void resetAll() {
        for (Conduit conduit : List.copyOf(instances.values())) {
            conduit.shutdown();
        }
        synchronized (Conduit.class) {
            instances.clear();
            defaultInstance = null;
        }
    }

    // ===== Accessors =====

    /** {@return this instance id, the unicast address of this instance} */
    public String instanceId() { return instanceId; }

    /** {@return the default channel} */
    public String defaultChannel() { return defaultChannel; }

    /** {@return the transport} */
    public Transport transport() { return transport; }

    /** {@return the counters of this instance} */
    public ConduitMetrics metrics() { return metrics; }

    /** {@return whether {@link #start()} completed and {@link #shutdown()} was not called} */
    public boolean isStarted() { return started; }

    // ===== Reception =====

    private void handleIncoming(String channel, byte[] data, boolean broadcast) {
        if (shutdown) {
            return; // Delivered while shutting down: the application may already be gone.
        }
        try {
            receive(channel, data, broadcast);
        } catch (RuntimeException e) {
            // Never let anything climb back into the transport's delivery thread.
            LOGGER.error("Unexpected failure while handling a packet on {}", channel, e);
        }
    }

    private void receive(String channel, byte[] data, boolean broadcast) {
        if (data.length > maxEnvelopeBytes) {
            refuse(null, data.length + " bytes on " + channel + ", over maxEnvelopeBytes (" + maxEnvelopeBytes + ")");
            return;
        }
        PacketEnvelope envelope;
        try {
            envelope = PacketEnvelope.decode(data);
        } catch (PacketEnvelope.MalformedEnvelopeException e) {
            refuse(null, "malformed envelope on " + channel + ": " + e.getMessage());
            return;
        }
        if (broadcast && instanceId.equals(envelope.senderId())) {
            return; // Our own broadcast, echoed back by the transport.
        }

        // Routing: the envelope must have been built for exactly where it arrived. Checked even
        // unsigned (cheap); with a verifier, it is what stops a signed packet replayed elsewhere.
        if (!envelope.namespace().equals(transport.channelPrefix()) || !envelope.channel().equals(channel)) {
            refuse(envelope, "built for channel '" + envelope.namespace() + envelope.channel()
                    + "', received on '" + transport.channelPrefix() + channel + "'");
            return;
        }
        if (broadcast ? envelope.target() != null : !instanceId.equals(envelope.target())) {
            refuse(envelope, "built for target " + envelope.target() + ", received "
                    + (broadcast ? "as a broadcast" : "by " + instanceId));
            return;
        }
        if (envelope.isAckResponse() != (!broadcast && channel.equals(ackChannel))) {
            refuse(envelope, envelope.isAckResponse() ? "ACK response off the reply channel" : "packet on the reply channel");
            return;
        }

        if (verifier != null && !authenticate(envelope)) {
            return;
        }

        if (envelope.isAckResponse()) {
            completeAck(envelope);
            return;
        }

        String wire = envelope.wireName();
        Registration registration = packetRegistry.byWire(wire);
        if (registration == null) {
            metrics.recordUnknownType();
            if (loggedUnknownTypes.size() < LOG_KEYS_CAP && loggedUnknownTypes.add(wire)) {
                LOGGER.debug("Unknown packet type '{}' on {} (logged once)", wire, channel);
            }
            answerUnhandled(envelope, AckException.Reason.UNKNOWN_TYPE);
            return;
        }

        Packet packet;
        try {
            packet = serializer.deserialize(compressor.decompress(envelope.payloadUnsafe()), registration.packetClass());
            if (packet == null) {
                throw new IllegalArgumentException("empty payload");
            }
        } catch (Exception e) {
            metrics.recordRefused(wire);
            if (logAllowed(envelope.senderId())) {
                LOGGER.warn("Cannot decode packet '{}' from {} (further failures from this sender muted for a minute)",
                        wire, envelope.senderId(), e);
            }
            answerUnhandled(envelope, AckException.Reason.CANNOT_DECODE); // the cause stays in the local log
            return;
        }
        metrics.recordReceived(wire);
        dispatch(envelope, packet, registration);
    }

    private boolean authenticate(PacketEnvelope envelope) {
        if (!envelope.isSigned()) {
            refuse(envelope, "unsigned envelope");
            return false;
        }
        Verdict verdict;
        try {
            verdict = verifier.verify(envelope.keyId(), envelope.signedData(), envelope.signature(), envelope);
        } catch (RuntimeException e) {
            LOGGER.error("Envelope verifier threw for {}", envelope, e);
            verdict = Verdict.refuse("verifier threw " + e);
        }
        if (verdict instanceof Verdict.Refused refused) {
            refuse(envelope, refused.reason());
            return false;
        }
        if (verdict == null) {
            refuse(envelope, "verifier returned no verdict");
            return false;
        }
        long now = clock.millis();
        long skew = Math.abs(now - envelope.timestampMillis());
        if (skew > maxClockSkew.toMillis()) {
            refuse(envelope, "timestamp off by " + skew + " ms (max " + maxClockSkew.toMillis() + " ms)");
            return false;
        }
        if (!replayGuard.firstSeen(envelope.keyId() + '/' + envelope.packetId(),
                envelope.timestampMillis() + maxClockSkew.toMillis(), now)) {
            refuse(envelope, "replayed packet id " + envelope.packetId());
            return false;
        }
        return true;
    }

    private void dispatch(PacketEnvelope envelope, Packet packet, Registration registration) {
        String wire = registration.wireName();
        EnvelopeReply reply = new EnvelopeReply(envelope, registration.replyType());
        if (metrics.enterHandlerQueue() > maxPendingHandlers) {
            metrics.leaveHandlerQueue();
            reject(envelope, wire, maxPendingHandlers + " packets already wait for their handler (maxPendingHandlers)");
            return;
        }
        Runnable task = () -> {
            metrics.leaveHandlerQueue();
            boolean found;
            try {
                found = handlerRegistry.dispatch(packet, reply);
            } catch (Throwable e) {
                metrics.recordHandlerFailure(wire);
                LOGGER.warn("Handler for packet '{}' failed", wire, e);
                reply.answer(AckException.Reason.HANDLER_FAILED); // the cause stays in the local log
                return;
            }
            if (!found) {
                LOGGER.debug("No handler for packet '{}'", wire);
                answerUnhandled(envelope, AckException.Reason.NO_HANDLER);
            }
        };
        try {
            handlerExecutor.execute(task);
        } catch (RuntimeException e) {
            // RejectedExecutionException, or whatever an executor throws instead of running the task
            // (Bukkit's scheduler on Folia: UnsupportedOperationException)
            metrics.leaveHandlerQueue();
            reject(envelope, wire, "the handler executor refused it (" + e + ")");
        }
    }

    /** Drops a packet this instance cannot take now: counted, logged at most once a minute per sender, NACKed. */
    private void reject(PacketEnvelope envelope, String wire, String why) {
        metrics.recordRejected(wire);
        if (logAllowed(envelope.senderId())) {
            LOGGER.warn("Rejected packet '{}' from {}: {} (further warnings for this sender muted for a minute)",
                    wire, envelope.senderId(), why);
        }
        answerUnhandled(envelope, AckException.Reason.REJECTED);
    }

    /**
     * The {@link Reply} given to a handler: answers the request once, and does nothing when the
     * sender asked for no reply.
     */
    private final class EnvelopeReply implements Reply<Object> {

        private final PacketEnvelope request;
        private final Type replyType;
        private final AtomicBoolean answered = new AtomicBoolean();

        EnvelopeReply(PacketEnvelope request, Type replyType) {
            this.request = request;
            this.replyType = replyType;
        }

        @Override
        public void ok(Object value) {
            if (!request.requiresAck() || !claim()) {
                return;
            }
            byte[] payload;
            try {
                payload = replyType == Void.class ? null : compressor.compress(serializer.serialize(value, replyType));
            } catch (Exception e) {
                metrics.recordHandlerFailure(request.wireName());
                LOGGER.warn("Cannot serialize the reply to '{}' as {}", request.wireName(), replyType.getTypeName(), e);
                sendAck(request, AckException.Reason.HANDLER_FAILED.code(), null, null);
                return;
            }
            sendAck(request, PacketEnvelope.STATUS_OK, null, payload);
        }

        @Override
        public void fail(String reason) {
            if (request.requiresAck() && claim()) {
                sendAck(request, AckException.Reason.REFUSED.code(), String.valueOf(reason), null);
            }
        }

        void answer(AckException.Reason reason) {
            if (request.requiresAck() && claim()) {
                sendAck(request, reason.code(), null, null);
            }
        }

        private boolean claim() {
            if (answered.compareAndSet(false, true)) {
                return true;
            }
            LOGGER.debug("Packet '{}' ({}) was already answered: further answers are ignored",
                    request.wireName(), request.packetId());
            return false;
        }
    }

    private void completeAck(PacketEnvelope envelope) {
        PendingAck pending = pendingAcks.get(envelope.ackId());
        if (pending == null) {
            LOGGER.trace("ACK {} matches no pending request (late, or another receiver answered first)", envelope.ackId());
            return;
        }
        if (pending.targetId != null && !pending.targetId.equals(envelope.senderId())) {
            refuse(envelope, "ACK from " + envelope.senderId() + " for a request sent to " + pending.targetId);
            return;
        }
        AckException.Reason reason = null;
        if (envelope.ackStatus() != PacketEnvelope.STATUS_OK) {
            reason = AckException.Reason.ofCode(envelope.ackStatus());
            if (reason == null) {
                refuse(envelope, "unknown ACK status " + envelope.ackStatus());
                return;
            }
        }
        if (!pendingAcks.remove(envelope.ackId(), pending)) {
            return;
        }
        if (reason != null) {
            pending.future.completeExceptionally(new AckException(reason, pending.wire, envelope.senderId(),
                    reason == AckException.Reason.REFUSED ? envelope.ackMessage() : null, null));
            return;
        }
        Object value;
        try {
            value = pending.replyType == Void.class ? null
                    : serializer.deserialize(compressor.decompress(envelope.payloadUnsafe()), pending.replyType);
        } catch (Exception e) {
            LOGGER.debug("Cannot decode the reply of {} to '{}'", envelope.senderId(), pending.wire, e);
            pending.future.completeExceptionally(new AckException(AckException.Reason.INVALID_REPLY, pending.wire,
                    envelope.senderId(), null, e));
            return;
        }
        pending.future.complete(value);
    }

    /**
     * NACKs a packet this instance cannot handle (unknown type, no handler, undecodable, refused
     * by the executor), but only when it was sent to this instance: on a broadcast, staying
     * silent lets the instance that does handle it answer, instead of losing the race to a NACK.
     */
    private void answerUnhandled(PacketEnvelope envelope, AckException.Reason reason) {
        if (envelope.target() != null && envelope.requiresAck()) {
            sendAck(envelope, reason.code(), null, null);
        }
    }

    /** Sends an ACK response if the envelope asked for one; never throws. */
    private void sendAck(PacketEnvelope request, byte status, String message, byte[] payload) {
        if (!request.requiresAck()) {
            return;
        }
        try {
            PacketEnvelope ack = PacketEnvelope.ackResponse(UUID.randomUUID().toString(), clock.millis(), instanceId,
                    transport.channelPrefix(), request.replyChannel(), request.senderId(), request.packetId(),
                    signer != null ? signer.keyId() : null, status, message, payload);
            byte[] data = ack.encode(signer);
            if (data.length > maxEnvelopeBytes && status != AckException.Reason.HANDLER_FAILED.code()) {
                metrics.recordHandlerFailure(request.wireName());
                LOGGER.warn("The answer to '{}' is {} bytes once encoded, over maxEnvelopeBytes ({}): answered {}",
                        request.wireName(), data.length, maxEnvelopeBytes, AckException.Reason.HANDLER_FAILED);
                sendAck(request, AckException.Reason.HANDLER_FAILED.code(), null, null);
                return;
            }
            transport.sendTo(request.replyChannel(), request.senderId(), data)
                    .whenComplete((v, error) -> {
                        if (error != null) {
                            LOGGER.warn("Failed to send ACK for {} to {}", request.packetId(), request.senderId(), unwrap(error));
                        }
                    });
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to send ACK for {} to {}", request.packetId(), request.senderId(), e);
        }
    }

    private void refuse(PacketEnvelope envelope, String reason) {
        metrics.recordRefused(envelope != null ? envelope.wireName() : null);
        if (envelope == null) {
            if (logAllowed("?")) {
                LOGGER.warn("Refused bytes: {} (further refusals of undecoded bytes muted for a minute)", reason);
            }
        } else if (logAllowed(envelope.senderId())) {
            LOGGER.warn("Refused envelope from {}: {} ({}; further refusals from this sender muted for a minute)",
                    envelope.senderId(), reason, envelope);
        }
    }

    /** At most one warning per sender per minute, for refusals and undecodable packets alike. */
    private boolean logAllowed(String sender) {
        long now = System.currentTimeMillis();
        if (lastRefusalLog.size() >= LOG_KEYS_CAP) {
            lastRefusalLog.clear(); // Senders are attacker-controlled: never let this map grow without bound.
        }
        Long previous = lastRefusalLog.get(sender);
        if (previous == null || now - previous >= REFUSAL_LOG_INTERVAL_MS) {
            lastRefusalLog.put(sender, now);
            return true;
        }
        return false;
    }

    // ===== Helpers =====

    private byte[] wrapPacket(Packet packet, Registration registration, String targetId, String packetId,
                              String replyChannel) throws Exception {
        byte[] payload = compressor.compress(serializer.serialize(packet, packet.getClass()));
        PacketEnvelope envelope = PacketEnvelope.packet(packetId, clock.millis(), instanceId,
                transport.channelPrefix(), registration.channel(), targetId, registration.wireName(),
                replyChannel, signer != null ? signer.keyId() : null, payload);
        byte[] data = envelope.encode(signer);
        if (data.length > maxEnvelopeBytes) {
            throw new IllegalArgumentException("Packet '" + registration.wireName() + "' is " + data.length
                    + " bytes once encoded, over maxEnvelopeBytes (" + maxEnvelopeBytes + ")");
        }
        return data;
    }

    private CompletableFuture<Void> subscribeChannel(String channel) {
        CompletableFuture<Void> broadcast = safely(() -> transport.subscribe(channel, broadcastHandler));
        CompletableFuture<Void> unicast = safely(() -> transport.subscribeUnicast(channel, instanceId, unicastHandler));
        CompletableFuture<Void> both = CompletableFuture.allOf(broadcast, unicast);
        both.whenComplete((v, error) -> {
            if (error != null) {
                LOGGER.error("Failed to subscribe channel {}", channel, unwrap(error));
            }
        });
        return both;
    }

    private CompletableFuture<Void> unsubscribeChannel(String channel) {
        CompletableFuture<Void> both = CompletableFuture.allOf(
                safely(() -> transport.unsubscribe(channel)),
                safely(() -> transport.unsubscribeUnicast(channel, instanceId)));
        both.whenComplete((v, error) -> {
            if (error != null) {
                LOGGER.error("Failed to unsubscribe channel {}", channel, unwrap(error));
            }
        });
        return both;
    }

    private String channelOf(Class<? extends Packet> packetClass) {
        PacketMeta meta = packetClass.getAnnotation(PacketMeta.class);
        return meta != null && !meta.channel().isEmpty() ? meta.channel() : defaultChannel;
    }

    private static CompletableFuture<Void> safely(java.util.function.Supplier<CompletableFuture<Void>> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static Throwable unwrap(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    private static final class ChannelState {
        int refs;
        CompletableFuture<Void> subscribed = CompletableFuture.completedFuture(null);
    }

    private record PendingAck(CompletableFuture<Object> future, String targetId, String wire, Type replyType) {}

    // ===== Builder =====

    /**
     * Creates a builder.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder of {@link Conduit}.
     */
    public static class Builder {

        private Transport transport;
        private Serializer serializer = new JsonSerializer();
        private Compressor compressor = new NoOpCompressor();
        private String defaultChannel = "conduit:packets";
        private String instanceId = UUID.randomUUID().toString();
        private String name;
        private boolean unregistered;
        private boolean requireWireNames;
        private Executor handlerExecutor;
        private EnvelopeSigner signer;
        private EnvelopeVerifier verifier;
        private Duration maxClockSkew = Duration.ofSeconds(30);
        private Clock clock = Clock.systemUTC();
        private int maxEnvelopeBytes = DEFAULT_MAX_ENVELOPE_BYTES;
        private int maxPendingHandlers = DEFAULT_MAX_PENDING_HANDLERS;

        private Builder() {
        }

        /**
         * The transport. Required.
         *
         * @param transport the transport
         * @return this builder
         */
        public Builder transport(Transport transport) {
            this.transport = transport;
            return this;
        }

        /**
         * The serializer. Default: {@link JsonSerializer}.
         *
         * @param serializer the serializer
         * @return this builder
         */
        public Builder serializer(Serializer serializer) {
            this.serializer = serializer;
            return this;
        }

        /**
         * The compressor. Default: {@link NoOpCompressor}.
         *
         * @param compressor the compressor
         * @return this builder
         */
        public Builder compressor(Compressor compressor) {
            this.compressor = compressor;
            return this;
        }

        /**
         * The channel of packets without a {@link PacketMeta#channel()}. Its {@code :ack} suffix is
         * this instance's reply channel. Default: {@code conduit:packets}.
         *
         * @param defaultChannel the default channel
         * @return this builder
         */
        public Builder defaultChannel(String defaultChannel) {
            this.defaultChannel = defaultChannel;
            return this;
        }

        /**
         * The unique id of this instance, its unicast address. Default: a random UUID.
         *
         * @param instanceId the instance id
         * @return this builder
         */
        public Builder instanceId(String instanceId) {
            this.instanceId = instanceId;
            return this;
        }

        /**
         * The name of this instance in the registry ({@link Conduit#getInstance(String)}).
         * Default: the instance id.
         *
         * @param name the registry name
         * @return this builder
         */
        public Builder name(String name) {
            this.name = name;
            return this;
        }

        /**
         * Keeps this instance out of the static registry: it is never returned by
         * {@link Conduit#getInstance()} nor {@link Conduit#getInstance(String)}, so the default
         * methods of {@link Packet} do not reach it. For several libraries embedding Conduit in
         * one JVM, each with its own instance.
         *
         * @return this builder
         */
        public Builder unregistered() {
            this.unregistered = true;
            return this;
        }

        /**
         * Refuses to register a packet type without an explicit wire name
         * ({@link PacketMeta#wire()} or {@link Conduit#registerPacket(String, Class)}).
         *
         * @return this builder
         */
        public Builder requireWireNames() {
            this.requireWireNames = true;
            return this;
        }

        /**
         * The executor every handler is called on. Decoding stays on the transport thread. Order of
         * reception is kept when the executor runs tasks one at a time in submission order. A task
         * the executor refuses, by throwing any exception from {@code execute}, drops the packet
         * (logged, counted in {@link ConduitMetrics#rejected()}, NACKed with
         * {@link AckException.Reason#REJECTED} if it was sent to this instance with an ACK request).
         * This executor is never shut down by Conduit.
         *
         * <p>Default: a single daemon thread owned by the instance and stopped by
         * {@link Conduit#shutdown()}: handlers run one at a time in order of reception, whatever
         * the transport, and may block (even on {@code sendWithAck(...).join()}) without stalling
         * reception. On a Minecraft server, pass the main-thread executor to touch the game from
         * handlers; {@code Runnable::run} runs them on the transport thread (fastest, but a
         * blocking handler then stalls all reception).</p>
         *
         * @param handlerExecutor the executor
         * @return this builder
         */
        public Builder handlerExecutor(Executor handlerExecutor) {
            this.handlerExecutor = Objects.requireNonNull(handlerExecutor, "handlerExecutor");
            return this;
        }

        /**
         * Signs every outgoing envelope, ACK responses included.
         *
         * @param signer the signer
         * @return this builder
         */
        public Builder signer(EnvelopeSigner signer) {
            this.signer = signer;
            return this;
        }

        /**
         * Verifies every incoming envelope, ACK responses included. Once set, an envelope is
         * refused (dropped, counted, never answered) if it is unsigned, refused by the verifier,
         * dated outside {@link #maxClockSkew(Duration)}, or a replay of one already accepted.
         *
         * @param verifier the verifier
         * @return this builder
         */
        public Builder verifier(EnvelopeVerifier verifier) {
            this.verifier = verifier;
            return this;
        }

        /**
         * How far an envelope's timestamp may be from this instance's clock, and how long its id
         * is remembered against replay. Only applies with a {@link #verifier(EnvelopeVerifier)}.
         * Default: 30 seconds.
         *
         * @param maxClockSkew the tolerance
         * @return this builder
         */
        public Builder maxClockSkew(Duration maxClockSkew) {
            this.maxClockSkew = maxClockSkew;
            return this;
        }

        /**
         * The largest envelope, in bytes, this instance sends or reads: header, signature and
         * (compressed) payload. Default: {@value Conduit#DEFAULT_MAX_ENVELOPE_BYTES} (1 MiB), the
         * default limit of a NATS server.
         *
         * <p>Sending a larger packet fails the future with an {@link IllegalArgumentException} and
         * sends nothing. A larger envelope received is refused before it is decoded (dropped,
         * counted in {@link ConduitMetrics#refused()}). A reply or refusal that would be larger is
         * replaced by a {@link AckException.Reason#HANDLER_FAILED HANDLER_FAILED} answer. Give every
         * instance of a bus the same limit.</p>
         *
         * @param maxEnvelopeBytes the limit, in bytes; {@link Integer#MAX_VALUE} for none
         * @return this builder
         * @throws IllegalArgumentException if the limit is not positive
         */
        public Builder maxEnvelopeBytes(int maxEnvelopeBytes) {
            if (maxEnvelopeBytes <= 0) {
                throw new IllegalArgumentException("maxEnvelopeBytes must be positive: " + maxEnvelopeBytes);
            }
            this.maxEnvelopeBytes = maxEnvelopeBytes;
            return this;
        }

        /**
         * How many received packets may wait for their handler to start, on any
         * {@linkplain #handlerExecutor(Executor) handler executor}. Default:
         * {@value Conduit#DEFAULT_MAX_PENDING_HANDLERS}.
         *
         * <p>Beyond, a packet is rejected instead of queued: dropped, counted in
         * {@link ConduitMetrics#rejected()}, logged at most once a minute per sender, and answered
         * with {@link AckException.Reason#REJECTED REJECTED} if it was sent to this instance with an
         * ACK request. {@link ConduitMetrics#pendingHandlers()} gives the current number.</p>
         *
         * @param maxPendingHandlers the limit; {@link Integer#MAX_VALUE} for none
         * @return this builder
         * @throws IllegalArgumentException if the limit is not positive
         */
        public Builder maxPendingHandlers(int maxPendingHandlers) {
            if (maxPendingHandlers <= 0) {
                throw new IllegalArgumentException("maxPendingHandlers must be positive: " + maxPendingHandlers);
            }
            this.maxPendingHandlers = maxPendingHandlers;
            return this;
        }

        /**
         * The clock that dates envelopes and checks their timestamps. Default: system UTC.
         *
         * @param clock the clock
         * @return this builder
         */
        public Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * Builds the instance and, unless {@link #unregistered()}, adds it to the registry (as the
         * default instance if there is none yet).
         *
         * @return the instance
         * @throws IllegalStateException if the transport is missing, or the registry name is taken
         */
        public Conduit build() {
            if (transport == null) {
                throw new IllegalStateException("Transport must be set");
            }
            Objects.requireNonNull(serializer, "serializer");
            Objects.requireNonNull(compressor, "compressor");
            Objects.requireNonNull(defaultChannel, "defaultChannel");
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(clock, "clock");
            if (maxClockSkew == null || maxClockSkew.isNegative() || maxClockSkew.isZero()) {
                throw new IllegalArgumentException("maxClockSkew must be positive");
            }
            if (unregistered) {
                return new Conduit(this, null);
            }
            String registryKey = name != null ? name : instanceId;
            Conduit conduit = new Conduit(this, registryKey);
            synchronized (Conduit.class) {
                if (instances.putIfAbsent(registryKey, conduit) != null) {
                    throw new IllegalStateException("A Conduit instance named '" + registryKey + "' already exists");
                }
                if (defaultInstance == null) {
                    defaultInstance = conduit;
                }
            }
            return conduit;
        }
    }
}
