# Conduit documentation

- [Getting started](getting-started.md): two instances talking in a few minutes, the examples,
  and what to check when a packet does not arrive
- [Packets](packets.md): defining and sending packets, which method for which packet, channels,
  wire names
- [Replies](replies.md): typed replies, the two handler shapes, why a reply may not come
- [Instances and handlers](instances.md): building, starting and stopping an instance, the default
  instance, types added at runtime, the threads of handlers and futures
- [Brokers](brokers.md): connecting to Redis, RabbitMQ and NATS, prefixes for shared brokers
- [TLS](tls.md): TLS on each broker, with a public or a private CA
- [Guarantees](guarantees.md): delivery, order, replies, broker outages and threads, each one tested
- [Limits and metrics](limits-and-metrics.md): oversized packets, floods, counters
- [Signed envelopes](signing.md): HMAC signatures, replays, a policy per key
- [Serialization](serialization.md): supported types, your own types, evolving a packet,
  another format, compression
- [Testing](testing.md): an in-memory bus for your tests
- [Minecraft networks](minecraft.md): a Paper/Folia plugin and a Velocity plugin, built and run
  as written
- [Java modules](modules.md): using Conduit in a modular application
- [Envelope format](envelope.md): the bytes on the wire and the order of the checks
- [Writing a transport](custom-transport.md): another broker, checked by `conduit-transport-tck`

The [Javadoc](https://javadoc.io/doc/dev.traqueur.conduit/conduit-core) is the complete reference;
[MIGRATING.md](../MIGRATING.md) lists the changes of 4.0 and 5.0.
