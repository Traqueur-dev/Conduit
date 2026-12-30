# Changelog

## 5.0.0 — Compile-time safety

Mistakes that threw at runtime no longer compile. The wire format does not change. Upgrading from
4.x: [MIGRATING.md](MIGRATING.md#migrating-from-4x-to-50).

### Breaking changes

- **`Packet` is sealed, with four exclusive kinds.** A plain broadcast packet implements the new
  `BroadcastPacket` instead of `Packet`. `TargetablePacket`, `AcknowledgeablePacket<R>` and
  `TargetableAcknowledgeablePacket<R>` no longer extend one another; the two with a reply share the
  new sealed `RequestPacket<R>`. A class that implements two kinds does not compile.
- **A packet can only be sent by the methods of its kind.** `Conduit.send` takes a
  `BroadcastPacket`, and the packet interfaces no longer inherit methods they cannot honour: the
  calls that threw an `UnsupportedOperationException` do not compile.
- **The builder is checked by the compiler.** `Conduit.builder()` only offers `transport(...)`, then
  every option. `name(...)` and `unregistered()` exclude each other (the name used to be ignored).
  A null transport or name is refused at once.
- **`Conduit.Builder` becomes top-level classes:** `ConduitTransportStep`, `ConduitBuilder`,
  `IdentifiedConduitBuilder`, and `ConduitOptions` for what the last two share. `TransportTck`'s
  `builder` and `started` use them.

## 4.0.0 — Typed replies

A major version: an acknowledgeable packet declares the type of its reply, and the sender gets
that value, or an `AckException` that says why there is none. The wire format changes (envelope
version 3): 3.x and 4.0 instances cannot share a bus, so every instance of a bus is upgraded at
once. The artifacts move to Maven Central, under the groupId `dev.traqueur.conduit`. Upgrading
from 3.x: [MIGRATING.md](MIGRATING.md).

### Breaking changes

- **Acknowledgeable packets declare a typed reply.** `AcknowledgeablePacket<R>` and
  `TargetableAcknowledgeablePacket<R>` take the reply type, read from the `implements` clause
  (`implements TargetableAcknowledgeablePacket<PlayerInfo>`, `<List<PlayerInfo>>`...); `<Void>`
  is a plain acknowledgment. `sendWithAck` returns a `CompletableFuture<R>` of the reply. A packet
  that implements either interface without a type argument is refused at registration.
- **One `registerHandler` for every packet, two handler shapes.** `packet -> ...`
  (`PacketHandler`, now `void handle(T packet) throws Exception`) for a packet without reply, and
  for an acknowledgeable packet with a `Void` reply, acknowledged when the handler returns.
  `(packet, reply) -> reply.ok(value)` (`AckHandler`) for an acknowledgeable packet: `reply.ok`
  answers with a value, `reply.fail(reason)` refuses; only the first call counts, from any thread.
  A plain handler registered for a packet whose reply is not `Void` is refused. Handlers no longer
  return a future.
- **`AckResponse` is removed.** When there is no reply, the future fails with an `AckException`
  whose `reason()` says why: `REFUSED` (with the handler's `refusal()`), `HANDLER_FAILED`,
  `NO_HANDLER`, `UNKNOWN_TYPE`, `CANNOT_DECODE`, `REJECTED`, or `INVALID_REPLY` when the sender
  cannot decode the reply.
- **`Serializer` takes the declared type:** `serialize(Object value, Type type)` and
  `deserialize(byte[] data, Type type)`, so that replies need not be packets.
- **Envelope format version 3:** an ACK response carries a status and the serialized reply. 3.x
  and 4.x instances cannot share a bus.

  Migrating from 3.0:

  ```java
  // 3.0
  record Reload() implements AcknowledgeablePacket {}
  conduit.registerHandler(Reload.class, (packet, ack) -> { reload(); ack.accept(AckResponse.ok()); return null; });
  conduit.registerHandler(Chat.class, (packet, ack) -> { show(packet); return null; });
  new Reload().sendWithAck().thenAccept(ack -> { if (ack.success()) ... });

  // 4.0
  record Reload() implements AcknowledgeablePacket<Void> {}
  conduit.registerHandler(Reload.class, packet -> reload());
  conduit.registerHandler(Chat.class, packet -> show(packet));
  new Reload().sendWithAck().thenRun(...);              // fails with an AckException when refused
  ```

  A 3.0 handler that sent `AckResponse.ok(message)` replies with a `String` instead
  (`AcknowledgeablePacket<String>`, `reply.ok(message)`), and one that sent
  `AckResponse.fail(reason)` calls `reply.fail(reason)`.
- **ACK timeouts are a `Duration`.** `Conduit.sendWithAck(packet, Duration)`,
  `sendWithAck(packet, targetId, Duration)`, and the packet default methods
  `sendWithAck(Duration)` and `sendWithAck(targetId, Duration)` replace the `long timeoutMs`
  overloads. A zero or negative timeout throws an `IllegalArgumentException` before anything is
  sent.
- **`Conduit.ConduitBuilder` is renamed `Conduit.Builder`.** `Conduit.builder()` is unchanged.
- **`getType()` is renamed `type()`** on `Transport`, `Serializer` and `Compressor`, like the
  other accessors of the API (`instanceId()`, `metrics()`). A custom transport, serializer or
  compressor must rename its method.
- **`Serializer` and `Compressor` declare `throws IOException`** instead of `throws Exception`.
  `JsonSerializer` declares no checked exception. A failure may still be thrown unchecked.
- **The envelope codec and the registries are internal.** `PacketEnvelope` (its factories,
  `encode`, `decode`, `MalformedEnvelopeException`), `PacketRegistry` and `HandlerRegistry` move
  to `fr.traqueur.conduit.internal`, which is not part of the API and not in the Javadoc.
  `EnvelopeVerifier.verify` and `EnvelopePolicy.check` now receive a read-only
  `fr.traqueur.conduit.security.Envelope`: `packetId()`, `timestamp()`, `senderId()`,
  `namespace()`, `channel()`, `target()`, `wireName()`, `requiresAck()`, `replyChannel()`,
  `isAckResponse()`, `ackId()`, `keyId()`. The payload is no longer reachable from a policy; the
  verifier still gets the signed bytes and the signature as arguments. A policy written as a
  lambda that only uses these accessors compiles unchanged.
- **A failed acknowledgment no longer carries the receiver's exception messages.** When a
  handler throws or the packet cannot be decoded, the sender gets an `AckException` of reason
  `HANDLER_FAILED` or `CANNOT_DECODE`, without the exception's message; the cause is still
  logged by the receiver. A handler that wants to send a reason back refuses with
  `reply.fail(reason)`.
- **`JsonSerializer` writes a slightly different JSON.** Null fields are written (`"clan":null`)
  instead of omitted, `byte[]` is a Base64 string instead of an array of numbers, and an integral
  number read into an `Object` (in a `Map<String, Object>`) is a `Long` instead of a `Double`.
- **Packets over 1 MiB are neither sent nor read by default** (`maxEnvelopeBytes`), and at most
  10,000 received packets wait for their handler (`maxPendingHandlers`); beyond, a packet is
  rejected instead of queued. Both limits can be raised, or removed with `Integer.MAX_VALUE`.
- **A packet the handler executor refuses is counted in `ConduitMetrics.rejected()`**, no longer
  in `handlerFailures()`. `ConduitMetrics.Counts` gains a `rejected` component.

### Added

- The MIT license is now in a `LICENSE` file (the README already announced it, but the repository
  had no license text).
- `CONTRIBUTING.md`, `SECURITY.md`, a code of conduct, and issue and pull request templates.
- **Every jar is a Java module** (`module-info`): `fr.traqueur.conduit`, `fr.traqueur.conduit.redis`,
  `fr.traqueur.conduit.rabbitmq`, `fr.traqueur.conduit.nats`, `fr.traqueur.conduit.tck`. `fr.traqueur.conduit.internal` is
  not exported. A transport module requires the core and its client library transitively, and
  `fr.traqueur.conduit.redis` also requires the Netty modules Lettuce needs, which a modular
  application would otherwise not load (`NoClassDefFoundError: io/netty/resolver/dns/DnsCnameCache`
  at connection). An application module opens its packet packages to `com.google.gson`. The build
  runs such an application on the module path against Redis, RabbitMQ and NATS.
- Complete POMs (description, license, developer, SCM, issue tracker) and signed artifacts, as
  Maven Central requires.
- `JsonSerializer` supports the `java.time` types (`Instant`, `Duration`, `LocalDate`,
  `ZonedDateTime`, `ZoneId`... as ISO-8601 text), `Optional` (its value, or `null` when empty) and
  `byte[]` (Base64). On Java 21, Gson alone failed on `Instant` and `Optional` ("Failed making field
  'java.time.Instant#seconds' accessible").
- `JsonSerializer.registerTypeAdapterFactory`, for generic types and class hierarchies.
  `registerTypeAdapter` and `registerTypeAdapterFactory` can be called from any thread while the
  conduit runs, and an adapter registered this way replaces the built-in one for its type.
- [docs/serialization.md](docs/serialization.md): supported types, custom adapters,
  polymorphism, evolving a packet across versions, and another serializer (Jackson).
- **`conduit-transport-tck`**: the suite every transport passes, published to check another
  transport. Extend `TransportTck` and implement `newTransport(channelPrefix)`: JUnit runs 48
  tests. It is in the BOM, and replaces the unpublished test jar of `conduit-core`. See
  [docs/custom-transport.md](docs/custom-transport.md).
- Limits against floods and oversized messages: `Builder.maxEnvelopeBytes(int)` (1 MiB by
  default) and `Builder.maxPendingHandlers(int)` (10,000 by default, whatever the handler
  executor), with `ConduitMetrics.rejected()` and the gauge `ConduitMetrics.pendingHandlers()`.
  A packet too large fails its future before anything is sent; an envelope too large is refused
  before it is decoded; a reply too large is answered with `HANDLER_FAILED`. Reception never
  blocks the transport.

### Changed

- **The Maven groupId is now `dev.traqueur.conduit`** (it was `fr.traqueur.conduit`), and the
  artifacts are published on Maven Central only, from a `vX.Y.Z` tag. The Java packages keep
  their names (`fr.traqueur.conduit...`).
- **`conduit-bom` only aligns Conduit's own modules.** It no longer constrains Gson, SLF4J,
  Lettuce, the RabbitMQ client or jnats. Importing it used to change libraries the application
  does not use through Conduit: with the 3.0.0 BOM, an application on `conduit-rabbitmq` that
  used Lettuce 6.8.1 for its own needs was moved to Lettuce 7.8.0; it now keeps 6.8.1. Each
  transport module still depends on the client version it is built and tested with.
- The Javadoc documents every public element and the build fails on a Javadoc warning.
- The RabbitMQ transport is tested on RabbitMQ 4.4 (it was 3.12, which is no longer supported);
  it uses no feature RabbitMQ 4.4 reports as deprecated.
- The build uses Gradle 9.9 and compiles with `--release 21`, so the bytecode and the JDK API
  used are those of Java 21 whatever JDK runs the build.
- **The examples check their outcome and run in the build** (`examplesTest`, part of `check`)
  against Redis and RabbitMQ in containers; `./gradlew runExample -Pexample=...` runs one. They
  no longer wait with fixed sleeps. `MultiTransportExample` sent its RabbitMQ packet through the
  default instance, which was on Redis: it now sends through each named instance.
- `QUICKSTART.md`, `DOCUMENTATION_INDEX.md` and the guide in `examples/README.md` are merged into
  [docs/getting-started.md](docs/getting-started.md). The quick start claimed that an instance
  prints the packets it broadcasts itself: it never receives them; the guide runs two instances.
- [docs/guarantees.md](docs/guarantees.md): delivery, order, replies, broker outages and threads,
  each statement a test run on Redis, RabbitMQ and NATS by every build (`guarantees-test`). The
  README no longer promises "reliable delivery": delivery is at most once.
- [docs/minecraft.md](docs/minecraft.md): a Paper/Folia plugin and a Velocity plugin, built as
  written and run on Paper 1.21.11 and 26.3, Folia 1.21.11 and 26.3, Velocity 3.5.1 and 4.3.1:
  shading and relocation, handlers on the server thread, replies back on it, shutdown.
- [docs/tls.md](docs/tls.md): TLS on Redis, RabbitMQ and NATS, with a CA the JVM trusts or a
  private one, run against brokers that only accept TLS (`TlsTest`). It names the two RabbitMQ
  settings that skip a check: no `enableHostnameVerification()`, and `useSslProtocol()` without
  an `SSLContext`, which trusts every certificate.
- **The README is short and the reference moves to `docs/`**, one page per topic: packets,
  replies, instances and handlers, brokers, limits and metrics, signed envelopes, testing, Java
  modules, with an index in [docs/README.md](docs/README.md). The pages of `docs/` are renamed in
  lower case (`docs/GUARANTEES.md` is now `docs/guarantees.md`, `docs/TRANSPORTS.md` is
  `docs/custom-transport.md`...). Every snippet of the README and of the new pages runs in
  `UsageTest`; the README no longer gives advice it does not test (the "Performance
  considerations" and "Best practices" sections), and its requirements name the versions the
  build runs on: Redis 7 and NATS Server 2.15, instead of "Redis 6+" and "NATS 2.2+".
- [MIGRATING.md](MIGRATING.md): upgrading from 3.x, with the 3.x code next to the 4.0 code. The
  4.0 code runs in `MigratingTest`; the 3.x code was run on 3.0.0, and so was a 3.0.0 instance
  next to a 4.0.0 one, to describe what a mixed bus does.

### Fixed

- **A handler executor that throws something else than `RejectedExecutionException` now rejects
  the packet** (counted in `rejected()`, NACKed with `REJECTED`). Before, the packet was lost
  with an "Unexpected failure" log, the sender waited for its timeout, and `pendingHandlers()`
  stayed one too high. On Folia, for example, Bukkit's scheduler throws
  `UnsupportedOperationException`.

## 3.0.0 — 2026-12-10

A major version: behaviours change, the send methods only accept the packets whose interface
offers them, and the APIs that were wrong are removed rather than deprecated. The wire format
does not change: instances on 3.0.0 and on 2.0.0 can share a bus during the upgrade.

### Breaking changes

- **The send methods follow the packet interfaces.** `Conduit.sendTo` takes a `TargetablePacket`,
  `sendWithAck(packet, timeout)` an `AcknowledgeablePacket`, `sendWithAck(packet, targetId,
  timeout)` a `TargetableAcknowledgeablePacket`: a wrong call no longer compiles. `send(Packet)`
  throws an `UnsupportedOperationException` naming the right method for a targetable or
  acknowledgeable packet, and `sendTo` for a targetable acknowledgeable one, exactly as the
  default methods of the interfaces already did.
- **A targetable packet is never broadcast, with or without ACK.**
  `TargetableAcknowledgeablePacket` used to inherit the broadcast `sendWithAck()` and
  `sendWithAck(timeoutMs)` of `AcknowledgeablePacket`; both now throw an
  `UnsupportedOperationException`, and so does `Conduit.sendWithAck(packet, timeoutMs)` for such
  a packet. Use `sendWithAck(targetId)` / `sendWithAck(packet, targetId, timeoutMs)`.
- `AckResponse.success(packetId...)`, `failure(packetId...)` and `error(...)` are removed: use
  `AckResponse.ok()`, `ok(message)`, `fail(message)` (the id was ignored anyway: Conduit sets the
  id of the request answered).
- `RabbitMQConfig.of(host, port)` is removed: its `guest/guest` credentials are only accepted
  from localhost by RabbitMQ. Use `localhost()` or `of(host, port, username, password)`.
- `HandlerRegistry.hasHandler` and `PacketRegistry.isChannelUsed` are removed (unused, and
  unreachable from a `Conduit`).

- **Handlers no longer run on the transport thread by default.** The default `handlerExecutor`
  is a single daemon thread owned by the instance (`conduit-handler-<name>`), stopped by
  `shutdown()`. Handlers still run one at a time in order of reception, now with every transport
  (RabbitMQ used to call them concurrently from its pool), and a handler can block, even on
  `sendWithAck(...).join()`, without stalling reception: on Redis that used to freeze all
  reception until the ACK timed out. `handlerExecutor(Runnable::run)` restores the old behaviour.
- **A broadcast is no longer NACKed by instances that cannot handle it.** An unknown type, a
  missing handler, an undecodable payload or a refused executor is NACKed only on a unicast. On a
  broadcast with ACK, the first answer wins, and an instance without handler used to answer
  "No handler registered" before the instance that did the work.
- **`sendTo` to an instance that is not running fails with `NoRouteException`** (new, in
  `fr.traqueur.conduit.transport`), on every transport, instead of succeeding silently; so does
  `sendWithAck(packet, targetId, ...)`, at once instead of after its timeout. Redis reads the
  receiver count of `PUBLISH`; RabbitMQ publishes unicasts `mandatory`.
- **The ACK callback is never null.** It does nothing when the sender asked for no ACK.
- **Nothing after `shutdown()`.** Sending fails, and packets still delivered are dropped instead
  of reaching handlers. A RabbitMQ transport on a provided connection no longer publishes after
  `close()`.

### Fixed

- RabbitMQ: `close()` during an outage now closes an owned connection (`abort()`), which stops
  its automatic recovery. It used to reconnect later and deliver to handlers of a closed
  application, leaking threads and the plugin's classloader.
- RabbitMQ: `broadcast`/`sendTo` no longer block the caller. Publishing (exchange declaration,
  channel opening, `basicPublish` under broker flow control) runs on a thread of the transport,
  in order.
- Redis: a failed `connect()` closes what it opened, so retrying no longer leaks client resources
  and their threads.
- `start()` whose subscriptions fail closes the transport and leaves the instance stopped, so it
  can be retried. A channel whose subscription failed is subscribed again by registering the type
  again (it used to keep the failed future forever).
- Undecodable payloads are logged at most once per sender per minute, like refusals.
- `GzipCompressor` refuses a payload that decompresses past 16 MiB by default (configurable), so
  a small hostile payload cannot expand into gigabytes.

### Added

- **NATS transport** (`conduit-nats`, jnats 2.27.0): `NatsTransport` from a `NatsConfig`, jnats
  `Options` or a provided `Connection` (never closed), with a channel prefix. Publishes are
  confirmed by a round trip and fail on a permission violation (`NatsPermissionException`); a
  unicast is a request answered on arrival, so one without recipient fails with
  `NoRouteException`. It runs the shared suite, and is in the BOM.
- `AckResponse.ok()`, `ok(String)`, `fail(String)`.
- The `Transport` Javadoc states the threading and close contract.
- A warning when a `RabbitMQConfig` uses `guest` on a host other than localhost.

### Build

- `commons-compress` removed (never used).
- Testcontainers aligned on 2.0.2 (`testcontainers-junit-jupiter`, `testcontainers-rabbitmq`).
- `examples/` is compiled by `check`.

## 2.0.0 — 2026-10-22

A major version: the wire format, the `Transport` interface and several signatures change, with
no compatibility layer. **Every instance on a bus must move to 2.0.0 together** (a 1.x and a 2.x
instance cannot read each other's envelopes).

### Added

- **Explicit wire names.** `@PacketMeta(wire = "shop.rotation.v1")` and
  `registerPacket(String wireName, Class)`. Without one, the class simple name is used.
  A wire name already used by another class is refused with an `IllegalStateException` naming
  both classes; so is a class registered under a second name. Registering the same class again
  does nothing. `ConduitBuilder.requireWireNames()` refuses any type without an explicit name.
  `@PacketMeta.channel` is now optional (empty means the default channel).
- **Hot registration.** `registerPacket` after `start()` subscribes the type's channel (broadcast
  and unicast) right away. `unregisterPacket(Class)` removes the type and its handler, and
  unsubscribes the channel once no registered type uses it. Channels are reference-counted, and
  the default channel is never unsubscribed. `unregisterHandler(Class)` is exposed. Both
  `registerPacket` and `unregisterPacket` return a `CompletableFuture<Void>` that completes once
  the subscription change is in effect. All of this is safe under concurrent reception.
- **Handler executor.** `ConduitBuilder.handlerExecutor(Executor)`: every handler runs on it, while
  decoding stays on the transport thread. A refused task drops the packet: it is logged, counted
  in `handlerFailures`, and NACKed if it required an ACK. Order is kept with a single-threaded
  executor. The default is still the transport thread.
- **In-memory transport.** `fr.traqueur.conduit.memory.InMemoryBus` in `conduit-core`, with no
  dependency. Every `bus.transport()` sees the others with Redis semantics: broadcast, unicast,
  ACKs, custom channels, prefix. Delivery is synchronous by default (the handler has run and the
  ACK is in when `send` returns); `InMemoryBus.async()` delivers in order on a background thread.
  Failure simulation: `disconnect(t)`/`reconnect(t)`, `dropNext(n)`, `dropAcks(n)`. The whole
  shared integration suite runs on both modes, as well as on Redis and RabbitMQ.
- **Signed envelopes.** `ConduitBuilder.signer(EnvelopeSigner)`, `.verifier(EnvelopeVerifier)`,
  `.maxClockSkew(Duration)` (default 30 s) and `.clock(Clock)`. `HmacSigner` and `HmacVerifier`
  provide HMAC-SHA256 from `javax.crypto`; `EnvelopeVerifier.and(EnvelopePolicy)` adds the
  application's rules. Once a verifier is configured, an envelope is refused if it is unsigned,
  badly signed, outside the clock skew, a replay, built for another channel, prefix or target, or
  refused by the policy. A refused envelope is counted, gets no NACK, and is logged at most once
  per sender per minute. ACK responses are signed and verified too. See
  [docs/envelope.md](docs/envelope.md).
- **Metrics.** `conduit.metrics()`: `sent`, `received`, `sendFailures`, `handlerFailures`,
  `refused`, `ackTimeouts`, `unknownType`, plus `byWire()` per registered wire name. They are
  `LongAdder`s, read without locking, and pull in no dependency.
- **Unregistered instances.** `ConduitBuilder.unregistered()` keeps an instance out of the static
  registry: it is never the default and never found by name.
- **RabbitMQ.** New constructors `RabbitMQTransport(ConnectionFactory)` and
  `RabbitMQTransport(Connection)`, and `RabbitMQTransport.builder()` with `config`,
  `connectionFactory`, `connection` and `channelPrefix`. A provided connection is never closed by
  the transport; only its own channels and queues are. The prefix starts every exchange and queue
  name, so one RabbitMQ permission regex (`^prefix:.*`) confines a user to one environment.
  Publishing uses publisher confirms: the future completes on the broker's confirmation, and fails
  on a nack, a refused permission (`ACCESS_REFUSED`) or a closed channel.
  Each subscription has its own channel, and declarations run on a short-lived one, so a refusal
  never closes the other subscriptions. A closed publish channel is reopened.
  `RabbitMQConfig.toString()` hides the password.
- **Redis.** New constructors `RedisTransport(RedisURI)` and `RedisTransport(RedisClient)`, and
  `RedisTransport.builder()` with `config`, `uri`, `client` and `channelPrefix`. A provided client,
  and its `ClientResources`, is never closed by the transport. `channelPrefix` applies to every
  channel (broadcast, unicast, ACK) and is signed. `RedisConfig` gains `username` (ACL) and
  `timeout`, and a builder.
- `Conduit.instanceId()`, `defaultChannel()`, `transport()` and `isStarted()`.

### Changed

- `send`, `sendTo`, `Packet.send()` and `TargetablePacket.sendTo()` return
  `CompletableFuture<Void>`. The future completes once the transport published, and fails on an
  unregistered type, a serialization error, a disconnected transport or a refusal by the backend
  (including Redis ACL `NOPERM`). Failures are no longer only logged.
- `Transport` is redesigned around futures and opaque bytes. `broadcast` and `sendTo` return
  `CompletableFuture<Void>`. `subscribe*` and `unsubscribe*` return futures, and
  `unsubscribeUnicast` and `channelPrefix()` are new. `broadcastWithAck`, `sendToWithAck` and
  `sendAckResponse` are gone: ACK routing now lives in `Conduit`, which works the same way on
  every transport.
- **ACKs** travel on one reply channel per instance, `<defaultChannel>:ack`, subscribed once at
  start, instead of a temporary subscription (Redis) or reply queue (RabbitMQ) per request.
  Measured on Redis 7, request plus ACK round-trip: sequential 1025 → ~895 µs; 2000 concurrent
  requests 585 → ~250 ms. That channel name is reserved.
- `start()` returns once every subscription is active (no more sleeping before the first send).
  It throws if called twice or after `shutdown()`.
- `shutdown()` fails pending ACK futures instead of letting them time out.
- A packet of an unknown or removed type is logged once at `debug` (it used to be logged at
  `error` every time) and NACKed when it asks for an ACK (it used to time out).
- A handler's exception reaches the requester as a failed ACK carrying its message, and is counted.
- Two instances under the same registry name are refused (the second used to replace the first
  silently).
- `RedisTransport` routes every message through a single listener. Unsubscribing removes the
  route; the per-subscription listeners used to accumulate.
- `RabbitMQTransport.unsubscribe` works for broadcast channels too, and an exchange declaration
  that fails is retried instead of being cached. Broadcast queues are now named
  (`<prefix>conduit.sub.<channel>.<random>`) instead of server-named.
- Lettuce 7.2.0 → 7.8.0.

### Removed

- The 1.x envelope format and `PacketEnvelope`'s metadata map, `toBytes()` and `fromBytes()`
  (replaced by `encode(signer)` and `decode(bytes)`).
- `RedisConfig`'s positional constructors other than the canonical one, and `RedisConfig.of(host,
  port, password[, ssl[, verifyPeer]])`. Use `RedisConfig.builder(host, port)`.
- `RedisConfig.toUri()`, which put the password in clear in a string.
- `RedisAckListener` and `RedisMessageListener`.

### Migrating from 1.3.0

| 1.3.0                                                  | 2.0.0                                                                  |
|--------------------------------------------------------|------------------------------------------------------------------------|
| `new RedisConfig(host, port, password, db)`            | `RedisConfig.builder(host, port).password(password).database(db).build()` |
| `RedisConfig.of(host, port, password, true)`           | `RedisConfig.builder(host, port).password(password).ssl().build()`     |
| `conduit.send(packet);` (void)                         | unchanged in source; the returned future can now be checked             |
| custom `Transport`                                     | implement the new interface; drop all ACK logic                        |
| `Thread.sleep(...)` after `start()`                    | not needed                                                             |
| `BaseConduitIntegrationTest.setupConduitInstances()`   | `newTransport(String channelPrefix)` (one fresh transport on the shared backend) |
| RabbitMQ exchanges `conduit.broadcast.<ch>`            | unchanged without prefix; `<prefix>conduit.broadcast.<ch>` with one     |
