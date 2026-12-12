package fr.traqueur.conduit.guarantees;

import fr.traqueur.conduit.nats.NatsConfig;
import fr.traqueur.conduit.nats.NatsTransport;
import fr.traqueur.conduit.transport.Transport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

class NatsGuaranteesTest extends GuaranteesSuite {

    static final int PORT = freePort();
    static final GenericContainer<?> NATS = fixedPort(new GenericContainer<>("nats:2.15-alpine")
            .withExposedPorts(4222)
            .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1)), 4222, PORT);

    @BeforeAll
    static void startBroker() {
        NATS.start();
    }

    @AfterAll
    static void stopBroker() {
        NATS.stop();
    }

    @Override
    Transport newTransport() {
        return new NatsTransport(NatsConfig.of(NATS.getHost(), PORT));
    }

    @Override
    GenericContainer<?> broker() {
        return NATS;
    }
}
