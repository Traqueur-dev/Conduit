package fr.traqueur.conduit.guarantees;

import fr.traqueur.conduit.rabbitmq.RabbitMQConfig;
import fr.traqueur.conduit.rabbitmq.RabbitMQTransport;
import fr.traqueur.conduit.transport.Transport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

class RabbitMQGuaranteesTest extends GuaranteesSuite {

    static final int PORT = freePort();
    static final GenericContainer<?> RABBITMQ = fixedPort(new GenericContainer<>("rabbitmq:4.4-alpine")
            .withExposedPorts(5672)
            .withEnv("RABBITMQ_DEFAULT_USER", "conduit")
            .withEnv("RABBITMQ_DEFAULT_PASS", "conduit")
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1)), 5672, PORT);

    @BeforeAll
    static void startBroker() {
        RABBITMQ.start();
    }

    @AfterAll
    static void stopBroker() {
        RABBITMQ.stop();
    }

    @Override
    Transport newTransport() {
        return new RabbitMQTransport(RabbitMQConfig.of(RABBITMQ.getHost(), PORT, "conduit", "conduit"));
    }

    @Override
    GenericContainer<?> broker() {
        return RABBITMQ;
    }
}
