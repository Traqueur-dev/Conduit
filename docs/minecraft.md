# Conduit on a Minecraft network

Paper and Folia servers and a Velocity proxy talking through Redis: a broadcast to every server,
and a question to one server with its answer. Every snippet below was built as written and run on
Paper 1.21.11 and 26.3, Folia 1.21.11 and 26.3, and Velocity 3.5.1 and 4.3.1, against Redis 7.

## The plugin jar

Shade Conduit into the plugin and relocate it together with its libraries. Paper and Velocity
ship their own Netty and Gson, and a server loads its own classes before the plugin's: without
relocation, the plugin silently runs on the server's versions. On Paper 1.21.11, Conduit then
ran on the server's Netty 4.2.7 instead of the 4.2.17 it was built with. It worked, but nothing
guarantees the next server version will. Relocated, the plugin uses its own copies. SLF4J stays
out of the jar: the server provides it, and Conduit's logs go to the server's log.

With Gradle and the [Shadow plugin](https://gradleup.com/shadow/):

```kotlin
// file: build.gradle.kts
plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    implementation(platform("dev.traqueur.conduit:conduit-bom:5.0.0"))
    implementation("dev.traqueur.conduit:conduit-redis")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(21)
}

tasks.shadowJar {
    archiveClassifier = ""
    dependencies {
        exclude(dependency("org.slf4j:slf4j-api"))
    }
    val libs = "com.example.network.libs"
    relocate("fr.traqueur.conduit", "$libs.conduit")
    relocate("io.lettuce", "$libs.lettuce")
    relocate("io.netty", "$libs.netty")
    relocate("reactor", "$libs.reactor")
    relocate("org.reactivestreams", "$libs.reactivestreams")
    relocate("com.google.gson", "$libs.gson")
    mergeServiceFiles()
}
```

`./gradlew shadowJar` builds `build/libs/<project>.jar`, about 8.4 MB with Lettuce and Netty.
For Velocity, replace the `compileOnly` line with:

```kotlin
// file: velocity:build.gradle.kts
compileOnly("com.velocitypowered:velocity-api:3.5.1")
annotationProcessor("com.velocitypowered:velocity-api:3.5.1")
```

## The packets

Servers and the proxy share the packet types. Give each one a wire name, so that the class may
live in a different package (or plugin) on each side:

```java
// file: src/main/java/com/example/network/Packets.java
package com.example.network;

import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;

public final class Packets {

    private Packets() {}

    /** Shown on every server. */
    @PacketMeta(wire = "network.announce.v1")
    public record Announce(String message) implements BroadcastPacket {}

    /** Asked to one server, which answers with its player count. */
    @PacketMeta(wire = "network.players.v1")
    public record OnlinePlayers(String askedBy) implements TargetableAcknowledgeablePacket<Integer> {}
}
```

## Paper and Folia

```yaml
# file: src/main/resources/plugin.yml
name: Network
version: 1.0
main: com.example.network.NetworkPlugin
api-version: '1.21'
folia-supported: true
commands:
  announce:
    usage: /announce <message>
  players:
    usage: /players <server>
```

```yaml
# file: src/main/resources/config.yml
redis-host: localhost
redis-port: 6379
# This server's address on the network: unique per server
instance-id: lobby-1
```

```java
// file: src/main/java/com/example/network/NetworkPlugin.java
package com.example.network;

import com.example.network.Packets.Announce;
import com.example.network.Packets.OnlinePlayers;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import net.kyori.adventure.text.Component;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.concurrent.Executor;

public final class NetworkPlugin extends JavaPlugin {

    private Conduit conduit;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        String instanceId = getConfig().getString("instance-id");

        // Paper: the main thread. Folia: the global region thread.
        Executor serverThread = task -> getServer().getGlobalRegionScheduler().execute(this, task);

        conduit = Conduit.builder()
                .transport(new RedisTransport(RedisConfig.of(
                        getConfig().getString("redis-host"), getConfig().getInt("redis-port"))))
                .instanceId(instanceId)
                .handlerExecutor(serverThread)
                .unregistered()
                .build();

        conduit.registerPacket(Announce.class);
        conduit.registerPacket(OnlinePlayers.class);
        conduit.registerHandler(Announce.class, announce ->
                getServer().broadcast(Component.text("[Network] " + announce.message())));
        conduit.registerHandler(OnlinePlayers.class, (request, reply) ->
                reply.ok(getServer().getOnlinePlayers().size()));

        try {
            conduit.start();
        } catch (Exception e) {
            getLogger().severe("Cannot join the network: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        getCommand("announce").setExecutor((sender, command, label, args) -> {
            if (args.length == 0) {
                return false;
            }
            conduit.send(new Announce(String.join(" ", args)));
            return true;
        });
        getCommand("players").setExecutor((sender, command, label, args) -> {
            if (args.length != 1) {
                return false;
            }
            String server = args[0];
            conduit.sendWithAck(new OnlinePlayers(instanceId), server, Duration.ofSeconds(3))
                    .whenCompleteAsync((count, error) -> sender.sendMessage(error == null
                            ? server + " has " + count + " players"
                            : server + " did not answer: " + error.getMessage()), serverThread);
            return true;
        });
    }

    @Override
    public void onDisable() {
        if (conduit != null) {
            conduit.shutdown();
        }
    }
}
```

With two servers, `lobby-1` and `lobby-2` (each with its own `instance-id`), and the proxy below:

```
> players lobby-2                      (console of lobby-1)
lobby-2 has 0 players
> players proxy
proxy has 0 players
> players lobby-3
lobby-3 did not answer: No instance 'lobby-3' listens on channel 'conduit:packets'
> announce Event starts in 5 minutes
[Network] Event starts in 5 minutes    (every other server, and the proxy)
```

What matters in this plugin:

- **`.unregistered()`.** The instance is never the default one, so nothing else in the server
  sends through it by accident with `packet.send()`; the plugin sends through its own instance,
  `conduit.send(...)`.
- **Handlers run on the server thread.** `handlerExecutor` hands every packet to the global
  region scheduler: the main thread on Paper (`Server thread`), the global region thread on Folia
  (`Folia Region Scheduler Thread`). Handlers may then touch the server like any scheduled task.
  On Folia, players and chunks belong to their region: reach them through their own scheduler
  (`player.getScheduler()`, the region scheduler), as Folia requires of any plugin.
- **`getScheduler().runTask(...)` also works as the executor on Paper, not on Folia**, where it
  throws `UnsupportedOperationException` and Conduit rejects the packet. The global region
  scheduler works on both.
- **Replies come back on a Redis thread.** `whenCompleteAsync(..., serverThread)` brings the
  answer back to the server thread. Never `join()` a future on the server thread: the server
  stops ticking until the answer or the timeout. An exception thrown inside such a callback is
  kept in the future it returns and never logged: keep callbacks simple, or log there yourself.
- **`start()` waits** until the subscriptions are active, and throws when Redis cannot be
  reached: the plugin then logs `Cannot join the network: Unable to connect to
  localhost/<unresolved>:6379` and disables itself, and the server starts without it.
- **`shutdown()` in `onDisable`** closes the connection; the server stops cleanly.
- **One `instance-id` per server.** It is the unicast address (`/players lobby-2`), and an
  instance ignores broadcasts sent under its own id: two servers sharing an id never see each
  other's announcements.

## Velocity

A proxy has no main thread: handlers run on the instance's own thread (`conduit-handler-proxy`),
one at a time, and may call the proxy's API.

```java
// file: velocity:src/main/java/com/example/network/ProxyPlugin.java
package com.example.network;

import com.example.network.Packets.Announce;
import com.example.network.Packets.OnlinePlayers;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.proxy.ProxyServer;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;
import net.kyori.adventure.text.Component;

@Plugin(id = "network", name = "Network", version = "1.0")
public final class ProxyPlugin {

    private final ProxyServer proxy;
    private Conduit conduit;

    @Inject
    public ProxyPlugin(ProxyServer proxy) {
        this.proxy = proxy;
    }

    @Subscribe
    public void onInitialize(ProxyInitializeEvent event) throws Exception {
        conduit = Conduit.builder()
                .transport(new RedisTransport(RedisConfig.localhost()))
                .instanceId("proxy")
                .unregistered()
                .build();

        conduit.registerPacket(Announce.class);
        conduit.registerPacket(OnlinePlayers.class);
        conduit.registerHandler(Announce.class, announce ->
                proxy.sendMessage(Component.text("[Network] " + announce.message())));
        conduit.registerHandler(OnlinePlayers.class, (request, reply) ->
                reply.ok(proxy.getPlayerCount()));
        conduit.start();
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (conduit != null) {
            conduit.shutdown();
        }
    }
}
```

The `@Plugin` annotation generates `velocity-plugin.json` at compile time (the
`annotationProcessor` line). The future of a `sendWithAck` made on the proxy completes on a Redis
thread: keep its callbacks short, or continue on the proxy's scheduler.
