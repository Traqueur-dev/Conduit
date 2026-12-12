# Java modules

Every jar is a Java module:

| Jar                     | Module                        |
|-------------------------|-------------------------------|
| `conduit-core`          | `fr.traqueur.conduit`         |
| `conduit-redis`         | `fr.traqueur.conduit.redis`   |
| `conduit-rabbitmq`      | `fr.traqueur.conduit.rabbitmq`|
| `conduit-nats`          | `fr.traqueur.conduit.nats`    |
| `conduit-transport-tck` | `fr.traqueur.conduit.tck`     |

A transport module brings the core and its client library with it. Gson builds your packets and
replies by reflection, so open their package to it:

```java
module com.example.lobby {
    requires fr.traqueur.conduit.redis;

    opens com.example.lobby.packets to com.google.gson;
}
```

Without it, sending fails with "Failed making method 'com.example.lobby.packets.Chat#player()'
accessible" (Gson then explains the fix). Records in an exported package also work without
`opens`; a class with private fields needs it. On the class path, nothing is needed.

`fr.traqueur.conduit.internal` is not exported: it is not part of the API.

The build runs such an application on the module path against Redis, RabbitMQ and NATS
([`jpms-test`](../jpms-test)).
