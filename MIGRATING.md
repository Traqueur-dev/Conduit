# Migrating

- [From 4.x to 5.0](#migrating-from-4x-to-50)
- [From 3.x to 4.0](#migrating-from-3x-to-40)

# Migrating from 4.x to 5.0

5.0 moves to compile time the mistakes that 4.x reported when the code ran. The wire format does
not change. The Java API does: recompile everything that uses Conduit, classes compiled against 4.x
fail to load or link with 5.0.

| 4.x                                        | 5.0                                              |
|--------------------------------------------|--------------------------------------------------|
| `implements Packet`                        | `implements BroadcastPacket`                     |
| `send(packet)` on a variable typed `Packet` | type it `BroadcastPacket`, or `switch` on the four kinds |
| `TargetablePacket` or `AcknowledgeablePacket` as a type that also covers `TargetableAcknowledgeablePacket` | `RequestPacket<R>` for the two packets with a reply |
| a class that implements two packet interfaces | one interface; with a reply from one instance, `TargetableAcknowledgeablePacket` |
| options before `.transport(...)`           | `.transport(...)` first                          |
| `.name(...)` with `.unregistered()`        | one of them (4.x ignored the name)               |
| `Conduit.Builder`                          | `ConduitBuilder`; `IdentifiedConduitBuilder` after `name` or `unregistered`; `ConduitOptions<?>` for either |
| `TransportTck.builder(...)`, `started(Conduit.Builder)` | return `ConduitBuilder`, take `ConduitOptions<?>` |

`Conduit.builder().transport(...)....build()`, handlers, and the other three packet interfaces are
written as before. `send`, `sendTo` and `sendWithAck` no longer throw an
`UnsupportedOperationException`: the calls that did no longer compile.

# Migrating from 3.x to 4.0

4.0 changes how a request gets its answer: an acknowledgeable packet declares the type of its
reply, a handler answers with a value or refuses with a reason, and the sender gets the value
itself. The wire format changes with it, and the artifacts move to Maven Central under a new
groupId. Everything else is a rename or a stricter default.

The 4.0 snippets of this page are run against Redis by
[`MigratingTest`](guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/MigratingTest.java).
The 3.x snippets were compiled and run on 3.0.0, and the mixed-version behaviour below was
measured with a 3.0.0 and a 4.0.0 instance on one Redis.

1. [Upgrade every instance at once](#1-upgrade-every-instance-at-once)
2. [Dependencies](#2-dependencies)
3. [Packets with a reply](#3-packets-with-a-reply)
4. [Handlers](#4-handlers)
5. [Sending and reading the reply](#5-sending-and-reading-the-reply)
6. [Renamed](#6-renamed)
7. [Your own serializer, compressor or transport](#7-your-own-serializer-compressor-or-transport)
8. [Envelope policies](#8-envelope-policies)
9. [Behaviour that changes without a compile error](#9-behaviour-that-changes-without-a-compile-error)

## 1. Upgrade every instance at once

4.0 writes envelopes in version 3, which 3.x cannot read, and reads no older version. A 3.x and
a 4.0 instance on one bus do not understand each other, in either direction:

- `send` succeeds: the broker accepted the packet. The receiver drops it and logs a warning,
  then mutes the following ones for a minute:

  ```
  WARN ... Refused bytes: malformed envelope on conduit:packets: unsupported envelope version 0x2 ...   (4.0 receiving from 3.x)
  WARN ... Refused envelope from ?: malformed envelope on conduit:packets: unsupported envelope version 0x3 ...   (3.x receiving from 4.0)
  ```

  Its `metrics().refused()` counts them.
- A `sendWithAck` gets no answer and fails with a `TimeoutException`.

Stop every instance of a bus, upgrade them, start them again. If they cannot all stop together,
start the 4.0 instances on a channel prefix of their own (`RedisTransport.builder()...
.channelPrefix("v4:")`, and the same on RabbitMQ and NATS): they then see none of the 3.x
traffic, and none of their packets reach a 3.x instance.

## 2. Dependencies

The groupId is now `dev.traqueur.conduit` (it was `fr.traqueur.conduit`), and the artifacts are
on Maven Central: the `repo.groupez.dev` repository is no longer needed.

```kotlin
dependencies {
    implementation(platform("dev.traqueur.conduit:conduit-bom:4.0.0"))
    implementation("dev.traqueur.conduit:conduit-redis")
}
```

The Java packages do not change: `fr.traqueur.conduit...`.

`conduit-bom` now aligns only Conduit's own modules. The 3.0.0 BOM also pinned Gson, SLF4J,
Lettuce, the RabbitMQ client and jnats, so an application that used one of them for its own
needs got Conduit's version. If you relied on that, declare the version yourself.

Every jar is now a Java module. On the class path, nothing changes. On the module path, open the
packages of your packets and replies to Gson (`opens com.example.packets to com.google.gson;`):
see [Java modules](docs/modules.md).

## 3. Packets with a reply

`AcknowledgeablePacket` and `TargetableAcknowledgeablePacket` take the type of the reply. A
packet that was only acknowledged takes `Void`. A packet that answered with
`AckResponse.ok(message)` takes the type of what it sends back: a `String` if it was a text, or
better, the value itself.

```java
// 3.x
public record Reload(String file) implements AcknowledgeablePacket {}
public record Balance(UUID player) implements TargetableAcknowledgeablePacket {}

// 4.0
public record Reload(String file) implements AcknowledgeablePacket<Void> {}
public record Balance(UUID player) implements TargetableAcknowledgeablePacket<Long> {}
```

A packet that implements either interface without a type argument still compiles, with a
raw-type warning, but `registerPacket` refuses it:

```
IllegalArgumentException: com.example.Reload must declare a concrete reply type, as in 'implements AcknowledgeablePacket<PlayerInfo>' (or <Void> for a plain acknowledgment); found R
```

## 4. Handlers

A handler no longer returns a future and no longer receives an `AckResponse` callback. There
are two shapes:

- `packet -> ...` for a packet without reply, and for an acknowledgeable packet whose reply is
  `Void`: it is acknowledged when the handler returns, and answered with `HANDLER_FAILED` if
  it throws.
- `(packet, reply) -> ...` for an acknowledgeable packet: `reply.ok(value)` answers,
  `reply.fail(reason)` refuses. Only the first call counts; it may come later, from any thread.

```java
// 3.x
conduit.registerHandler(Chat.class, (packet, ack) -> {
    show(packet.text());
    return CompletableFuture.completedFuture(null);
});
conduit.registerHandler(Reload.class, (packet, ack) -> {
    reload(packet.file());
    ack.accept(AckResponse.ok());
    return CompletableFuture.completedFuture(null);
});
conduit.registerHandler(Balance.class, (packet, ack) -> {
    Long balance = balances.get(packet.player());
    ack.accept(balance == null ? AckResponse.fail("unknown player") : AckResponse.ok(Long.toString(balance)));
    return CompletableFuture.completedFuture(null);
});

// 4.0
conduit.registerHandler(Chat.class, packet -> show(packet.text()));
conduit.registerHandler(Reload.class, packet -> reload(packet.file()));
conduit.registerHandler(Balance.class, (packet, reply) -> {
    Long balance = balances.get(packet.player());
    if (balance == null) {
        reply.fail("unknown player");
    } else {
        reply.ok(balance);
    }
});
```

A plain handler for a packet whose reply is not `Void` compiles, but `registerHandler` refuses
it: `IllegalArgumentException: Balance replies with java.lang.Long: register a handler that takes
(packet, reply)`.

## 5. Sending and reading the reply

The future of `sendWithAck` carries the reply. When there is none, it fails with an
`AckException` whose `reason()` says why: `REFUSED` (the text is in `refusal()`),
`HANDLER_FAILED`, `NO_HANDLER`, `UNKNOWN_TYPE`, `CANNOT_DECODE`, `REJECTED` or `INVALID_REPLY`.
A timeout still fails it with a `TimeoutException`. Timeouts are a `Duration`: the
`long timeoutMs` overloads are gone.

```java
// 3.x
conduit.sendWithAck(new Balance(player), "bank", 2000).thenAccept(ack -> {
    if (ack.success()) {
        show(Long.parseLong(ack.message()));
    } else {
        warn("no balance: " + ack.message());
    }
});

// 4.0
conduit.sendWithAck(new Balance(player), "bank", Duration.ofSeconds(2)).whenComplete((balance, error) -> {
    if (error == null) {
        show(balance);
    } else if (error instanceof AckException ack && ack.reason() == AckException.Reason.REFUSED) {
        warn("no balance: " + ack.refusal());
    } else {
        warn("no answer: " + error);
    }
});
```

`whenComplete` on the future that `sendWithAck` returns receives the `AckException` itself. A
later stage (after `thenApply`, `thenAccept`...) receives it wrapped in a `CompletionException`:
read `getCause()` there.

The receiver no longer sends its exception messages: a handler that throws is answered with
`HANDLER_FAILED` and no text, and the cause stays in the receiver's log. The only text sent back
is the reason given to `reply.fail(reason)`.

## 6. Renamed

| 3.x                                               | 4.0                                    |
|---------------------------------------------------|----------------------------------------|
| `Conduit.ConduitBuilder`                          | `Conduit.Builder` (`Conduit.builder()` is unchanged) |
| `getType()` on `Transport`, `Serializer`, `Compressor` | `type()`                          |
| `sendWithAck(packet, long timeoutMs)`             | `sendWithAck(packet, Duration timeout)` |
| `AckResponse`                                     | the reply value, or an `AckException`  |

`PacketEnvelope`, `PacketRegistry` and `HandlerRegistry` are no longer part of the API: they
moved to `fr.traqueur.conduit.internal`, which a module does not export.

## 7. Your own serializer, compressor or transport

A `Serializer` now gets the declared type, so that a reply can be any type, not only a packet:

```java
// 3.x
byte[] serialize(Packet packet) throws Exception;
<T extends Packet> T deserialize(byte[] data, Class<T> packetClass) throws Exception;
String getType();

// 4.0
byte[] serialize(Object value, Type type) throws IOException;
<T> T deserialize(byte[] data, Type type) throws IOException;
String type();
```

`Compressor` declares `throws IOException` instead of `throws Exception`, and `getType()`
becomes `type()` on `Compressor` and `Transport`. A transport has nothing else to change; check it
with the published suite `conduit-transport-tck` ([docs/custom-transport.md](docs/custom-transport.md)).

## 8. Envelope policies

`EnvelopeVerifier.verify` and `EnvelopePolicy.check` receive a read-only
`fr.traqueur.conduit.security.Envelope` instead of a `PacketEnvelope`. It keeps the routing
accessors (`packetId()`, `timestamp()`, `senderId()`, `channel()`, `target()`, `wireName()`,
`keyId()`...); `payload()`, `ackResponseBody()`, `timestampMillis()` and the signature accessors
are gone. A policy written as a lambda on the remaining accessors compiles unchanged, like this
one, which refuses the `admin` channel to every key but the proxy's:

```java
HmacVerifier.sha256(keys).and((keyId, envelope) ->
        envelope.channel().equals("admin") && !keyId.equals("proxy")
                ? EnvelopeVerifier.Verdict.refuse(keyId + " may not send on admin")
                : EnvelopeVerifier.Verdict.accept());
```

## 9. Behaviour that changes without a compile error

- **Limits.** By default, a packet over 1 MiB once encoded is neither sent (its future fails with
  an `IllegalArgumentException`) nor read, and at most 10,000 received packets wait for their
  handler; beyond, a packet is rejected instead of queued. Raise them with
  `Conduit.builder().maxEnvelopeBytes(...)` and `.maxPendingHandlers(...)`, or remove them
  with `Integer.MAX_VALUE`. See [Limits](docs/limits-and-metrics.md).
- **Metrics.** A packet the handler executor refuses is counted in `rejected()`, no longer in
  `handlerFailures()`.
- **JSON.** `JsonSerializer` now writes null fields (`"clan":null`) instead of omitting them,
  writes `byte[]` as a Base64 string instead of an array of numbers, and reads an integral number
  into an `Object` (in a `Map<String, Object>`) as a `Long` instead of a `Double`. This matters
  only if something else reads or writes Conduit's JSON. `java.time` types and `Optional` now
  work without an adapter: see [docs/serialization.md](docs/serialization.md).

The complete list is in the [changelog](CHANGELOG.md).
