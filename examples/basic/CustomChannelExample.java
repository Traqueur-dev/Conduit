package examples.basic;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

/**
 * Channels: @PacketMeta(channel = ...) sends a type on its own channel. An instance subscribes to
 * the channel of every type it registered, and to its default channel.
 */
public class CustomChannelExample {

    // On the default channel
    public record SystemPacket(String systemEvent) implements BroadcastPacket {}

    @PacketMeta(channel = "player-events")
    public record PlayerJoinPacket(UUID playerId, String playerName) implements BroadcastPacket {}

    @PacketMeta(channel = "player-events")
    public record PlayerLeavePacket(UUID playerId, String playerName) implements BroadcastPacket {}

    @PacketMeta(channel = "game-events")
    public record GameStartPacket(String gameId, int playerCount) implements BroadcastPacket {}

    @PacketMeta(channel = "game-events")
    public record GameEndPacket(String gameId, String winner) implements BroadcastPacket {}

    public static void main(String[] args) throws Exception {
        Conduit server1 = setupConduit("server-1");
        Conduit server2 = setupConduit("server-2");
        try {
            registerPackets(server1);
            registerPackets(server2);

            List<String> log = new CopyOnWriteArrayList<>();
            CountDownLatch received = new CountDownLatch(6);
            server2.registerHandler(SystemPacket.class, packet -> record(log, received, "[SYSTEM] " + packet.systemEvent()));
            server2.registerHandler(PlayerJoinPacket.class, packet -> record(log, received, "[PLAYER] " + packet.playerName() + " joined"));
            server2.registerHandler(PlayerLeavePacket.class, packet -> record(log, received, "[PLAYER] " + packet.playerName() + " left"));
            server2.registerHandler(GameStartPacket.class, packet -> record(log, received,
                    "[GAME] " + packet.gameId() + " started with " + packet.playerCount() + " players"));
            server2.registerHandler(GameEndPacket.class, packet -> record(log, received,
                    "[GAME] " + packet.gameId() + " won by " + packet.winner()));

            server1.start();
            server2.start();

            server1.send(new SystemPacket("Server initialized")).join();
            server1.send(new PlayerJoinPacket(UUID.randomUUID(), "Alice")).join();
            server1.send(new PlayerJoinPacket(UUID.randomUUID(), "Bob")).join();
            server1.send(new GameStartPacket("game-123", 2)).join();
            server1.send(new GameEndPacket("game-123", "Alice")).join();
            server1.send(new PlayerLeavePacket(UUID.randomUUID(), "Bob")).join();

            Check.await(received, "six packets on three channels");
            // Sent one after the other on one channel, they were handled in that order
            Check.that(log.indexOf("[PLAYER] Alice joined") < log.indexOf("[PLAYER] Bob joined")
                            && log.indexOf("[PLAYER] Bob joined") < log.indexOf("[PLAYER] Bob left"),
                    "player-events in the order sent, got " + log);
            Check.that(log.indexOf("[GAME] game-123 started with 2 players") < log.indexOf("[GAME] game-123 won by Alice"),
                    "game-events in the order sent, got " + log);
        } finally {
            server1.shutdown();
            server2.shutdown();
        }
    }

    private static void record(List<String> log, CountDownLatch received, String line) {
        System.out.println(line);
        log.add(line);
        received.countDown();
    }

    private static void registerPackets(Conduit conduit) {
        conduit.registerPacket(SystemPacket.class);
        conduit.registerPacket(PlayerJoinPacket.class);
        conduit.registerPacket(PlayerLeavePacket.class);
        conduit.registerPacket(GameStartPacket.class);
        conduit.registerPacket(GameEndPacket.class);
    }

    private static Conduit setupConduit(String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .build();
    }
}
