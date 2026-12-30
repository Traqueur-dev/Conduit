package examples.advanced;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.rabbitmq.RabbitMQTransport;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

/**
 * Several networks in one application: one Conduit per network, each on its own transport.
 * Networks do not see each other's packets; an application that belongs to both relays itself.
 *
 * <p>Give the instances a name, and send through the instance (conduit.send(packet)):
 * packet.send() only ever uses the default instance.</p>
 */
public class MultiTransportExample {

    public record EventPacket(String eventType, String data) implements BroadcastPacket {}

    public static void main(String[] args) throws Exception {
        // This application, on two networks
        Conduit redis = setupRedis("app-redis", "app");
        Conduit rabbit = setupRabbitMQ("app-rabbitmq", "app");
        // One peer on each network
        Conduit redisPeer = setupRedis("redis-peer", "redis-peer");
        Conduit rabbitPeer = setupRabbitMQ("rabbitmq-peer", "rabbitmq-peer");
        try {
            CountDownLatch onRedis = new CountDownLatch(1);
            CountDownLatch onRabbit = new CountDownLatch(1);
            for (Conduit conduit : new Conduit[]{redis, rabbit, redisPeer, rabbitPeer}) {
                conduit.registerPacket(EventPacket.class);
            }
            redisPeer.registerHandler(EventPacket.class, e -> {
                System.out.println("[Redis peer] " + e.eventType() + ": " + e.data());
                onRedis.countDown();
            });
            rabbitPeer.registerHandler(EventPacket.class, e -> {
                System.out.println("[RabbitMQ peer] " + e.eventType() + ": " + e.data());
                onRabbit.countDown();
            });
            for (Conduit conduit : new Conduit[]{redis, rabbit, redisPeer, rabbitPeer}) {
                conduit.start();
            }

            // Sent on Redis: only the Redis peer receives it
            Conduit.getInstance("app-redis").send(new EventPacket("REDIS_EVENT", "sent on Redis")).join();
            Check.await(onRedis, "the Redis peer to receive the Redis event");
            Check.nothingArrives(onRabbit, Duration.ofMillis(500), "the RabbitMQ peer received the Redis event");

            // Sent on RabbitMQ: the RabbitMQ peer receives it
            Conduit.getInstance("app-rabbitmq").send(new EventPacket("RABBITMQ_EVENT", "sent on RabbitMQ")).join();
            Check.await(onRabbit, "the RabbitMQ peer to receive the RabbitMQ event");
        } finally {
            redis.shutdown();
            rabbit.shutdown();
            redisPeer.shutdown();
            rabbitPeer.shutdown();
        }
    }

    private static Conduit setupRedis(String name, String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .name(name)
                .instanceId(instanceId)
                .build();
    }

    private static Conduit setupRabbitMQ(String name, String instanceId) {
        return Conduit.builder()
                .transport(new RabbitMQTransport(Brokers.rabbitMQ()))
                .name(name)
                .instanceId(instanceId)
                .build();
    }
}
