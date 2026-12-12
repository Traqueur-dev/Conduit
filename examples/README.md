# Examples

One program per pattern, each checking its own outcome: the build runs them all against Redis and
RabbitMQ in containers (`./gradlew examplesTest`, part of `check`).

```bash
./gradlew runExample -Pexample=basic.UnicastExample
```

What each example shows, how to point them at your brokers, and what to check when a packet does
not arrive: [Getting started](../docs/getting-started.md#the-examples).
