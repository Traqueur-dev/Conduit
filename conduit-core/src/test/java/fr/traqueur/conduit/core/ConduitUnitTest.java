package fr.traqueur.conduit.core;

import fr.traqueur.conduit.memory.InMemoryBus;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.Packet;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.packet.TargetablePacket;
import fr.traqueur.conduit.security.HmacSigner;
import fr.traqueur.conduit.security.HmacVerifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class ConduitUnitTest {

    public record Ping(String value) implements Packet {}

    public record AckPing(String value) implements AcknowledgeablePacket {}

    @PacketMeta(channel = "custom")
    public record Custom(String value) implements Packet {}

    @AfterEach
    void reset() {
        Conduit.resetAll();
    }

    @Test
    @DisplayName("Packet.send() without a default instance fails with a clear message")
    void sendWithoutDefaultInstance() {
        assertThatThrownBy(() -> new Ping("x").send())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No default Conduit instance")
                .hasMessageContaining("unregistered");
    }

    @Test
    @DisplayName("An unregistered instance is neither the default nor found by name")
    void unregisteredStaysOutOfTheRegistry() {
        Conduit hidden = Conduit.builder().transport(new InMemoryBus().transport()).name("hidden").unregistered().build();

        assertThatThrownBy(Conduit::getInstance).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> Conduit.getInstance("hidden")).isInstanceOf(IllegalArgumentException.class);

        Conduit visible = Conduit.builder().transport(new InMemoryBus().transport()).name("visible").build();
        assertThat(Conduit.getInstance()).isSameAs(visible);
        assertThat(Conduit.getInstance("visible")).isSameAs(visible);
        hidden.shutdown();
        assertThat(Conduit.getInstance()).isSameAs(visible);
    }

    @Test
    @DisplayName("Two instances under one registry name are refused")
    void duplicateNameIsRefused() {
        Conduit.builder().transport(new InMemoryBus().transport()).name("dup").build();
        assertThatThrownBy(() -> Conduit.builder().transport(new InMemoryBus().transport()).name("dup").build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dup");
    }

    @Test
    @DisplayName("Shutdown fails the pending ACKs and removes the instance from the registry")
    void shutdownFailsPendingAcks() throws Exception {
        InMemoryBus bus = new InMemoryBus();
        Conduit conduit = Conduit.builder().transport(bus.transport()).name("x").build();
        conduit.registerPacket(AckPing.class);
        conduit.start();

        var pending = conduit.sendWithAck(new AckPing("nobody answers"), 60_000);
        conduit.shutdown();

        assertThat(pending).isCompletedExceptionally();
        assertThatThrownBy(() -> Conduit.getInstance("x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(conduit::start).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Secrets never appear in toString()")
    void secretsStayOutOfToString() {
        byte[] secret = "super-secret-value-32-bytes-long".getBytes(StandardCharsets.UTF_8);
        assertThat(HmacSigner.sha256("k", secret).toString()).doesNotContain("super-secret");
        assertThat(HmacVerifier.sha256(Map.of("k", secret)).toString()).doesNotContain("super-secret").contains("k");
    }

    @Test
    @DisplayName("The reply channel is reserved")
    void ackChannelIsReserved() {
        @PacketMeta(channel = "conduit:packets:ack")
        record Squatter() implements Packet {}
        Conduit conduit = Conduit.builder().transport(new InMemoryBus().transport()).unregistered().build();
        assertThatThrownBy(() -> conduit.registerPacket(Squatter.class)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("A packet delivered while shutting down reaches no handler")
    void nothingIsDispatchedAfterShutdown() throws Exception {
        InMemoryBus bus = new InMemoryBus();
        ForwardingTransport receiving = new ForwardingTransport(bus.transport());
        receiving.keepDeliveringAfterClose = true;
        Conduit sender = Conduit.builder().transport(bus.transport()).instanceId("a").unregistered().build();
        Conduit receiver = Conduit.builder().transport(receiving).instanceId("b").handlerExecutor(Runnable::run).unregistered().build();
        AtomicInteger handled = new AtomicInteger();
        for (Conduit c : new Conduit[]{sender, receiver}) {
            c.registerPacket(Ping.class);
            c.start();
        }
        receiver.registerHandler(Ping.class, (packet, ack) -> { handled.incrementAndGet(); return null; });

        receiver.shutdown();
        sender.send(new Ping("in flight")).get(5, TimeUnit.SECONDS);

        assertThat(handled.get()).isZero();
        assertThat(receiver.send(new Ping("from the grave"))).isCompletedExceptionally();
        sender.shutdown();
    }

    @Test
    @DisplayName("A start whose subscriptions failed leaves the instance stopped, and can be retried")
    void failedStartCanBeRetried() throws Exception {
        InMemoryBus bus = new InMemoryBus();
        ForwardingTransport flaky = new ForwardingTransport(bus.transport());
        flaky.failNextSubscriptions.set(1);
        Conduit conduit = Conduit.builder().transport(flaky).instanceId("flaky").handlerExecutor(Runnable::run).unregistered().build();
        Conduit other = Conduit.builder().transport(bus.transport()).instanceId("other").unregistered().build();
        conduit.registerPacket(Ping.class);
        other.registerPacket(Ping.class);
        other.start();

        assertThatThrownBy(conduit::start).hasMessageContaining("simulated");
        assertThat(conduit.isStarted()).isFalse();

        conduit.start();
        AtomicInteger handled = new AtomicInteger();
        conduit.registerHandler(Ping.class, (packet, ack) -> { handled.incrementAndGet(); return null; });
        other.send(new Ping("after retry")).get(5, TimeUnit.SECONDS);
        assertThat(handled.get()).isEqualTo(1);
        conduit.shutdown();
        other.shutdown();
    }

    @Test
    @DisplayName("A channel whose subscription failed is subscribed again by registering the type again")
    void failedChannelSubscriptionIsRetried() throws Exception {
        InMemoryBus bus = new InMemoryBus();
        Conduit sender = Conduit.builder().transport(bus.transport()).instanceId("a").unregistered().build();
        Conduit receiver = Conduit.builder().transport(bus.transport()).instanceId("b").handlerExecutor(Runnable::run).unregistered().build();
        sender.start();
        receiver.start();
        sender.registerPacket(Custom.class).get(5, TimeUnit.SECONDS);

        bus.disconnect(receiver.transport());
        assertThat(receiver.registerPacket(Custom.class)).isCompletedExceptionally();
        bus.reconnect(receiver.transport());
        receiver.registerPacket(Custom.class).get(5, TimeUnit.SECONDS);

        AtomicInteger handled = new AtomicInteger();
        receiver.registerHandler(Custom.class, (packet, ack) -> { handled.incrementAndGet(); return null; });
        sender.send(new Custom("now subscribed")).get(5, TimeUnit.SECONDS);
        assertThat(handled.get()).isEqualTo(1);
        sender.shutdown();
        receiver.shutdown();
    }

    @Test
    @DisplayName("By default, handlers run on a thread of the instance, stopped by shutdown()")
    void defaultHandlerThread() throws Exception {
        InMemoryBus bus = new InMemoryBus();
        Conduit sender = Conduit.builder().transport(bus.transport()).instanceId("a").unregistered().build();
        Conduit receiver = Conduit.builder().transport(bus.transport()).instanceId("b").unregistered().build();
        for (Conduit c : new Conduit[]{sender, receiver}) {
            c.registerPacket(Ping.class);
            c.start();
        }
        AtomicReference<String> thread = new AtomicReference<>();
        receiver.registerHandler(Ping.class, (packet, ack) -> { thread.set(Thread.currentThread().getName()); return null; });

        sender.send(new Ping("x")).get(5, TimeUnit.SECONDS);
        await().atMost(5, TimeUnit.SECONDS).until(() -> thread.get() != null);
        assertThat(thread.get()).isEqualTo("conduit-handler-b");

        receiver.shutdown();
        sender.shutdown();
        await().atMost(5, TimeUnit.SECONDS).until(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(t -> t.getName().equals("conduit-handler-b")));
    }

    public record Kick(String value) implements TargetablePacket {}

    public record Sync(String value) implements TargetableAcknowledgeablePacket {}

    @Test
    @DisplayName("send() refuses what the packet's interface does not offer, like its default methods")
    void sendFollowsThePacketInterfaces() throws Exception {
        Conduit conduit = Conduit.builder().transport(new InMemoryBus().transport()).unregistered().build();
        for (Class<? extends Packet> type : java.util.List.of(Ping.class, AckPing.class, Kick.class, Sync.class)) {
            conduit.registerPacket(type);
        }
        conduit.start();

        assertThat(conduit.send(new Ping("ok"))).isCompleted();
        assertThatThrownBy(() -> conduit.send(new Kick("x")))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("sendTo(packet, targetId)");
        assertThatThrownBy(() -> conduit.send(new AckPing("x")))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("sendWithAck(packet, timeoutMs)");
        assertThatThrownBy(() -> conduit.send(new Sync("x")))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("sendWithAck(packet, targetId, timeoutMs)");
        assertThatThrownBy(() -> conduit.sendTo(new Sync("x"), "b"))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("sendWithAck(packet, targetId, timeoutMs)");
        // A targetable packet is never broadcast, not even with an ACK.
        assertThatThrownBy(() -> conduit.sendWithAck(new Sync("x"), 1_000))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("sendWithAck(packet, targetId, timeoutMs)");
        // The default methods say the same.
        assertThatThrownBy(() -> new Kick("x").send()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new Sync("x").sendWithAck()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new Sync("x").sendWithAck(1_000L)).isInstanceOf(UnsupportedOperationException.class);
        conduit.shutdown();
    }
}
