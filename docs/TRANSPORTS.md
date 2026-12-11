# Writing a transport

Conduit ships transports for Redis, RabbitMQ, NATS and an in-memory bus. Another backend plugs in
by implementing `fr.traqueur.conduit.transport.Transport`, and `conduit-transport-tck` checks that
it behaves like the others.

## What a transport does

A transport only moves opaque bytes on named channels. Envelopes, acknowledgments, signatures,
limits and dispatch all live in `Conduit`. The `Transport` Javadoc is the contract; in short:

- **`broadcast(channel, data)`** reaches every instance subscribed to the channel with
  `subscribe`. `sendTo(channel, targetId, data)` reaches the single instance subscribed with
  `subscribeUnicast(channel, targetId, ...)`, and fails with a `NoRouteException` when there is
  none.
- **The returned futures** complete once the backend accepted the message and fail when it did
  not. They never block the caller on network I/O: `send` is called from application threads, a
  game server's main thread for example.
- **Channel names are logical.** A transport with a `channelPrefix()` applies it to every
  physical name, in both directions, so that environments sharing a backend never see each other.
- **Handlers** are called on the transport's own threads, must not break its delivery loop when
  they throw, and receive the logical channel name.
- **After `close()`**, `isConnected()` is false and nothing is published, even on a client the
  application provided; `connect()` may be called again.

## Checking it with the TCK

Add the suite to the tests:

**Gradle (Kotlin DSL):**
```kotlin
dependencies {
    testImplementation(platform("dev.traqueur.conduit:conduit-bom:4.0.0"))
    testImplementation("dev.traqueur.conduit:conduit-transport-tck")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.1")
}

tasks.test {
    useJUnitPlatform()
}
```

**Maven:**
```xml
<dependency>
  <groupId>dev.traqueur.conduit</groupId>
  <artifactId>conduit-transport-tck</artifactId>
  <version>4.0.0</version>
  <scope>test</scope>
</dependency>
```

Then extend `TransportTck` and say how to make a transport on a backend shared by the test class:

```java
class MyTransportTckTest extends TransportTck {

    static final MyServer server = MyServer.start();

    @Override
    protected Transport newTransport(String channelPrefix) {
        return MyTransport.builder().server(server).channelPrefix(channelPrefix).build();
    }
}
```

JUnit runs the inherited tests, 47 in 4.0.0: broadcast and unicast, acknowledgments and typed
replies, custom channels and prefixes, ordering, a unicast without recipient, a disconnected
transport, size and queue limits, signed envelopes and replays. Every instance a test builds talks
through a fresh transport from `newTransport`, on that same backend.

Two methods can be overridden:

- `settle()`: how long to wait before asserting that something did not arrive; half a second by
  default.
- `builder(instanceId, channelPrefix)`: the builder of every instance, to set a handler executor
  for example.

The suite brings JUnit Jupiter with it. For a real server, start it once for the class, with
[Testcontainers](https://testcontainers.com/) for example, as Conduit's own transport tests do.
