package fr.traqueur.conduit.packet;

import fr.traqueur.conduit.core.Conduit;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * A packet broadcast to every instance, whose sender waits for a reply of type {@code R}: the
 * first instance whose handler replies wins. {@code Void} makes it a plain acknowledgment.
 *
 * <pre>
 * public record ListPlayers() implements AcknowledgeablePacket&lt;List&lt;PlayerInfo&gt;&gt; {}
 * public record ReloadConfig() implements AcknowledgeablePacket&lt;Void&gt; {}
 *
 * new ListPlayers().sendWithAck().thenAccept(players -&gt; ...);
 * </pre>
 *
 * <p>The reply type is read from the {@code implements} clause, so it must be concrete there:
 * a packet that implements this interface without a type argument is refused at registration.</p>
 *
 * @param <R> the reply type
 * @author Traqueur
 * @see fr.traqueur.conduit.handler.AckHandler
 */
public interface AcknowledgeablePacket<R> extends Packet {

    /**
     * Not supported: an acknowledgeable packet is sent with {@link #sendWithAck()}.
     *
     * @throws UnsupportedOperationException always
     */
    @Override
    default CompletableFuture<Void> send() {
        throw new UnsupportedOperationException(
                "Use sendWithAck() for acknowledgeable packets. Regular send() is not supported.");
    }

    /**
     * Broadcasts this packet through the default instance and waits at most 5 seconds for a reply.
     *
     * @return a future of the reply, as {@link Conduit#sendWithAck(AcknowledgeablePacket, Duration)}
     */
    default CompletableFuture<R> sendWithAck() {
        return sendWithAck(Duration.ofSeconds(5));
    }

    /**
     * Broadcasts this packet through the default instance and waits for a reply.
     *
     * @param timeout how long to wait for the reply
     * @return a future of the reply, as {@link Conduit#sendWithAck(AcknowledgeablePacket, Duration)}
     */
    default CompletableFuture<R> sendWithAck(Duration timeout) {
        return Conduit.getInstance().sendWithAck(this, timeout);
    }
}
