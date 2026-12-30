package fr.traqueur.conduit.core;

/**
 * Builder of {@link Conduit}, once its registration is settled by {@link ConduitBuilder#name(String)}
 * or {@link ConduitBuilder#unregistered()}: neither can be called any more.
 */
public final class IdentifiedConduitBuilder extends ConduitOptions<IdentifiedConduitBuilder> {

    IdentifiedConduitBuilder(ConduitConfig config) {
        super(config);
    }

    @Override
    IdentifiedConduitBuilder self() {
        return this;
    }
}
