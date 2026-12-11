package fr.traqueur.conduit.security;

import java.time.Instant;

/**
 * Read-only view of an incoming envelope, handed to an {@link EnvelopeVerifier} and an
 * {@link EnvelopePolicy} to decide whether it is accepted.
 *
 * <p>Every field below is covered by the signature: once the verifier has accepted the
 * signature, none of them can have been altered by whoever relayed the envelope.</p>
 *
 * @author Traqueur
 */
public interface Envelope {

    /** {@return unique id of this envelope (the anti-replay key)} */
    String packetId();

    /** {@return sender clock when the envelope was built} */
    Instant timestamp();

    /** {@return instance id of the sender} */
    String senderId();

    /** {@return the transport channel prefix the envelope was built for, never null} */
    String namespace();

    /** {@return logical channel the envelope was published on} */
    String channel();

    /** {@return unicast target instance id, or null for a broadcast} */
    String target();

    /** {@return packet type name, null for an ACK response} */
    String wireName();

    /** {@return whether the sender waits for an acknowledgment} */
    boolean requiresAck();

    /** {@return channel the sender listens on for ACKs, or null} */
    String replyChannel();

    /** {@return whether this envelope carries an acknowledgment response} */
    boolean isAckResponse();

    /** {@return for an ACK response, the packetId of the request it answers; null otherwise} */
    String ackId();

    /** {@return the signer key id, or null if unsigned} */
    String keyId();
}
