# Packets

What a packet is, how it is sent, and the channel and name it travels under. Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java) against a real broker.

## Defining and sending

A packet is a record that implements one of four interfaces:

```java
// To every instance
public record Chat(String player, String text) implements BroadcastPacket {}
// To one instance
public record Whisper(String to, String text) implements TargetablePacket {}
// To every instance, acknowledged
public record ReloadConfig(String file) implements AcknowledgeablePacket<Void> {}
// To one instance, with a reply
public record GetPlayer(String name) implements TargetableAcknowledgeablePacket<PlayerInfo> {}
```

Every instance registers the types it sends or receives, and a handler for those it receives:

```java
conduit.registerPacket(Chat.class);
conduit.registerPacket(Whisper.class);
conduit.registerHandler(Chat.class, chat -> System.out.println(chat.player() + ": " + chat.text()));
conduit.start();

conduit.send(new Chat("Steve", "Hello"));             // to every other instance
conduit.sendTo(new Whisper("Alex", "hi"), "lobby-2"); // to the instance "lobby-2"
```

An instance never receives its own broadcasts. `send` and `sendTo` return a future that
completes once the broker accepted the packet, and fails if it refused it. A `sendTo` to an
instance that is not running fails with a `NoRouteException`.

The packet's default methods do the same through the default instance:
`new Chat("Steve", "Hello").send()`, `new Whisper("Alex", "hi").sendTo("lobby-2")`.

## Which method for which packet

The instance methods accept exactly what the packet's interface offers, like its default methods:

| Packet interface                  | Method                                   |
|-----------------------------------|------------------------------------------|
| `BroadcastPacket`                 | `send(packet)`                           |
| `TargetablePacket`                | `sendTo(packet, targetId)`               |
| `AcknowledgeablePacket`           | `sendWithAck(packet, timeout)`           |
| `TargetableAcknowledgeablePacket` | `sendWithAck(packet, targetId, timeout)` |

A targetable packet is never broadcast, with or without ACK. Any other call does not compile, and
neither does a class that implements two of these interfaces. `Packet` is their sealed root: it
cannot be implemented directly, and a `switch` over the four interfaces is exhaustive.


## Channels

Packets travel on the default channel unless their type names another:

```java
@PacketMeta(channel = "player-events")
public record PlayerJoin(UUID playerId, String name) implements BroadcastPacket {}
```

An instance subscribes to a channel when it registers the first type that uses it, and
unsubscribes when it removes the last one. The default channel is never unsubscribed.


## Wire names

The name a type travels under is what receivers use to find its class. Make it explicit, unique,
and stable across renames:

```java
@PacketMeta(channel = "shop", wire = "shop.rotation.v1")
public record ShopRotation(String shopId, String periodKey) implements BroadcastPacket {}

conduit.registerPacket(ShopRotation.class);                    // uses `wire`
conduit.registerPacket("shop.rotation.v1", ShopRotation.class); // or explicitly
```

Without `wire`, the class's simple name is used, so renaming the class breaks every instance
that still uses the old name. One wire name for two classes is refused with an `IllegalStateException`
("Wire name 'shop.rotation.v1' is already used by ...").
`requireWireNames()` on the builder refuses any type without an explicit name.
