# Limits and metrics

What protects an instance from oversized packets and floods, and what it counts. Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java) against a real broker.

## Limits

```java
Conduit.builder()
    .transport(transport)
    .maxEnvelopeBytes(256 * 1024)  // default: 1 MiB
    .maxPendingHandlers(1_000)     // default: 10,000
    .build();
```

- **`maxEnvelopeBytes`**: the largest envelope (header, signature and compressed payload) an
  instance sends or reads. A larger packet is not sent: the future fails with an
  `IllegalArgumentException` ("Packet 'Chat' is 2138 bytes once encoded, over maxEnvelopeBytes
  (1024)", for a `Chat` of 2,000 characters). A larger envelope received is refused before it is decoded. A reply that would be
  larger is answered with `HANDLER_FAILED`. The default, 1 MiB, is also the default limit of a
  NATS server. Give every instance of a bus the same limit.
- **`maxPendingHandlers`**: how many received packets may wait for their handler, on any
  executor. Beyond, a packet is rejected instead of queued: dropped, counted in `rejected()`,
  logged at most once a minute per sender, and answered with `REJECTED` if it was sent to this
  instance with an ACK request. Reception never blocks the transport, so a slow handler or a
  flood cannot freeze an instance or exhaust its memory. `metrics().pendingHandlers()` tells how
  many packets wait now.

`Integer.MAX_VALUE` removes a limit.


## Metrics

```java
ConduitMetrics m = conduit.metrics();
m.sent(); m.received(); m.sendFailures(); m.handlerFailures();
m.rejected(); m.refused(); m.ackTimeouts(); m.unknownType();
m.pendingHandlers(); // packets waiting for their handler, now
m.byWire();          // Map<String, Counts>, per registered wire name
```
