package fr.traqueur.conduit.core;

/**
 * The receiver of an acknowledgeable packet did not reply with a value: the future returned by
 * {@code sendWithAck} fails with this exception.
 *
 * <p>The message never carries the receiver's exception messages: the cause stays in the
 * receiver's log. Only a {@link Reason#REFUSED refusal} carries a reason, the one the handler
 * gave to {@link fr.traqueur.conduit.handler.Reply#fail(String)}.</p>
 *
 * @author Traqueur
 */
public final class AckException extends RuntimeException {

    /**
     * Why there is no reply.
     */
    public enum Reason {
        /** The handler threw before replying, or its reply could not be serialized or was too large. */
        HANDLER_FAILED((byte) 1),
        /** The receiver knows the packet type but has no handler for it. */
        NO_HANDLER((byte) 2),
        /** The receiver does not know the packet type. */
        UNKNOWN_TYPE((byte) 3),
        /** The receiver could not decode the packet. */
        CANNOT_DECODE((byte) 4),
        /** The receiver could not take the packet now: too many packets waited for their handler, or its handler executor refused it. */
        REJECTED((byte) 5),
        /** The handler refused the packet, with a reason ({@link AckException#refusal()}). */
        REFUSED((byte) 6),
        /** The reply arrived, but this instance could not decode it into the reply type. */
        INVALID_REPLY((byte) 7);

        private final byte code;

        Reason(byte code) {
            this.code = code;
        }

        /** {@return the code of this reason in an ACK response} */
        byte code() {
            return code;
        }

        /**
         * The reason of an ACK response code.
         *
         * @param code the code
         * @return the reason, or null for an unknown code
         */
        static Reason ofCode(byte code) {
            for (Reason reason : values()) {
                if (reason.code == code && reason != INVALID_REPLY) {
                    return reason;
                }
            }
            return null;
        }
    }

    private static final long serialVersionUID = 1L;

    /** Why there is no reply. */
    private final Reason reason;
    /** The wire name of the packet that was sent. */
    private final String wireName;
    /** The instance id of the receiver that answered. */
    private final String responder;
    /** The handler's reason, for a refusal. */
    private final String refusal;

    AckException(Reason reason, String wireName, String responder, String refusal, Throwable cause) {
        super(message(reason, wireName, responder, refusal), cause);
        this.reason = reason;
        this.wireName = wireName;
        this.responder = responder;
        this.refusal = refusal;
    }

    private static String message(Reason reason, String wire, String responder, String refusal) {
        return switch (reason) {
            case HANDLER_FAILED -> "The handler of '" + wire + "' failed on " + responder;
            case NO_HANDLER -> responder + " has no handler for '" + wire + "'";
            case UNKNOWN_TYPE -> responder + " does not know the packet type '" + wire + "'";
            case CANNOT_DECODE -> responder + " could not decode '" + wire + "'";
            case REJECTED -> responder + " rejected '" + wire + "': overloaded";
            case REFUSED -> responder + " refused '" + wire + "': " + refusal;
            case INVALID_REPLY -> "The reply of " + responder + " to '" + wire + "' could not be decoded";
        };
    }

    /** {@return why there is no reply} */
    public Reason reason() {
        return reason;
    }

    /** {@return the wire name of the packet that was sent} */
    public String wireName() {
        return wireName;
    }

    /** {@return the instance id of the receiver that answered} */
    public String responder() {
        return responder;
    }

    /** {@return the reason the handler gave, for {@link Reason#REFUSED}; null otherwise} */
    public String refusal() {
        return refusal;
    }
}
