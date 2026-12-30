package fr.traqueur.conduit.guarantees;

import com.rabbitmq.client.ConnectionFactory;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.nats.NatsTransport;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.rabbitmq.RabbitMQTransport;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import fr.traqueur.conduit.transport.Transport;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SslOptions;
import io.nats.client.Options;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManagerFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Every snippet of docs/tls.md, run against real brokers that only speak TLS. Their certificate
 * (src/test/resources/tls) is signed by a private CA and valid for {@code localhost} only. The
 * test JVM trusts that CA through {@code -Djavax.net.ssl.trustStore} (see build.gradle.kts).
 */
class TlsTest {

    public record Note(String text) implements BroadcastPacket {}

    static final Path TLS = Path.of("src/test/resources/tls");
    static final Path CA = TLS.resolve("ca.crt");
    static final Path ROGUE_CA = TLS.resolve("rogue-ca.crt");

    static final GenericContainer<?> REDIS = redisWith("server");

    /** A Redis whose certificate is self-signed: no truststore of this JVM knows it. */
    static final GenericContainer<?> REDIS_SELF_SIGNED = redisWith("self-signed");

    static final GenericContainer<?> RABBITMQ = rabbitmqWith("server");

    /** A RabbitMQ whose certificate is self-signed: no truststore of this JVM knows it. */
    static final GenericContainer<?> RABBITMQ_SELF_SIGNED = rabbitmqWith("self-signed");

