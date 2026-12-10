package fr.traqueur.conduit.nats;

import fr.traqueur.conduit.core.BaseConduitIntegrationTest;
import fr.traqueur.conduit.transport.Transport;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The shared suite on a real NATS server.
 */
@Testcontainers
class ConduitNatsIntegrationTest extends BaseConduitIntegrationTest {

    @Container
    static GenericContainer<?> nats = new GenericContainer<>(DockerImageName.parse("nats:2.15-alpine"))
            .withExposedPorts(4222)
            .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));

    @Override
    protected Transport newTransport(String channelPrefix) {
        return NatsTransport.builder()
                .config(NatsConfig.of(nats.getHost(), nats.getFirstMappedPort()))
                .channelPrefix(channelPrefix)
                .build();
    }
}
