package fr.traqueur.conduit.serialization;

import java.io.IOException;
import java.lang.reflect.Type;

/**
 * Turns packets and replies into bytes and back (JSON, binary, etc.).
 *
 * <p>Conduit passes the declared type: the packet class for a packet, and for a reply the type the
 * packet declares, which may be generic ({@code List<PlayerInfo>}). A failure may also be thrown
 * as an unchecked exception: Conduit handles both the same way (a failed send, a refused packet,
 * or an {@link fr.traqueur.conduit.core.AckException} for a reply). Must be thread-safe.</p>
 *
 * @author Traqueur
 */
public interface Serializer {

    /**
     * Serializes a value.
     *
     * @param value the packet or reply; a reply may be null
     * @param type  its declared type
     * @return the bytes
     * @throws IOException if serialization fails
     */
    byte[] serialize(Object value, Type type) throws IOException;

    /**
     * Deserializes a value.
     *
     * @param data the bytes
     * @param type the declared type to build
     * @param <T>  the type to build
     * @return the value
     * @throws IOException if deserialization fails
     */
    <T> T deserialize(byte[] data, Type type) throws IOException;

    /**
     * Gets the serializer type identifier.
     *
     * @return serializer type (e.g., "json", "binary")
     */
    String type();
}
