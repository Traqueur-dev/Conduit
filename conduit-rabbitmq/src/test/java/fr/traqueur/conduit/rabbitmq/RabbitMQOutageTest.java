package fr.traqueur.conduit.rabbitmq;

import com.rabbitmq.client.ConnectionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A broker that goes away while the transport is open. Its own container, since it is paused.
 */
@Testcontainers
class RabbitMQOutageTest {

    @Container
    static RabbitMQContainer rabbitmq = new RabbitMQContainer(DockerImageName.parse("rabbitmq:3.12-alpine"));

    @Test
    @DisplayName("close() during an outage stops the recovery: the connection never comes back")
    void closeDuringOutageStopsRecovery() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(rabbitmq.getHost());
        factory.setPort(rabbitmq.getAmqpPort());
        factory.setUsername(rabbitmq.getAdminUsername());
        factory.setPassword(rabbitmq.getAdminPassword());
        factory.setAutomaticRecoveryEnabled(true);
        factory.setNetworkRecoveryInterval(500);
        factory.setRequestedHeartbeat(1);
        factory.setConnectionTimeout(1000);
        RabbitMQTransport transport = new RabbitMQTransport(factory);
        transport.connect();
        transport.subscribe("outage", (channel, data) -> { }).get(10, TimeUnit.SECONDS);

        var docker = rabbitmq.getDockerClient();
        docker.pauseContainerCmd(rabbitmq.getContainerId()).exec();
        try {
            // Missed heartbeats: the connection is down, and recovering.
            await().atMost(20, TimeUnit.SECONDS).until(() -> !transport.connection().isOpen());
            transport.close();
        } finally {
            docker.unpauseContainerCmd(rabbitmq.getContainerId()).exec();
        }

        // The broker is back: a recovery still running would have reconnected by now.
        Thread.sleep(5_000);
        assertThat(transport.connection().isOpen()).isFalse();
        assertThat(transport.isConnected()).isFalse();
    }
}
