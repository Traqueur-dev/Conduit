# Conduit

[![Maven Central](https://img.shields.io/maven-central/v/dev.traqueur.conduit/conduit-core?label=Maven%20Central)](https://central.sonatype.com/namespace/dev.traqueur.conduit)
[![CI](https://github.com/Traqueur-dev/Conduit/actions/workflows/ci.yml/badge.svg)](https://github.com/Traqueur-dev/Conduit/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Java 21+](https://img.shields.io/badge/Java-21%2B-orange)

**Typed messages between the instances of a Java application, over Redis, RabbitMQ or NATS.**

```java
public record Balance(String player) implements TargetableAcknowledgeablePacket<Long> {}

// On the bank
Conduit bank = Conduit.builder()
        .transport(new RedisTransport(RedisConfig.localhost()))
        .instanceId("bank")
        .build();
Map<String, Long> balances = Map.of("Steve", 120L);
bank.registerPacket(Balance.class);
bank.registerHandler(Balance.class, (request, reply) -> {
    Long balance = balances.get(request.player());
    if (balance == null) {
        reply.fail("unknown player");
    } else {
        reply.ok(balance);
    }
});
bank.start();

// On a lobby
Conduit lobby = Conduit.builder()
        .transport(new RedisTransport(RedisConfig.localhost()))
        .instanceId("lobby-1")
        .build();
lobby.registerPacket(Balance.class);
lobby.start();
lobby.sendWithAck(new Balance("Steve"), "bank", Duration.ofSeconds(2))
        .thenAccept(balance -> System.out.println("Steve has " + balance));
```

When Steve has no account, the future fails with:

```
fr.traqueur.conduit.core.AckException: bank refused 'Balance': unknown player
```

A message is a record. It goes to every instance or to one, and a request gets a typed reply, or
an exception that says why there is none. Switching from Redis to RabbitMQ or NATS changes one
line: the transport.

[![A 28-second demo: a broadcast, a typed reply, a refusal, and the same code on Redis, RabbitMQ and NATS](docs/media/conduit.jpg)](https://github.com/Traqueur-dev/Conduit/raw/main/docs/media/conduit.mp4)

[Watch the 28-second demo](https://github.com/Traqueur-dev/Conduit/raw/main/docs/media/conduit.mp4)

## Installation

Conduit is on Maven Central and needs Java 21. Pick one transport; it brings the core with it.

Gradle (Kotlin DSL):

```kotlin
dependencies {
    implementation("dev.traqueur.conduit:conduit-redis:5.0.0")
    // or conduit-rabbitmq, conduit-nats
}
```

Gradle (Groovy DSL):

```groovy
dependencies {
    implementation 'dev.traqueur.conduit:conduit-redis:5.0.0'
}
```

Maven:

```xml
<dependency>
    <groupId>dev.traqueur.conduit</groupId>
    <artifactId>conduit-redis</artifactId>
    <version>5.0.0</version>
</dependency>
```

A BOM, `dev.traqueur.conduit:conduit-bom`, aligns the versions of every module. First time?
[Getting started](docs/getting-started.md) runs two instances in a few minutes. Upgrading from
3.x or 4.x? See [MIGRATING.md](MIGRATING.md). Building a Minecraft network? See
[docs/minecraft.md](docs/minecraft.md).

## Why not the broker's client directly?

Lettuce, the RabbitMQ client and jnats move bytes well. Between the instances of one
application, you then add a format, a way to route a message to one instance, requests that wait
for an answer with a timeout, and a way to tell "refused" from "nobody listens" from "the broker
is down". Conduit is that layer, and only that: packets are records, a reply is typed by the
packet that asks for it, every failure has a type the sender can test, and the same code runs on
the three brokers.

## What it does

**Send**
- broadcast to every instance (`send`), or to one by its id (`sendTo`);
- a packet's interface says what it allows: a targetable packet is never broadcast by mistake;
- channels to group packets, and wire names that survive a class rename.

→ [Packets](docs/packets.md)

**Ask and reply**
- `sendWithAck` returns the reply: a record, a `String`, a `List<...>`, or `Void` for a plain
  acknowledgment;
- the handler answers with `reply.ok(value)` or refuses with `reply.fail(reason)`, from any thread;
- no reply means an `AckException` with a reason (`REFUSED`, `HANDLER_FAILED`, `NO_HANDLER`...),
  or a `TimeoutException`.

→ [Replies](docs/replies.md) · [Instances and handlers](docs/instances.md)

**Three brokers, one behaviour**
- Redis pub/sub, RabbitMQ and NATS pass the same 48 tests, published as `conduit-transport-tck`;
- a prefix shares one broker between environments; on RabbitMQ and NATS, a user confined to it
  cannot leave it;
- TLS on each, with the settings that quietly disable its checks.

→ [Brokers](docs/brokers.md) · [TLS](docs/tls.md) · [Writing a transport](docs/custom-transport.md)

**Guarantees you can look up**
- at most once, in order per sender and channel, nothing redelivered;
- a refused publication, or a unicast to an instance that is not running, fails its future;
- what a broker restart or freeze does, measured on each broker.

→ [Guarantees](docs/guarantees.md)

**Run in production**
- limits by default: 1 MiB per packet, 10,000 packets waiting for their handler;
- HMAC-signed envelopes with replay and clock-skew checks, and a policy per key;
- metrics per packet type; JSON with records, `java.time` and `Optional`, or your own serializer;
- a Java module per jar ([Java modules](docs/modules.md)).

→ [Limits and metrics](docs/limits-and-metrics.md) · [Signed envelopes](docs/signing.md) ·
[Serialization](docs/serialization.md)

**Test**
- an in-memory bus with the brokers' semantics, which can drop messages or disconnect an instance.

→ [Testing](docs/testing.md)

## Known limits

- **At most once.** Nothing is stored for an instance that is down, and a packet whose handler
  fails is not delivered again. For work that must not be lost, use a queue you acknowledge.
- **No order is promised between senders**, nor between channels.
- **Tested versions only**: Redis 7, RabbitMQ 4.4 and NATS Server 2.15. Others may work; they are
  not tested.
- **On a frozen RabbitMQ**, a `send` future stays pending: bound it with `orTimeout`. Redis and
  NATS fail it after their command timeout.
- **One format per bus.** Every instance must use the same serializer and compressor, and a 3.x
  instance cannot share a bus with a later one.
- In a **modular application**, open the packages of your packets and replies to
  `com.google.gson` ([Java modules](docs/modules.md)).

## Contributing

Issues and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). `./gradlew build`
runs the tests, which start Redis, RabbitMQ and NATS in containers (Docker must be running), and
checks the Javadoc. To report a vulnerability, see [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE)
