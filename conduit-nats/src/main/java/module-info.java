/**
 * The NATS transport for Conduit, on jnats.
 *
 * <p>Its public API takes the client's own types, so the client's module is required transitively,
 * although it is an automatic module.
 */
@SuppressWarnings("requires-transitive-automatic")
module fr.traqueur.conduit.nats {
    requires transitive fr.traqueur.conduit;
    requires transitive io.nats.jnats;
    requires org.slf4j;

    exports fr.traqueur.conduit.nats;
}