    static final GenericContainer<?> NATS = withCertificate(new GenericContainer<>("nats:2.15-alpine"), "server")
            .withExposedPorts(4222)
            .withCommand("--tls", "--tlscert=/tls/server.crt", "--tlskey=/tls/server.key")
            .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));

    static GenericContainer<?> redisWith(String certificate) {
        return withCertificate(new GenericContainer<>("redis:7-alpine"), certificate)
                .withExposedPorts(6379)
                .withCommand("redis-server", "--port", "0", "--tls-port", "6379",
                        "--tls-cert-file", "/tls/server.crt", "--tls-key-file", "/tls/server.key",
                        "--tls-auth-clients", "no")
                .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1));
    }

    static GenericContainer<?> rabbitmqWith(String certificate) {
        return withCertificate(new GenericContainer<>("rabbitmq:4.4-alpine"), certificate)
                .withExposedPorts(5671)
                .withEnv("RABBITMQ_DEFAULT_USER", "conduit")
                .withEnv("RABBITMQ_DEFAULT_PASS", "conduit")
                .withCopyToContainer(MountableFile.forClasspathResource("tls/rabbitmq.conf", 0644),
                        "/etc/rabbitmq/conf.d/90-tls.conf")
                .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
    }

    /** Copies {@code <name>.crt} and {@code <name>.key} to /tls/server.crt and /tls/server.key. */
    static GenericContainer<?> withCertificate(GenericContainer<?> container, String name) {
        return container
                .withCopyToContainer(MountableFile.forClasspathResource("tls/" + name + ".crt", 0644), "/tls/server.crt")
                .withCopyToContainer(MountableFile.forClasspathResource("tls/" + name + ".key", 0644), "/tls/server.key");
    }

    @BeforeAll
    static void startBrokers() {
        List.of(REDIS, REDIS_SELF_SIGNED, RABBITMQ, RABBITMQ_SELF_SIGNED, NATS).parallelStream().forEach(GenericContainer::start);
    }

    @AfterAll
    static void stopBrokers() {
        List.of(REDIS, REDIS_SELF_SIGNED, RABBITMQ, RABBITMQ_SELF_SIGNED, NATS).forEach(GenericContainer::stop);
    }

    private final List<Conduit> conduits = new ArrayList<>();
    private final List<RedisClient> clients = new ArrayList<>();

    @AfterEach
    void shutdownAll() {
        conduits.forEach(Conduit::shutdown);
        clients.forEach(RedisClient::shutdown);
    }

    // ===== The snippets of docs/tls.md =====

    /** docs/tls.md: an SSLContext that trusts one CA, read from a PEM file. */
    static SSLContext trusting(Path caPem) throws Exception {
        KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
        trusted.load(null, null);
        try (InputStream in = Files.newInputStream(caPem)) {
            trusted.setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trusted);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }

    static Transport redisJvmTruststore(String host, int port) {
        return new RedisTransport(RedisConfig.builder(host, port).ssl().build());
    }

    RedisClient redisClient(String host, int port, File caPem) {
        RedisClient client = RedisClient.create(RedisURI.builder()
                .withHost(host)
                .withPort(port)
                .withSsl(true)
                .build());
        client.setOptions(ClientOptions.builder()
                .sslOptions(SslOptions.builder().trustManager(caPem).build())
                .build());
        clients.add(client);
        return client;
    }

    static Transport rabbitmq(String host, int port, SSLContext ssl, boolean verifyHostname) {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername("conduit");
        factory.setPassword("conduit");
        factory.useSslProtocol(ssl);
        if (verifyHostname) {
            factory.enableHostnameVerification();
        }
        return new RabbitMQTransport(factory);
    }

    static Transport rabbitmqTrustingEverything(String host, int port) throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername("conduit");
        factory.setPassword("conduit");
        factory.useSslProtocol();
        return new RabbitMQTransport(factory);
    }

    static Transport nats(String host, int port, SSLContext ssl) {
        return new NatsTransport(new Options.Builder()
                .server("tls://" + host + ":" + port)
                .sslContext(ssl)
                .build());
    }

    static Transport natsDefaultContext(String host, int port) {
        return new NatsTransport(new Options.Builder()
                .server("tls://" + host + ":" + port)
                .build());
    }

    static int redisPort() {
        return REDIS.getMappedPort(6379);
    }

    static int rabbitmqPort() {
        return RABBITMQ.getMappedPort(5671);
    }

    static int natsPort() {
        return NATS.getMappedPort(4222);
    }

    // ===== Redis =====

    @Test
    @DisplayName("Redis: ssl() verifies the server against the JVM truststore")
    void redisSslWithJvmTruststore() throws Exception {
        roundTrip(() -> redisJvmTruststore("localhost", redisPort()));
    }

    @Test
    @DisplayName("Redis: ssl() refuses a certificate issued for another host name")
    void redisSslChecksHostname() {
        Throwable failure = catchThrowable(() -> roundTrip(() -> redisJvmTruststore("127.0.0.1", redisPort())));

        assertThat(failure).isInstanceOf(RedisConnectionException.class);
        assertThat(handshakeFailure(failure)).hasMessageContaining(WRONG_HOST);
    }

    @Test
    @DisplayName("Redis: a client built on a PEM CA trusts that CA, and outlives the instance")
    void redisClientWithPemCa() throws Exception {
        roundTrip(() -> new RedisTransport(redisClient("localhost", redisPort(), CA.toFile())));

        conduits.forEach(Conduit::shutdown);
        for (RedisClient client : clients) {
            try (var connection = client.connect()) {
                assertThat(connection.sync().ping()).isEqualTo("PONG");
            }
        }
    }

    @Test
    @DisplayName("Redis: a client built on another CA refuses the server")
    void redisClientWithOtherCa() {
        Throwable failure = catchThrowable(() ->
                roundTrip(() -> new RedisTransport(redisClient("localhost", redisPort(), ROGUE_CA.toFile()))));

        assertThat(failure).isInstanceOf(RedisConnectionException.class).hasMessageStartingWith("Unable to connect to");
        assertThat(failure.getCause()).isInstanceOf(SSLHandshakeException.class).hasMessageContaining(UNTRUSTED);
    }

    @Test
    @DisplayName("Redis: sslWithoutPeerVerification() accepts a self-signed certificate, for any host name")
    void redisWithoutPeerVerification() throws Exception {
        int port = REDIS_SELF_SIGNED.getMappedPort(6379);
        Throwable verified = catchThrowable(() -> roundTrip(() -> redisJvmTruststore("localhost", port)));
        assertThat(handshakeFailure(verified)).hasMessageContaining(UNTRUSTED);

        roundTrip(() -> new RedisTransport(RedisConfig.builder("127.0.0.1", port)
                .sslWithoutPeerVerification().build()));
    }

    @Test
    @DisplayName("Redis: without ssl(), start() fails on a TLS port")
    void redisPlainOnTlsPort() {
        Throwable failure = catchThrowable(() ->
                roundTrip(() -> new RedisTransport(RedisConfig.builder("localhost", redisPort()).build())));

        assertThat(failure).isInstanceOf(RedisConnectionException.class);
    }

    // ===== RabbitMQ =====

    @Test
    @DisplayName("RabbitMQ: useSslProtocol(context) + enableHostnameVerification() trusts that context's CA")
    void rabbitmqWithContext() throws Exception {
        SSLContext ssl = trusting(CA);
        roundTrip(() -> rabbitmq("localhost", rabbitmqPort(), ssl, true));
    }

    @Test
    @DisplayName("RabbitMQ: the JVM's default SSLContext uses the JVM truststore")
    void rabbitmqWithDefaultContext() throws Exception {
        SSLContext ssl = SSLContext.getDefault();
        roundTrip(() -> rabbitmq("localhost", rabbitmqPort(), ssl, true));
    }

    @Test
    @DisplayName("RabbitMQ: a context on another CA refuses the server")
    void rabbitmqWithOtherCa() throws Exception {
        SSLContext ssl = trusting(ROGUE_CA);

        Throwable failure = catchThrowable(() -> roundTrip(() -> rabbitmq("localhost", rabbitmqPort(), ssl, true)));

        assertThat(failure).isInstanceOf(SSLHandshakeException.class).hasMessageContaining(UNTRUSTED);
    }

    @Test
    @DisplayName("RabbitMQ: enableHostnameVerification() refuses a certificate issued for another host name")
    void rabbitmqChecksHostname() throws Exception {
        SSLContext ssl = trusting(CA);

        Throwable failure = catchThrowable(() -> roundTrip(() -> rabbitmq("127.0.0.1", rabbitmqPort(), ssl, true)));

        assertThat(handshakeFailure(failure)).hasMessageContaining(WRONG_HOST);
    }

    @Test
    @DisplayName("RabbitMQ: without enableHostnameVerification(), the host name is not checked")
    void rabbitmqWithoutHostnameVerification() throws Exception {
        SSLContext ssl = trusting(CA);
        roundTrip(() -> rabbitmq("127.0.0.1", rabbitmqPort(), ssl, false));
    }

    @Test
    @DisplayName("RabbitMQ: useSslProtocol() without argument trusts even a self-signed certificate")
    void rabbitmqUseSslProtocolTrustsEverything() throws Exception {
        int port = RABBITMQ_SELF_SIGNED.getMappedPort(5671);
        SSLContext jvm = SSLContext.getDefault();
        Throwable verified = catchThrowable(() -> roundTrip(() -> rabbitmq("localhost", port, jvm, true)));
        assertThat(handshakeFailure(verified)).hasMessageContaining(UNTRUSTED);

        roundTrip(() -> sneaky(() -> rabbitmqTrustingEverything("localhost", port)));
    }

    // ===== NATS =====

    @Test
    @DisplayName("NATS: tls:// with sslContext(context) trusts that context's CA")
    void natsWithContext() throws Exception {
        SSLContext ssl = trusting(CA);
        roundTrip(() -> nats("localhost", natsPort(), ssl));
    }

    @Test
    @DisplayName("NATS: tls:// alone uses the JVM truststore")
    void natsWithDefaultContext() throws Exception {
        roundTrip(() -> natsDefaultContext("localhost", natsPort()));
    }

    @Test
    @DisplayName("NATS: a context on another CA refuses the server")
    void natsWithOtherCa() throws Exception {
        SSLContext ssl = trusting(ROGUE_CA);

        Throwable failure = catchThrowable(() -> roundTrip(() -> nats("localhost", natsPort(), ssl)));

        assertThat(failure).isInstanceOf(IOException.class)
                .hasMessage("Unable to connect to NATS servers: [tls://localhost:" + natsPort() + "]");
        assertThat(handshakeFailure(failure)).hasMessageContaining(UNTRUSTED);
    }

    @Test
    @DisplayName("NATS: the host name is checked")
    void natsChecksHostname() throws Exception {
        SSLContext ssl = trusting(CA);

        Throwable failure = catchThrowable(() -> roundTrip(() -> nats("127.0.0.1", natsPort(), ssl)));

        assertThat(handshakeFailure(failure))
                .hasMessageStartingWith("TLS certificate name check failed for 127.0.0.1:" + natsPort()
                        + ". The certificate is not issued for 127.0.0.1, which is the host of its url.")
                .hasMessageContaining(WRONG_HOST);
    }

    // ===== Helpers =====

    static final String UNTRUSTED = "PKIX path building failed";
    static final String WRONG_HOST = "No subject alternative names matching IP address 127.0.0.1 found";

    /** The handshake failure in a chain of causes. */
    static SSLHandshakeException handshakeFailure(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof SSLHandshakeException handshake) {
                return handshake;
            }
        }
        throw new AssertionError("No SSLHandshakeException in " + failure, failure);
    }

    interface Sneaky<T> { T get() throws Exception; }

    static <T> T sneaky(Sneaky<T> s) {
        try {
            return s.get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Two instances on that transport; one broadcast goes from one to the other. */
    void roundTrip(Supplier<Transport> transports) throws Exception {
        Conduit receiver = conduit("receiver", transports.get());
        CompletableFuture<String> received = new CompletableFuture<>();
        receiver.registerHandler(Note.class, note -> { received.complete(note.text()); });
        receiver.start();
        Conduit sender = conduit("sender", transports.get());
        sender.start();
        sender.send(new Note("hello")).get(10, TimeUnit.SECONDS);
        assertThat(received.get(10, TimeUnit.SECONDS)).isEqualTo("hello");
    }

    Conduit conduit(String id, Transport transport) {
        Conduit conduit = Conduit.builder().transport(transport).instanceId(id).unregistered().build();
        conduit.registerPacket(Note.class);
        conduits.add(conduit);
        return conduit;
    }
}
