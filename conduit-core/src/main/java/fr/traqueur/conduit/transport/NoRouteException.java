package fr.traqueur.conduit.transport;

/**
 * A unicast found no recipient: no instance with the target id listens on that channel (it is
 * stopped, restarting, or the id is wrong). The message was not delivered and will not be.
 *
 * <p>Every transport reports it the same way, by failing the future of
 * {@link Transport#sendTo(String, String, byte[])}, and so of {@code Conduit.sendTo} and
 * {@code Conduit.sendWithAck(packet, targetId, ...)}.</p>
 *
 * @author Traqueur
 */
public class NoRouteException extends RuntimeException {

    /**
     * Creates the exception for a target that does not listen on a channel.
     *
     * @param channel  the logical channel
     * @param targetId the target instance id
     */
    public NoRouteException(String channel, String targetId) {
        super("No instance '" + targetId + "' listens on channel '" + channel + "'");
    }
}
