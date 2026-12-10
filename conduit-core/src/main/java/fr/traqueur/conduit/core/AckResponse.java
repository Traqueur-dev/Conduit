package fr.traqueur.conduit.core;

import java.time.Instant;

/**
 * An acknowledgment: whether the receiver processed the packet, with an optional message.
 *
 * <p>A handler builds one with {@link #ok()}, {@link #ok(String)} or {@link #fail(String)} and
 * passes it to its ACK callback. Conduit fills in which request it answers: {@link #packetId()}
 * is only meaningful on the response the sender receives.</p>
 *
 * @param packetId  on a received response, the id of the request it answers; ignored when sending
 * @param success   whether the packet was processed successfully
 * @param message   optional message providing additional information
 * @param timestamp when the acknowledgment was created
 *
 * @author Traqueur
 */
public record AckResponse(String packetId, boolean success, String message, Instant timestamp) {

    /**
     * A success without a message.
     *
     * @return a success response
     */
    public static AckResponse ok() {
        return new AckResponse(null, true, null, Instant.now());
    }

    /**
     * A success with a message.
     *
     * @param message the message
     * @return a success response
     */
    public static AckResponse ok(String message) {
        return new AckResponse(null, true, message, Instant.now());
    }

    /**
     * A failure.
     *
     * @param message why it failed
     * @return a failure response
     */
    public static AckResponse fail(String message) {
        return new AckResponse(null, false, message, Instant.now());
    }
}
