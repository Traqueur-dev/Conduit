package fr.traqueur.conduit.core;

import fr.traqueur.conduit.transport.Transport;

/**
 * First step of {@link Conduit#builder()}: the transport, without which nothing else can be
 * configured.
 */
@FunctionalInterface
public interface ConduitTransportStep {

    /**
     * The transport. Required.
     *
     * @param transport the transport
     * @return the builder
     */
    ConduitBuilder transport(Transport transport);
}
