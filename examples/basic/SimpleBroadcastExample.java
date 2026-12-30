package examples.basic;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/**
 * Broadcast: one instance sends, every instance that handles the type receives.
 *
 * <p>Both instances live in this JVM to keep the example in one file; in production each one is
 * a separate process (a server, a pod) with its own Conduit.</p>
 */
public class SimpleBroadcastExample {

    public record ChatMessagePacket(UUID senderId, String message) implements BroadcastPacket {}

    public static void main(String[] args) throws Exception {
        // The first instance built becomes the default one, used by packet.send()
        Conduit sender = setupConduit("sender-instance");
        Conduit receiver = setupConduit("receiver-instance");
        try {
            sender.registerPacket(ChatMessagePacket.class);
            receiver.registerPacket(ChatMessagePacket.class);

            CountDownLatch received = new CountDownLatch(1);
            receiver.registerHandler(ChatMessagePacket.class, packet -> {
                System.out.println("Received from " + packet.senderId() + ": " + packet.message());
                received.countDown();
            });

            // start() returns once the subscriptions are active: no need to wait before sending
            sender.start();
            receiver.start();

            // The future completes once the broker accepted the message
            new ChatMessagePacket(UUID.randomUUID(), "Hello from sender!").send().join();

            Check.await(received, "the receiver to get the message");
        } finally {
            sender.shutdown();
            receiver.shutdown();
        }
    }

    private static Conduit setupConduit(String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .build();
    }
}
