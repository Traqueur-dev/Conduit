/**
 * The Redis Pub/Sub transport for Conduit, on Lettuce.
 *
 * <p>Its public API takes the client's own types, so the client's module is required transitively,
 * although it is an automatic module.
 */
@SuppressWarnings("requires-transitive-automatic")
module fr.traqueur.conduit.redis {
    requires transitive fr.traqueur.conduit;
    requires transitive lettuce.core;
    requires io.netty.resolver;
    // Lettuce is an automatic module: the explicit Netty modules it needs at run time are not resolved
    // for it. This one brings them all (handler, transport, codec, buffer...).
    requires io.netty.resolver.dns;
    requires org.slf4j;

    exports fr.traqueur.conduit.redis;
}
