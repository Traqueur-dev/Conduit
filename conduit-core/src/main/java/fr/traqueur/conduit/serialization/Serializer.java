package fr.traqueur.conduit.serialization;

import fr.traqueur.conduit.packet.Packet;

import java.io.IOException;

/**
 * Abstraction for packet serialization strategies (JSON, Binary, etc.).
 *
 * <p>A failure may also be thrown as an unchecked exception: Conduit handles both the same
 * way (a failed send, or a refused packet on reception).</p>
 *
 * @author Traqueur
 */
public interface Serializer {
    
    /**
     * Serializes a packet to bytes.
     * 
     * @param packet the packet to serialize
     * @return serialized data
     * @throws IOException if serialization fails
     */
    byte[] serialize(Packet packet) throws IOException;
    
    /**
     * Deserializes bytes to a packet.
     * 
     * @param data the serialized data
     * @param packetClass the target packet class
     * @param <T> the packet type
     * @return the deserialized packet
     * @throws IOException if deserialization fails
     */
    <T extends Packet> T deserialize(byte[] data, Class<T> packetClass) throws IOException;
    
    /**
     * Gets the serializer type identifier.
     * 
     * @return serializer type (e.g., "json", "binary")
     */
    String type();
}