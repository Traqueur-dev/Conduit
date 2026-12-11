package fr.traqueur.conduit.internal;

import fr.traqueur.conduit.packet.AcknowledgeablePacket;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads the reply type an acknowledgeable packet declares in its {@code implements} clause,
 * through intermediate interfaces and superclasses.
 *
 * @author Traqueur
 */
public final class ReplyTypes {

    private ReplyTypes() {
    }

    /**
     * The reply type of a packet class.
     *
     * @param packetClass the packet class
     * @return the reply type, or null if the class is not an {@link AcknowledgeablePacket}
     * @throws IllegalArgumentException if the class implements it without a concrete reply type
     */
    public static Type of(Class<?> packetClass) {
        if (!AcknowledgeablePacket.class.isAssignableFrom(packetClass)) {
            return null;
        }
        Type found = find(packetClass, Map.of());
        if (found == null || !isConcrete(found)) {
            throw new IllegalArgumentException(packetClass.getName() + " must declare a concrete reply type, as in "
                    + "'implements AcknowledgeablePacket<PlayerInfo>' (or <Void> for a plain acknowledgment); found "
                    + (found == null ? "none" : found.getTypeName()));
        }
        return found;
    }

    private static Type find(Class<?> type, Map<TypeVariable<?>, Type> bindings) {
        for (Type itf : type.getGenericInterfaces()) {
            Type found = inspect(itf, bindings);
            if (found != null) {
                return found;
            }
        }
        Type superclass = type.getGenericSuperclass();
        return superclass == null ? null : inspect(superclass, bindings);
    }

    private static Type inspect(Type type, Map<TypeVariable<?>, Type> bindings) {
        if (type instanceof Class<?> raw) {
            if (raw == AcknowledgeablePacket.class) {
                return raw.getTypeParameters()[0]; // raw use: no reply type, reported by of()
            }
            return AcknowledgeablePacket.class.isAssignableFrom(raw) ? find(raw, Map.of()) : null;
        }
        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw) {
            if (!AcknowledgeablePacket.class.isAssignableFrom(raw)) {
                return null;
            }
            Type[] args = parameterized.getActualTypeArguments();
            if (raw == AcknowledgeablePacket.class) {
                return resolve(args[0], bindings);
            }
            TypeVariable<?>[] params = raw.getTypeParameters();
            Map<TypeVariable<?>, Type> next = new HashMap<>();
            for (int i = 0; i < params.length; i++) {
                next.put(params[i], resolve(args[i], bindings));
            }
            return find(raw, next);
        }
        return null;
    }

    private static Type resolve(Type type, Map<TypeVariable<?>, Type> bindings) {
        return type instanceof TypeVariable<?> variable ? bindings.getOrDefault(variable, variable) : type;
    }

    private static boolean isConcrete(Type type) {
        if (type instanceof Class<?>) {
            return true;
        }
        if (type instanceof ParameterizedType parameterized) {
            for (Type arg : parameterized.getActualTypeArguments()) {
                if (!isConcrete(arg)) {
                    return false;
                }
            }
            return true;
        }
        if (type instanceof GenericArrayType array) {
            return isConcrete(array.getGenericComponentType());
        }
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                if (!isConcrete(bound)) {
                    return false;
                }
            }
            return true;
        }
        return !(type instanceof TypeVariable<?>);
    }
}
