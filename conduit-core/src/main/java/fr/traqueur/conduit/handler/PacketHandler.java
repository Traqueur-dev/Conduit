package fr.traqueur.conduit.handler;

import fr.traqueur.conduit.core.AckResponse;
import fr.traqueur.conduit.packet.Packet;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Handler for processing received packets.
 *
 * <p>The handler may return a {@link CompletableFuture} to perform work asynchronously.
 * Returning {@code null} is treated as synchronous completion (equivalent to
 * {@link CompletableFuture#completedFuture(Object) CompletableFuture.completedFuture(null)}).
 * If the handler throws or its future fails, the sender of an ACK request gets a failure.</p>
 *
 * <p>The ACK callback is never null; it does nothing when the sender asked for no ACK. A sender
 * waiting for an ACK gets one only if the handler calls it (or fails): a handler that finishes
 * without calling it lets the request time out.</p>
 *
 * <p>Sync example:</p>
 * <pre>
 * conduit.registerHandler(MyPacket.class, (packet, ack) -> {
 *     process(packet);
 *     ack.accept(AckResponse.ok("done"));
 *     return null;
 * });
 * </pre>
 *
 * <p>Async example (supply your own executor):</p>
 * <pre>
 * conduit.registerHandler(MyPacket.class, (packet, ack) ->
 *     CompletableFuture.runAsync(() -> {
 *         process(packet);
 *         ack.accept(AckResponse.ok());
 *     }, executor)
 * );
 * </pre>
 *
 * @param <T> the type of packet this handler processes
 * @author Traqueur
 */
@FunctionalInterface
public interface PacketHandler<T extends Packet> {

    /**
     * Handles a received packet.
     *
     * @param packet the received packet
     * @param ackCallback sends the acknowledgment; never null, does nothing if the sender asked for none
     * @return a future that completes when handling is done, or {@code null} for synchronous completion
     */
    CompletableFuture<Void> handle(T packet, Consumer<AckResponse> ackCallback);
}