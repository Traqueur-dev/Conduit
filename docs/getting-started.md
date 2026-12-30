# Getting started

Two instances of an application talking through Redis, in a few minutes. Then the examples, which
go further, and what to check when a packet does not arrive.

## 1. Add Conduit

Java 21 or later. Pick a transport: `conduit-redis`, `conduit-rabbitmq` or `conduit-nats`; it
brings the core with it.

**Gradle (Kotlin DSL):**

```kotlin
dependencies {
    implementation(platform("dev.traqueur.conduit:conduit-bom:4.0.0"))
    implementation("dev.traqueur.conduit:conduit-redis")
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

## 2. Start Redis

```bash
docker run -d -p 6379:6379 redis:7-alpine
```

## 3. Write the application

A packet is a record. Every instance registers the packet types it uses, and a handler for those
it receives:

```java
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;

public class QuickStart {

    public record HelloPacket(String from, String text) implements BroadcastPacket {}

    public static void main(String[] args) throws Exception {
        String id = args[0];
        Conduit conduit = Conduit.builder()
                .transport(new RedisTransport(RedisConfig.localhost()))
                .instanceId(id)
                .build();

        conduit.registerPacket(HelloPacket.class);
        conduit.registerHandler(HelloPacket.class, hello ->
                System.out.println(hello.from() + " says: " + hello.text()));
        conduit.start();

        new HelloPacket(id, "Hello!").send().join();
        System.out.println(id + " is up. Press Enter to stop.");
        System.in.read();
        conduit.shutdown();
    }
}
```

`start()` returns once the instance listens, so it can send right away. `send()` broadcasts
through the default instance (the first one built) and returns a future that completes once Redis
accepted the packet.

## 4. Run two instances

In a first terminal, run `QuickStart lobby-1`; in a second, `QuickStart lobby-2`. The first one
prints:

```
lobby-1 is up. Press Enter to stop.
lobby-2 says: Hello!
```

The second prints only its own line: an instance never receives its own broadcasts, and
`lobby-1` said hello before `lobby-2` listened. Conduit does not keep packets for instances that
are not there yet.

Without a logging backend, SLF4J first prints `No SLF4J providers were found`: add one, such as
`org.slf4j:slf4j-simple`, to see what Conduit logs.

## The examples

[examples/](../examples) holds one program per pattern. Each one checks its outcome and throws if
it did not happen; the build runs them all against Redis and RabbitMQ in containers, so they work
with the version they come with.

| Example                                                                        | Shows                                                                                         |
|--------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|
| [SimpleBroadcastExample](../examples/basic/SimpleBroadcastExample.java)        | a broadcast, received by every other instance                                                 |
| [UnicastExample](../examples/basic/UnicastExample.java)                        | a `TargetablePacket` sent to one instance by its id                                           |
| [AcknowledgmentExample](../examples/basic/AcknowledgmentExample.java)          | a typed reply with `reply.ok(...)`, and a refusal with `reply.fail(...)`                      |
| [CustomChannelExample](../examples/basic/CustomChannelExample.java)            | `@PacketMeta(channel = ...)`, and the order of packets on one channel                         |
| [CompressionExample](../examples/advanced/CompressionExample.java)             | `GzipCompressor`, and `maxEnvelopeBytes` refusing a packet that only fits compressed          |
| [PubSubPatternExample](../examples/advanced/PubSubPatternExample.java)         | services that register only the types they handle, so they only listen to their channels      |
| [LoadBalancingExample](../examples/advanced/LoadBalancingExample.java)         | a coordinator spreading tasks over workers with `sendWithAck(packet, workerId, timeout)`      |
| [MultiTransportExample](../examples/advanced/MultiTransportExample.java)       | one application on a Redis network and a RabbitMQ network, with named instances               |

To run one from a clone of the repository, with Redis on `localhost:6379` (and RabbitMQ on
`localhost:5672` for `MultiTransportExample`):

```bash
./gradlew runExample -Pexample=basic.UnicastExample
```

Elsewhere, say where the brokers are: `REDIS_HOST`, `REDIS_PORT`, `RABBITMQ_HOST`,
`RABBITMQ_PORT` (as environment variables or system properties).

```bash
docker run -d -p 5672:5672 rabbitmq:4.4-alpine
```

The examples run several instances in one JVM to fit in one file. In production, each instance is
its own process, and the code is the same.

## A packet does not arrive?

- **The receiver did not register the type.** An instance listens to the channel of every type
  it registered, and decodes only the types it knows: register the type on both sides.
- **The receiver has the same instance id.** An instance ignores the broadcasts sent under its
  own id, so two instances sharing an id do not hear each other. Leave the id out for a random
  one, or give each instance its own.
- **The receiver was not started yet.** Packets are not kept: a broadcast sent before `start()`
  returned on the receiver is lost, and a unicast to an instance that does not listen fails with
  a `NoRouteException`.
- **The instances are not configured alike.** They must share the transport and its channel
  prefix, the default channel, the serializer and the compressor. A packet that cannot be decoded
  is refused: it is logged and counted in `metrics().refused()`.
- **It is over `maxEnvelopeBytes`** (1 MiB by default). The sender's future fails with the
  encoded size; see [Limits](limits-and-metrics.md).
- **The handler throws.** The exception is logged and counted in `metrics().handlerFailures()`.

`conduit.metrics()` counts what each instance sent, received, refused and rejected, by packet
type: it is the first place to look.
