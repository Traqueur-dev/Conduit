package examples.basic;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.TargetablePacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * Unicast: a TargetablePacket goes to one instance, addressed by its instance id.
 */
public class UnicastExample {

    public record DirectMessagePacket(String message) implements TargetablePacket {}

    public static void main(String[] args) throws Exception {
        List<Conduit> servers = List.of(setupConduit("server-1"), setupConduit("server-2"), setupConduit("server-3"));
        try {
            CountDownLatch received = new CountDownLatch(1);
            CountDownLatch misdelivered = new CountDownLatch(1);
            for (Conduit server : servers) {
                server.registerPacket(DirectMessagePacket.class);
                server.registerHandler(DirectMessagePacket.class, packet -> {
                    System.out.println(server.instanceId() + " received: " + packet.message());
                    (server.instanceId().equals("server-2") ? received : misdelivered).countDown();
                });
                server.start();
            }

            // Sent from server-1, only server-2 receives it
            servers.get(0).sendTo(new DirectMessagePacket("This message is only for server-2"), "server-2").join();

            Check.await(received, "server-2 to get the message");
            Check.nothingArrives(misdelivered, Duration.ofMillis(500), "another server got the message");
        } finally {
            servers.forEach(Conduit::shutdown);
        }
    }

    private static Conduit setupConduit(String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .build();
    }
}
