package fr.traqueur.conduit.guarantees;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.packet.TargetablePacket;
import fr.traqueur.conduit.transport.NoRouteException;
import fr.traqueur.conduit.transport.Transport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Every statement of docs/guarantees.md, run against one real broker. Each broker runs on a fixed
 * host port, so that it can be stopped and started again at the same address.
 */
abstract class GuaranteesSuite {

    public record Note(int n) implements BroadcastPacket {}

    public record Direct(int n) implements TargetablePacket {}

    public record Slow(int millis) implements TargetableAcknowledgeablePacket<String> {}

    public record Ask() implements AcknowledgeablePacket<String> {}

    private final List<Conduit> conduits = new ArrayList<>();

    /** A new transport to the broker. */
    abstract Transport newTransport();

    /** The broker's container. */
    abstract GenericContainer<?> broker();

    @AfterEach
    void shutdownAll() {
        conduits.forEach(Conduit::shutdown);
    }

    // ===== Delivery =====

    @Test
    @DisplayName("send() completes once the broker accepted the packet, even if nobody listens")
    void sendWithoutReceiver() throws Exception {
        Conduit alone = started("alone");

        alone.send(new Note(1)).get(10, TimeUnit.SECONDS);

        assertThat(alone.metrics().sent()).isEqualTo(1);
    }

    @Test
    @DisplayName("A broadcast sent while the receiver is down is lost: nothing is kept for it")
    void broadcastWhileReceiverDownIsLost() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = started("receiver");
        receiver.shutdown();

        sender.send(new Note(1)).get(10, TimeUnit.SECONDS);

