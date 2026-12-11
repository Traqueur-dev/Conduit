package fr.traqueur.conduit.nats;

import fr.traqueur.conduit.core.AckResponse;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.Packet;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Nats;
import io.nats.client.Options;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * What only NATS can say: a provided connection, permission violations, the prefix on the wire.
 * The server runs with two users: {@code admin}, allowed everything, and {@code lobby}, allowed
 * {@code lobby.>} but not {@code lobby.forbidden-events}.
 */
@Testcontainers
class NatsTransportTest {

    @Container
    static GenericContainer<?> nats = new GenericContainer<>(DockerImageName.parse("nats:2.15-alpine"))
            .withCopyFileToContainer(MountableFile.forClasspathResource("nats-auth.conf"), "/etc/nats/auth.conf")
            .withCommand("nats-server", "-c", "/etc/nats/auth.conf")
            .withExposedPorts(4222)
            .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));

    @PacketMeta(channel = "allowed-events", wire = "test.allowed.v1")
    public record AllowedPacket(String value) implements AcknowledgeablePacket {}

    @PacketMeta(channel = "forbidden-events", wire = "test.forbidden.v1")
    public record ForbiddenPacket(String value) implements Packet {}

    public record Hello(String value) implements Packet {}

    private final List<Conduit> conduits = new CopyOnWriteArrayList<>();

    @AfterEach
    void shutdown() {
        conduits.forEach(Conduit::shutdown);
    }

    private static NatsConfig config(String user, String password) {
        return NatsConfig.of(nats.getHost(), nats.getFirstMappedPort(), user, password);
    }

    private static Connection adminConnection() throws Exception {
        return Nats.connect(new Options.Builder()
                .server("nats://" + nats.getHost() + ":" + nats.getFirstMappedPort())
                .userInfo("admin", "admin-pw")
                .build());
    }

    private Conduit conduit(NatsTransport transport, String id, String defaultChannel) {
        Conduit c = Conduit.builder().transport(transport).instanceId(id).defaultChannel(defaultChannel).unregistered().build();
        conduits.add(c);
        return c;
    }

    @Test
    @DisplayName("A provided Connection survives the transport's close(), and serves another transport")
    void providedConnectionSurvivesClose() throws Exception {
        try (Connection application = adminConnection()) {
            Conduit first = conduit(new NatsTransport(application), "first", "conduit-test");
            first.registerPacket(Hello.class);
            first.start();
            first.shutdown();

            assertThat(application.getStatus()).isEqualTo(Connection.Status.CONNECTED);

            Conduit a = conduit(NatsTransport.builder().connection(application).build(), "a", "conduit-test");
            Conduit b = conduit(NatsTransport.builder().connection(application).build(), "b", "conduit-test");
            for (Conduit c : List.of(a, b)) {
                c.registerPacket(Hello.class);
                c.start();
            }
            AtomicInteger got = new AtomicInteger();
            b.registerHandler(Hello.class, (p, ack) -> { got.incrementAndGet(); return null; });
            a.send(new Hello("x")).get(10, TimeUnit.SECONDS);
            await().atMost(10, TimeUnit.SECONDS).until(() -> got.get() == 1);
        }
    }

    @Test
    @DisplayName("Nothing is published after close(), even on a provided connection")
    void nothingIsPublishedAfterClose() throws Exception {
        try (Connection application = adminConnection()) {
            NatsTransport transport = new NatsTransport(application);
            Conduit conduit = conduit(transport, "closed", "closed-test");
            conduit.registerPacket(Hello.class);
            conduit.start();
            conduit.send(new Hello("before")).get(10, TimeUnit.SECONDS);

            conduit.shutdown();

            assertThat(application.getStatus()).isEqualTo(Connection.Status.CONNECTED);
            assertThat(transport.isConnected()).isFalse();
            assertThatThrownBy(() -> conduit.send(new Hello("after")).get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> transport.broadcast("closed-test", new byte[]{1}).get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("A permission violation fails the send future and the subscription future, and nothing else")
    void permissionRefusalFailsTheFuture() throws Exception {
        NatsTransport transport = NatsTransport.builder().config(config("lobby", "lobby-pw")).channelPrefix("lobby.").build();
        Conduit lobby = conduit(transport, "lobby-1", "packets");
        lobby.registerPacket(AllowedPacket.class);
        lobby.start();
        Conduit peer = conduit(NatsTransport.builder().config(config("lobby", "lobby-pw")).channelPrefix("lobby.").build(),
                "lobby-2", "packets");
        peer.registerPacket(AllowedPacket.class);
        peer.start();
        peer.registerHandler(AllowedPacket.class, (p, ack) -> { ack.accept(AckResponse.ok("ok")); return null; });

        CompletableFuture<Void> subscription = lobby.registerPacket(ForbiddenPacket.class);
        assertThatThrownBy(() -> subscription.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(NatsPermissionException.class)
                .hasMessageContaining("Subscription");

        assertThatThrownBy(() -> lobby.send(new ForbiddenPacket("x")).get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(NatsPermissionException.class)
                .hasMessageContaining("Publish");
        assertThat(lobby.metrics().sendFailures()).isEqualTo(1);

        // What the permissions allow still works, ACK included (reply subject lobby.packets:ack.lobby-1).
        assertThat(lobby.sendWithAck(new AllowedPacket("ok"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS).message()).isEqualTo("ok");
    }

    @Test
    @DisplayName("The prefix is a permission boundary: outside of it, start() fails")
    void prefixIsAPermissionBoundary() {
        Conduit outside = conduit(NatsTransport.builder().config(config("lobby", "lobby-pw")).channelPrefix("other.").build(),
                "lobby-3", "packets");
        assertThatThrownBy(outside::start).isInstanceOf(NatsPermissionException.class).hasMessageContaining("other.packets");
    }

    @Test
    @DisplayName("The prefix is on every subject, and isolates environments")
    void prefixIsolates() throws Exception {
        NatsConfig admin = config("admin", "admin-pw");
        Conduit prod1 = conduit(NatsTransport.builder().config(admin).channelPrefix("prod.").build(), "p1", "conduit-test");
        Conduit prod2 = conduit(NatsTransport.builder().config(admin).channelPrefix("prod.").build(), "p2", "conduit-test");
        Conduit staging = conduit(NatsTransport.builder().config(admin).channelPrefix("staging.").build(), "s1", "conduit-test");
        for (Conduit c : List.of(prod1, prod2, staging)) {
            c.registerPacket(AllowedPacket.class);
            c.start();
        }
        AtomicInteger stagingGot = new AtomicInteger();
        staging.registerHandler(AllowedPacket.class, (p, ack) -> { stagingGot.incrementAndGet(); return null; });
        prod2.registerHandler(AllowedPacket.class, (p, ack) -> { ack.accept(AckResponse.ok()); return null; });

        try (Connection spy = adminConnection()) {
            List<String> seen = new CopyOnWriteArrayList<>();
            Dispatcher all = spy.createDispatcher(m -> seen.add(m.getSubject()));
            all.subscribe(">");
            spy.flush(java.time.Duration.ofSeconds(5));

            assertThat(prod1.sendWithAck(new AllowedPacket("x"), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS).success()).isTrue();

            await().atMost(10, TimeUnit.SECONDS).until(() -> seen.contains("prod.conduit-test:ack.p1"));
            assertThat(seen).contains("prod.allowed-events")
                    .filteredOn(s -> !s.startsWith("$SYS")).allMatch(s -> s.startsWith("prod."));
            Thread.sleep(300);
            assertThat(stagingGot.get()).isZero();
        }
    }
}
