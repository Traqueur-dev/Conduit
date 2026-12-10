package fr.traqueur.conduit.redis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** What happens when Redis is not there: needs no container. */
class RedisTransportConnectTest {

    private static long lettuceThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .filter(t -> t.getName().startsWith("lettuce-"))
                .count();
    }

    @Test
    @DisplayName("A failed connect() leaks no thread, however often it is retried")
    void failedConnectLeaksNothing() {
        long before = lettuceThreads();
        // Port 1: nothing listens, the connection is refused at once.
        RedisConfig nowhere = RedisConfig.builder("127.0.0.1", 1).timeout(Duration.ofSeconds(2)).build();
        RedisTransport transport = new RedisTransport(nowhere);

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(transport::connect).isInstanceOf(RuntimeException.class);
            assertThat(transport.isConnected()).isFalse();
        }

        await().atMost(15, TimeUnit.SECONDS).until(() -> lettuceThreads() <= before);
    }
}
