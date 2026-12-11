package fr.traqueur.conduit.jpms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the application module on the module path, in its own JVM, against real brokers.
 */
@Testcontainers
class ModulePathTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @Container
    static RabbitMQContainer rabbitmq = new RabbitMQContainer(DockerImageName.parse("rabbitmq:3.12-alpine"));

    @Container
    static GenericContainer<?> nats = new GenericContainer<>(DockerImageName.parse("nats:2.15-alpine"))
            .withExposedPorts(4222)
            .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));

    @Test
    @DisplayName("An application module uses every transport from the module path")
    void everyTransportFromTheModulePath() throws IOException, InterruptedException {
        String java = ProcessHandle.current().info().command().orElse("java");
        Process process = new ProcessBuilder(java,
                "--module-path", System.getProperty("jpms.modulePath"),
                "--module", "fr.traqueur.conduit.jpms/fr.traqueur.conduit.jpms.app.Main",
                redis.getHost(),
                String.valueOf(redis.getFirstMappedPort()),
                String.valueOf(rabbitmq.getAmqpPort()), rabbitmq.getAdminUsername(), rabbitmq.getAdminPassword(),
                String.valueOf(nats.getFirstMappedPort()))
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();

        String expected = ": Chat[player=Steve, text=hello, at=2026-12-11T10:15:30Z] | note"
                + " | PlayerInfo[name=Steve, level=7, clan=Optional[red]] | [Steve, Alex]";
        assertThat(output).as(output)
                .contains("module fr.traqueur.conduit.jpms uses fr.traqueur.conduit");
        for (String transport : List.of("in-memory", "redis", "rabbitmq", "nats")) {
            assertThat(output).as(output).contains(transport + expected);
        }
        assertThat(process.exitValue()).as(output).isZero();
    }
}
