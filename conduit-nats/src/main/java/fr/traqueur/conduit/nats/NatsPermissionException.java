package fr.traqueur.conduit.nats;

/**
 * The NATS server refused a publish or a subscription to this connection's user
 * ({@code Permissions Violation}). The connection stays open; only that subject is refused.
 *
 * @author Traqueur
 */
public class NatsPermissionException extends RuntimeException {

    NatsPermissionException(String serverError) {
        super(serverError);
    }
}
