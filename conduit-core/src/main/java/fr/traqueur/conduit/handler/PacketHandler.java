package fr.traqueur.conduit.handler;

import fr.traqueur.conduit.packet.Packet;

/**
 * Handler of a packet.
 *
 * <pre>
 * conduit.registerHandler(Hello.class, packet -&gt; log(packet.message()));
 * </pre>
 *
 * <p>For an acknowledgeable packet that declares {@code Void} as reply type, the sender gets its
 * acknowledgment when the handler returns normally. An acknowledgeable packet with any other reply
 * type needs an {@link AckHandler}. A thrown exception is logged and counted; a sender waiting for
 * an acknowledgment gets an {@link fr.traqueur.conduit.core.AckException} of reason
 * {@code HANDLER_FAILED}. Runs on the handler executor.</p>
 *
 * @param <T> the packet type
 * @author Traqueur
 * @see AckHandler
 */
@FunctionalInterface
public interface PacketHandler<T extends Packet> {

    /**
     * Handles a received packet.
     *
     * @param packet the packet
     * @throws Exception if handling fails
     */
    void handle(T packet) throws Exception;
}
