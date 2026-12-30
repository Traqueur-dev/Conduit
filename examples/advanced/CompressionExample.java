package examples.advanced;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.compression.GzipCompressor;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.ConduitBuilder;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;

/**
 * Compression: with a GzipCompressor, the envelope carries the payload gzipped. Every instance of
 * a network must use the same compressor.
 *
 * <p>maxEnvelopeBytes caps the encoded envelope, compression included: here a 4 KiB cap refuses
 * the list uncompressed, and lets it through gzipped.</p>
 */
public class CompressionExample {

    public record PlayerListPacket(List<String> players) implements BroadcastPacket {}

    private static final int MAX_ENVELOPE_BYTES = 4 * 1024;

    public static void main(String[] args) throws Exception {
        PlayerListPacket packet = new PlayerListPacket(IntStream.range(0, 500)
                .mapToObj(i -> "player-" + i + "@lobby-" + (i % 4))
                .toList());

        // Without compression, the encoded packet is over the cap: the send fails, nothing is published
        Conduit plain = setupConduit("plain", false);
        try {
            plain.registerPacket(PlayerListPacket.class);
            plain.start();
            plain.send(packet).join();
            throw new IllegalStateException("Expected the uncompressed packet to be refused");
        } catch (CompletionException e) {
            System.out.println("Uncompressed: " + e.getCause().getMessage());
            Check.that(e.getCause() instanceof IllegalArgumentException, "an IllegalArgumentException, got " + e.getCause());
        } finally {
            plain.shutdown();
        }

        // Gzipped, it fits, and arrives intact
        Conduit sender = setupConduit("sender", true);
        Conduit receiver = setupConduit("receiver", true);
        try {
            sender.registerPacket(PlayerListPacket.class);
            receiver.registerPacket(PlayerListPacket.class);

            CountDownLatch received = new CountDownLatch(1);
            receiver.registerHandler(PlayerListPacket.class, p -> {
                System.out.println("Gzipped: received " + p.players().size() + " players");
                Check.that(p.equals(packet), "the list sent");
                received.countDown();
            });

            sender.start();
            receiver.start();

            sender.send(packet).join();
            Check.await(received, "the gzipped list");
        } finally {
            sender.shutdown();
            receiver.shutdown();
        }
    }

    private static Conduit setupConduit(String instanceId, boolean gzip) {
        ConduitBuilder builder = Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .maxEnvelopeBytes(MAX_ENVELOPE_BYTES);
        if (gzip) {
            builder.compressor(new GzipCompressor());
        }
        return builder.build();
    }
}
