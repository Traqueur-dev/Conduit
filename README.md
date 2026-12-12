# Conduit

A lightweight, high-performance Java messaging library for distributed microservices communication. Conduit provides a unified abstraction over different message transport mechanisms (Redis, RabbitMQ, NATS) with support for broadcast/unicast messaging, acknowledgments, and flexible serialization.

[![Java](https://img.shields.io/badge/Java-21-blue.svg)](https://openjdk.java.net/)
[![License](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)

https://github.com/user-attachments/assets/cc4a9b60-3f68-450d-a652-8db21d36e49f

## Features

- **Multiple Transport Backends**: Redis (PubSub), RabbitMQ (AMQP) and NATS implementations
- **Flexible Messaging Patterns**:
  - Broadcast (pub/sub to all instances)
  - Unicast (direct messaging to specific instance)
  - Requests with a typed reply (`sendWithAck`), or the reason there is none
- **Clear guarantees**: at-most-once delivery, in order per sender and channel, failures the sender
  can see; each one tested on real brokers ([docs/GUARANTEES.md](docs/GUARANTEES.md))
- **Type-Safe Packets**: Record-based packet definitions with compile-time safety
- **Custom Channels**: Route different packet types to different channels
- **Pluggable Serialization**: JSON out of the box (records, `java.time`, `Optional`), custom adapters or your own serializer
- **Optional Compression**: Built-in Gzip compression support
- **Zero Configuration**: Sensible defaults with builder pattern for customization
- **Test-Friendly**: Comprehensive test utilities and patterns

## Quick Start

Two instances talking in a few minutes, the examples, and what to check when a packet does not
arrive: [Getting started](docs/GETTING_STARTED.md).
On a Minecraft network (Paper, Folia, Velocity): [docs/MINECRAFT.md](docs/MINECRAFT.md).
TLS on each transport, and the settings that quietly disable its checks: [docs/TLS.md](docs/TLS.md).

### Installation

#### Recommended: using the BOM

Import `conduit-bom` to keep the versions of all Conduit modules aligned:

**Gradle (Kotlin DSL):**
```kotlin
dependencies {
    implementation(platform("dev.traqueur.conduit:conduit-bom:4.0.0"))
    implementation("dev.traqueur.conduit:conduit-redis")      // Redis transport
    // OR
    implementation("dev.traqueur.conduit:conduit-rabbitmq")  // RabbitMQ transport
    // OR
    implementation("dev.traqueur.conduit:conduit-nats")      // NATS transport
}
```

**Maven:**
```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>dev.traqueur.conduit</groupId>
      <artifactId>conduit-bom</artifactId>
      <version>4.0.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>dev.traqueur.conduit</groupId>
    <artifactId>conduit-redis</artifactId>
  </dependency>
</dependencies>
```

#### Without BOM

```gradle
dependencies {
    // Choose your transport (conduit-core is included transitively)
    implementation 'dev.traqueur.conduit:conduit-redis:4.0.0'
    // OR
    implementation 'dev.traqueur.conduit:conduit-rabbitmq:4.0.0'
    // OR
    implementation 'dev.traqueur.conduit:conduit-nats:4.0.0'
}
```

**Note:** The `conduit-core` module is automatically included as a transitive dependency when you add a transport module.

#### Java modules

Every jar is a Java module: `fr.traqueur.conduit` (core), `fr.traqueur.conduit.redis`,
`fr.traqueur.conduit.rabbitmq`, `fr.traqueur.conduit.nats` and `fr.traqueur.conduit.tck`. A transport module brings the core
and its client library with it. Gson builds your packets and replies by reflection, so open their
package to it:

```java
module com.example.lobby {
    requires fr.traqueur.conduit.redis;

    opens com.example.lobby.packets to com.google.gson;
}
```

Without it, sending fails with "Failed making method 'com.example.lobby.packets.Chat#player()'
accessible" (Gson then explains the fix). Records in an exported package also work without
`opens`; a class with private fields needs it. On the class path, nothing is needed.

### Basic Usage

#### 1. Define Your Packets

Packets are simple Java records implementing the `Packet` interface:

```java
import fr.traqueur.conduit.packet.Packet;

public record ChatMessagePacket(UUID senderId, String message) implements Packet {}
```

#### 2. Initialize Conduit

```java
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;

// Configure Redis transport
RedisConfig config = RedisConfig.localhost();
RedisTransport transport = new RedisTransport(config);

// Build Conduit instance
Conduit conduit = Conduit.builder()
    .transport(transport)
    .instanceId("server-1")
    .build();
```

#### 3. Register Packets and Handlers

```java
// Register packet type
conduit.registerPacket(ChatMessagePacket.class);

// Register handler for incoming messages
conduit.registerHandler(ChatMessagePacket.class, packet -> {
    System.out.println("Received: " + packet.message());
});

// Start listening
conduit.start();
```

#### 4. Send Messages

```java
// Broadcast to all instances; the future says whether the transport published it
conduit.send(new ChatMessagePacket(UUID.randomUUID(), "Hello World!"))
    .exceptionally(error -> { log.warn("not sent", error); return null; });

// Or through the default instance
new ChatMessagePacket(UUID.randomUUID(), "Hello World!").send();
```

## Usage Examples

### Broadcast Messaging

Send a message to all connected instances:

```java
public record EventPacket(String eventType, String data) implements Packet {}

// Sender
conduit.registerPacket(EventPacket.class);
new EventPacket("USER_LOGIN", "user123").send();

// Receiver
conduit.registerPacket(EventPacket.class);
conduit.registerHandler(EventPacket.class, packet -> {
    System.out.println("Event: " + packet.eventType());
});
```

### Unicast Messaging

Send a message to a specific instance:

```java
import fr.traqueur.conduit.packet.TargetablePacket;

public record DirectMessagePacket(String content) implements TargetablePacket {}

// Register and send to specific instance
conduit.registerPacket(DirectMessagePacket.class);
new DirectMessagePacket("Private message").sendTo("server-2");
```

### Acknowledgments and Typed Replies

An acknowledgeable packet declares the type of its reply; `Void` makes it a plain acknowledgment:

```java
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;

public record PlayerInfo(String name, int level) {}
public record GetPlayer(String name) implements TargetableAcknowledgeablePacket<PlayerInfo> {}
public record ReloadConfig(String file) implements AcknowledgeablePacket<Void> {}

conduit.registerPacket(GetPlayer.class);
conduit.registerPacket(ReloadConfig.class);

// Receiver: (packet, reply) answers with a value, or refuses with a reason
conduit.registerHandler(GetPlayer.class, (packet, reply) -> {
    PlayerInfo info = players.get(packet.name());
    if (info == null) {
        reply.fail("unknown player");
    } else {
        reply.ok(info);
    }
});
// A Void packet takes a plain handler: the acknowledgment goes out when it returns
conduit.registerHandler(ReloadConfig.class, packet -> reload(packet.file()));

// Sender: the future carries the reply
new GetPlayer("Steve").sendWithAck("lobby-1", Duration.ofSeconds(2))
    .thenAccept(info -> System.out.println(info.name() + " is level " + info.level()));
new ReloadConfig("server.properties").sendWithAck(Duration.ofSeconds(5))
    .thenRun(() -> System.out.println("Reloaded"));
```

The reply type is read from the `implements` clause: it can be a record, a `String`, a
`List<PlayerInfo>`... anything the serializer handles. A packet that implements
`AcknowledgeablePacket` without a type argument is refused when it is registered. `reply` may be
called later, from any thread; only the first call counts, and a handler that never calls it lets
the request time out.

When there is no reply, the future fails with an `AckException` whose `reason()` says why:
`REFUSED` (with the handler's `refusal()`), `HANDLER_FAILED`, `NO_HANDLER`, `UNKNOWN_TYPE`,
`CANNOT_DECODE`, `REJECTED` (the receiver is overloaded, see [Limits](#limits)) or `INVALID_REPLY` (the sender could not
decode the reply). A timeout fails it with a `TimeoutException`.

A broadcast with ACK completes with the first answer, and only instances whose handler ran
answer it: an instance that does not know the type, has no handler, or cannot decode the packet
stays silent. A unicast to such an instance is NACKed, and a unicast to an instance that is not
running fails at once with a `NoRouteException`.

The futures of `send*` complete on a transport thread, not the server's main thread: continue
with `thenAcceptAsync(callback, mainThreadExecutor)` before touching the game.

### Custom Channels

Route different packet types to different channels:

```java
import fr.traqueur.conduit.core.PacketMeta;

@PacketMeta(channel = "player-events")
public record PlayerJoinPacket(UUID playerId, String name) implements Packet {}

@PacketMeta(channel = "game-events")
public record GameStartPacket(String gameId) implements Packet {}

// Each packet type automatically uses its designated channel
```

### Compression

Enable Gzip compression for large payloads:

```java
import fr.traqueur.conduit.compression.GzipCompressor;

Conduit conduit = Conduit.builder()
    .transport(transport)
    .compressor(new GzipCompressor())
    .build();
```

## Transport Configurations

### Redis

```java
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;

// Localhost (default)
RedisConfig config = RedisConfig.localhost();

// Custom host/port
RedisConfig config = RedisConfig.of("redis.example.com", 6379);

// Full configuration: ACL user, database, TLS (docs/TLS.md), command timeout
RedisConfig config = RedisConfig.builder("redis.example.com", 6380)
    .credentials("lobby", "password")
    .database(0)
    .ssl()
    .timeout(Duration.ofSeconds(2))
    .build();

RedisTransport transport = new RedisTransport(config);

// Or from a Lettuce URI (anything RedisConfig does not cover)
RedisTransport transport = new RedisTransport(RedisURI.create("rediss://lobby:pw@redis:6380/0"));

// Or on the application's own client, which the transport never closes,
// with every channel prefixed so environments sharing one Redis do not see each other
RedisTransport transport = RedisTransport.builder()
    .client(applicationRedisClient)
    .channelPrefix("prod:")
    .build();
```

A refused publication (Redis down, ACL `NOPERM`...) fails the future returned by `send`.

### RabbitMQ

```java
import fr.traqueur.conduit.rabbitmq.RabbitMQConfig;
import fr.traqueur.conduit.rabbitmq.RabbitMQTransport;

// Localhost (default)
RabbitMQConfig config = RabbitMQConfig.localhost();

// With authentication (RabbitMQ only accepts guest/guest from localhost)
RabbitMQConfig config = RabbitMQConfig.of("rabbitmq.example.com", 5672, "user", "pass");

// Full configuration
RabbitMQConfig config = new RabbitMQConfig("host", 5672, "user", "pass", "/");

RabbitMQTransport transport = new RabbitMQTransport(config);

// Or from a ConnectionFactory (TLS: docs/TLS.md, timeouts, credentials provider...)
RabbitMQTransport transport = new RabbitMQTransport(connectionFactory);

// Or on the application's own connection, which the transport never closes,
// with every exchange and queue prefixed so environments sharing one broker do not see each other
RabbitMQTransport transport = RabbitMQTransport.builder()
    .connection(applicationConnection)
    .channelPrefix("prod:")
    .build();
```

Publishing uses publisher confirms. A refused publication (nack, `ACCESS_REFUSED`, closed channel)
fails the future returned by `send`. A RabbitMQ user confined to one prefix
(`set_permissions ... "^prod:.*" "^prod:.*" "^prod:.*"`) cannot touch another environment.

### NATS

```java
import fr.traqueur.conduit.nats.NatsConfig;
import fr.traqueur.conduit.nats.NatsTransport;

// Localhost (default)
NatsConfig config = NatsConfig.localhost();

// With authentication, and how long a publish waits for the server (default 10 seconds)
NatsConfig config = NatsConfig.of("nats.example.com", 4222, "lobby", "pass")
    .withTimeout(Duration.ofSeconds(5));

NatsTransport transport = new NatsTransport(config);

// Or from jnats Options (TLS: docs/TLS.md, NKeys, credentials file, cluster...)
NatsTransport transport = new NatsTransport(options);

// Or on the application's own connection, which the transport never closes,
// with every subject prefixed so environments sharing one server do not see each other
NatsTransport transport = NatsTransport.builder()
    .connection(applicationConnection)
    .channelPrefix("prod.")
    .build();
```

Subjects are `<prefix><channel>` (broadcast) and `<prefix><channel>.<instanceId>` (unicast).
NATS Core confirms nothing by itself, so the transport asks: a publish completes on the `PONG`
of the `PING` that follows it, and fails with `NatsPermissionException` if the server refused the
subject in between; a unicast is a request that the recipient's transport answers on arrival,
and the server's "no responders" fails it with `NoRouteException`. With a prefix ending in a dot,
a user allowed `prod.>` (publish and subscribe) cannot touch another environment; the
connection opened from a `NatsConfig` keeps its reply inboxes under the prefix (`prod._INBOX.`),
so it needs no other permission. With your own `Options` or connection, the recipients of a
unicast must be allowed to publish on your inbox prefix.

## Advanced Usage

### Wire Names

The name a type travels under is what receivers use to find its class. Make it explicit, unique,
and stable across renames:

```java
@PacketMeta(channel = "shop", wire = "shop.rotation.v1")
public record ShopRotationPacket(String shopId, String periodKey) implements Packet {}

conduit.registerPacket(ShopRotationPacket.class);                    // uses `wire`
conduit.registerPacket("shop.rotation.v1", ShopRotationPacket.class); // or explicitly
```

Without `wire`, the class simple name is used. One wire name for two classes is refused.
`Conduit.builder().requireWireNames()` refuses any type without an explicit name.

### Registering and Removing at Runtime

Types and handlers can come and go after `start()`: a module enabled on a running server works.

```java
conduit.registerPacket(ShopRotationPacket.class).join(); // subscribes "shop" if needed
conduit.registerHandler(ShopRotationPacket.class, handler);
// ...
conduit.unregisterPacket(ShopRotationPacket.class);       // removes the type and its handler;
                                                          // unsubscribes "shop" once unused
```

Channels are reference-counted, and the default channel is never unsubscribed. A packet of a
removed type is handled as an unknown type: it is logged once at debug level, and NACKed if it
was sent to this instance with an ACK request.

If a channel's subscription fails (the broker is reconnecting), the future of `registerPacket`
fails; registering the type again retries it. If `start()` fails, the transport is closed again
and `start()` can be retried.

### Handler Executor

```java
Conduit.builder()
    .transport(transport)
    .handlerExecutor(mainThreadExecutor) // default: one thread owned by the instance
    .build();
```

Every handler runs on that executor; decoding stays on the transport thread. By default it is a
single thread owned by the instance and stopped by `shutdown()`: handlers run one at a time, in
order of reception, with every transport, and a handler may block (even on
`sendWithAck(...).join()`) without stalling reception. Pass the server's main-thread executor to
touch the game from handlers. `Runnable::run` runs handlers on the transport thread: fastest, but
a blocking handler then stalls all reception. A task the executor refuses (`execute` throws,
whatever the exception) drops the packet: it is logged, counted in `rejected()`, and NACKed with
`REJECTED` if it was sent to this instance with an ACK request.

### Limits

```java
Conduit.builder()
    .transport(transport)
    .maxEnvelopeBytes(256 * 1024)  // default: 1 MiB
    .maxPendingHandlers(1_000)     // default: 10,000
    .build();
```

- **`maxEnvelopeBytes`**: the largest envelope (header, signature and compressed payload) an
  instance sends or reads. A larger packet is not sent: the future fails with an
  `IllegalArgumentException` ("Packet 'Chat' is 2169 bytes once encoded, over maxEnvelopeBytes
  (1024)"). A larger envelope received is refused before it is decoded. A reply that would be
  larger is answered with `HANDLER_FAILED`. The default, 1 MiB, is also the default limit of a
  NATS server. Give every instance of a bus the same limit.
- **`maxPendingHandlers`**: how many received packets may wait for their handler, on any
  executor. Beyond, a packet is rejected instead of queued: dropped, counted in `rejected()`,
  logged at most once a minute per sender, and answered with `REJECTED` if it was sent to this
  instance with an ACK request. Reception never blocks the transport, so a slow handler or a
  flood cannot freeze an instance or exhaust its memory. `metrics().pendingHandlers()` tells how
  many packets wait now.

`Integer.MAX_VALUE` removes a limit.

### Signed Envelopes

```java
Conduit.builder()
    .signer(HmacSigner.sha256("paper-lobby-1", secret))
    .verifier(HmacVerifier.sha256(keysById).and((keyId, env) -> myPolicy(keyId, env)))
    .maxClockSkew(Duration.ofSeconds(30))
    .build();
```

With a verifier, an envelope is refused (no handler, no NACK, counted) if it is unsigned, badly
signed, too old or too far in the future, a replay, built for another channel or target, or
refused by the policy. ACKs are signed too. The exact format and the order of the checks are in
[docs/ENVELOPE.md](docs/ENVELOPE.md).

### Metrics

```java
ConduitMetrics m = conduit.metrics();
m.sent(); m.received(); m.sendFailures(); m.handlerFailures();
m.rejected(); m.refused(); m.ackTimeouts(); m.unknownType();
m.pendingHandlers(); // packets waiting for their handler, now
m.byWire();          // Map<String, Counts>, per registered wire name
```

### Instances Outside the Registry

`Conduit.builder()...unregistered().build()` creates an instance that is never the default and
never found by `getInstance(name)`. Use it when several libraries in one JVM each embed Conduit,
and send through the instance (`conduit.send`, `sendTo`, `sendWithAck`). It is the safe choice for a Minecraft plugin: the default
instance is global to the classloader, so with Conduit shared between plugins, `packet.send()`
would go through whichever plugin built its instance first, and when that instance shuts down no
other takes its place.

### Which Method for Which Packet

The instance methods accept exactly what the packet's interface offers, like its default methods:

| Packet interface                  | Method                                                       |
|-----------------------------------|--------------------------------------------------------------|
| `Packet`                          | `send(packet)`                                               |
| `TargetablePacket`                | `sendTo(packet, targetId)`                                   |
| `AcknowledgeablePacket`           | `sendWithAck(packet, timeout)`                               |
| `TargetableAcknowledgeablePacket` | `sendWithAck(packet, targetId, timeout)`                     |

A targetable packet is never broadcast, with or without ACK. A wrong `sendTo` or a targeted
`sendWithAck` on the wrong type does not compile; any other wrong call throws an
`UnsupportedOperationException` naming the right method.

### Combined Unicast + Acknowledgment

```java
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;

public record DataSyncPacket(String data) implements TargetableAcknowledgeablePacket<Void> {}

// Send to specific instance and wait for confirmation
conduit.registerPacket(DataSyncPacket.class);
new DataSyncPacket("important-data")
    .sendWithAck("server-2", Duration.ofSeconds(10)) // target instance, 10 s timeout
    .thenRun(() -> System.out.println("Sync confirmed"));
```

### Multiple Conduit Instances

```java
// Server 1
Conduit server1 = Conduit.builder()
    .transport(new RedisTransport(config))
    .instanceId("server-1")
    .build();

// Server 2
Conduit server2 = Conduit.builder()
    .transport(new RedisTransport(config))
    .instanceId("server-2")
    .build();

// Both can communicate bidirectionally
```

### Serialization

Packets and replies are JSON by default (Gson). Records, collections, `java.time` types,
`Optional` and `byte[]` work out of the box; adapters for your own types can be registered at any
time:

```java
JsonSerializer json = new JsonSerializer();
json.registerTypeAdapter(BlockPos.class, blockPosAdapter);

Conduit conduit = Conduit.builder()
    .transport(transport)
    .serializer(json)
    .build();
```

Supported types, evolving a packet without breaking older instances, polymorphism and plugging in
another format (Jackson, for example) are covered in [docs/SERIALIZATION.md](docs/SERIALIZATION.md).

### Error Handling

```java
conduit.registerHandler(MyPacket.class, (packet, reply) -> {
    reply.ok(process(packet)); // a thrown exception is logged, counted, and answered with HANDLER_FAILED
});
```

An `AckException` never carries the receiver's exception messages: the cause stays in the
receiver's log. To send a reason back, the handler refuses with `reply.fail(reason)`, the only
text a receiver sends to the sender.

## Architecture

### Packet Lifecycle

**Sending:**
1. User calls `conduit.send(packet)` (or `packet.send()`); it fails once the instance is shut down
2. Packet serialized (JSON by default), then compressed (if enabled)
3. `Conduit` wraps it in an envelope: id, timestamp, sender, channel, target, wire name, and a signature if a signer is set
4. Envelope published via `Transport`; the returned future completes once it is published

**Receiving:**
1. `Transport` receives raw bytes from channel
2. `Conduit` decodes the envelope and ignores its own broadcasts
3. Checks routing, then signature, clock skew and replay (if a verifier is set)
4. Looks the wire name up, deserializes the payload
5. Dispatches to the registered `PacketHandler` on the handler executor
6. Sends the ACK response to the sender's reply channel if required (a broadcast only by an instance whose handler ran)

### Transport Implementations

- **Redis**: Uses Lettuce async client with PubSub. Unicast via `channel:instanceId` pattern.
- **RabbitMQ**: Uses AMQP client with fanout exchanges (broadcast) and direct exchanges (unicast). Publishes with confirms on a thread of its own, so `send` never blocks the caller.
- **NATS**: Uses jnats with one dispatcher. Publishes and confirms (`PING`/`PONG`, permission violations) on a thread of its own; a unicast is a request answered with a delivery receipt.
- **In-memory** (`InMemoryBus`, in `conduit-core`): the same semantics in-process, for tests.

Another backend plugs in by implementing `Transport`; `conduit-transport-tck` checks that it
behaves like these four. See [docs/TRANSPORTS.md](docs/TRANSPORTS.md).

ACKs travel back on one reply channel per instance (`<defaultChannel>:ack`, unicast to the
requester), subscribed once at start.

## Best Practices

1. **Instance IDs**: Use meaningful instance identifiers (e.g., "lobby-server-1", "game-server-2")
2. **Channel Organization**: Group related packets into custom channels for better organization
3. **Packet Design**: Keep packets immutable and use records for simplicity
4. **Wire Names**: Give every packet an explicit `@PacketMeta(wire = ...)` and turn on `requireWireNames()`
5. **Shutdown**: Always call `conduit.shutdown()` to clean up resources
6. **ACK Timeouts**: Set reasonable timeouts based on expected processing time
7. **Error Handling**: Always handle errors in packet handlers and send appropriate ACK responses

## Testing

No Docker needed: an `InMemoryBus` connects instances in-process, with the semantics of Redis.

```java
InMemoryBus bus = new InMemoryBus();                 // synchronous: delivered before send returns
Conduit a = Conduit.builder().transport(bus.transport()).instanceId("a").unregistered().build();
Conduit b = Conduit.builder().transport(bus.transport()).instanceId("b")
        .handlerExecutor(Runnable::run)              // handlers on the delivering thread too
        .unregistered().build();
// register, start, then:
a.send(new ChatMessagePacket(id, "hi"));             // b's handler has already run here

bus.disconnect(a.transport());  // a's sends fail, a receives nothing
bus.dropNext(2);                // the next two messages are lost
bus.dropAcks(1);                // the next ACK never arrives: the request times out
InMemoryBus.async();            // delivery on a background thread, in order
```

The shared suite `TransportTck` (artifact `conduit-transport-tck`) runs on every transport; a
transport module only provides `newTransport(channelPrefix)`. It is published, to check your own
transport too: see [docs/TRANSPORTS.md](docs/TRANSPORTS.md).

## Performance Considerations

- **Compression**: Use Gzip compression for payloads > 1KB
- **Serialization**: JSON is convenient but consider binary formats for high-throughput scenarios
- **Channel Count**: Limit custom channels to avoid resource overhead
- **ACK Usage**: Only use acknowledgments when delivery confirmation is required
- **Connections**: Every transport opens few connections (Redis two, RabbitMQ and NATS one) and shares them

## Requirements

- Java 21 or higher
- Redis 6+ (for Redis transport)
- RabbitMQ 4.4 (for RabbitMQ transport: the version the tests run on; older versions are not tested)
- NATS Server 2.2+ (for NATS transport: "no responders")

## Building from Source

```bash
./gradlew build
```

Run tests (requires Docker for integration tests):
```bash
./gradlew test
```

## License

[MIT License](LICENSE)

## Contributing

Contributions are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). To report a vulnerability, see
[SECURITY.md](SECURITY.md).

## Support

For issues and questions, please use the [GitHub Issues](https://github.com/Traqueur-dev/Conduit/issues) page.
