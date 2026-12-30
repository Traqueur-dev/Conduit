package fr.traqueur.conduit.core;

import fr.traqueur.conduit.packet.Packet;
import fr.traqueur.conduit.transport.Transport;

import java.util.Objects;

/**
 * Builder of {@link Conduit}, once the transport is set. The registration is still open: choose
 * {@link #name(String)} or {@link #unregistered()}, or neither to register under the instance id.
 */
public final class ConduitBuilder extends ConduitOptions<ConduitBuilder> {

    ConduitBuilder(ConduitConfig config) {
        super(config);
    }

    @Override
    ConduitBuilder self() {
        return this;
    }

    /**
     * The name of this instance in the registry ({@link Conduit#getInstance(String)}).
     * Default: the instance id.
     *
     * @param name the registry name
     * @return the builder, where the registration is settled
     */
    public IdentifiedConduitBuilder name(String name) {
        config.name = Objects.requireNonNull(name, "name");
        return new IdentifiedConduitBuilder(config);
    }

    /**
     * Keeps this instance out of the static registry: it is never returned by
     * {@link Conduit#getInstance()} nor {@link Conduit#getInstance(String)}, so the default
     * methods of {@link Packet} do not reach it. For several libraries embedding Conduit in
     * one JVM, each with its own instance.
     *
     * @return the builder, where the registration is settled
     */
    public IdentifiedConduitBuilder unregistered() {
        config.unregistered = true;
        return new IdentifiedConduitBuilder(config);
    }
}
