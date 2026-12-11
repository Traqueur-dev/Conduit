package fr.traqueur.conduit.packet;

import fr.traqueur.conduit.core.AckResponse;
import fr.traqueur.conduit.core.Conduit;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * Interface for packets that require acknowledgment responses (broadcast with ACK).
 * 
 * <p>Example:</p>
 * <pre>
 * public record ConfigReloadPacket() implements AcknowledgeablePacket {}
 * 
 * // Send and wait for acknowledgment
 * new ConfigReloadPacket()
 *     .sendWithAck()
 *     .thenAccept(ack -> {
 *         if (ack.success()) {
 *             System.out.println("Config reloaded!");
 *         }
 *     });
 * </pre>
 *
 * @author Traqueur
 */
public interface AcknowledgeablePacket extends Packet {
    
    /**
     * Regular send is not supported for acknowledgeable packets.
     * Use {@link #sendWithAck()} instead.
     *
     * @throws UnsupportedOperationException always thrown
     */
    @Override
    default CompletableFuture<Void> send() {
        throw new UnsupportedOperationException(
            "Use sendWithAck() for acknowledgeable packets. Regular send() is not supported."
        );
    }
    
    /**
     * Sends this packet via broadcast and waits for an acknowledgment response.
     * Waits at most 5 seconds.
     * 
     * @return a CompletableFuture containing the acknowledgment response
     */
    default CompletableFuture<AckResponse> sendWithAck() {
        return sendWithAck(Duration.ofSeconds(5));
    }
    
    /**
     * Sends this packet via broadcast and waits for an acknowledgment response with custom timeout.
     * 
     * @param timeout how long to wait for the acknowledgment
     * @return a CompletableFuture containing the acknowledgment response
     */
    default CompletableFuture<AckResponse> sendWithAck(Duration timeout) {
        return Conduit.getInstance().sendWithAck(this, timeout);
    }
}