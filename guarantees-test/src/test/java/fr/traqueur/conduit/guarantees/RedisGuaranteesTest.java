package fr.traqueur.conduit.guarantees;

import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import fr.traqueur.conduit.transport.Transport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;

class RedisGuaranteesTest extends GuaranteesSuite {

    static final int PORT = freePort();
    static final GenericContainer<?> REDIS = fixedPort(new GenericContainer<>("redis:7-alpine").withExposedPorts(6379), 6379, PORT);

    @BeforeAll
    static void startBroker() {
        REDIS.start();
    }

    @AfterAll
    static void stopBroker() {
        REDIS.stop();
    }

    @Override
    Transport newTransport() {
        return new RedisTransport(RedisConfig.of(REDIS.getHost(), PORT));
    }

    @Override
    GenericContainer<?> broker() {
        return REDIS;
    }
}
