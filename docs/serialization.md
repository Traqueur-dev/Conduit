# Serialization

Conduit turns packets and replies into bytes with a `Serializer`. The default one,
`JsonSerializer`, writes JSON through [Gson](https://github.com/google/gson). Every instance that
exchanges a packet must use the same serializer: the envelope does not say which one wrote the
payload.

## Supported types

Out of the box, `JsonSerializer` handles:

| Type | Written as |
|------|------------|
| primitives, their wrappers, `String`, enums | JSON numbers, booleans, strings |
| records and plain classes with fields | JSON objects |
| `List`, `Set`, `Map`, arrays | JSON arrays and objects |
| `UUID`, `URI`, `URL`, `Locale`, `BigDecimal`, `BigInteger` | strings and numbers |
| `Instant`, `Duration`, `Period`, `LocalDate`, `LocalTime`, `LocalDateTime`, `OffsetTime`, `OffsetDateTime`, `ZonedDateTime`, `Year`, `YearMonth`, `MonthDay`, `ZoneId`, `ZoneOffset` | their ISO-8601 text: `"2026-12-11T10:15:30Z"`, `"PT1H30M"` |
| `Optional<T>` | the value, or `null` when empty |
| `byte[]` | a Base64 string |

```java
@PacketMeta(wire = "lobby.last-seen.v1")
public record LastSeen(String player, Optional<String> server, Instant at) implements BroadcastPacket {}
```

```json
{"player":"Steve","server":null,"at":"2026-12-11T10:15:30Z"}
```

Null fields are written, so an empty `Optional` is read back as `Optional.empty()`. A number read
into an `Object`, in a `Map<String, Object>` for example, becomes a `Long` when it is integral and a
`Double` otherwise.

Replies use the same serializer, with the type declared by the packet: a packet that
`implements AcknowledgeablePacket<Optional<Instant>>` gets an `Optional<Instant>` back.

## Your own types

Records and classes made of supported types need nothing. For a type Gson cannot build, or one
you want written differently, register a `TypeAdapter` on the serializer you give to the builder:

```java
public record BlockPos(int x, int y, int z) {}

JsonSerializer json = new JsonSerializer();
json.registerTypeAdapter(BlockPos.class, new TypeAdapter<BlockPos>() {
    @Override
    public void write(JsonWriter out, BlockPos pos) throws IOException {
        out.value(pos.x() + "," + pos.y() + "," + pos.z());
    }

    @Override
    public BlockPos read(JsonReader in) throws IOException {
        String[] p = in.nextString().split(",");
        return new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
    }
}.nullSafe());

Conduit conduit = Conduit.builder()
    .transport(transport)
    .serializer(json)
    .build();
```

`{"pos":"10,64,-3"}` is now how a `BlockPos` field travels. `nullSafe()` lets the adapter skip
`null` values.

- **Any time, from any thread.** Keep a reference to the serializer and register when you need to,
  for example when a plugin that brings its own types loads. The adapter applies to the messages
  serialized or deserialized after `registerTypeAdapter` returns, and the conduit can keep sending
  and receiving meanwhile.
- **Your adapter wins.** An adapter you register for a type replaces the built-in one, for
  `Instant` for example.
- **Families of types.** For a generic type or a class hierarchy, register a `TypeAdapterFactory`
  with `registerTypeAdapterFactory`.

Register the adapter on every instance that sends or receives the type.

## Interfaces and polymorphism

Gson reads a field as its declared type. A field declared as an interface, sealed or not, cannot
be read back ("Interfaces can't be instantiated!"), and a field declared as a class is read back as
that class, without the fields of a subclass. Two options:

- declare one packet per concrete type, which is often the clearest on the wire;
- or register a `TypeAdapterFactory` that writes a discriminator next to the fields, such as
  `"kind": "circle"`, and uses it to pick the class when reading.

## Evolving a packet

Instances of different versions run side by side during a deployment. The JSON format is lenient,
and `JsonSerializer` reads a message written by an older or newer version of a record like this:

| Change in the record | Reading a message written by the other version |
|----------------------|-----------------------------------------------|
| Field added | The field gets its default value: `null`, `0`, `false` |
| Field removed | The value is ignored |
| Field renamed | The old value is ignored and the new field gets its default value, **silently** |
| Field type changed, the value still fits (`int` to `String`) | The value is converted: `7` becomes `"7"` |
| Field type changed, the value does not fit | The packet cannot be decoded |

A new `Optional` field missing from an older message is `null`, not `Optional.empty()`. Give it a
default in a compact constructor:

```java
public record PlayerInfo(String name, int level, Optional<String> clan) {
    public PlayerInfo {
        clan = clan == null ? Optional.empty() : clan;
    }
}
```

For a change the older version cannot read, such as a rename or an incompatible type, publish a new
packet with a new wire name (`lobby.last-seen.v2`) and keep handling the old one until every
instance is upgraded.

A packet that cannot be decoded is dropped: the receiver logs a warning with the cause, counts it
in `metrics().refused()`, and answers an acknowledged unicast with an `AckException` of reason
`CANNOT_DECODE` ("lobby-1 could not decode 'lobby.last-seen.v1'"). The cause stays in the
receiver's log.

## Another serializer

Implement `Serializer` to use another format. `type` is the declared type of the value: a packet
class, or the reply type of an acknowledgeable packet, which can be generic (`List<PlayerInfo>`).
Here with Jackson (`jackson-databind`, with `jackson-datatype-jsr310` and `jackson-datatype-jdk8`
for `java.time` and `Optional`):

```java
public final class JacksonSerializer implements Serializer {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Override
    public byte[] serialize(Object value, Type type) throws IOException {
        return mapper.writerFor(mapper.constructType(type)).writeValueAsBytes(value);
    }

    @Override
    public <T> T deserialize(byte[] data, Type type) throws IOException {
        return mapper.readValue(data, mapper.constructType(type));
    }

    @Override
    public String type() {
        return "jackson";
    }
}
```

`serialize` may receive `null`: the value of a `reply.ok(null)`. An exception thrown by
`deserialize` makes the packet undecodable, as described above.

## Compression

Gzip compresses every payload:

```java
Conduit conduit = Conduit.builder()
    .transport(transport)
    .compressor(new GzipCompressor())
    .build();
```

Every instance of a bus must use the same serializer and compressor: an instance without the
compressor cannot decode what a compressing one sends. This section runs in
[`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java).
