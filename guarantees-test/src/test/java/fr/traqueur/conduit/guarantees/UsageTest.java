package fr.traqueur.conduit.guarantees;

import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.rabbitmq.client.ConnectionFactory;
import fr.traqueur.conduit.compression.GzipCompressor;
import fr.traqueur.conduit.core.AckException;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.ConduitMetrics;
import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.memory.InMemoryBus;
import fr.traqueur.conduit.nats.NatsConfig;
import fr.traqueur.conduit.nats.NatsTransport;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.Packet;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.packet.TargetablePacket;
import fr.traqueur.conduit.rabbitmq.RabbitMQConfig;
import fr.traqueur.conduit.rabbitmq.RabbitMQTransport;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import fr.traqueur.conduit.security.EnvelopeVerifier;
import fr.traqueur.conduit.security.HmacSigner;
import fr.traqueur.conduit.security.HmacVerifier;
import fr.traqueur.conduit.serialization.JsonSerializer;
import fr.traqueur.conduit.transport.NoRouteException;
import fr.traqueur.conduit.transport.Transport;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.Options;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The snippets of README.md and of the topic pages of docs/ (packets, replies, instances, brokers,
 * limits and metrics, signing, testing, compression), run against Redis, RabbitMQ and NATS. Host
 * names of the pages are replaced by the containers'.
 */
class UsageTest {

    // ===== docs/packets.md and docs/replies.md =====
    public record PlayerInfo(String name, int level) {}

    // To every instance
    public record Chat(String player, String text) implements Packet {}
    // To one instance
    public record Whisper(String to, String text) implements TargetablePacket {}
    // To every instance, acknowledged
    public record ReloadConfig(String file) implements AcknowledgeablePacket<Void> {}
    // To one instance, with a reply
    public record GetPlayer(String name) implements TargetableAcknowledgeablePacket<PlayerInfo> {}

    @PacketMeta(channel = "player-events")
    public record PlayerJoin(UUID playerId, String name) implements Packet {}

    @PacketMeta(channel = "shop", wire = "shop.rotation.v1")
    public record ShopRotation(String shopId, String periodKey) implements Packet {}

    @PacketMeta(channel = "shop", wire = "shop.rotation.v1")
    public record OtherRotation(String shopId) implements Packet {}

    // ===== README.md =====
    public record Balance(String player) implements TargetableAcknowledgeablePacket<Long> {}

    public record Announcement(String text) implements Packet {}

    @PacketMeta(channel = "admin")
    public record Kick(String player) implements Packet {}

    public record BlockPos(int x, int y, int z) {}

