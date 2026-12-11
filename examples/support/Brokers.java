package examples.support;

import fr.traqueur.conduit.nats.NatsConfig;
import fr.traqueur.conduit.rabbitmq.RabbitMQConfig;
import fr.traqueur.conduit.redis.RedisConfig;

/**
 * Where the examples find their brokers: on localhost with the default ports, unless the
 * environment says otherwise (REDIS_HOST / REDIS_PORT, RABBITMQ_HOST / RABBITMQ_PORT,
 * NATS_HOST / NATS_PORT, or the same names as system properties). In your own code, write
 * {@code RedisConfig.localhost()} or {@code RedisConfig.of(host, port)} directly.
 */
public final class Brokers {

    private Brokers() {}

    public static RedisConfig redis() {
        return RedisConfig.of(host("REDIS"), port("REDIS", 6379));
    }

    public static RabbitMQConfig rabbitMQ() {
        return RabbitMQConfig.of(host("RABBITMQ"), port("RABBITMQ", 5672), "guest", "guest");
    }

    public static NatsConfig nats() {
        return NatsConfig.of(host("NATS"), port("NATS", 4222));
    }

    private static String host(String broker) {
        return setting(broker + "_HOST", "localhost");
    }

    private static int port(String broker, int defaultPort) {
        return Integer.parseInt(setting(broker + "_PORT", String.valueOf(defaultPort)));
    }

    private static String setting(String name, String defaultValue) {
        String value = System.getProperty(name, System.getenv(name));
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
