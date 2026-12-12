# Brokers

Connecting each transport: hosts, credentials, an existing client, and a prefix to share one broker between environments. TLS has [its own page](tls.md). Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java) against Redis, RabbitMQ and NATS; host names such as `redis.example.com` are replaced there by the test's brokers.


## Redis

```java
// Localhost, port 6379
RedisConfig config = RedisConfig.localhost();

// Another host
RedisConfig config = RedisConfig.of("redis.example.com", 6379);

// ACL user, database, TLS (docs/tls.md), command timeout
RedisConfig config = RedisConfig.builder("redis.example.com", 6380)
    .credentials("lobby", "password")
    .database(0)
    .ssl()
    .timeout(Duration.ofSeconds(2))
    .build();

RedisTransport transport = new RedisTransport(config);

// Or from a Lettuce URI (anything RedisConfig does not cover)
RedisTransport transport = new RedisTransport(RedisURI.create("rediss://lobby:pw@redis.example.com:6380/0"));

// Or on the application's own client, which the transport never closes,
// with every channel prefixed so environments sharing one Redis do not see each other
RedisTransport transport = RedisTransport.builder()
    .client(applicationRedisClient)
    .channelPrefix("prod:")
    .build();
```

The transport opens two connections, one to publish and one to subscribe. A refused publication
(Redis down, ACL `NOPERM`...) fails the future returned by `send`.

## RabbitMQ

```java
// Localhost, guest/guest
RabbitMQConfig config = RabbitMQConfig.localhost();

// Another host: RabbitMQ only accepts guest/guest from localhost
RabbitMQConfig config = RabbitMQConfig.of("rabbitmq.example.com", 5672, "lobby", "password");

// With a virtual host
RabbitMQConfig config = new RabbitMQConfig("rabbitmq.example.com", 5672, "lobby", "password", "/");

RabbitMQTransport transport = new RabbitMQTransport(config);

// Or from a ConnectionFactory (TLS: docs/tls.md, timeouts, credentials provider...)
RabbitMQTransport transport = new RabbitMQTransport(connectionFactory);

// Or on the application's own connection, which the transport never closes,
// with every exchange and queue prefixed so environments sharing one broker do not see each other
RabbitMQTransport transport = RabbitMQTransport.builder()
    .connection(applicationConnection)
    .channelPrefix("prod:")
    .build();
```

Broadcasts go through fanout exchanges, unicasts through direct exchanges. Publishing uses
publisher confirms on a thread of the transport, so `send` never blocks the caller. A refused
publication (nack, `ACCESS_REFUSED`, closed channel) fails the future returned by `send`. A
RabbitMQ user confined to one prefix (`set_permissions ... "^prod:.*" "^prod:.*" "^prod:.*"`)
cannot touch another environment.

## NATS

```java
// Localhost, port 4222
NatsConfig config = NatsConfig.localhost();

// With authentication, and how long a publish waits for the server (default 10 seconds)
NatsConfig config = NatsConfig.of("nats.example.com", 4222, "lobby", "password")
    .withTimeout(Duration.ofSeconds(5));

NatsTransport transport = new NatsTransport(config);

// Or from jnats Options (TLS: docs/tls.md, NKeys, credentials file, cluster...)
NatsTransport transport = new NatsTransport(options);

// Or on the application's own connection, which the transport never closes,
// with every subject prefixed so environments sharing one server do not see each other
NatsTransport transport = NatsTransport.builder()
    .connection(applicationConnection)
    .channelPrefix("prod.")
    .build();
```

Subjects are `<prefix><channel>` (broadcast) and `<prefix><channel>.<instanceId>` (unicast).
NATS Core confirms nothing by itself, so the transport asks: a publish completes on the `PONG`
of the `PING` that follows it, and fails with `NatsPermissionException` if the server refused the
subject in between; a unicast is a request that the recipient's transport answers on arrival,
and the server's "no responders" fails it with `NoRouteException`. With a prefix ending in a dot,
a user allowed `prod.>` (publish and subscribe) cannot touch another environment; the
connection opened from a `NatsConfig` keeps its reply inboxes under the prefix (`prod._INBOX.`),
so it needs no other permission. With your own `Options` or connection, the recipients of a
unicast must be allowed to publish on your inbox prefix.

## Another broker

A transport implements `Transport`, and `conduit-transport-tck` checks that it behaves like
these: see [Writing a transport](custom-transport.md).