    public record Place(BlockPos at) implements Packet {}

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379)
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1));

    static final GenericContainer<?> RABBITMQ = new GenericContainer<>("rabbitmq:4.4-alpine")
            .withExposedPorts(5672)
            .withEnv("RABBITMQ_DEFAULT_USER", "lobby")
            .withEnv("RABBITMQ_DEFAULT_PASS", "password")
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));

    static final GenericContainer<?> NATS = new GenericContainer<>("nats:2.15-alpine")
            .withExposedPorts(4222)
            .withCommand("--user", "lobby", "--pass", "password")
            .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));

    @BeforeAll
    static void startBrokers() {
        List.of(REDIS, RABBITMQ, NATS).parallelStream().forEach(GenericContainer::start);
    }

    @AfterAll
    static void stopBrokers() {
        List.of(REDIS, RABBITMQ, NATS).forEach(GenericContainer::stop);
    }

    final List<Conduit> conduits = new ArrayList<>();
    final List<AutoCloseable> closeables = new ArrayList<>();
    final List<String> out = new CopyOnWriteArrayList<>();

    @AfterEach
    void shutdownAll() throws Exception {
        conduits.forEach(Conduit::shutdown);
        for (AutoCloseable closeable : closeables) {
            closeable.close();
        }
    }

    static String redisHost() {
        return REDIS.getHost();
    }

    static int redisPort() {
        return REDIS.getMappedPort(6379);
    }

    Transport redis() {
        return new RedisTransport(RedisConfig.of(redisHost(), redisPort()));
    }

    Conduit unregistered(String id) {
        Conduit conduit = Conduit.builder().transport(redis()).instanceId(id).unregistered().build();
        conduits.add(conduit);
        return conduit;
    }

    // ===== README.md =====

    @Test
    @DisplayName("README: the bank answers the lobby, or refuses with an AckException")
    void readme() throws Exception {
        Map<String, Long> balances = Map.of("Steve", 120L);

        Conduit bank = Conduit.builder()
                .transport(redis())
                .instanceId("bank")
                .build();
        conduits.add(bank);
        bank.registerPacket(Announcement.class);
        bank.registerPacket(Balance.class);
        bank.registerHandler(Announcement.class, announcement -> out.add(announcement.text()));
        // --- README snippet ---
        bank.registerHandler(Balance.class, (request, reply) -> {
            Long balance = balances.get(request.player());
            if (balance == null) {
                reply.fail("unknown player");
            } else {
                reply.ok(balance);
            }
        });
        bank.start();

        Conduit lobby = Conduit.builder()
                .transport(redis())
                .instanceId("lobby-1")
                .build();
        conduits.add(lobby);
        lobby.registerPacket(Announcement.class);
        lobby.registerPacket(Balance.class);
        lobby.start();

        // --- README snippet ---
        lobby.sendWithAck(new Balance("Steve"), "bank", Duration.ofSeconds(2))
                .thenAccept(balance -> out.add("Steve has " + balance))
                .get(5, TimeUnit.SECONDS);
        lobby.send(new Announcement("Event starts in 5 minutes")).get(5, TimeUnit.SECONDS);
        await(() -> out.contains("Event starts in 5 minutes"));
        assertThat(out).contains("Steve has 120");

        Throwable refused = catchThrowable(() ->
                lobby.sendWithAck(new Balance("Alex"), "bank", Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS));
        assertThat(refused.getCause())
                .hasToString("fr.traqueur.conduit.core.AckException: bank refused 'Balance': unknown player");
        assertThat(((AckException) refused.getCause()).reason()).isEqualTo(AckException.Reason.REFUSED);
        assertThat(((AckException) refused.getCause()).refusal()).isEqualTo("unknown player");

        // The default instance is the first one built
        assertThat(Conduit.getInstance()).isSameAs(bank);
    }

    // ===== docs/packets.md =====

    @Test
    @DisplayName("packets.md: broadcast, unicast, default methods, NoRouteException, wrong methods")
    void packets() throws Exception {
        Conduit lobby2 = Conduit.builder().transport(redis()).instanceId("lobby-2").build();
        conduits.add(lobby2);
        lobby2.registerPacket(Chat.class);
        lobby2.registerPacket(Whisper.class);
        lobby2.registerHandler(Chat.class, chat -> out.add("lobby-2 " + chat.player() + ": " + chat.text()));
        lobby2.registerHandler(Whisper.class, whisper -> out.add("lobby-2 whisper " + whisper.text()));
        lobby2.start();

        Conduit conduit = unregistered("lobby-1");
        // --- snippet ---
        conduit.registerPacket(Chat.class);
        conduit.registerPacket(Whisper.class);
        conduit.registerHandler(Chat.class, chat -> out.add("self " + chat.player() + ": " + chat.text()));
        conduit.start();

        conduit.send(new Chat("Steve", "Hello")).get(5, TimeUnit.SECONDS);
        conduit.sendTo(new Whisper("Alex", "hi"), "lobby-2").get(5, TimeUnit.SECONDS);
        await(() -> out.contains("lobby-2 Steve: Hello") && out.contains("lobby-2 whisper hi"));
        Thread.sleep(300);
        assertThat(out).noneMatch(line -> line.startsWith("self"));

        // The default methods go through the default instance: lobby-2, which ignores its own broadcast
        Conduit lobby3 = unregistered("lobby-3");
        lobby3.registerPacket(Chat.class);
        lobby3.registerHandler(Chat.class, chat -> out.add("lobby-3 " + chat.text()));
        lobby3.start();
        new Chat("Steve", "Hello again").send().get(5, TimeUnit.SECONDS);
        await(() -> out.contains("lobby-3 Hello again"));

        Throwable noRoute = catchThrowable(() ->
                conduit.sendTo(new Whisper("Alex", "hi"), "lobby-9").get(5, TimeUnit.SECONDS));
        assertThat(noRoute.getCause()).isInstanceOf(NoRouteException.class);

        conduit.registerPacket(ReloadConfig.class);
        Throwable wrong = catchThrowable(() -> conduit.send(new ReloadConfig("x")));
        assertThat(wrong).isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("sendWithAck");
    }

    @Test
    @DisplayName("packets.md: wire names, explicit or annotated; a duplicate and a missing name are refused")
    void wireNames() {
        Conduit conduit = unregistered("shop-1");
        // --- snippet ---
        conduit.registerPacket(ShopRotation.class);                    // uses `wire`
        conduit.registerPacket("shop.rotation.v1", ShopRotation.class); // or explicitly

        Throwable duplicate = catchThrowable(() -> conduit.registerPacket(OtherRotation.class));
        assertThat(duplicate).isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Wire name 'shop.rotation.v1' is already used by");

        Conduit strict = Conduit.builder().transport(redis()).instanceId("strict").requireWireNames().unregistered().build();
        conduits.add(strict);
        assertThat(catchThrowable(() -> strict.registerPacket(Chat.class))).isInstanceOf(IllegalArgumentException.class);
        strict.registerPacket(ShopRotation.class);
    }

    @Test
    @DisplayName("packets.md: a packet on another channel reaches only the instances that registered it")
    void channels() throws Exception {
        Conduit receiver = unregistered("receiver");
        receiver.registerPacket(PlayerJoin.class);
        receiver.registerHandler(PlayerJoin.class, join -> out.add(join.name()));
        receiver.start();
        Conduit sender = unregistered("sender");
        sender.registerPacket(PlayerJoin.class);
        sender.start();

        sender.send(new PlayerJoin(UUID.randomUUID(), "Steve")).get(5, TimeUnit.SECONDS);
        await(() -> out.contains("Steve"));
    }

    // ===== docs/replies.md =====

    @Test
    @DisplayName("replies.md: a typed reply, a refusal, a Void acknowledgment, a non-positive timeout")
    void replies() throws Exception {
        Map<String, PlayerInfo> players = Map.of("Steve", new PlayerInfo("Steve", 7));
        Conduit receiver = Conduit.builder().transport(redis()).instanceId("lobby-1").unregistered().build();
        conduits.add(receiver);
        Conduit conduit = receiver;
        // --- snippet: both sides register the types ---
        conduit.registerPacket(GetPlayer.class);
        conduit.registerPacket(ReloadConfig.class);

        // Receiver: (packet, reply) answers with a value, or refuses with a reason
        conduit.registerHandler(GetPlayer.class, (packet, reply) -> {
            PlayerInfo info = players.get(packet.name());
            if (info == null) {
                reply.fail("unknown player");
            } else {
                reply.ok(info);
            }
        });
        // A Void packet takes a plain handler: the acknowledgment goes out when it returns
        conduit.registerHandler(ReloadConfig.class, packet -> out.add("reload " + packet.file()));
        receiver.start();

        conduit = unregistered("sender");
        conduit.registerPacket(GetPlayer.class);
        conduit.registerPacket(ReloadConfig.class);
        conduit.start();

        // Sender: the future carries the reply
        conduit.sendWithAck(new GetPlayer("Steve"), "lobby-1", Duration.ofSeconds(2))
                .thenAccept(info -> out.add(info.name() + " is level " + info.level()))
                .get(5, TimeUnit.SECONDS);
        conduit.sendWithAck(new ReloadConfig("server.properties"), Duration.ofSeconds(5))
                .thenRun(() -> out.add("Reloaded"))
                .get(10, TimeUnit.SECONDS);

        assertThat(out).containsExactly("Steve is level 7", "reload server.properties", "Reloaded");

        Conduit sender = conduit;
        Throwable zero = catchThrowable(() -> sender.sendWithAck(new ReloadConfig("x"), Duration.ZERO));
        assertThat(zero).isInstanceOf(IllegalArgumentException.class);

        Throwable refused = catchThrowable(() ->
                sender.sendWithAck(new GetPlayer("Alex"), "lobby-1", Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS));
        assertThat(((AckException) refused.getCause()).reason()).isEqualTo(AckException.Reason.REFUSED);
    }

    // ===== docs/instances.md =====

    @Test
    @DisplayName("instances.md: build, start, shut down; the registry by name; a duplicate name is refused")
    void instances() throws Exception {
        // --- snippet ---
        Conduit conduit = Conduit.builder()
                .transport(new RedisTransport(RedisConfig.of(redisHost(), redisPort())))
                .instanceId("lobby-1")        // default: a random UUID
                .build();
        conduits.add(conduit);
        conduit.registerPacket(Chat.class);
        conduit.start();

        assertThat(Conduit.getInstance("lobby-1")).isSameAs(conduit);
        Throwable duplicate = catchThrowable(() -> Conduit.builder().transport(redis()).instanceId("lobby-1").build());
        assertThat(duplicate).isInstanceOf(IllegalStateException.class)
                .hasMessage("A Conduit instance named 'lobby-1' already exists");

        Conduit named = Conduit.builder().transport(redis()).instanceId("lobby-1").name("shop").build();
        conduits.add(named);
        assertThat(Conduit.getInstance("shop")).isSameAs(named);

        Conduit anonymous = Conduit.builder().transport(redis()).unregistered().build();
        conduits.add(anonymous);
        assertThat(UUID.fromString(anonymous.instanceId())).isNotNull();

        conduit.shutdown();
        assertThat(catchThrowable(() -> conduit.send(new Chat("Steve", "late")).get(5, TimeUnit.SECONDS))).isNotNull();
    }

    @Test
    @DisplayName("instances.md: a type registered and removed at runtime")
    void runtimeRegistration() throws Exception {
        Conduit sender = unregistered("sender");
        sender.registerPacket(ShopRotation.class);
        sender.start();
        Conduit conduit = unregistered("shop-1");
        conduit.start();

        // --- snippet ---
        conduit.registerPacket(ShopRotation.class).join(); // subscribes "shop" if needed
        conduit.registerHandler(ShopRotation.class, rotation -> out.add(rotation.shopId()));
        sender.send(new ShopRotation("weapons", "2026-W50")).get(5, TimeUnit.SECONDS);
        await(() -> out.contains("weapons"));

        conduit.unregisterPacket(ShopRotation.class).get(5, TimeUnit.SECONDS); // unsubscribes "shop"
        sender.send(new ShopRotation("armor", "2026-W50")).get(5, TimeUnit.SECONDS);
        Thread.sleep(500);
        assertThat(out).containsExactly("weapons");
    }

    @Test
    @DisplayName("instances.md: handlers run on the given executor; one that throws is counted, not retried")
    void handlerExecutor() throws Exception {
        Executor mainThreadExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "main-thread"));
        Transport transport = redis();
        // --- snippet ---
        Conduit conduit = Conduit.builder()
                .transport(transport)
                .handlerExecutor(mainThreadExecutor) // default: one thread owned by the instance
                .unregistered()
                .build();
        conduits.add(conduit);
        conduit.registerPacket(Chat.class);
        conduit.registerHandler(Chat.class, chat -> {
            out.add(Thread.currentThread().getName());
            throw new IllegalStateException("boom");
        });
        conduit.start();
        Conduit sender = unregistered("sender");
        sender.registerPacket(Chat.class);
        sender.start();

        sender.send(new Chat("Steve", "hi")).get(5, TimeUnit.SECONDS);
        await(() -> conduit.metrics().handlerFailures() == 1);
        Thread.sleep(300);
        assertThat(out).containsExactly("main-thread");
    }

    // ===== docs/brokers.md =====

    @Test
    @DisplayName("brokers.md: every Redis configuration of the page")
    void redisConfigurations() throws Exception {
        RedisConfig local = RedisConfig.localhost();
        assertThat(local.host()).isEqualTo("localhost");
        assertThat(local.port()).isEqualTo(6379);

        RedisConfig config = RedisConfig.of(redisHost(), redisPort());
        roundTrip(() -> new RedisTransport(config));

        // ACL user, database, TLS, command timeout: built as written (TLS runs in TlsTest)
        RedisConfig full = RedisConfig.builder("redis.example.com", 6380)
                .credentials("lobby", "password")
                .database(0)
                .ssl()
                .timeout(Duration.ofSeconds(2))
                .build();
        assertThat(full.ssl()).isTrue();
        assertThat(new RedisTransport(full)).isNotNull();

        assertThat(new RedisTransport(RedisURI.create("rediss://lobby:pw@redis.example.com:6380/0"))).isNotNull();
        roundTrip(() -> new RedisTransport(RedisURI.create("redis://" + redisHost() + ":" + redisPort() + "/0")));

        RedisClient applicationRedisClient = RedisClient.create(RedisURI.create("redis://" + redisHost() + ":" + redisPort()));
        closeables.add(applicationRedisClient::shutdown);
        roundTrip(() -> RedisTransport.builder()
                .client(applicationRedisClient)
                .channelPrefix("prod:")
                .build());

        // Two connections per transport: one to publish, one to subscribe
        try (var connection = applicationRedisClient.connect()) {
            long before = connection.sync().clientList().lines().count();
            Conduit one = unregistered("counted");
            one.start();
            long after = connection.sync().clientList().lines().count();
            assertThat(after - before).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("brokers.md: every RabbitMQ configuration of the page")
    void rabbitmqConfigurations() throws Exception {
        String host = RABBITMQ.getHost();
        int port = RABBITMQ.getMappedPort(5672);
        assertThat(RabbitMQConfig.localhost()).isNotNull();

        RabbitMQConfig config = RabbitMQConfig.of(host, port, "lobby", "password");
        roundTrip(() -> new RabbitMQTransport(config));

        RabbitMQConfig withVhost = new RabbitMQConfig(host, port, "lobby", "password", "/");
        roundTrip(() -> new RabbitMQTransport(withVhost));

        ConnectionFactory connectionFactory = new ConnectionFactory();
        connectionFactory.setHost(host);
        connectionFactory.setPort(port);
        connectionFactory.setUsername("lobby");
        connectionFactory.setPassword("password");
        roundTrip(() -> new RabbitMQTransport(connectionFactory));

        com.rabbitmq.client.Connection applicationConnection = connectionFactory.newConnection();
        closeables.add(applicationConnection);
        roundTrip(() -> RabbitMQTransport.builder()
                .connection(applicationConnection)
                .channelPrefix("prod:")
                .build());
        assertThat(applicationConnection.isOpen()).isTrue();
    }

    @Test
    @DisplayName("brokers.md: every NATS configuration of the page")
    void natsConfigurations() throws Exception {
        String host = NATS.getHost();
        int port = NATS.getMappedPort(4222);
        assertThat(NatsConfig.localhost()).isNotNull();

        NatsConfig config = NatsConfig.of(host, port, "lobby", "password")
                .withTimeout(Duration.ofSeconds(5));
        roundTrip(() -> new NatsTransport(config));

        Options options = new Options.Builder()
                .server("nats://" + host + ":" + port)
                .userInfo("lobby", "password")
                .build();
        roundTrip(() -> new NatsTransport(options));

        Connection applicationConnection = Nats.connect(options);
        closeables.add(applicationConnection);
        roundTrip(() -> NatsTransport.builder()
                .connection(applicationConnection)
                .channelPrefix("prod.")
                .build());
        assertThat(applicationConnection.getStatus()).isEqualTo(Connection.Status.CONNECTED);
    }

    // ===== docs/serialization.md (adapters and compression) =====

    @Test
    @DisplayName("serialization.md: an adapter registered on the serializer; Gzip, and a bus that does not share it")
    void serializationAndCompression() throws Exception {
        TypeAdapter<BlockPos> blockPosAdapter = new TypeAdapter<>() {
            @Override
            public void write(JsonWriter writer, BlockPos pos) throws IOException {
                writer.value(pos.x() + "," + pos.y() + "," + pos.z());
            }

            @Override
            public BlockPos read(JsonReader reader) throws IOException {
                String[] parts = reader.nextString().split(",");
                return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            }
        };
        Transport transport = redis();
        // --- snippet ---
        JsonSerializer json = new JsonSerializer();
        json.registerTypeAdapter(BlockPos.class, blockPosAdapter);

        Conduit conduit = Conduit.builder()
                .transport(transport)
                .serializer(json)
                .unregistered()
                .build();
        conduits.add(conduit);
        assertThat(new String(json.serialize(new BlockPos(1, 64, -3), BlockPos.class), StandardCharsets.UTF_8))
                .isEqualTo("\"1,64,-3\"");

        Transport gzipTransport = redis();
        // --- snippet ---
        Conduit gzip = Conduit.builder()
                .transport(gzipTransport)
                .compressor(new GzipCompressor())
                .unregistered()
                .build();
        conduits.add(gzip);

        Conduit gzipReceiver = Conduit.builder().transport(redis()).compressor(new GzipCompressor())
                .instanceId("gzip-receiver").unregistered().build();
        conduits.add(gzipReceiver);
        Conduit plainReceiver = unregistered("plain-receiver");
        for (Conduit c : List.of(gzip, gzipReceiver, plainReceiver)) {
            c.registerPacket(Chat.class);
            c.registerHandler(Chat.class, chat -> out.add(c.instanceId() + " " + chat.text()));
            c.start();
        }
        gzip.send(new Chat("Steve", "compressed")).get(5, TimeUnit.SECONDS);
        await(() -> out.contains("gzip-receiver compressed"));
        Thread.sleep(500);
        assertThat(out).doesNotContain("plain-receiver compressed");
    }

    // ===== docs/limits-and-metrics.md =====

    @Test
    @DisplayName("limits-and-metrics.md: a packet over maxEnvelopeBytes is not sent; the metrics count")
    void limitsAndMetrics() throws Exception {
        Transport transport = redis();
        // --- snippet ---
        Conduit limited = Conduit.builder()
                .transport(transport)
                .maxEnvelopeBytes(256 * 1024)  // default: 1 MiB
                .maxPendingHandlers(1_000)     // default: 10,000
                .unregistered()
                .build();
        conduits.add(limited);

        Conduit small = Conduit.builder().transport(redis()).instanceId("small").maxEnvelopeBytes(1024).unregistered().build();
        conduits.add(small);
        small.registerPacket(Chat.class);
        small.start();
        Throwable tooLarge = catchThrowable(() -> small.send(new Chat("Steve", "x".repeat(2000))).get(5, TimeUnit.SECONDS));
        assertThat(tooLarge.getCause()).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Packet 'Chat' is 2138 bytes once encoded, over maxEnvelopeBytes (1024)");

        Conduit conduit = small;
        // --- snippet ---
        ConduitMetrics m = conduit.metrics();
        m.sent(); m.received(); m.sendFailures(); m.handlerFailures();
        m.rejected(); m.refused(); m.ackTimeouts(); m.unknownType();
        m.pendingHandlers(); // packets waiting for their handler, now
        m.byWire();          // Map<String, Counts>, per registered wire name
        assertThat(m.byWire()).containsKey("Chat");
    }

    // ===== docs/signing.md =====

    @Test
    @DisplayName("signing.md: the signed builder of the page refuses admin packets from anyone but the proxy")
    void signing() throws Exception {
        byte[] secret = "secret-of-lobby-1".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> keysById = Map.of(
                "paper-lobby-1", secret,
                "proxy", "secret-of-proxy".getBytes(StandardCharsets.UTF_8));
        Transport transport = redis();
        // --- snippet ---
        Conduit lobby = Conduit.builder()
                .transport(transport)
                .signer(HmacSigner.sha256("paper-lobby-1", secret))
                .verifier(HmacVerifier.sha256(keysById).and((keyId, envelope) ->
                        envelope.channel().equals("admin") && !keyId.equals("proxy")
                                ? EnvelopeVerifier.Verdict.refuse(keyId + " may not send on admin")
                                : EnvelopeVerifier.Verdict.accept()))
                .maxClockSkew(Duration.ofSeconds(30))
                .instanceId("paper-lobby-1")
                .unregistered()
                .build();
        conduits.add(lobby);
        Conduit server = Conduit.builder().transport(redis()).instanceId("server")
                .signer(HmacSigner.sha256("proxy", keysById.get("proxy")))
                .verifier(HmacVerifier.sha256(keysById).and((keyId, envelope) ->
                        envelope.channel().equals("admin") && !keyId.equals("proxy")
                                ? EnvelopeVerifier.Verdict.refuse(keyId + " may not send on admin")
                                : EnvelopeVerifier.Verdict.accept()))
                .unregistered().build();
        conduits.add(server);
        Conduit unsigned = unregistered("unsigned");
        for (Conduit c : List.of(lobby, server, unsigned)) {
            c.registerPacket(Kick.class);
            c.registerPacket(Chat.class);
        }
        server.registerHandler(Kick.class, kick -> out.add("kick " + kick.player()));
        server.registerHandler(Chat.class, chat -> out.add("chat " + chat.text()));
        lobby.registerHandler(Kick.class, kick -> out.add("lobby kick " + kick.player()));
        for (Conduit c : List.of(lobby, server, unsigned)) {
            c.start();
        }

        lobby.send(new Kick("Steve")).get(5, TimeUnit.SECONDS);
        lobby.send(new Chat("Steve", "signed")).get(5, TimeUnit.SECONDS);
        unsigned.send(new Chat("Alex", "unsigned")).get(5, TimeUnit.SECONDS);
        server.send(new Kick("Alex")).get(5, TimeUnit.SECONDS);

        await(() -> out.contains("chat signed") && out.contains("lobby kick Alex") && server.metrics().refused() == 2);
        assertThat(out).doesNotContain("kick Steve", "chat unsigned");
    }

    // ===== docs/testing.md =====

    @Test
    @DisplayName("testing.md: the in-memory bus delivers before send returns, and drops or disconnects on demand")
    void inMemoryBus() throws Exception {
        // --- snippet ---
        InMemoryBus bus = new InMemoryBus();                 // synchronous: delivered before send returns
        Conduit a = Conduit.builder().transport(bus.transport()).instanceId("a").unregistered().build();
        Conduit b = Conduit.builder().transport(bus.transport()).instanceId("b")
                .handlerExecutor(Runnable::run)              // handlers on the delivering thread too
                .unregistered().build();
        conduits.add(a);
        conduits.add(b);
        closeables.add(bus);
        for (Conduit c : List.of(a, b)) {
            c.registerPacket(Chat.class);
            c.registerPacket(ReloadConfig.class);
        }
        b.registerHandler(Chat.class, chat -> out.add(chat.text()));
        b.registerHandler(ReloadConfig.class, reload -> out.add("reload"));
        a.start();
        b.start();

        a.send(new Chat("Steve", "hi"));                     // b's handler has already run here
        assertThat(out).containsExactly("hi");

        bus.dropNext(2);                // the next two messages are lost
        a.send(new Chat("Steve", "lost 1")).get();
        a.send(new Chat("Steve", "lost 2")).get();
        a.send(new Chat("Steve", "kept")).get();
        assertThat(out).containsExactly("hi", "kept");

        bus.dropAcks(1);                // the next ACK never arrives: the request times out
        Throwable timeout = catchThrowable(() -> a.sendWithAck(new ReloadConfig("x"), Duration.ofMillis(300)).get(5, TimeUnit.SECONDS));
        assertThat(timeout).isInstanceOf(ExecutionException.class).cause().isInstanceOf(TimeoutException.class);

        bus.disconnect(a.transport());  // a's sends fail, a receives nothing
        assertThat(catchThrowable(() -> a.send(new Chat("Steve", "offline")).get(5, TimeUnit.SECONDS))).isNotNull();

        InMemoryBus async = InMemoryBus.async();            // a bus that delivers on a background thread, in order
        closeables.add(async);
        Conduit c = Conduit.builder().transport(async.transport()).instanceId("c").unregistered().build();
        Conduit d = Conduit.builder().transport(async.transport()).instanceId("d").unregistered().build();
        conduits.add(c);
        conduits.add(d);
        List<String> ordered = new CopyOnWriteArrayList<>();
        for (Conduit x : List.of(c, d)) {
            x.registerPacket(Chat.class);
        }
        d.registerHandler(Chat.class, chat -> ordered.add(chat.text()));
        c.start();
        d.start();
        for (int i = 0; i < 100; i++) {
            c.send(new Chat("Steve", String.valueOf(i)));
        }
        await(() -> ordered.size() == 100);
        for (int i = 0; i < 100; i++) {
            assertThat(ordered.get(i)).isEqualTo(String.valueOf(i));
        }
    }

    // ===== Helpers =====

    interface TransportFactory {
        Transport create() throws Exception;
    }

    /** Two instances on transports made by the factory; one broadcast and one unicast go across. */
    void roundTrip(TransportFactory transports) throws Exception {
        String id = UUID.randomUUID().toString();
        Conduit receiver = Conduit.builder().transport(transports.create()).instanceId("receiver-" + id).unregistered().build();
        Conduit sender = Conduit.builder().transport(transports.create()).instanceId("sender-" + id).unregistered().build();
        conduits.add(receiver);
        conduits.add(sender);
        CompletableFuture<String> broadcast = new CompletableFuture<>();
        CompletableFuture<String> unicast = new CompletableFuture<>();
        for (Conduit c : List.of(receiver, sender)) {
            c.registerPacket(Chat.class);
            c.registerPacket(Whisper.class);
        }
        receiver.registerHandler(Chat.class, chat -> { broadcast.complete(chat.text()); });
        receiver.registerHandler(Whisper.class, whisper -> { unicast.complete(whisper.text()); });
        receiver.start();
        sender.start();
        sender.send(new Chat("Steve", "all")).get(10, TimeUnit.SECONDS);
        sender.sendTo(new Whisper("Alex", "one"), receiver.instanceId()).get(10, TimeUnit.SECONDS);
        assertThat(broadcast.get(10, TimeUnit.SECONDS)).isEqualTo("all");
        assertThat(unicast.get(10, TimeUnit.SECONDS)).isEqualTo("one");
        receiver.shutdown();
        sender.shutdown();
    }

    static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("condition not met in 10 s");
            }
            Thread.sleep(20);
        }
    }
}
