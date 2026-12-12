package fr.traqueur.conduit.internal;

import fr.traqueur.conduit.handler.Reply;
import fr.traqueur.conduit.packet.Packet;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry for packet handlers: at most one handler per packet type.
 *
 * @author Traqueur
 */
public class HandlerRegistry {

    /**
     * A registered handler, already adapted to its packet type and reply style.
     */
    @FunctionalInterface
    public interface Invoker {
        /**
         * Runs the handler.
         *
         * @param packet the packet, of the registered type
         * @param reply  answers the sender; does nothing if the sender asked for no reply
         * @throws Exception whatever the handler throws
         */
        void invoke(Packet packet, Reply<Object> reply) throws Exception;
    }

    private final Map<Class<? extends Packet>, Invoker> handlers = new ConcurrentHashMap<>();

    /**
     * Creates a new handler registry.
     */
    public HandlerRegistry() {
    }

    /**
     * Registers a handler for a packet type, replacing any previous one.
     *
     * @param packetClass the packet class
     * @param invoker     the adapted handler
     */
    public void register(Class<? extends Packet> packetClass, Invoker invoker) {
        handlers.put(packetClass, invoker);
    }

    /**
     * Runs the handler of a packet, on the calling thread.
     *
     * @param packet the packet
     * @param reply  answers the sender
     * @return whether a handler was found
     * @throws Exception whatever the handler throws
     */
    public boolean dispatch(Packet packet, Reply<Object> reply) throws Exception {
        Invoker invoker = handlers.get(packet.getClass());
        if (invoker == null) {
            return false;
        }
        invoker.invoke(packet, reply);
        return true;
    }

    /**
     * Unregisters the handler of a packet type.
     *
     * @param packetClass the packet class
     * @return true if a handler was removed
     */
    public boolean unregisterHandler(Class<? extends Packet> packetClass) {
        return handlers.remove(packetClass) != null;
    }
}
