package examples.test;

import examples.advanced.CompressionExample;
import examples.advanced.LoadBalancingExample;
import examples.advanced.MultiTransportExample;
import examples.advanced.PubSubPatternExample;
import examples.basic.AcknowledgmentExample;
import examples.basic.CustomChannelExample;
import examples.basic.SimpleBroadcastExample;
import examples.basic.UnicastExample;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * Runs every example against real brokers: an example checks its own outcome and throws if it
 * did not happen.
 */
class ExamplesTest {

    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);
    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:4.4-alpine");

    @BeforeAll
    static void startBrokers() {
        REDIS.start();
        RABBITMQ.start();
        System.setProperty("REDIS_HOST", REDIS.getHost());
        System.setProperty("REDIS_PORT", String.valueOf(REDIS.getMappedPort(6379)));
        System.setProperty("RABBITMQ_HOST", RABBITMQ.getHost());
        System.setProperty("RABBITMQ_PORT", String.valueOf(RABBITMQ.getAmqpPort()));
    }

    @AfterAll
    static void stopBrokers() {
        REDIS.stop();
        RABBITMQ.stop();
    }

    @Test
    void simpleBroadcast() throws Exception {
        SimpleBroadcastExample.main(new String[0]);
    }

    @Test
    void unicast() throws Exception {
        UnicastExample.main(new String[0]);
    }

    @Test
    void acknowledgment() throws Exception {
        AcknowledgmentExample.main(new String[0]);
    }

    @Test
    void customChannel() throws Exception {
        CustomChannelExample.main(new String[0]);
    }

    @Test
    void compression() throws Exception {
        CompressionExample.main(new String[0]);
    }

    @Test
    void pubSubPattern() throws Exception {
        PubSubPatternExample.main(new String[0]);
    }

    @Test
    void loadBalancing() throws Exception {
        LoadBalancingExample.main(new String[0]);
    }

    @Test
    void multiTransport() throws Exception {
        MultiTransportExample.main(new String[0]);
    }
}
