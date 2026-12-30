package fr.traqueur.conduit.packet;

import fr.traqueur.conduit.core.Conduit;

import java.util.concurrent.CompletableFuture;

/**
 * Interface for packets that can be sent to a specific target instance (unicast).
 * 
 * <p>Example:</p>
 * <pre>
 * public record PlayerKickPacket(UUID playerId) implements TargetablePacket {}
 * 
 * // Send to specific server instance
 * new PlayerKickPacket(uuid).sendTo("server-lobby-1");
 * </pre>
 *
 * @author Traqueur
 */
public non-sealed interface TargetablePacket extends Packet, Exclusive<TargetablePacket> {

    /**
     * Sends this packet to a specific target instance (unicast).
     *
     * @param targetId the unique identifier of the target instance
     * @return a future that completes once the transport published it
     */
    default CompletableFuture<Void> sendTo(String targetId) {
        return Conduit.getInstance().sendTo(this, targetId);
    }
}