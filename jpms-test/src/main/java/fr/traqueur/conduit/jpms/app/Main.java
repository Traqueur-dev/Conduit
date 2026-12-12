package fr.traqueur.conduit.jpms.app;

import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.jpms.packets.Packets.Chat;
import fr.traqueur.conduit.jpms.packets.Packets.GetPlayer;
import fr.traqueur.conduit.jpms.packets.Packets.ListNames;
import fr.traqueur.conduit.jpms.packets.Packets.Note;
import fr.traqueur.conduit.jpms.packets.Packets.PlayerInfo;
import fr.traqueur.conduit.memory.InMemoryBus;
import fr.traqueur.conduit.nats.NatsConfig;
import fr.traqueur.conduit.nats.NatsTransport;
import fr.traqueur.conduit.rabbitmq.RabbitMQConfig;
import fr.traqueur.conduit.rabbitmq.RabbitMQTransport;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import fr.traqueur.conduit.transport.Transport;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Sends a broadcast, a unicast with a record reply and one with a generic reply over every transport,
 * and prints one line per transport.
 *
 * <p>Arguments: host, Redis port, RabbitMQ port, RabbitMQ user, RabbitMQ password, NATS port.
 */
public final class Main {
    private Main() {}

    /**
     * Runs the checks.
     *
     * @param args host, Redis port, RabbitMQ port, RabbitMQ user, RabbitMQ password, NATS port
     * @throws Exception if a check fails
     */
    public static void main(String[] args) throws Exception {
        String host = args[0];
        System.out.println("module " + Main.class.getModule().getName() + " uses " + Conduit.class.getModule().getName());
        InMemoryBus bus = new InMemoryBus();
        run("in-memory", bus::transport);
        run("redis", () -> RedisTransport.builder()
                .config(RedisConfig.of(host, Integer.parseInt(args[1]))).build());
        run("rabbitmq", () -> RabbitMQTransport.builder()
                .config(RabbitMQConfig.of(host, Integer.parseInt(args[2]), args[3], args[4])).build());
        run("nats", () -> NatsTransport.builder()
                .config(NatsConfig.of(host, Integer.parseInt(args[5]))).build());
        System.exit(0);
    }

    private static void run(String name, Supplier<Transport> transport) throws Exception {
        Conduit hub = Conduit.builder().transport(transport.get()).instanceId("hub").unregistered().build();
        Conduit lobby = Conduit.builder().transport(transport.get()).instanceId("lobby").unregistered().build();
        for (Conduit c : List.of(hub, lobby)) {
            c.registerPacket(Chat.class).get(10, TimeUnit.SECONDS);
            c.registerPacket(Note.class).get(10, TimeUnit.SECONDS);
            c.registerPacket(GetPlayer.class).get(10, TimeUnit.SECONDS);
            c.registerPacket(ListNames.class).get(10, TimeUnit.SECONDS);
            c.start();
        }
        BlockingQueue<Object> received = new LinkedBlockingQueue<>();
        lobby.registerHandler(Chat.class, received::add);
        lobby.registerHandler(Note.class, note -> received.add(note.text()));
        lobby.registerHandler(GetPlayer.class, (packet, reply) -> reply.ok(new PlayerInfo(packet.name(), 7, Optional.of("red"))));
        lobby.registerHandler(ListNames.class, (packet, reply) -> reply.ok(List.of("Steve", "Alex")));

        hub.send(new Chat("Steve", "hello", Instant.parse("2026-12-11T10:15:30Z"))).get(10, TimeUnit.SECONDS);
        Object chat = received.poll(10, TimeUnit.SECONDS);
        hub.send(new Note("note")).get(10, TimeUnit.SECONDS);
        Object note = received.poll(10, TimeUnit.SECONDS);
        PlayerInfo player = hub.sendWithAck(new GetPlayer("Steve"), "lobby", Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);
        List<String> names = hub.sendWithAck(new ListNames(), "lobby", Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);
        System.out.println(name + ": " + chat + " | " + note + " | " + player + " | " + names);
        hub.shutdown();
        lobby.shutdown();
    }
}
