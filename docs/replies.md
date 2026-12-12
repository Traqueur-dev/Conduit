# Replies

A packet that asks for an answer: the reply type, the two handler shapes, and why a reply may not come. Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java) against a real broker.


An acknowledgeable packet declares the type of its reply; `Void` makes it a plain
acknowledgment:

```java
public record PlayerInfo(String name, int level) {}
public record GetPlayer(String name) implements TargetableAcknowledgeablePacket<PlayerInfo> {}
public record ReloadConfig(String file) implements AcknowledgeablePacket<Void> {}

// Both sides register the types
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
conduit.sendWithAck(new GetPlayer("Steve"), "lobby-1", Duration.ofSeconds(2))
    .thenAccept(info -> System.out.println(info.name() + " is level " + info.level()));
conduit.sendWithAck(new ReloadConfig("server.properties"), Duration.ofSeconds(5))
    .thenRun(() -> System.out.println("Reloaded"));
```

The reply type is read from the `implements` clause: a record, a `String`, a
`List<PlayerInfo>`... anything the serializer handles. A packet that implements
`AcknowledgeablePacket` without a type argument is refused when it is registered. `reply` may be
called later, from any thread; only the first call counts, and a handler that never calls it lets
the request time out.

When there is no reply, the future fails with an `AckException` whose `reason()` says why:

| Reason           | When                                                                 |
|------------------|----------------------------------------------------------------------|
| `REFUSED`        | the handler called `reply.fail(reason)`; the text is in `refusal()`  |
| `HANDLER_FAILED` | the handler threw; the exception stays in the receiver's log         |
| `NO_HANDLER`     | the receiver knows the type but has no handler for it                |
| `UNKNOWN_TYPE`   | the receiver does not know the type                                  |
| `CANNOT_DECODE`  | the receiver could not decode the packet                             |
| `REJECTED`       | the receiver is overloaded ([Limits](limits-and-metrics.md#limits)) |
| `INVALID_REPLY`  | the sender could not decode the reply                                |

A timeout fails the future with a `TimeoutException`. A zero or negative timeout throws an
`IllegalArgumentException` before anything is sent.

A broadcast with ACK completes with the first answer, and only instances whose handler ran
answer it: an instance that does not know the type, has no handler, or cannot decode the packet
stays silent. A unicast to such an instance is answered with the reason, and a unicast to an
instance that is not running fails at once with a `NoRouteException`.

`whenComplete` and `exceptionally` on the future that `sendWithAck` returns receive the
`AckException` itself; a later stage receives it wrapped in a `CompletionException`.
