package fr.traqueur.conduit.packet;

/**
 * Root of all packets. Sealed: a packet implements exactly one of its four kinds, preferably as a
 * record.
 *
 * <ul>
 *   <li>{@link BroadcastPacket}: sent to every instance;</li>
 *   <li>{@link TargetablePacket}: sent to one instance;</li>
 *   <li>{@link AcknowledgeablePacket}: sent to every instance, the first reply wins;</li>
 *   <li>{@link TargetableAcknowledgeablePacket}: sent to one instance, which replies.</li>
 * </ul>
 *
 * <p>Each kind offers only the methods that can send it, and a class that implements two of them
 * does not compile.</p>
 *
 * @author Traqueur
 * @see fr.traqueur.conduit.core.PacketMeta
 */
public sealed interface Packet permits BroadcastPacket, TargetablePacket, RequestPacket {
}
