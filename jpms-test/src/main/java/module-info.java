/**
 * An application module, as a user writes it.
 */
module fr.traqueur.conduit.jpms {
    requires fr.traqueur.conduit.redis;
    requires fr.traqueur.conduit.rabbitmq;
    requires fr.traqueur.conduit.nats;

    opens fr.traqueur.conduit.jpms.packets to com.google.gson;
}
