package fr.traqueur.conduit.handler;

import fr.traqueur.conduit.packet.AcknowledgeablePacket;

/**
 * Handler of an acknowledgeable packet, which answers through {@link Reply}.
 *
 * <pre>
 * conduit.registerHandler(GetPlayer.class, (packet, reply) -&gt; reply.ok(players.find(packet.id())));
 * </pre>
 *
 * <p>If the handler throws before replying, the sender's future fails with an
 * {@link fr.traqueur.conduit.core.AckException} of reason {@code HANDLER_FAILED}; the exception
 * is logged here and never sent back. Runs on the handler executor.</p>
 *
 * @param <T> the packet type
 * @param <R> the reply type the packet declares
 * @author Traqueur
 * @see PacketHandler
 */
@FunctionalInterface
public interface AckHandler<T extends AcknowledgeablePacket<R>, R> {

    /**
     * Handles a received packet.
     *
     * @param packet the packet
     * @param reply  answers the sender; never null
     * @throws Exception if handling fails: logged, counted, and answered with {@code HANDLER_FAILED}
     */
    void handle(T packet, Reply<R> reply) throws Exception;
}
