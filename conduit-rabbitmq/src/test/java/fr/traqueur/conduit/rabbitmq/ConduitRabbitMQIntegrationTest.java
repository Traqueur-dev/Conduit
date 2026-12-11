package fr.traqueur.conduit.rabbitmq;

import fr.traqueur.conduit.tck.TransportTck;
import fr.traqueur.conduit.transport.Transport;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The shared suite on a real RabbitMQ.
 */
@Testcontainers
class ConduitRabbitMQIntegrationTest extends TransportTck {

    @Container
    static RabbitMQContainer rabbitmq = new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.4-alpine"));

    @Override
    protected Transport newTransport(String channelPrefix) {
        return RabbitMQTransport.builder()
                .config(new RabbitMQConfig(rabbitmq.getHost(), rabbitmq.getAmqpPort(),
                        rabbitmq.getAdminUsername(), rabbitmq.getAdminPassword(), "/"))
                .channelPrefix(channelPrefix)
                .build();
    }
}
