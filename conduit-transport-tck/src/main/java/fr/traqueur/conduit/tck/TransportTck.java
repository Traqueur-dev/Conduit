package fr.traqueur.conduit.tck;

import fr.traqueur.conduit.compression.GzipCompressor;
import fr.traqueur.conduit.core.AckException;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.ConduitBuilder;
import fr.traqueur.conduit.core.ConduitOptions;
import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.packet.Packet;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.packet.TargetablePacket;
import fr.traqueur.conduit.security.EnvelopeVerifier.Verdict;
import fr.traqueur.conduit.security.HmacSigner;
import fr.traqueur.conduit.security.HmacVerifier;
import fr.traqueur.conduit.serialization.Serializer;
import fr.traqueur.conduit.transport.NoRouteException;
import fr.traqueur.conduit.transport.Transport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The behaviour every {@link Transport} must give Conduit: broadcast, unicast, acknowledgments and
 * typed replies, custom channels and prefixes, ordering, failures, limits, signed envelopes...
 * Conduit's own transports (in-memory, Redis, RabbitMQ, NATS) pass it.
 *
 * <p>To check a transport, extend this class in a test and say how to make a transport on a
 * backend shared by the whole test class; JUnit runs the inherited tests:</p>
 *
 * <pre>{@code
 * class MyTransportTckTest extends TransportTck {
 *     @Override
 *     protected Transport newTransport(String channelPrefix) {
 *         return MyTransport.builder().server(server).channelPrefix(channelPrefix).build();
 *     }
 * }
 * }</pre>
 *
 * <p>Every instance a test builds talks through a fresh transport from
 * {@link #newTransport(String)}, on that same backend. Override {@link #settle()} for a backend
 * that delivers faster or slower than half a second, and {@link #builder(String, String)} to
 * configure every instance (a handler executor, for example).</p>
 *
 * @author Traqueur
 */
public abstract class TransportTck {

    /** Creates the suite. */
    protected TransportTck() {
    }

    /** An instance named {@code instance-1}, started before each test with the standard packets registered. */
    protected Conduit conduit1;
    /** An instance named {@code instance-2}, started before each test with the standard packets registered. */
    protected Conduit conduit2;
    private final List<Conduit> extra = new ArrayList<>();
    private final List<Transport> rawTransports = new ArrayList<>();
    private final List<ExecutorService> executors = new ArrayList<>();

    // Test packets

    /**
     * A broadcast on the default channel.
     *
     * @param senderId the sender
     * @param message  the text
     */
    public record ChatMessagePacket(UUID senderId, String message) implements BroadcastPacket {}
    /**
     * A broadcast on a custom channel.
     *
     * @param playerId the player
     * @param playerName the name
     */

    @PacketMeta(channel = "player-events")
    public record PlayerJoinPacket(UUID playerId, String playerName) implements BroadcastPacket {}

    /**
     * A unicast.
     *
     * @param playerId the player
     * @param reason the reason
     */
    public record PlayerKickPacket(UUID playerId, String reason) implements TargetablePacket {}

    /**
     * A broadcast with a {@code String} reply.
     *
     * @param config the configuration
     */
    public record ConfigReloadPacket(String config) implements AcknowledgeablePacket<String> {}

    /**
     * A unicast with a {@code String} reply.
     *
     * @param data the data
     */
    public record DataSyncPacket(String data) implements TargetableAcknowledgeablePacket<String> {}
    /**
     * A broadcast with a plain acknowledgment, on its own channel.
     *
     * @param value the value
     */

    @PacketMeta(channel = "late", wire = "test.late.v1")
    public record LatePacket(String value) implements AcknowledgeablePacket<Void> {}
    /**
     * A unicast with a plain acknowledgment, on a channel shared with {@link SharedB}.
     *
     * @param value the value
     */

    @PacketMeta(channel = "shared", wire = "test.shared.a.v1")
    public record SharedA(String value) implements TargetableAcknowledgeablePacket<Void> {}
    /**
     * A broadcast on a channel shared with {@link SharedA}.
     *
     * @param value the value
     */

    @PacketMeta(channel = "shared", wire = "test.shared.b.v1")
    public record SharedB(String value) implements BroadcastPacket {}
    /**
     * A packet with an explicit wire name.
     *
     * @param shopId the shop
     */

    @PacketMeta(wire = "test.rotation.v1")
    public record RotationV1(String shopId) implements BroadcastPacket {}
    /**
     * {@link RotationV1} after a rename of its class: same wire name.
     *
     * @param shopId the shop
     */

    @PacketMeta(wire = "test.rotation.v1")
    public record RenamedRotation(String shopId) implements BroadcastPacket {}
    /**
     * A broadcast with a reply, for the signed envelope tests.
     *
     * @param value the value
     */

    @PacketMeta(channel = "secure", wire = "test.secure.v1")
    public record SecurePacket(String value) implements AcknowledgeablePacket<String> {}
    /**
     * A broadcast on another channel, for the signed envelope tests.
     *
     * @param value the value
     */

    @PacketMeta(channel = "secure-other", wire = "test.secure.other.v1")
    public record OtherSecurePacket(String value) implements BroadcastPacket {}

    /**
     * A broadcast numbered for the ordering tests.
     *
     * @param n the number
     */
    public record SequencePacket(int n) implements BroadcastPacket {}

    /**
     * A reply value.
     *
     * @param name the name
     * @param level the level
     * @param tags the tags
     */
    public record PlayerInfo(String name, int level, List<String> tags) {}
    /**
     * A unicast with a record reply.
     *
     * @param name the player
     */

    @PacketMeta(channel = "replies", wire = "test.get-player.v1")
    public record GetPlayer(String name) implements TargetableAcknowledgeablePacket<PlayerInfo> {}
    /**
     * A broadcast with a generic reply.
     */

    @PacketMeta(channel = "replies", wire = "test.list-players.v1")
    public record ListPlayers() implements AcknowledgeablePacket<List<PlayerInfo>> {}
    /**
     * A unicast with {@code java.time} and {@code Optional} in the packet and the reply.
     *
     * @param name the player
     * @param server the server, if known
     * @param askedAt when the question was asked
     */

    @PacketMeta(channel = "replies", wire = "test.last-seen.v1")
    public record LastSeen(String name, Optional<String> server, Instant askedAt)
            implements TargetableAcknowledgeablePacket<Optional<Instant>> {}

    /** Asked as a number... */
    @PacketMeta(channel = "replies", wire = "test.ask.v1")
    public record AskNumber() implements TargetableAcknowledgeablePacket<Integer> {}

    /** ...and answered as text by an instance with another version of the packet. */
    @PacketMeta(channel = "replies", wire = "test.ask.v1")
    public record AskNumberAsText() implements TargetableAcknowledgeablePacket<String> {}

    /**
     * Makes a transport on the backend shared by the whole test class.
     *
     * @param channelPrefix the channel prefix, {@code ""} for none
     * @return a new, unconnected transport
     * @throws Exception if the transport cannot be made
     */
    protected abstract Transport newTransport(String channelPrefix) throws Exception;

    /**
     * Makes a transport without channel prefix.
     *
     * @return a new, unconnected transport
     * @throws Exception if the transport cannot be made
     */
    protected Transport newTransport() throws Exception {
        return newTransport("");
    }

    /**
     * How long to wait before asserting that something did not arrive. Default: half a second.
     *
     * @return the delay
     */
    protected Duration settle() {
        return Duration.ofMillis(500);
    }

    /**
     * A builder for an instance on a new transport without prefix.
     *
     * @param instanceId the instance id
     * @return the builder
     * @throws Exception if the transport cannot be made
     */
    protected ConduitBuilder builder(String instanceId) throws Exception {
        return builder(instanceId, "");
    }

    /**
     * A builder for every instance of the suite: a new transport, the instance id, and the
     * default channel {@code conduit-test}.
     *
     * @param instanceId    the instance id
     * @param channelPrefix the channel prefix of the transport
     * @return the builder
     * @throws Exception if the transport cannot be made
     */
    protected ConduitBuilder builder(String instanceId, String channelPrefix) throws Exception {
        return Conduit.builder()
                .transport(newTransport(channelPrefix))
                .instanceId(instanceId)
                .defaultChannel("conduit-test");
    }

    /**
     * Builds an instance, registers the standard packets, starts it, and shuts it down after the test.
     *
     * @param builder the builder
     * @return the started instance
     * @throws Exception if the instance cannot start
     */
    protected Conduit started(ConduitOptions<?> builder) throws Exception {
        Conduit conduit = builder.build();
        extra.add(conduit);
        registerPackets(conduit);
        conduit.start();
        return conduit;
    }

    @BeforeEach
    void setUp() throws Exception {
        conduit1 = builder("instance-1").build();
        conduit2 = builder("instance-2").build();
        registerPackets(conduit1);
        registerPackets(conduit2);
        conduit1.start();
        conduit2.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conduit1 != null) conduit1.shutdown();
        if (conduit2 != null) conduit2.shutdown();
        extra.forEach(Conduit::shutdown);
        for (Transport raw : rawTransports) {
            raw.close();
        }
        executors.forEach(ExecutorService::shutdownNow);
    }

    private void registerPackets(Conduit conduit) {
        conduit.registerPacket(ChatMessagePacket.class);
        conduit.registerPacket(PlayerJoinPacket.class);
        conduit.registerPacket(PlayerKickPacket.class);
        conduit.registerPacket(ConfigReloadPacket.class);
        conduit.registerPacket(DataSyncPacket.class);
    }

    private void sleepSettle() throws InterruptedException {
        Thread.sleep(settle().toMillis());
    }

    private ExecutorService singleThread(String name) {
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(r, name));
        executors.add(executor);
        return executor;
    }

    /** A bare transport on the same backend, to capture and re-publish raw bytes like an attacker would. */
    private Transport rawTransport() throws Exception {
        return rawTransport("");
    }

    private Transport rawTransport(String channelPrefix) throws Exception {
        Transport raw = newTransport(channelPrefix);
        raw.connect();
        rawTransports.add(raw);
        return raw;
    }

    // ===== 1.3.0 behaviour =====

    @Test
    @DisplayName("Should send and receive simple broadcast packet")
    void shouldSendAndReceiveBroadcastPacket() throws Exception {
        UUID senderId = UUID.randomUUID();
        AtomicReference<ChatMessagePacket> received = new AtomicReference<>();
        conduit2.registerHandler(ChatMessagePacket.class, packet -> {
            received.set(packet);
        });

        conduit1.send(new ChatMessagePacket(senderId, "Hello World")).get(10, TimeUnit.SECONDS);

        await().atMost(10, TimeUnit.SECONDS).until(() -> received.get() != null);
        assertThat(received.get().senderId()).isEqualTo(senderId);
        assertThat(received.get().message()).isEqualTo("Hello World");
    }

    @Test
    @DisplayName("Should respect @PacketMeta channel annotation")
    void shouldRespectPacketMetaChannel() throws Exception {
        UUID playerId = UUID.randomUUID();
        AtomicReference<PlayerJoinPacket> received = new AtomicReference<>();
        conduit2.registerHandler(PlayerJoinPacket.class, packet -> {
            received.set(packet);
        });

        conduit1.send(new PlayerJoinPacket(playerId, "TestPlayer"));

        await().atMost(10, TimeUnit.SECONDS).until(() -> received.get() != null);
        assertThat(received.get().playerId()).isEqualTo(playerId);
    }

    @Test
    @DisplayName("Should send unicast packet to specific target only")
    void shouldSendUnicastPacket() throws Exception {
        AtomicInteger got1 = new AtomicInteger();
        AtomicInteger got2 = new AtomicInteger();
        conduit1.registerHandler(PlayerKickPacket.class, packet -> { got1.incrementAndGet(); });
        conduit2.registerHandler(PlayerKickPacket.class, packet -> { got2.incrementAndGet(); });

        conduit1.sendTo(new PlayerKickPacket(UUID.randomUUID(), "Cheating"), "instance-2");

        await().atMost(10, TimeUnit.SECONDS).until(() -> got2.get() == 1);
        sleepSettle();
        assertThat(got1.get()).isZero();
    }

    @Test
    @DisplayName("Should send packet with ACK and receive acknowledgment")
    void shouldSendPacketWithAck() throws Exception {
        conduit2.registerHandler(ConfigReloadPacket.class, (packet, reply) -> {
            reply.ok("Config reloaded successfully");
        });

        String reply = conduit1.sendWithAck(new ConfigReloadPacket("server.properties"), Duration.ofSeconds(15))
                .get(15, TimeUnit.SECONDS);

        assertThat(reply).isEqualTo("Config reloaded successfully");
    }

    @Test
    @DisplayName("Should send unicast packet with ACK to specific target")
    void shouldSendUnicastPacketWithAck() throws Exception {
        conduit2.registerHandler(DataSyncPacket.class, (packet, reply) -> {
            reply.ok("Data synced: " + packet.data());
        });

        String reply = conduit1.sendWithAck(new DataSyncPacket("important-data"), "instance-2", Duration.ofSeconds(15))
                .get(15, TimeUnit.SECONDS);

        assertThat(reply).isEqualTo("Data synced: important-data");
    }

    @Test
    @DisplayName("A unicast with ACK to an instance without handler is NACKed")
    void shouldReceiveErrorAckWhenNoHandler() throws Exception {
        AckException failure = ackFailure(conduit1.sendWithAck(new DataSyncPacket("test"), "instance-2", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.NO_HANDLER);
        assertThat(failure.responder()).isEqualTo("instance-2");
        assertThat(failure.wireName()).isEqualTo("DataSyncPacket");
        assertThat(failure).hasMessage("instance-2 has no handler for 'DataSyncPacket'");
    }

    @Test
    @DisplayName("Broadcast reaches every other instance, never the sender")
    void shouldHandleMultipleBroadcastReceivers() throws Exception {
        Conduit conduit3 = started(builder("instance-3"));
        AtomicInteger got1 = new AtomicInteger();
        AtomicInteger got2 = new AtomicInteger();
        AtomicInteger got3 = new AtomicInteger();
        conduit1.registerHandler(ChatMessagePacket.class, packet -> { got1.incrementAndGet(); });
        conduit2.registerHandler(ChatMessagePacket.class, packet -> { got2.incrementAndGet(); });
        conduit3.registerHandler(ChatMessagePacket.class, packet -> { got3.incrementAndGet(); });

        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "Broadcast message"));

        await().atMost(10, TimeUnit.SECONDS).until(() -> got2.get() == 1 && got3.get() == 1);
        sleepSettle();
        assertThat(got1.get()).isZero();
    }

    @Test
    @DisplayName("Should handle packet with compression (Gzip)")
    void shouldHandlePacketWithCompression() throws Exception {
        Conduit a = started(builder("gzip-1").compressor(new GzipCompressor()));
        Conduit b = started(builder("gzip-2").compressor(new GzipCompressor()));
        AtomicReference<ChatMessagePacket> received = new AtomicReference<>();
        b.registerHandler(ChatMessagePacket.class, packet -> { received.set(packet); });

        String largeMessage = "A".repeat(1000);
        a.send(new ChatMessagePacket(UUID.randomUUID(), largeMessage)).get(10, TimeUnit.SECONDS);

        await().atMost(10, TimeUnit.SECONDS).until(() -> received.get() != null);
        assertThat(received.get().message()).isEqualTo(largeMessage);
    }

    @Test
    @DisplayName("Should handle packet with async handler on different thread")
    void shouldHandlePacketWithAsyncHandler() throws Exception {
        ExecutorService executor = singleThread("async-handler");
        AtomicReference<String> handlerThread = new AtomicReference<>();
        conduit2.registerHandler(ConfigReloadPacket.class, (packet, reply) ->
                CompletableFuture.runAsync(() -> {
                    handlerThread.set(Thread.currentThread().getName());
                    reply.ok("Handled async");
                }, executor));

        String reply = conduit1.sendWithAck(new ConfigReloadPacket("async-config"), Duration.ofSeconds(15)).get(15, TimeUnit.SECONDS);

        assertThat(handlerThread.get()).isEqualTo("async-handler");
        assertThat(reply).isEqualTo("Handled async");
    }

    // ===== 2.1 review fixes =====

    @Test
    @DisplayName("A broadcast ACK comes from the instance that handles it, not from one that cannot")
    void broadcastAckIsAnsweredByTheInstanceThatHandlesIt() throws Exception {
        started(builder("no-handler"));                     // knows the type, has no handler
        Conduit unaware = builder("unaware").build();       // does not know the type at all
        extra.add(unaware);
        unaware.registerPacket(ChatMessagePacket.class);
        unaware.start();
        // The real handler answers late: the others must not answer first.
        conduit2.registerHandler(ConfigReloadPacket.class, (packet, reply) -> CompletableFuture.runAsync(
                () -> reply.ok("reloaded"),
                CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS)));

        String reply = conduit1.sendWithAck(new ConfigReloadPacket("all"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(reply).isEqualTo("reloaded");
    }

    @Test
    @DisplayName("With the default executor, a handler may block on an ACK without stalling reception")
    void handlerMayWaitForAnAck() throws Exception {
        conduit1.registerHandler(ConfigReloadPacket.class, (packet, reply) -> { reply.ok("nested"); });
        AtomicReference<String> nested = new AtomicReference<>();
        conduit2.registerHandler(ChatMessagePacket.class, packet -> {
            try {
                nested.set(conduit2.sendWithAck(new ConfigReloadPacket("from a handler"), Duration.ofSeconds(5)).get(10, TimeUnit.SECONDS));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "go")).get(10, TimeUnit.SECONDS);

        await().atMost(15, TimeUnit.SECONDS).until(() -> nested.get() != null);
        assertThat(nested.get()).isEqualTo("nested");
    }

    @Test
    @DisplayName("A unicast to an instance nobody runs fails with NoRouteException, at once")
    void unicastWithoutRecipientFails() {
        assertThatThrownBy(() -> conduit1.sendTo(new PlayerKickPacket(UUID.randomUUID(), "x"), "nobody").get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(NoRouteException.class);
        // Not a timeout: the ACK request fails as soon as the broker says nobody is there.
        assertThatThrownBy(() -> conduit1.sendWithAck(new DataSyncPacket("x"), "nobody", Duration.ofSeconds(60)).get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(NoRouteException.class);
        assertThat(conduit1.metrics().sendFailures()).isEqualTo(2);
    }

    @Test
    @DisplayName("An undecodable payload is refused and counted; the packets after it still arrive")
    void undecodablePayloadIsRefused() throws Exception {
        AtomicInteger got = new AtomicInteger();
        conduit2.registerHandler(ChatMessagePacket.class, packet -> { got.incrementAndGet(); });
        // An older version of the application, whose payloads this one cannot read.
        Conduit old = started(builder("old-version").serializer(new Serializer() {
            @Override
            public byte[] serialize(Object value, java.lang.reflect.Type type) {
                return "not json {".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public <T> T deserialize(byte[] data, java.lang.reflect.Type type) {
                throw new IllegalArgumentException("not readable");
            }

            @Override
            public String type() {
                return "garbage";
            }
        }));

        old.send(new ChatMessagePacket(UUID.randomUUID(), "unreadable")).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> conduit2.metrics().refused() == 1);

        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "fine")).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> got.get() == 1);
        assertThat(conduit2.metrics().received()).isEqualTo(1);
    }


    // ===== 1. Wire names =====

    @Test
    @DisplayName("Two classes under one wire name are refused, naming both")
    void wireNameCollisionIsRefused() {
        conduit1.registerPacket(RotationV1.class);

        assertThatThrownBy(() -> conduit1.registerPacket(RenamedRotation.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(RotationV1.class.getName())
                .hasMessageContaining(RenamedRotation.class.getName())
                .hasMessageContaining("test.rotation.v1");
        assertThatThrownBy(() -> conduit1.registerPacket("ChatMessagePacket", SharedB.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ChatMessagePacket.class.getName());
        assertThatThrownBy(() -> conduit1.registerPacket("another.name", RotationV1.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("test.rotation.v1");

        // Same class, same name: nothing happens.
        conduit1.registerPacket(RotationV1.class).join();
        conduit1.registerPacket("test.rotation.v1", RotationV1.class).join();
    }

    @Test
    @DisplayName("The wire name, not the class name, finds the type: a renamed class still talks")
    void wireNameSurvivesRename() throws Exception {
        conduit1.registerPacket(RotationV1.class);
        conduit2.registerPacket(RenamedRotation.class);
        AtomicReference<RenamedRotation> received = new AtomicReference<>();
        conduit2.registerHandler(RenamedRotation.class, packet -> { received.set(packet); });

        conduit1.send(new RotationV1("shop-1")).get(10, TimeUnit.SECONDS);

        await().atMost(10, TimeUnit.SECONDS).until(() -> received.get() != null);
        assertThat(received.get().shopId()).isEqualTo("shop-1");
        assertThat(conduit2.metrics().byWire().get("test.rotation.v1").received()).isEqualTo(1);
    }

    @Test
    @DisplayName("requireWireNames refuses a type without an explicit wire name")
    void requireWireNamesRefusesImplicitNames() throws Exception {
        Conduit strict = builder("strict").requireWireNames().unregistered().build();
        extra.add(strict);

        assertThatThrownBy(() -> strict.registerPacket(ChatMessagePacket.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(ChatMessagePacket.class.getName());
        strict.registerPacket(RotationV1.class).join();
        strict.registerPacket("test.chat.v1", ChatMessagePacket.class).join();
    }

    // ===== 2. Hot registration =====

    @Test
    @DisplayName("A packet registered after start() on a custom channel is received")
    void packetRegisteredAfterStartIsReceived() throws Exception {
        AtomicReference<LatePacket> received = new AtomicReference<>();
        conduit2.registerPacket(LatePacket.class).get(10, TimeUnit.SECONDS);
        conduit2.registerHandler(LatePacket.class, (packet, reply) -> {
            received.set(packet);
            reply.ok(null);
        });
        conduit1.registerPacket(LatePacket.class).get(10, TimeUnit.SECONDS);

        Void reply = conduit1.sendWithAck(new LatePacket("hello"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(reply).isNull();
        assertThat(received.get().value()).isEqualTo("hello");
    }

    @Test
    @DisplayName("A channel shared by two types stays subscribed until the last one leaves")
    void sharedChannelIsReferenceCounted() throws Exception {
        for (Conduit c : List.of(conduit1, conduit2)) {
            c.registerPacket(SharedA.class).get(10, TimeUnit.SECONDS);
            c.registerPacket(SharedB.class).get(10, TimeUnit.SECONDS);
        }
        AtomicInteger gotB = new AtomicInteger();
        conduit2.registerHandler(SharedA.class, (packet, reply) -> { reply.ok(null); });
        conduit2.registerHandler(SharedB.class, packet -> { gotB.incrementAndGet(); });

        // Remove A: B, on the same channel, still arrives; A is now an unknown type, NACKed when sent to it.
        conduit2.unregisterPacket(SharedA.class).get(10, TimeUnit.SECONDS);
        conduit1.send(new SharedB("still here"));
        await().atMost(10, TimeUnit.SECONDS).until(() -> gotB.get() == 1);

        AckException nack = ackFailure(conduit1.sendWithAck(new SharedA("gone"), "instance-2", Duration.ofSeconds(10)));
        assertThat(nack.reason()).isEqualTo(AckException.Reason.UNKNOWN_TYPE);
        assertThat(nack).hasMessage("instance-2 does not know the packet type 'test.shared.a.v1'");
        assertThat(conduit2.metrics().unknownType()).isEqualTo(1);

        // Remove B too: the channel is unsubscribed, nothing arrives any more.
        conduit2.unregisterPacket(SharedB.class).get(10, TimeUnit.SECONDS);
        long seenBefore = conduit2.metrics().received() + conduit2.metrics().unknownType();
        conduit1.send(new SharedB("nobody listens")).get(10, TimeUnit.SECONDS);
        sleepSettle();
        assertThat(conduit2.metrics().received() + conduit2.metrics().unknownType()).isEqualTo(seenBefore);
        assertThat(gotB.get()).isEqualTo(1);

        // And it comes back when a type uses it again.
        conduit2.registerPacket(SharedB.class).get(10, TimeUnit.SECONDS);
        conduit2.registerHandler(SharedB.class, packet -> { gotB.incrementAndGet(); });
        conduit1.send(new SharedB("back"));
        await().atMost(10, TimeUnit.SECONDS).until(() -> gotB.get() == 2);
    }

    @Test
    @DisplayName("Removing a type from the default channel keeps the default channel")
    void defaultChannelIsNeverUnsubscribed() throws Exception {
        AtomicInteger got = new AtomicInteger();
        conduit2.unregisterPacket(ChatMessagePacket.class).get(10, TimeUnit.SECONDS);
        conduit2.registerHandler(ConfigReloadPacket.class, (packet, reply) -> { got.incrementAndGet(); reply.ok(null); });

        assertThat(conduit1.sendWithAck(new ConfigReloadPacket("x"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS)).isNull();
        assertThat(got.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Registering, removing and receiving concurrently")
    void concurrentRegistrationAndReception() throws Exception {
        AtomicInteger got = new AtomicInteger();
        conduit2.registerHandler(ChatMessagePacket.class, packet -> { got.incrementAndGet(); });
        ExecutorService churn = Executors.newFixedThreadPool(4);
        executors.add(churn);
        List<CompletableFuture<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(CompletableFuture.runAsync(() -> {
                for (int j = 0; j < 50; j++) {
                    conduit2.registerPacket(SharedB.class).join();
                    conduit2.unregisterPacket(SharedB.class).join();
                }
            }, churn));
        }
        for (int i = 0; i < 100; i++) {
            conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "m" + i));
        }
        CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).get(60, TimeUnit.SECONDS);
        await().atMost(15, TimeUnit.SECONDS).until(() -> got.get() == 100);
    }

    // ===== 3. Sends that report =====

    @Test
    @DisplayName("Sending on a disconnected transport fails the future")
    void sendOnDisconnectedTransportFails() throws Exception {
        Conduit notStarted = builder("not-started").unregistered().build();
        extra.add(notStarted);
        notStarted.registerPacket(ChatMessagePacket.class);
        notStarted.registerPacket(ConfigReloadPacket.class);

        assertThatThrownBy(() -> notStarted.send(new ChatMessagePacket(UUID.randomUUID(), "x")).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> notStarted.sendWithAck(new ConfigReloadPacket("x"), Duration.ofSeconds(5)).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
        assertThat(notStarted.metrics().sendFailures()).isEqualTo(2);

        conduit1.shutdown();
        assertThatThrownBy(() -> conduit1.sendTo(new PlayerKickPacket(UUID.randomUUID(), "x"), "instance-2").get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
    }

    @Test
    @DisplayName("Sending an unregistered type or an unserializable packet fails the future")
    void sendFailuresAreReported() throws Exception {
        assertThatThrownBy(() -> conduit1.send(new SharedB("unregistered")).get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalArgumentException.class);

        Conduit broken = started(builder("broken").serializer(new fr.traqueur.conduit.serialization.Serializer() {
            @Override public byte[] serialize(Object value, java.lang.reflect.Type type) { throw new IllegalStateException("cannot serialize"); }
            @Override public <T> T deserialize(byte[] data, java.lang.reflect.Type type) { throw new IllegalStateException(); }
            @Override public String type() { return "broken"; }
        }));
        assertThatThrownBy(() -> broken.send(new ChatMessagePacket(UUID.randomUUID(), "x")).get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("cannot serialize");
        assertThat(broken.metrics().byWire().get("ChatMessagePacket").sendFailures()).isEqualTo(1);
    }

    // ===== 4. Handler executor =====

    @Test
    @DisplayName("Handlers run on the configured executor, in order of reception")
    void handlersRunOnExecutorInOrder() throws Exception {
        Conduit sender = started(builder("seq-sender"));
        Conduit receiver = started(builder("seq-receiver").handlerExecutor(singleThread("main-thread")));
        sender.registerPacket(SequencePacket.class);
        receiver.registerPacket(SequencePacket.class);
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        List<String> threads = new CopyOnWriteArrayList<>();
        receiver.registerHandler(SequencePacket.class, packet -> {
            order.add(packet.n());
            threads.add(Thread.currentThread().getName());
        });

        for (int i = 0; i < 200; i++) {
            sender.send(new SequencePacket(i));
        }

        await().atMost(15, TimeUnit.SECONDS).until(() -> order.size() == 200);
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 200; i++) expected.add(i);
        assertThat(order).containsExactlyElementsOf(expected);
        assertThat(threads).containsOnly("main-thread");
    }

    @Test
    @DisplayName("A handler that throws on the executor is counted and NACKed")
    void handlerThrowingOnExecutorIsNacked() throws Exception {
        Conduit receiver = started(builder("throwing").handlerExecutor(singleThread("handler-thread")));
        receiver.registerHandler(DataSyncPacket.class, (packet, reply) -> { throw new IllegalStateException("boom"); });

        // Unicast, so that only the throwing instance answers.
        AckException failure = ackFailure(conduit1.sendWithAck(new DataSyncPacket("x"), "throwing", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.HANDLER_FAILED);
        assertThat(failure.getMessage()).doesNotContain("boom"); // it stays in the receiver's log
        assertThat(receiver.metrics().handlerFailures()).isEqualTo(1);
    }

    // ===== Limits =====

    @Test
    @DisplayName("A packet over maxEnvelopeBytes is not sent: the future fails and nothing arrives")
    void oversizedPacketIsNotSent() throws Exception {
        Conduit small = started(builder("small-sender").maxEnvelopeBytes(1024));
        AtomicInteger received = new AtomicInteger();
        conduit2.registerHandler(ChatMessagePacket.class, packet -> { received.incrementAndGet(); });

        Throwable failure = catchThrowable(() ->
                small.send(new ChatMessagePacket(UUID.randomUUID(), "x".repeat(2000))).get(10, TimeUnit.SECONDS));

        assertThat(failure).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("Packet 'ChatMessagePacket' is ")
                .hasMessageEndingWith(" bytes once encoded, over maxEnvelopeBytes (1024)");
        assertThat(small.metrics().sendFailures()).isEqualTo(1);
        small.send(new ChatMessagePacket(UUID.randomUUID(), "fits")).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> received.get() == 1);
    }

    @Test
    @DisplayName("An envelope over maxEnvelopeBytes is refused before decoding")
    void oversizedEnvelopeIsRefused() throws Exception {
        Conduit small = started(builder("small-receiver").maxEnvelopeBytes(1024));
        AtomicInteger calls = new AtomicInteger();
        small.registerHandler(ChatMessagePacket.class, packet -> { calls.incrementAndGet(); });

        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "x".repeat(2000))).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> small.metrics().refused() == 1);
        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "fits")).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> calls.get() == 1);

        assertThat(small.metrics().received()).isEqualTo(1);
    }

    @Test
    @DisplayName("A reply over maxEnvelopeBytes is answered with HANDLER_FAILED")
    void oversizedReplyIsAHandlerFailure() throws Exception {
        Conduit small = started(builder("small-answerer").maxEnvelopeBytes(1024));
        small.registerHandler(DataSyncPacket.class, (packet, reply) -> reply.ok("x".repeat(2000)));

        AckException failure = ackFailure(conduit1.sendWithAck(new DataSyncPacket("x"), "small-answerer", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.HANDLER_FAILED);
        assertThat(small.metrics().handlerFailures()).isEqualTo(1);
    }

    @Test
    @DisplayName("Beyond maxPendingHandlers, a packet is rejected, counted and NACKed, and the queue drains")
    void fullHandlerQueueRejects() throws Exception {
        Conduit busy = started(builder("busy").maxPendingHandlers(2).handlerExecutor(singleThread("busy-handler")));
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        List<String> handled = new CopyOnWriteArrayList<>();
        busy.registerHandler(DataSyncPacket.class, (packet, reply) -> {
            firstStarted.countDown();
            release.await();
            handled.add(packet.data());
            reply.ok(packet.data());
        });

        CompletableFuture<String> first = conduit1.sendWithAck(new DataSyncPacket("1"), "busy", Duration.ofSeconds(20));
        assertThat(firstStarted.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<String> second = conduit1.sendWithAck(new DataSyncPacket("2"), "busy", Duration.ofSeconds(20));
        CompletableFuture<String> third = conduit1.sendWithAck(new DataSyncPacket("3"), "busy", Duration.ofSeconds(20));
        await().atMost(10, TimeUnit.SECONDS).until(() -> busy.metrics().pendingHandlers() == 2);

        AckException failure = ackFailure(conduit1.sendWithAck(new DataSyncPacket("4"), "busy", Duration.ofSeconds(10)));
        assertThat(failure.reason()).isEqualTo(AckException.Reason.REJECTED);
        assertThat(failure).hasMessage("busy rejected 'DataSyncPacket': overloaded");
        assertThat(busy.metrics().rejected()).isEqualTo(1);
        assertThat(busy.metrics().byWire().get("DataSyncPacket").rejected()).isEqualTo(1);

        release.countDown();
        assertThat(CompletableFuture.allOf(first, second, third).thenApply(v -> List.of(first.join(), second.join(), third.join()))
                .get(15, TimeUnit.SECONDS)).containsExactly("1", "2", "3");
        assertThat(handled).containsExactly("1", "2", "3");
        assertThat(busy.metrics().pendingHandlers()).isZero();
    }

    @Test
    @DisplayName("A closed executor drops the packet, NACKs it, and nothing reaches the transport")
    void closedExecutorDropsAndNacks() throws Exception {
        ExecutorService closed = singleThread("closed");
        closed.shutdown();
        Conduit receiver = started(builder("closed-executor").handlerExecutor(closed));
        AtomicInteger calls = new AtomicInteger();
        receiver.registerHandler(DataSyncPacket.class, (packet, reply) -> { calls.incrementAndGet(); });

        AckException failure = ackFailure(conduit1.sendWithAck(new DataSyncPacket("x"), "closed-executor", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.REJECTED);
        assertThat(calls.get()).isZero();
        assertThat(receiver.metrics().rejected()).isEqualTo(1);
        assertThat(receiver.metrics().handlerFailures()).isZero();
        assertThat(receiver.metrics().pendingHandlers()).isZero();
        // The transport survived: the next packet still arrives on another instance.
        AtomicInteger later = new AtomicInteger();
        conduit2.registerHandler(ChatMessagePacket.class, packet -> { later.incrementAndGet(); });
        receiver.send(new ChatMessagePacket(UUID.randomUUID(), "still alive"));
        await().atMost(10, TimeUnit.SECONDS).until(() -> later.get() == 1);
    }

    @Test
    @DisplayName("An executor that throws something else than RejectedExecutionException also rejects")
    void throwingExecutorRejects() throws Exception {
        // As Bukkit's scheduler does on Folia
        Conduit receiver = started(builder("throwing-executor").handlerExecutor(task -> {
            throw new UnsupportedOperationException();
        }));
        AtomicInteger calls = new AtomicInteger();
        receiver.registerHandler(DataSyncPacket.class, (packet, reply) -> { calls.incrementAndGet(); });

        AckException failure = ackFailure(conduit1.sendWithAck(new DataSyncPacket("x"), "throwing-executor", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.REJECTED);
        assertThat(calls.get()).isZero();
        assertThat(receiver.metrics().rejected()).isEqualTo(1);
        assertThat(receiver.metrics().pendingHandlers()).isZero();
    }

    // ===== 6. Signed envelopes =====

    private static final byte[] SECRET_A = "secret-of-server-a-32-bytes-long".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECRET_B = "secret-of-server-b-32-bytes-long".getBytes(StandardCharsets.UTF_8);
    private static final HmacVerifier KEYS = HmacVerifier.sha256(Map.of("server-a", SECRET_A, "server-b", SECRET_B));

    private Conduit signed(String id, String keyId, byte[] secret) throws Exception {
        Conduit c = started(builder(id)
                .signer(HmacSigner.sha256(keyId, secret))
                .verifier(KEYS)
                .maxClockSkew(Duration.ofSeconds(5)));
        c.registerPacket(SecurePacket.class).get(10, TimeUnit.SECONDS);
        c.registerPacket(OtherSecurePacket.class).get(10, TimeUnit.SECONDS);
        return c;
    }

    /**
     * The {@link AckException} a send-with-ACK future fails with.
     *
     * @param future the future
     * @return the exception
     */
    public static AckException ackFailure(CompletableFuture<?> future) {
        Throwable thrown = catchThrowable(() -> future.get(15, TimeUnit.SECONDS));
        assertThat(thrown).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(AckException.class);
        return (AckException) thrown.getCause();
    }

    private static void ackSecure(Conduit c, AtomicInteger calls) {
        c.registerHandler(SecurePacket.class, (packet, reply) -> {
            calls.incrementAndGet();
            reply.ok("ok " + packet.value());
        });
    }

    @Test
    @DisplayName("Signed packets and their signed ACKs pass between instances that share the keys")
    void signedRoundTrip() throws Exception {
        Conduit a = signed("signed-a", "server-a", SECRET_A);
        Conduit b = signed("signed-b", "server-b", SECRET_B);
        AtomicInteger calls = new AtomicInteger();
        ackSecure(b, calls);

        String reply = a.sendWithAck(new SecurePacket("v"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(reply).isEqualTo("ok v");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(a.metrics().refused()).isZero();
        assertThat(b.metrics().refused()).isZero();
    }

    @Test
    @DisplayName("A wrong signature is refused: no handler, no NACK, counted")
    void badSignatureIsRefused() throws Exception {
        Conduit b = signed("signed-b", "server-b", SECRET_B);
        // Claims to be server-a, signs with a key that is not server-a's.
        Conduit forger = signed("forger", "server-a", "not-the-secret-of-server-a-at-all".getBytes(StandardCharsets.UTF_8));
        AtomicInteger calls = new AtomicInteger();
        ackSecure(b, calls);

        CompletableFuture<String> ack = forger.sendWithAck(new SecurePacket("forged"), Duration.ofMillis(1500));

        assertThatThrownBy(() -> ack.get(15, TimeUnit.SECONDS)).hasCauseInstanceOf(TimeoutException.class);
        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 1);
        assertThat(calls.get()).isZero();
        assertThat(forger.metrics().ackTimeouts()).isEqualTo(1);
    }

    @Test
    @DisplayName("An unsigned packet is refused by an instance that verifies")
    void unsignedIsRefused() throws Exception {
        Conduit b = signed("signed-b", "server-b", SECRET_B);
        conduit1.registerPacket(SecurePacket.class).get(10, TimeUnit.SECONDS);
        AtomicInteger calls = new AtomicInteger();
        ackSecure(b, calls);

        conduit1.sendWithAck(new SecurePacket("plain"), Duration.ofSeconds(10)); // refused or captured: the ACK is not awaited

        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 1);
        assertThat(calls.get()).isZero();
    }

    @Test
    @DisplayName("A timestamp outside maxClockSkew is refused")
    void oldTimestampIsRefused() throws Exception {
        Conduit b = signed("signed-b", "server-b", SECRET_B);
        Conduit late = started(builder("late-clock")
                .signer(HmacSigner.sha256("server-a", SECRET_A))
                .clock(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(-5))));
        late.registerPacket(SecurePacket.class).get(10, TimeUnit.SECONDS);
        AtomicInteger calls = new AtomicInteger();
        ackSecure(b, calls);

        late.sendWithAck(new SecurePacket("old"), Duration.ofSeconds(10)); // refused or captured: the ACK is not awaited

        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 1);
        assertThat(calls.get()).isZero();
    }

    @Test
    @DisplayName("A signed packet replayed is refused; replayed on another channel too")
    void replaysAreRefused() throws Exception {
        Conduit a = signed("signed-a", "server-a", SECRET_A);
        Conduit b = signed("signed-b", "server-b", SECRET_B);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger otherCalls = new AtomicInteger();
        ackSecure(b, calls);
        b.registerHandler(OtherSecurePacket.class, packet -> { otherCalls.incrementAndGet(); });

        Transport attacker = rawTransport();
        List<byte[]> captured = new CopyOnWriteArrayList<>();
        attacker.subscribe("secure", (ch, data) -> captured.add(data)).get(10, TimeUnit.SECONDS);

        a.sendWithAck(new SecurePacket("once"), Duration.ofSeconds(10)); // refused or captured: the ACK is not awaited
        await().atMost(10, TimeUnit.SECONDS).until(() -> calls.get() == 1 && captured.size() == 1);

        // Same bytes, same channel: a replay.
        attacker.broadcast("secure", captured.get(0)).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 1);
        // Same bytes, another channel the victim listens on.
        attacker.broadcast("secure-other", captured.get(0)).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 2);
        // Same bytes, sent as a unicast to the victim.
        attacker.sendTo("secure", "signed-b", captured.get(0)).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 3);

        sleepSettle();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(otherCalls.get()).isZero();
    }

    @Test
    @DisplayName("The verifier's policy decides who may send what")
    void policyRefusalIsRefused() throws Exception {
        Conduit b = started(builder("policy-b")
                .signer(HmacSigner.sha256("server-b", SECRET_B))
                .verifier(KEYS.and((keyId, env) -> "server-a".equals(keyId) && "test.secure.v1".equals(env.wireName())
                        ? Verdict.refuse("server-a may not send " + env.wireName())
                        : Verdict.accept())));
        b.registerPacket(SecurePacket.class).get(10, TimeUnit.SECONDS);
        Conduit a = signed("signed-a", "server-a", SECRET_A);
        AtomicInteger calls = new AtomicInteger();
        ackSecure(b, calls);

        a.sendWithAck(new SecurePacket("not allowed"), Duration.ofSeconds(10)); // refused or captured: the ACK is not awaited

        await().atMost(10, TimeUnit.SECONDS).until(() -> b.metrics().refused() == 1);
        assertThat(calls.get()).isZero();
        assertThat(b.metrics().byWire().get("test.secure.v1").refused()).isEqualTo(1);
    }

    @Test
    @DisplayName("A forged ACK is refused and the request keeps waiting for the real one")
    void forgedAckIsRefused() throws Exception {
        Conduit a = signed("signed-a", "server-a", SECRET_A);
        Conduit b = signed("signed-b", "server-b", SECRET_B);
        // b answers, but its answer travels through an instance with a wrong key: a cannot trust it.
        Conduit badResponder = started(builder("bad-responder")
                .signer(HmacSigner.sha256("server-b", "wrong-key-wrong-key-wrong-key-xx".getBytes(StandardCharsets.UTF_8)))
                .verifier(KEYS));
        badResponder.registerPacket(SecurePacket.class).get(10, TimeUnit.SECONDS);
        // The forged responder accepts a's request (a's signature is good) and answers with a bad signature.
        badResponder.registerHandler(SecurePacket.class, (packet, reply) -> { reply.ok("forged"); });
        AtomicInteger calls = new AtomicInteger();
        b.registerHandler(SecurePacket.class, (packet, reply) -> {
            calls.incrementAndGet();
            CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS)
                    .execute(() -> reply.ok("genuine"));
        });

        String reply = a.sendWithAck(new SecurePacket("v"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(reply).isEqualTo("genuine");
        await().atMost(10, TimeUnit.SECONDS).until(() -> a.metrics().refused() == 1);
    }

    @Test
    @DisplayName("A signed packet replayed under another prefix is refused")
    void replayUnderAnotherPrefixIsRefused() throws Exception {
        Conduit a = started(builder("prod-a", "prod:").signer(HmacSigner.sha256("server-a", SECRET_A)).verifier(KEYS));
        Conduit victim = started(builder("staging-b", "staging:").signer(HmacSigner.sha256("server-b", SECRET_B)).verifier(KEYS));
        for (Conduit c : List.of(a, victim)) {
            c.registerPacket(SecurePacket.class).get(10, TimeUnit.SECONDS);
        }
        AtomicInteger calls = new AtomicInteger();
        ackSecure(victim, calls);

        Transport spy = rawTransport("prod:");
        List<byte[]> captured = new CopyOnWriteArrayList<>();
        spy.subscribe("secure", (ch, data) -> captured.add(data)).get(10, TimeUnit.SECONDS);
        a.sendWithAck(new SecurePacket("prod only"), Duration.ofSeconds(10)); // refused or captured: the ACK is not awaited
        await().atMost(10, TimeUnit.SECONDS).until(() -> captured.size() == 1);

        rawTransport("staging:").broadcast("secure", captured.get(0)).get(10, TimeUnit.SECONDS);

        await().atMost(10, TimeUnit.SECONDS).until(() -> victim.metrics().refused() == 1);
        assertThat(calls.get()).isZero();
    }

    // ===== 7. Channel prefix =====

    @Test
    @DisplayName("Two prefixes on one backend do not see each other, ACKs included")
    void prefixesIsolate() throws Exception {
        Conduit prod1 = started(builder("p1", "prod:"));
        Conduit prod2 = started(builder("p2", "prod:"));
        Conduit staging = started(builder("s1", "staging:"));
        AtomicInteger stagingGot = new AtomicInteger();
        AtomicInteger prodGot = new AtomicInteger();
        AtomicInteger unprefixedGot = new AtomicInteger();
        staging.registerHandler(ConfigReloadPacket.class, (packet, reply) -> { stagingGot.incrementAndGet(); });
        conduit2.registerHandler(ConfigReloadPacket.class, (packet, reply) -> { unprefixedGot.incrementAndGet(); });
        prod2.registerHandler(ConfigReloadPacket.class, (packet, reply) -> {
            prodGot.incrementAndGet();
            reply.ok("prod answers");
        });

        String reply = prod1.sendWithAck(new ConfigReloadPacket("x"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(reply).isEqualTo("prod answers");
        sleepSettle();
        assertThat(prodGot.get()).isEqualTo(1);
        assertThat(stagingGot.get()).isZero();
        assertThat(unprefixedGot.get()).isZero();
        assertThat(prod1.transport().channelPrefix()).isEqualTo("prod:");
    }

    // ===== 7b. Typed replies =====

    private Conduit[] replyPair(String suffix) throws Exception {
        Conduit asker = started(builder("asker-" + suffix));
        Conduit answerer = started(builder("answerer-" + suffix));
        for (Conduit c : List.of(asker, answerer)) {
            c.registerPacket(GetPlayer.class).get(10, TimeUnit.SECONDS);
            c.registerPacket(ListPlayers.class).get(10, TimeUnit.SECONDS);
            c.registerPacket(LastSeen.class).get(10, TimeUnit.SECONDS);
        }
        return new Conduit[]{asker, answerer};
    }

    @Test
    @DisplayName("A unicast reply arrives typed: a record with a list inside")
    void typedReplyToUnicast() throws Exception {
        Conduit[] pair = replyPair("record");
        pair[1].registerHandler(GetPlayer.class, (packet, reply) ->
                reply.ok(new PlayerInfo(packet.name(), 7, List.of("vip", "builder"))));

        PlayerInfo info = pair[0].sendWithAck(new GetPlayer("Steve"), "answerer-record", Duration.ofSeconds(10))
                .get(15, TimeUnit.SECONDS);

        assertThat(info).isEqualTo(new PlayerInfo("Steve", 7, List.of("vip", "builder")));
    }

    @Test
    @DisplayName("A broadcast reply may be generic: List<PlayerInfo> comes back as records")
    void genericReplyToBroadcast() throws Exception {
        Conduit[] pair = replyPair("generic");
        pair[1].registerHandler(ListPlayers.class, (packet, reply) ->
                reply.ok(List.of(new PlayerInfo("Steve", 7, List.of()), new PlayerInfo("Alex", 3, List.of()))));

        List<PlayerInfo> players = pair[0].sendWithAck(new ListPlayers(), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(players).extracting(PlayerInfo::name).containsExactly("Steve", "Alex");
        assertThat(players.get(0)).isInstanceOf(PlayerInfo.class);
    }

    @Test
    @DisplayName("java.time and Optional cross the wire, in the packet and in the reply")
    void javaTimeAndOptional() throws Exception {
        Conduit[] pair = replyPair("time");
        Instant seen = Instant.parse("2026-12-11T10:15:30.123Z");
        List<LastSeen> received = new CopyOnWriteArrayList<>();
        pair[1].registerHandler(LastSeen.class, (packet, reply) -> {
            received.add(packet);
            reply.ok(packet.server().isPresent() ? Optional.of(seen) : Optional.empty());
        });
        Instant askedAt = Instant.now();

        Optional<Instant> known = pair[0].sendWithAck(new LastSeen("Steve", Optional.of("lobby-1"), askedAt),
                "answerer-time", Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);
        Optional<Instant> unknown = pair[0].sendWithAck(new LastSeen("Alex", Optional.empty(), askedAt),
                "answerer-time", Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);

        assertThat(known).contains(seen);
        assertThat(unknown).isEmpty();
        assertThat(received).containsExactly(
                new LastSeen("Steve", Optional.of("lobby-1"), askedAt),
                new LastSeen("Alex", Optional.empty(), askedAt));
    }

    @Test
    @DisplayName("A null reply reaches the sender as null")
    void nullReply() throws Exception {
        Conduit[] pair = replyPair("null");
        pair[1].registerHandler(GetPlayer.class, (packet, reply) -> reply.ok(null));

        assertThat(pair[0].sendWithAck(new GetPlayer("nobody"), "answerer-null", Duration.ofSeconds(10))
                .get(15, TimeUnit.SECONDS)).isNull();
    }

    @Test
    @DisplayName("reply.fail(reason) fails the sender's future with that reason, and only that text")
    void refusalCarriesItsReason() throws Exception {
        Conduit[] pair = replyPair("refused");
        pair[1].registerHandler(GetPlayer.class, (packet, reply) -> reply.fail("server full"));

        AckException failure = ackFailure(pair[0].sendWithAck(new GetPlayer("Steve"), "answerer-refused", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.REFUSED);
        assertThat(failure.refusal()).isEqualTo("server full");
        assertThat(failure).hasMessage("answerer-refused refused 'test.get-player.v1': server full");
    }

    @Test
    @DisplayName("Only the first answer counts; a handler that throws after replying does not change it")
    void onlyTheFirstAnswerCounts() throws Exception {
        Conduit[] pair = replyPair("first");
        pair[1].registerHandler(GetPlayer.class, (packet, reply) -> {
            reply.ok(new PlayerInfo("first", 1, List.of()));
            reply.ok(new PlayerInfo("second", 2, List.of()));
            reply.fail("too late");
            throw new IllegalStateException("after the reply");
        });

        PlayerInfo info = pair[0].sendWithAck(new GetPlayer("x"), "answerer-first", Duration.ofSeconds(10))
                .get(15, TimeUnit.SECONDS);

        assertThat(info.name()).isEqualTo("first");
        await().atMost(10, TimeUnit.SECONDS).until(() -> pair[1].metrics().handlerFailures() == 1);
    }

    @Test
    @DisplayName("A Void packet with a one-argument handler is acknowledged when the handler returns, NACKed if it throws")
    void voidPacketWithPlainHandler() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Conduit plain = started(builder("plain"));
        plain.registerPacket(LatePacket.class).get(10, TimeUnit.SECONDS);
        conduit1.registerPacket(LatePacket.class).get(10, TimeUnit.SECONDS);
        plain.registerHandler(LatePacket.class, packet -> calls.incrementAndGet());

        assertThat(conduit1.sendWithAck(new LatePacket("x"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS)).isNull();
        assertThat(calls.get()).isEqualTo(1);

        plain.registerHandler(LatePacket.class, packet -> { throw new IllegalStateException("broken"); });
        AckException failure = ackFailure(conduit1.sendWithAck(new LatePacket("y"), Duration.ofSeconds(10)));
        assertThat(failure.reason()).isEqualTo(AckException.Reason.HANDLER_FAILED);
        assertThat(failure.responder()).isEqualTo("plain");
    }

    @Test
    @DisplayName("A reply the sender cannot decode into its reply type fails with INVALID_REPLY")
    void undecodableReply() throws Exception {
        Conduit asker = started(builder("asker-invalid"));
        Conduit answerer = started(builder("answerer-invalid"));
        asker.registerPacket(AskNumber.class).get(10, TimeUnit.SECONDS);
        answerer.registerPacket(AskNumberAsText.class).get(10, TimeUnit.SECONDS);
        answerer.registerHandler(AskNumberAsText.class, (packet, reply) -> reply.ok("not a number"));

        AckException failure = ackFailure(asker.sendWithAck(new AskNumber(), "answerer-invalid", Duration.ofSeconds(10)));

        assertThat(failure.reason()).isEqualTo(AckException.Reason.INVALID_REPLY);
        assertThat(failure.wireName()).isEqualTo("test.ask.v1");
        assertThat(failure).hasMessage("The reply of answerer-invalid to 'test.ask.v1' could not be decoded");
        assertThat(failure.getCause()).isNotNull();
    }

    // ===== 8. Metrics =====

    @Test
    @DisplayName("Counters: sent, received, unknown type, ACK timeouts, per wire name")
    void metricsCount() throws Exception {
        conduit2.registerHandler(ChatMessagePacket.class, packet -> { });
        conduit2.registerHandler(ConfigReloadPacket.class, (packet, reply) -> { }); // never answers

        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "1")).get(10, TimeUnit.SECONDS);
        conduit1.send(new ChatMessagePacket(UUID.randomUUID(), "2")).get(10, TimeUnit.SECONDS);
        CompletableFuture<String> unanswered = conduit1.sendWithAck(new ConfigReloadPacket("x"), Duration.ofMillis(300));
        assertThatThrownBy(() -> unanswered.get(15, TimeUnit.SECONDS)).hasCauseInstanceOf(TimeoutException.class);

        await().atMost(10, TimeUnit.SECONDS).until(() -> conduit2.metrics().received() == 3);
        assertThat(conduit1.metrics().sent()).isEqualTo(3);
        assertThat(conduit1.metrics().ackTimeouts()).isEqualTo(1);
        assertThat(conduit1.metrics().byWire().get("ChatMessagePacket").sent()).isEqualTo(2);
        assertThat(conduit1.metrics().byWire().get("ConfigReloadPacket").ackTimeouts()).isEqualTo(1);
        assertThat(conduit2.metrics().byWire().get("ChatMessagePacket").received()).isEqualTo(2);

        conduit1.registerPacket(RotationV1.class);
        conduit1.send(new RotationV1("s")).get(10, TimeUnit.SECONDS);
        await().atMost(10, TimeUnit.SECONDS).until(() -> conduit2.metrics().unknownType() == 1);
        assertThat(conduit2.metrics().byWire()).doesNotContainKey("test.rotation.v1");
    }

    // ===== Waiting =====

    private static Await await() {
        return new Await();
    }

    /** Polls a condition until it holds, or fails the test after a timeout. */
    private static final class Await {
        private long timeoutNanos = TimeUnit.SECONDS.toNanos(10);

        Await atMost(long amount, TimeUnit unit) {
            this.timeoutNanos = unit.toNanos(amount);
            return this;
        }

        void until(java.util.concurrent.Callable<Boolean> condition) throws Exception {
            long deadline = System.nanoTime() + timeoutNanos;
            while (!Boolean.TRUE.equals(condition.call())) {
                if (System.nanoTime() - deadline > 0) {
                    throw new AssertionError("Condition not met within " + Duration.ofNanos(timeoutNanos));
                }
                Thread.sleep(10);
            }
        }
    }

}
