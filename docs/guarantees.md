# Guarantees

What Conduit promises, and what it does not, on Redis, RabbitMQ and NATS. Every statement below is
a test run against real brokers (Redis 7, RabbitMQ 4.4, NATS 2.15) by every build:
[`GuaranteesSuite`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/GuaranteesSuite.java)
(named below by its methods), or the [transport TCK](custom-transport.md) where noted. The three brokers
behave alike, except where a table says otherwise.

## In short

- **At most once.** A packet is delivered once, or not at all. Nothing is stored, retried or
  redelivered: not by Redis Pub/Sub, not by RabbitMQ, not by NATS Core, as Conduit uses them.
- **In order, per sender and channel.** Packets one instance sends on one channel are handled in
  the order sent, by the default handler executor.
- **Failures are visible to the sender** when the sender can know: no broker, no recipient for a
  unicast, no answer to a request. A broadcast that nobody receives is not an error.

If a packet must survive a receiver that is down, or be processed at least once, Conduit is not
the tool: use a durable queue (RabbitMQ queues, Redis Streams, NATS JetStream) directly.

## Sending

| Statement | Verified by |
|---|---|
| `send()` completes once the broker accepted the packet, even when nobody listens. It means "published", not "delivered". | `sendWithoutReceiver` |
| A broadcast sent while the receiver is down is lost: when the receiver starts again, it gets only what is sent after. | `broadcastWhileReceiverDownIsLost` |
| A unicast to an instance that does not listen fails at once with `NoRouteException: No instance 'nobody' listens on channel 'conduit:packets'`. | `unicastToAbsentInstance`; TCK `unicastWithoutRecipientFails` |
| 2,000 broadcasts sent back to back by one instance on one channel are handled in the order sent. Conduit promises no order between different senders or channels, and with a handler executor that runs several handlers at once, the order is that executor's. | `orderFromOneSender`; TCK `handlersRunOnExecutorInOrder` |
| A packet over `maxEnvelopeBytes` (1 MiB by default) is not sent: the future fails with its size. | TCK `oversizedPacketIsNotSent` |

## Receiving

| Statement | Verified by |
|---|---|
| A handler that throws is not called again for that packet: it is logged and counted in `handlerFailures()`, and an ACK request is answered `HANDLER_FAILED`. | `failedHandlerIsNotRetried`; TCK `handlerThrowingOnExecutorIsNacked` |
| Beyond `maxPendingHandlers` packets waiting for their handler (10,000 by default), a packet is rejected: counted in `rejected()`, and NACKed with `REJECTED`. Nothing blocks the sender: there is no backpressure across the network. | TCK `fullHandlerQueueRejects` |

## Replies

| Statement | Verified by |
|---|---|
| When the timeout of `sendWithAck` expires, the future fails with a `TimeoutException`, and `ackTimeouts()` counts it. The handler is not stopped: it runs to its end, and its late reply is dropped. A sender that tries again may run the handler twice: make such handlers idempotent. | `ackTimeoutDoesNotCancelTheHandler` |
| A `sendWithAck` broadcast completes with the first answer; the others are dropped. Instances that know the type but have no handler do not answer first. | `broadcastAckTakesTheFirstAnswer`; TCK `broadcastAckIsAnsweredByTheInstanceThatHandlesIt` |
| A handler's first `reply.ok` or `reply.fail` counts; later calls, or an exception after replying, change nothing. | TCK `onlyTheFirstAnswerCounts` |

## Broker outages

| Statement | Verified by |
|---|---|
| While the broker is down, `send` fails at once (in under a second; 0 to 1 ms measured) with `IllegalStateException: Transport redis is not connected` (`rabbitmq`, `nats`). Nothing is buffered to be sent later. | `brokerRestart` |
| When the broker is back, every instance reconnects and subscribes again by itself; delivery resumed about 0.5 to 1.2 s (Redis), 2.2 s (NATS) and 5 s (RabbitMQ, which retries every 5 s) after the broker started. Packets sent during the outage are lost. | `brokerRestart` |
| A broker that freezes without closing the connection is not seen as down: `send()` still returns at once, and its future waits for the broker. Once the broker answers again, the future completes and the packet is delivered. | `frozenBroker` |

How long the future of a send waits on a frozen broker depends on the transport. These were
measured by freezing the broker for 75 s (`./gradlew :guarantees-test:test -Pguarantees.long=true`,
`frozenBrokerBound`):

| Transport | The future of `send` |
|---|---|
| Redis | fails after 60 s with `RedisCommandTimeoutException` (Lettuce's command timeout: `RedisConfig.Builder.timeout`) |
| NATS | fails after 10 s with a `TimeoutException` (the transport's timeout: `NatsConfig.withTimeout`) |
| RabbitMQ | still waits after 75 s: nothing bounds it. Use `orTimeout` on the future if the caller must not wait. |

## Threads

| Statement | Verified by |
|---|---|
| Handlers run on the handler executor: by default, one thread per instance, `conduit-handler-<instance id>`, one packet at a time. | `threads`; TCK `handlersRunOnExecutorInOrder` |
| The futures of `send`, `sendTo` and `sendWithAck` complete on a thread of the transport (observed: `lettuce-nioEventLoop-*` on Redis; `AMQP Connection ...` and `pool-*` threads of the RabbitMQ client; jnats threads named `conduit:*`). A callback attached with `thenAccept` usually runs there (or on a thread that waits on the future with `get()`): never block in it, or choose its thread with `thenAcceptAsync(..., executor)`. | `threads` |

See [minecraft.md](minecraft.md) to bring callbacks back to a game server's thread.

## Running the checks

```bash
./gradlew :guarantees-test:test                            # about a minute, Docker needed
./gradlew :guarantees-test:test -Pguarantees.long=true     # adds the 75 s freezes
```

The measured times (reconnection, freeze) are printed by the tests and vary from one machine to
the next; the statements themselves are asserted.
