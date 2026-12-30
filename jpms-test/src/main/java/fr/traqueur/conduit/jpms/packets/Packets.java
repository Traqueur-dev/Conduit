package fr.traqueur.conduit.jpms.packets;

import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The packets of the application, in a package opened to Gson. */
public final class Packets {
    private Packets() {}

    /** A broadcast. */
    public record Chat(String player, String text, Instant at) implements BroadcastPacket {}

    /** A reply value. */
    public record PlayerInfo(String name, int level, Optional<String> clan) {}

    /** A unicast with a record reply. */
    public record GetPlayer(String name) implements TargetableAcknowledgeablePacket<PlayerInfo> {}

    /** A unicast with a generic reply. */
    public record ListNames() implements TargetableAcknowledgeablePacket<List<String>> {}

    /** A plain class: Gson sets its private field, which needs the package opened. */
    public static final class Note implements BroadcastPacket {
        private String text;

        /** For Gson. */
        public Note() {}

        /** @param text the text */
        public Note(String text) { this.text = text; }

        /** @return the text */
        public String text() { return text; }
    }
}
