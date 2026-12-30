package fr.traqueur.conduit.packet;

/**
 * A packet whose sender waits for a reply. Sealed: implement {@link AcknowledgeablePacket} or
 * {@link TargetableAcknowledgeablePacket}.
 *
 * @param <R> the reply type
 */
public sealed interface RequestPacket<R> extends Packet
        permits AcknowledgeablePacket, TargetableAcknowledgeablePacket {
}
