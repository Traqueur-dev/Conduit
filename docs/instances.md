# Instances and handlers

Building an instance, starting and stopping it, the default instance, types that come and go at runtime, and the threads handlers and futures run on. Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java) against a real broker.

## Instances

```java
Conduit conduit = Conduit.builder()
    .transport(new RedisTransport(RedisConfig.localhost()))
    .instanceId("lobby-1")        // default: a random UUID
    .build();
// register types and handlers, then
conduit.start();
// ...
conduit.shutdown();
```

`start()` returns once the instance's subscriptions are active. If it fails, the transport is
closed again and `start()` can be retried. After `shutdown()`, sending fails.

The first instance built becomes the default one, used by the packets' default methods
(`packet.send()`) and returned by `Conduit.getInstance()`. Every instance can be found by its
name with `Conduit.getInstance(name)`: the one given with `.name(...)`, or else its instance id.
A second instance with the same name in one JVM is refused:
`IllegalStateException: A Conduit instance named 'lobby-1' already exists`.

`Conduit.builder()...unregistered().build()` creates an instance that is never the default and
never found by `getInstance`. Use it when several libraries in one JVM each embed Conduit, and
send through the instance (`conduit.send`, `sendTo`, `sendWithAck`). It is the safe choice for a
Minecraft plugin: the default instance is global to the classloader, so with Conduit shared
between plugins, `packet.send()` would go through whichever plugin built its instance first.

The builder starts with `transport(...)`: nothing else is available before it. `name(...)` and
`unregistered()` exclude each other: once one is called, neither is offered any more. A method that
completes a builder in either state takes a `ConduitOptions<?>`.

## Registering and removing at runtime

Types and handlers can come and go after `start()`: a module enabled on a running server works.

```java
conduit.registerPacket(ShopRotation.class).join(); // subscribes "shop" if needed
conduit.registerHandler(ShopRotation.class, rotation -> refresh(rotation.shopId()));
// ...
conduit.unregisterPacket(ShopRotation.class);       // removes the type and its handler;
                                                    // unsubscribes "shop" once unused
```

A packet of a removed type is handled as an unknown type: it is logged once at debug level, and
answered with `UNKNOWN_TYPE` if it was sent to this instance with an ACK request. If a channel's
subscription fails (the broker is reconnecting), the future of `registerPacket` fails; registering
the type again retries it.


## Handlers and threads

```java
Conduit.builder()
    .transport(transport)
    .handlerExecutor(mainThreadExecutor) // default: one thread owned by the instance
    .build();
```

Every handler runs on that executor; decoding stays on the transport thread. By default it is a
single thread owned by the instance and stopped by `shutdown()`: handlers run one at a time, in
order of reception, and a handler may block (even on `sendWithAck(...).join()`) without stalling
reception. Pass the server's main-thread executor to touch the game from handlers.
`Runnable::run` runs handlers on the transport thread: fastest, but a blocking handler then
stalls all reception. A task the executor refuses (`execute` throws, whatever the exception)
drops the packet: it is logged, counted in `rejected()`, and answered with `REJECTED` if it was
sent to this instance with an ACK request.

A handler that throws is logged and counted in `handlerFailures()`; the packet is not delivered
again. For an acknowledgeable packet, the sender gets `HANDLER_FAILED`, without the exception's
message. To send a reason back, refuse with `reply.fail(reason)`: it is the only text a receiver
sends to the sender.

The futures of `send*` complete on a thread of the transport, not your application's: continue
with `thenAcceptAsync(callback, mainThreadExecutor)` before touching state that belongs to
another thread. [Guarantees](guarantees.md#threads) names those threads.


## How a packet travels

**Sending:**

1. `conduit.send(packet)` (or `packet.send()`) fails at once if the instance is shut down.
2. The packet is serialized (JSON by default), then compressed if a compressor is set.
3. It is wrapped in an envelope: id, timestamp, sender, channel, target, wire name, and a
   signature if a signer is set ([the envelope format](envelope.md)).
4. The transport publishes the envelope; the future completes once the broker accepted it.

**Receiving:**

1. The transport receives the bytes on a channel the instance subscribed to.
2. The instance decodes the envelope and ignores its own broadcasts.
3. It checks the target, then, with a verifier, the signature, the clock skew and replays.
4. It looks the wire name up and deserializes the payload.
5. The handler runs on the handler executor.
6. If the sender asked for an ACK, the answer goes to the sender's reply channel
   (`<defaultChannel>:ack`, subscribed once at start). For a broadcast, only instances whose
   handler ran answer.