        List<Integer> received = new CopyOnWriteArrayList<>();
        Conduit restarted = conduit("receiver");
        restarted.registerHandler(Note.class, note -> { received.add(note.n()); });
        restarted.start();
        sender.send(new Note(2)).get(10, TimeUnit.SECONDS);
        await(() -> received.contains(2));
        Thread.sleep(500);
        assertThat(received).containsExactly(2);
    }

    @Test
    @DisplayName("A unicast to an instance that does not listen fails with NoRouteException")
    void unicastToAbsentInstance() {
        Conduit sender = started("sender");

        Throwable failure = catchThrowable(() -> sender.sendTo(new Direct(1), "nobody").get(10, TimeUnit.SECONDS));

        assertThat(failure).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOf(NoRouteException.class)
                .hasMessage("No instance 'nobody' listens on channel 'conduit:packets'");
    }

    @Test
    @DisplayName("2,000 broadcasts from one sender on one channel are handled in the order sent")
    void orderFromOneSender() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = conduit("receiver");
        List<Integer> received = new CopyOnWriteArrayList<>();
        receiver.registerHandler(Note.class, note -> { received.add(note.n()); });
        receiver.start();

        List<CompletableFuture<Void>> sent = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            sent.add(sender.send(new Note(i)));
        }
        CompletableFuture.allOf(sent.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        await(() -> received.size() == 2000);
        for (int i = 0; i < 2000; i++) {
            assertThat(received.get(i)).isEqualTo(i);
        }
    }

    @Test
    @DisplayName("A handler that throws is not called again: the packet is not redelivered")
    void failedHandlerIsNotRetried() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = conduit("receiver");
        AtomicInteger calls = new AtomicInteger();
        receiver.registerHandler(Note.class, note -> {
            calls.incrementAndGet();
            throw new IllegalStateException("boom");
        });
        receiver.start();

        sender.send(new Note(1)).get(10, TimeUnit.SECONDS);

        await(() -> receiver.metrics().handlerFailures() == 1);
        Thread.sleep(2000);
        assertThat(calls.get()).isEqualTo(1);
    }

    // ===== Replies =====

    @Test
    @DisplayName("An ACK timeout fails the sender's future, but does not stop the handler; its late reply is dropped")
    void ackTimeoutDoesNotCancelTheHandler() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = conduit("receiver");
        AtomicBoolean finished = new AtomicBoolean();
        receiver.registerHandler(Slow.class, (slow, reply) -> {
            Thread.sleep(slow.millis());
            finished.set(true);
            reply.ok("too late");
        });
        receiver.start();

        Throwable failure = catchThrowable(() ->
                sender.sendWithAck(new Slow(1500), "receiver", Duration.ofMillis(300)).get(10, TimeUnit.SECONDS));

        assertThat(failure).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(TimeoutException.class);
        assertThat(finished.get()).isFalse();
        await(finished::get);
        assertThat(sender.metrics().ackTimeouts()).isEqualTo(1);
    }

    @Test
    @DisplayName("A broadcast sendWithAck completes with the first answer; the others are dropped")
    void broadcastAckTakesTheFirstAnswer() throws Exception {
        Conduit sender = started("sender");
        Conduit fast = conduit("fast");
        Conduit slow = conduit("slow");
        AtomicBoolean slowAnswered = new AtomicBoolean();
        fast.registerHandler(Ask.class, (ask, reply) -> reply.ok("fast"));
        slow.registerHandler(Ask.class, (ask, reply) -> {
            Thread.sleep(500);
            reply.ok("slow");
            slowAnswered.set(true);
        });
        fast.start();
        slow.start();

        String answer = sender.sendWithAck(new Ask(), Duration.ofSeconds(10)).get(10, TimeUnit.SECONDS);

        assertThat(answer).isEqualTo("fast");
        await(slowAnswered::get);
    }

    // ===== Threads =====

    @Test
    @DisplayName("Handlers run on conduit-handler-<id>; futures complete on a thread of the transport")
    void threads() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = conduit("receiver");
        AtomicReference<String> handlerThread = new AtomicReference<>();
        receiver.registerHandler(Slow.class, (slow, reply) -> {
            handlerThread.set(Thread.currentThread().getName());
            Thread.sleep(slow.millis());
            reply.ok("done");
        });
        receiver.start();

        AtomicReference<String> sendThread = new AtomicReference<>();
        AtomicReference<String> replyThread = new AtomicReference<>();
        // The handler sleeps, so that both futures are still pending when the callbacks are attached
        CompletableFuture<String> reply = sender.sendWithAck(new Slow(500), "receiver", Duration.ofSeconds(10));
        reply.whenComplete((r, e) -> replyThread.set(Thread.currentThread().getName()));
        CompletableFuture<Void> send = sender.sendTo(new Direct(1), "receiver");
        send.whenComplete((r, e) -> sendThread.set(Thread.currentThread().getName()));
        // No get() here: a thread waiting in get() may run the callbacks itself
        await(() -> replyThread.get() != null && sendThread.get() != null);

        System.out.printf("%s threads: handler=%s, send future=%s, reply future=%s%n",
                getClass().getSimpleName(), handlerThread.get(), sendThread.get(), replyThread.get());
        assertThat(handlerThread.get()).isEqualTo("conduit-handler-receiver");
        assertThat(sendThread.get()).isNotEqualTo(Thread.currentThread().getName()).doesNotStartWith("conduit-handler");
        assertThat(replyThread.get()).isNotEqualTo(Thread.currentThread().getName()).doesNotStartWith("conduit-handler");
    }

    // ===== Broker outages =====

    @Test
    @DisplayName("Broker stopped: send fails at once, nothing is buffered; restarted: both instances reconnect by themselves")
    void brokerRestart() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = conduit("receiver");
        List<Integer> received = new CopyOnWriteArrayList<>();
        receiver.registerHandler(Note.class, note -> { received.add(note.n()); });
        receiver.registerHandler(Direct.class, direct -> { received.add(-direct.n()); });
        receiver.start();

        DockerClient docker = DockerClientFactory.instance().client();
        docker.stopContainerCmd(broker().getContainerId()).withTimeout(0).exec();
        await(() -> !sender.transport().isConnected());

        long before = System.nanoTime();
        Throwable failure = catchThrowable(() -> sender.send(new Note(1)).get(10, TimeUnit.SECONDS));
        long failedAfterMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
        assertThat(failure).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Transport " + sender.transport().type() + " is not connected");
        assertThat(failedAfterMs).isLessThan(1000);

        docker.startContainerCmd(broker().getContainerId()).exec();
        long restarted = System.nanoTime();
        // The first broadcasts may still be lost while the subscriptions come back: keep sending
        AtomicInteger n = new AtomicInteger(100);
        await(() -> {
            if (sender.transport().isConnected()) {
                sender.send(new Note(n.incrementAndGet()));
            }
            Thread.sleep(200);
            return received.stream().anyMatch(i -> i > 100);
        }, Duration.ofSeconds(60));
        long backAfterMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - restarted);
        sender.sendTo(new Direct(7), "receiver").get(10, TimeUnit.SECONDS);
        await(() -> received.contains(-7));

        System.out.printf("%s restart: send failed after %d ms, delivery back %d ms after the broker started%n",
                getClass().getSimpleName(), failedAfterMs, backAfterMs);
        assertThat(received).doesNotContain(1);
    }

    @Test
    @DisplayName("Broker frozen, connection open: send() returns at once, its future waits until the broker answers")
    void frozenBroker() throws Exception {
        Conduit sender = started("sender");
        Conduit receiver = conduit("receiver");
        List<Integer> received = new CopyOnWriteArrayList<>();
        receiver.registerHandler(Note.class, note -> { received.add(note.n()); });
        receiver.start();

        DockerClient docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(broker().getContainerId()).exec();
        CompletableFuture<Void> send;
        try {
            long before = System.nanoTime();
            send = sender.send(new Note(1));
            long returnedAfterMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
            Thread.sleep(3000);
            System.out.printf("%s frozen: send() returned after %d ms; after 3 s the future is %s, connected=%s%n",
                    getClass().getSimpleName(), returnedAfterMs, send.isDone() ? "done" : "pending",
                    sender.transport().isConnected());
            assertThat(returnedAfterMs).isLessThan(100);
            assertThat(send).isNotDone();
            assertThat(sender.transport().isConnected()).isTrue();
        } finally {
            docker.unpauseContainerCmd(broker().getContainerId()).exec();
        }
        send.get(30, TimeUnit.SECONDS);
        await(() -> received.contains(1));
    }

    @Test
    @EnabledIfSystemProperty(named = "guarantees.long", matches = "true")
    @DisplayName("Broker frozen for 75 s: how long the send future waits (long: -Dguarantees.long=true)")
    void frozenBrokerBound() throws Exception {
        Conduit sender = started("sender");
        DockerClient docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(broker().getContainerId()).exec();
        long before = System.nanoTime();
        try {
            Throwable failure = catchThrowable(() -> sender.send(new Note(1)).get(75, TimeUnit.SECONDS));
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
            System.out.printf("%s frozen 75 s: the future %s after %d ms%n", getClass().getSimpleName(),
                    failure == null ? "succeeded"
                            : failure instanceof TimeoutException ? "was still pending"
                            : "failed with " + failure.getCause(), ms);
        } finally {
            docker.unpauseContainerCmd(broker().getContainerId()).exec();
        }
    }

    // ===== Helpers =====

    Conduit conduit(String id) {
        Conduit conduit = Conduit.builder()
                .transport(newTransport())
                .instanceId(id)
                .unregistered()
                .build();
        conduit.registerPacket(Note.class);
        conduit.registerPacket(Direct.class);
        conduit.registerPacket(Slow.class);
        conduit.registerPacket(Ask.class);
        conduits.add(conduit);
        return conduit;
    }

    Conduit started(String id) {
        Conduit conduit = conduit(id);
        try {
            conduit.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return conduit;
    }

    interface Condition {
        boolean holds() throws Exception;
    }

    static void await(Condition condition) throws Exception {
        await(condition, Duration.ofSeconds(20));
    }

    static void await(Condition condition, Duration atMost) throws Exception {
        long deadline = System.nanoTime() + atMost.toNanos();
        while (!condition.holds()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Condition not met within " + atMost);
            }
            Thread.sleep(50);
        }
    }

    /** A free port on this host, to bind the broker to a fixed address that survives a restart. */
    static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Binds the container's port to the given host port. */
    static <T extends GenericContainer<?>> T fixedPort(T container, int containerPort, int hostPort) {
        container.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                new PortBinding(Ports.Binding.bindPort(hostPort), new ExposedPort(containerPort))));
        return container;
    }
}
