package fr.traqueur.conduit.nats;

import java.time.Duration;

/**
 * Connection settings for a {@link NatsTransport} that opens its own connection. To reuse a
 * connection the application already has, pass it to
 * {@link NatsTransport#NatsTransport(io.nats.client.Connection)} instead; for anything this record
 * does not cover (TLS, NKeys, credentials files, several servers), pass jnats
 * {@link io.nats.client.Options}.
 *
 * @param host     NATS server host
 * @param port     NATS server port
 * @param username user name, or null for no authentication
 * @param password password, or null
 * @param timeout  how long a publish waits for the server to confirm it (and a unicast for its
 *                 recipient), or null for 10 seconds
 *
 * @author Traqueur
 */
public record NatsConfig(String host, int port, String username, String password, Duration timeout) {

    /**
     * Local NATS: {@code localhost:4222}, no authentication.
     *
     * @return the configuration
     */
    public static NatsConfig localhost() {
        return of("localhost", 4222);
    }

    /**
     * Creates the configuration of a server without authentication.
     *
     * @param host the host
     * @param port the port
     * @return a configuration without authentication
     */
    public static NatsConfig of(String host, int port) {
        return new NatsConfig(host, port, null, null, null);
    }

    /**
     * Creates the configuration of a server with user and password authentication.
     *
     * @param host     the host
     * @param port     the port
     * @param username the user name
     * @param password its password
     * @return a configuration with user and password
     */
    public static NatsConfig of(String host, int port, String username, String password) {
        return new NatsConfig(host, port, username, password, null);
    }

    /**
     * Sets how long a publish waits for the server.
     *
     * @param timeout how long a publish waits for the server to confirm it
     * @return a copy with that timeout
     */
    public NatsConfig withTimeout(Duration timeout) {
        return new NatsConfig(host, port, username, password, timeout);
    }

    /** The password never appears here. */
    @Override
    public String toString() {
        return "NatsConfig[nats://" + (username != null ? username + "@" : "") + host + ":" + port
                + (password != null ? ", password=***" : "") + (timeout != null ? ", timeout=" + timeout : "") + "]";
    }
}
