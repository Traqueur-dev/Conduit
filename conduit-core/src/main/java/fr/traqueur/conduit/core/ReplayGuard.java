package fr.traqueur.conduit.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Remembers the ids of accepted envelopes for as long as their timestamp is within the clock
 * skew: past that, the timestamp check refuses them anyway.
 */
final class ReplayGuard {

    private final Map<String, Long> seen = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Map.Entry<String, Long>> expiries = new ConcurrentLinkedQueue<>();

    /**
     * @param key       the envelope's {@code keyId/packetId}
     * @param expiresAt until when to remember it, epoch milliseconds
     * @param now       the current time, epoch milliseconds
     * @return whether the key was not already remembered (and is now)
     */
    boolean firstSeen(String key, long expiresAt, long now) {
        Map.Entry<String, Long> head;
        while ((head = expiries.peek()) != null && head.getValue() < now) {
            if (expiries.remove(head)) {
                seen.remove(head.getKey(), head.getValue());
            }
        }
        if (seen.putIfAbsent(key, expiresAt) != null) {
            return false;
        }
        expiries.add(Map.entry(key, expiresAt));
        return true;
    }
}
