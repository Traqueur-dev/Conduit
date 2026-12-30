package fr.traqueur.conduit.guarantees;

import fr.traqueur.conduit.core.AckException;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.IdentifiedConduitBuilder;
import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import fr.traqueur.conduit.security.EnvelopeVerifier;
import fr.traqueur.conduit.security.HmacSigner;
import fr.traqueur.conduit.security.HmacVerifier;
import fr.traqueur.conduit.serialization.JsonSerializer;
import fr.traqueur.conduit.serialization.Serializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** The 4.0 snippets of MIGRATING.md, against Redis. */
class MigratingTest {

    // ===== MIGRATING.md, section 3 =====
    public record Reload(String file) implements AcknowledgeablePacket<Void> {}
    public record Balance(UUID player) implements TargetableAcknowledgeablePacket<Long> {}

    public record Chat(String text) implements BroadcastPacket {}

    @SuppressWarnings("rawtypes")
    public record Raw() implements AcknowledgeablePacket {}

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379)
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1));

    @BeforeAll
    static void startRedis() {
        REDIS.start();
    }

    @AfterAll
    static void stopRedis() {
        REDIS.stop();
    }

    final List<String> seen = new CopyOnWriteArrayList<>();
    final List<String> warnings = new CopyOnWriteArrayList<>();
    final Map<UUID, Long> balances = new ConcurrentHashMap<>();
    final List<Conduit> conduits = new ArrayList<>();

    @AfterEach
    void shutdown() {
        conduits.forEach(Conduit::shutdown);
    }

    void show(Object value) {
        seen.add("show " + value);
    }

    void reload(String file) {
        seen.add("reload " + file);
    }

    void warn(String text) {
        warnings.add(text);
    }

    /** MIGRATING.md, section 4, 4.0 side. */
    void handlers(Conduit conduit) {
        conduit.registerHandler(Chat.class, packet -> show(packet.text()));
        conduit.registerHandler(Reload.class, packet -> reload(packet.file()));
        conduit.registerHandler(Balance.class, (packet, reply) -> {
            Long balance = balances.get(packet.player());
            if (balance == null) {
                reply.fail("unknown player");
            } else {
                reply.ok(balance);
            }
        });
    }

    /** MIGRATING.md, section 5, 4.0 side. */
    CompletableFuture<Long> ask(Conduit conduit, UUID player) {
        return conduit.sendWithAck(new Balance(player), "bank", Duration.ofSeconds(2)).whenComplete((balance, error) -> {
            if (error == null) {
                show(balance);
            } else if (error instanceof AckException ack && ack.reason() == AckException.Reason.REFUSED) {
                warn("no balance: " + ack.refusal());
            } else {
                warn("no answer: " + error);
            }
        });
    }

    @Test
    @DisplayName("The handlers and the sender of MIGRATING.md answer, refuse and acknowledge")
    void handlersAndSender() throws Exception {
        Conduit bank = started("bank");
        Conduit lobby = started("lobby");
        UUID known = UUID.randomUUID();
        balances.put(known, 42L);

        assertThat(ask(lobby, known).get(5, TimeUnit.SECONDS)).isEqualTo(42L);
        catchThrowable(() -> ask(lobby, UUID.randomUUID()).get(5, TimeUnit.SECONDS));
        lobby.sendWithAck(new Reload("config.yml"), Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS);
        lobby.send(new Chat("hi")).get(5, TimeUnit.SECONDS);
        await(() -> seen.contains("show hi"));

        assertThat(seen).contains("show 42", "reload config.yml", "show hi");
        assertThat(warnings).contains("no balance: unknown player");
        assertThat(bank.metrics().handlerFailures()).isZero();
    }

    @Test
    @DisplayName("whenComplete gets the AckException itself; a later stage gets it in a CompletionException")
    void exceptionWrapping() throws Exception {
        started("bank");
        Conduit lobby = started("lobby");
        AtomicReference<Throwable> direct = new AtomicReference<>();
        AtomicReference<Throwable> later = new AtomicReference<>();

        CompletableFuture<Long> reply = lobby.sendWithAck(new Balance(UUID.randomUUID()), "bank", Duration.ofSeconds(2));
        CompletableFuture<Void> done = CompletableFuture.allOf(
                reply.whenComplete((b, error) -> direct.set(error)).handle((b, e) -> null),
                reply.thenApply(b -> b).whenComplete((b, error) -> later.set(error)).handle((b, e) -> null));
        done.get(5, TimeUnit.SECONDS);

        assertThat(direct.get()).isInstanceOf(AckException.class);
        assertThat(later.get()).isInstanceOf(CompletionException.class).cause().isSameAs(direct.get());
        assertThat(direct.get()).hasMessage("bank refused 'Balance': unknown player");
    }

    @Test
    @DisplayName("A Void handler that throws is answered with HANDLER_FAILED, without the exception's message")
    void voidHandlerThrows() throws Exception {
        Conduit bank = conduit("bank");
        bank.registerHandler(Reload.class, packet -> { throw new IllegalStateException("disk full"); });
        bank.start();
        Conduit lobby = started("lobby");

        Throwable failure = catchThrowable(() ->
                lobby.sendWithAck(new Reload("config.yml"), Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS));

        assertThat(failure.getCause()).isInstanceOf(AckException.class)
                .hasMessage("The handler of 'Reload' failed on bank")
                .hasMessageNotContaining("disk full");
        assertThat(((AckException) failure.getCause()).reason()).isEqualTo(AckException.Reason.HANDLER_FAILED);
    }

    @Test
    @DisplayName("A packet without reply type, or a plain handler for a non-Void reply, is refused")
    void refusals() {
        Conduit conduit = conduit("bank");

        Throwable raw = catchThrowable(() -> conduit.registerPacket(Raw.class));
        Throwable plain = catchThrowable(() -> conduit.registerHandler(Balance.class, packet -> show(packet)));

        assertThat(raw).isInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith("$Raw must declare a concrete reply type, as in 'implements"
                        + " AcknowledgeablePacket<PlayerInfo>' (or <Void> for a plain acknowledgment); found R");
        assertThat(plain).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Balance replies with java.lang.Long: register a handler that takes (packet, reply)");
    }

    @PacketMeta(channel = "admin")
    public record Kick(String player) implements BroadcastPacket {}

    @Test
    @DisplayName("The policy of MIGRATING.md section 8 refuses admin packets from anyone but the proxy")
    void policy() throws Exception {
        Map<String, byte[]> keys = Map.of("proxy", "secret-1".getBytes(StandardCharsets.UTF_8),
                "lobby", "secret-2".getBytes(StandardCharsets.UTF_8));
        // ===== MIGRATING.md, section 8 =====
        EnvelopeVerifier verifier =
        HmacVerifier.sha256(keys).and((keyId, envelope) ->
                envelope.channel().equals("admin") && !keyId.equals("proxy")
                        ? EnvelopeVerifier.Verdict.refuse(keyId + " may not send on admin")
                        : EnvelopeVerifier.Verdict.accept());

        List<String> kicked = new CopyOnWriteArrayList<>();
        Conduit server = signed("server", HmacSigner.sha256("server", "unused".getBytes(StandardCharsets.UTF_8)), verifier);
        server.registerHandler(Kick.class, kick -> { kicked.add(kick.player()); });
        server.start();
        Conduit lobby = signed("lobby", HmacSigner.sha256("lobby", keys.get("lobby")), null);
        lobby.start();
        Conduit proxy = signed("proxy", HmacSigner.sha256("proxy", keys.get("proxy")), null);
        proxy.start();

        lobby.send(new Kick("Steve")).get(5, TimeUnit.SECONDS);
        proxy.send(new Kick("Alex")).get(5, TimeUnit.SECONDS);

        await(() -> kicked.contains("Alex") && server.metrics().refused() == 1);
        assertThat(kicked).containsExactly("Alex");
    }

    Conduit signed(String id, HmacSigner signer, EnvelopeVerifier verifier) {
        IdentifiedConduitBuilder builder = Conduit.builder()
                .transport(new RedisTransport(RedisConfig.of(REDIS.getHost(), REDIS.getMappedPort(6379))))
                .instanceId(id)
                .signer(signer)
                .unregistered();
        if (verifier != null) {
            builder.verifier(verifier);
        }
        Conduit conduit = builder.build();
        conduit.registerPacket(Kick.class);
        conduits.add(conduit);
        return conduit;
    }

    @Test
    @DisplayName("JsonSerializer writes null fields and Base64 byte[], and reads integral numbers as Long")
    void json() throws Exception {
        record Profile(String name, String clan, byte[] avatar) {}
        Serializer json = new JsonSerializer();

        String written = new String(json.serialize(new Profile("Steve", null, new byte[]{1, 2, 3}), Profile.class),
                StandardCharsets.UTF_8);
        Map<String, Object> read = json.deserialize("{\"level\":3}".getBytes(StandardCharsets.UTF_8),
                new com.google.gson.reflect.TypeToken<Map<String, Object>>() {}.getType());

        assertThat(written).isEqualTo("{\"name\":\"Steve\",\"clan\":null,\"avatar\":\"AQID\"}");
        assertThat(read.get("level")).isEqualTo(3L);
    }

    /** MIGRATING.md, section 7: the 4.0 shape of a Serializer compiles. */
    static final class Upper implements Serializer {
        private final JsonSerializer json = new JsonSerializer();

        @Override
        public byte[] serialize(Object value, Type type) throws IOException {
            return json.serialize(value, type);
        }

        @Override
        public <T> T deserialize(byte[] data, Type type) throws IOException {
            return json.deserialize(data, type);
        }

        @Override
        public String type() {
            return "json";
        }
    }

    Conduit conduit(String id) {
        Conduit conduit = Conduit.builder()
                .transport(new RedisTransport(RedisConfig.of(REDIS.getHost(), REDIS.getMappedPort(6379))))
                .instanceId(id)
                .unregistered()
                .build();
        conduit.registerPacket(Reload.class);
        conduit.registerPacket(Balance.class);
        conduit.registerPacket(Chat.class);
        conduits.add(conduit);
        return conduit;
    }

    Conduit started(String id) throws Exception {
        Conduit conduit = conduit(id);
        handlers(conduit);
        conduit.start();
        return conduit;
    }

    static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("condition not met in 10 s");
            }
            Thread.sleep(20);
        }
    }
}
