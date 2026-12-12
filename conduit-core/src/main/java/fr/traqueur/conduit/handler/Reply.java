package fr.traqueur.conduit.handler;

/**
 * Answers an acknowledgeable packet: the sender's {@code sendWithAck} future completes with the
 * value, or fails with an {@link fr.traqueur.conduit.core.AckException}.
 *
 * <p>Only the first call counts: later calls are ignored. It may be called after the handler
 * returned, from any thread. A handler that never calls it lets the request time out. When the
 * sender asked for no reply (the packet was not sent with {@code sendWithAck}), every call does
 * nothing. Thread-safe.</p>
 *
 * @param <R> the reply type the packet declares
 * @author Traqueur
 */
public interface Reply<R> {

    /**
     * Replies with a value.
     *
     * @param value the reply; null is allowed and reaches the sender as null
     */
    void ok(R value);

    /**
     * Refuses the packet. The sender's future fails with an
     * {@link fr.traqueur.conduit.core.AckException} of reason
     * {@link fr.traqueur.conduit.core.AckException.Reason#REFUSED REFUSED}, carrying this reason:
     * it is the only text a receiver sends back, so it must not contain anything secret.
     *
     * @param reason why the packet is refused
     */
    void fail(String reason);
}
