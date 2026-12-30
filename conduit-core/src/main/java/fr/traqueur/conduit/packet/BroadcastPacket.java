package fr.traqueur.conduit.packet;

import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.ConduitBuilder;

import java.util.concurrent.CompletableFuture;

/**
 * A packet broadcast to every instance, without reply.
 *
 * <pre>
 * {@literal @}PacketMeta(channel = "events", wire = "events.start.v1")
 * public record EventStartPacket(String eventId) implements BroadcastPacket {}
 * </pre>
 *
 * <p>The default methods of the packet interfaces go through the default instance
 * ({@link Conduit#getInstance()}); with several instances, or one built
 * {@linkplain ConduitBuilder#unregistered() unregistered}, call {@code conduit.send(packet)}
 * instead.</p>
 *
 * @author Traqueur
 */
public non-sealed interface BroadcastPacket extends Packet, Exclusive<BroadcastPacket> {

    /**
     * Broadcasts this packet through the default instance.
     *
     * @return a future that completes once the transport published it
     * @throws IllegalStateException if there is no default instance
     */
    default CompletableFuture<Void> send() {
        return Conduit.getInstance().send(this);
    }
}
