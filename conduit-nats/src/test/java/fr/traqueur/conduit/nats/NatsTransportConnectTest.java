package fr.traqueur.conduit.nats;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What needs no server: a failed connect, subject validation, the builder.
 */
class NatsTransportConnectTest {

    @Test
    @DisplayName("A failed connect() leaves the transport closed, and can be retried")
    void failedConnect() {
        NatsTransport transport = new NatsTransport(NatsConfig.of("127.0.0.1", 1));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(transport::connect).isInstanceOf(Exception.class);
            assertThat(transport.isConnected()).isFalse();
            assertThat(transport.broadcast("x", new byte[]{1})).isCompletedExceptionally();
        }
        assertThat(Thread.getAllStackTraces().keySet()).noneMatch(t -> t.getName().equals("conduit-nats-io"));
    }

    @Test
    @DisplayName("Wildcards, whitespace and empty tokens are refused as subjects")
    void subjects() {
        assertThat(NatsTransport.invalidSubject("prod.packets:ack.1234")).isNull();
        assertThat(NatsTransport.invalidSubject("prod.>")).contains("wildcard");
        assertThat(NatsTransport.invalidSubject("prod.*.x")).contains("wildcard");
        assertThat(NatsTransport.invalidSubject("a b")).contains("whitespace");
        assertThat(NatsTransport.invalidSubject("prod..x")).contains("empty token");
        assertThat(NatsTransport.invalidSubject("x.")).contains("empty token");
    }

    @Test
    @DisplayName("The builder wants exactly one source; the config never shows its password")
    void builderAndConfig() {
        assertThatThrownBy(() -> NatsTransport.builder().build()).isInstanceOf(IllegalStateException.class);
        NatsConfig config = NatsConfig.of("nats", 4222, "lobby", "secret").withTimeout(Duration.ofSeconds(3));
        assertThat(config.toString()).doesNotContain("secret").contains("lobby@nats:4222");
        assertThat(NatsTransport.optionsOf(config, "prod.").getInboxPrefix()).isEqualTo("prod._INBOX.");
        assertThat(NatsTransport.builder().config(config).channelPrefix("prod.").build().channelPrefix()).isEqualTo("prod.");
    }
}
