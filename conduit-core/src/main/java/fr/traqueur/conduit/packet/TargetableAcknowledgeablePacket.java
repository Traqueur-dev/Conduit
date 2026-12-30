package fr.traqueur.conduit.packet;

import fr.traqueur.conduit.core.Conduit;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * A packet sent to one instance, whose sender waits for a reply of type {@code R}. {@code Void}
 * makes it a plain acknowledgment.
 *
 * <pre>
 * public record GetPlayer(UUID id) implements TargetableAcknowledgeablePacket&lt;PlayerInfo&gt; {}
 *
 * new GetPlayer(id).sendWithAck("lobby-1").thenAccept(info -&gt; ...);
 * </pre>
 *
 * <p>A targetable packet is never broadcast, with or without acknowledgment.</p>
 *
 * @param <R> the reply type
 * @author Traqueur
 * @see fr.traqueur.conduit.handler.AckHandler
 */
public non-sealed interface TargetableAcknowledgeablePacket<R>
        extends RequestPacket<R>, Exclusive<TargetableAcknowledgeablePacket<?>> {

    /**
     * Sends this packet to one instance through the default instance and waits at most 5 seconds
     * for its reply.
     *
     * @param targetId the target instance id
     * @return a future of the reply, as
     *         {@link Conduit#sendWithAck(TargetableAcknowledgeablePacket, String, Duration)}
     */
    default CompletableFuture<R> sendWithAck(String targetId) {
        return sendWithAck(targetId, Duration.ofSeconds(5));
    }

    /**
     * Sends this packet to one instance through the default instance and waits for its reply.
     *
     * @param targetId the target instance id
     * @param timeout  how long to wait for the reply
     * @return a future of the reply, as
     *         {@link Conduit#sendWithAck(TargetableAcknowledgeablePacket, String, Duration)}
     */
    default CompletableFuture<R> sendWithAck(String targetId, Duration timeout) {
        return Conduit.getInstance().sendWithAck(this, targetId, timeout);
    }
}
