/**
 * Conduit: typed messages between the instances of a service, over a pluggable transport.
 *
 * <p>Gson builds packets and replies by reflection: a module that declares packets must open their
 * package to {@code com.google.gson}, for example {@code opens com.example.packets to com.google.gson;}.
 */
module fr.traqueur.conduit {
    requires transitive com.google.gson;
    requires org.slf4j;

    exports fr.traqueur.conduit.compression;
    exports fr.traqueur.conduit.core;
    exports fr.traqueur.conduit.handler;
    exports fr.traqueur.conduit.memory;
    exports fr.traqueur.conduit.packet;
    exports fr.traqueur.conduit.security;
    exports fr.traqueur.conduit.serialization;
    exports fr.traqueur.conduit.transport;
}
