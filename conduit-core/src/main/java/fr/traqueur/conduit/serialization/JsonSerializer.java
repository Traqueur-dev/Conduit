package fr.traqueur.conduit.serialization;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.ToNumberPolicy;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.Optional;
import java.util.function.Function;

/**
 * The default serializer: JSON, through Gson.
 *
 * <p>Besides what Gson handles by itself (primitives, strings, enums, records, collections, maps,
 * {@link java.util.UUID}…), it supports out of the box:
 * <ul>
 *   <li>the {@code java.time} types ({@link Instant}, {@link Duration}, {@link LocalDate},
 *       {@link ZonedDateTime}, {@link ZoneId}…), written as their ISO-8601 text;</li>
 *   <li>{@link Optional}, written as its value, or {@code null} when empty;</li>
 *   <li>{@code byte[]}, written as a Base64 string.</li>
 * </ul>
 *
 * <p>Null fields are written, so that an empty {@code Optional} field is read back as
 * {@code Optional.empty()}. A number read into an {@code Object} (in a {@code Map<String, Object>},
 * for example) becomes a {@link Long} when it is integral, a {@link Double} otherwise.
 *
 * <p>Adapters for other types can be added at any time, from any thread, with
 * {@link #registerTypeAdapter(Class, TypeAdapter)} and {@link #registerTypeAdapterFactory(TypeAdapterFactory)}.
 * An adapter you register takes precedence over the built-in one for the same type.
 *
 * @author Traqueur
 */
public class JsonSerializer implements Serializer {

    private final GsonBuilder builder;
    private volatile Gson gson;

    /**
     * Creates a JSON serializer with the built-in adapters.
     */
    public JsonSerializer() {
        this.builder = new GsonBuilder()
                .disableHtmlEscaping()
                .serializeNulls()
                .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
                .registerTypeAdapter(byte[].class, new Base64Adapter().nullSafe())
                .registerTypeAdapterFactory(new OptionalAdapterFactory());
        registerText(Instant.class, Instant::parse);
        registerText(Duration.class, Duration::parse);
        registerText(Period.class, Period::parse);
        registerText(LocalDate.class, LocalDate::parse);
        registerText(LocalTime.class, LocalTime::parse);
        registerText(LocalDateTime.class, LocalDateTime::parse);
        registerText(OffsetTime.class, OffsetTime::parse);
        registerText(OffsetDateTime.class, OffsetDateTime::parse);
        registerText(ZonedDateTime.class, ZonedDateTime::parse);
        registerText(Year.class, Year::parse);
        registerText(YearMonth.class, YearMonth::parse);
        registerText(MonthDay.class, MonthDay::parse);
        registerText(ZoneOffset.class, ZoneOffset::of);
        // ZoneId is abstract: its instances are ZoneRegion or ZoneOffset.
        this.builder.registerTypeHierarchyAdapter(ZoneId.class, new TextAdapter<>(ZoneId::of).nullSafe());
        this.gson = builder.create();
    }

    /**
     * Registers an adapter for a type, replacing the built-in one if there is one.
     * The serializer can keep being used while you register: the adapter applies to the
     * messages serialized or deserialized after this method returns.
     *
     * @param <T> the type
     * @param type the class of the type
     * @param typeAdapter the adapter
     */
    public <T> void registerTypeAdapter(Class<T> type, TypeAdapter<T> typeAdapter) {
        synchronized (builder) {
            builder.registerTypeAdapter(type, typeAdapter);
            gson = builder.create();
        }
    }

    /**
     * Registers an adapter factory, for families of types such as generic types or class hierarchies.
     * Like {@link #registerTypeAdapter(Class, TypeAdapter)}, it takes precedence over the built-in adapters
     * and applies to the messages serialized or deserialized after this method returns.
     *
     * @param factory the factory
     */
    public void registerTypeAdapterFactory(TypeAdapterFactory factory) {
        synchronized (builder) {
            builder.registerTypeAdapterFactory(factory);
            gson = builder.create();
        }
    }

    @Override
    public byte[] serialize(Object value, Type type) {
        return gson.toJson(value, type).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public <T> T deserialize(byte[] data, Type type) {
        return gson.fromJson(new String(data, StandardCharsets.UTF_8), type);
    }

    @Override
    public String type() {
        return "json";
    }

    private <T> void registerText(Class<T> type, Function<String, T> parser) {
        builder.registerTypeAdapter(type, new TextAdapter<>(parser).nullSafe());
    }

    /** Writes a value as its {@code toString()} and reads it back with a parser. */
    private static final class TextAdapter<T> extends TypeAdapter<T> {
        private final Function<String, T> parser;

        TextAdapter(Function<String, T> parser) {
            this.parser = parser;
        }

        @Override
        public void write(JsonWriter out, T value) throws IOException {
            out.value(value.toString());
        }

        @Override
        public T read(JsonReader in) throws IOException {
            return parser.apply(in.nextString());
        }
    }

    private static final class Base64Adapter extends TypeAdapter<byte[]> {
        @Override
        public void write(JsonWriter out, byte[] value) throws IOException {
            out.value(Base64.getEncoder().encodeToString(value));
        }

        @Override
        public byte[] read(JsonReader in) throws IOException {
            return Base64.getDecoder().decode(in.nextString());
        }
    }

    /** {@code Optional<T>} is written as its value, or {@code null} when it is empty. */
    private static final class OptionalAdapterFactory implements TypeAdapterFactory {
        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> typeToken) {
            if (typeToken.getRawType() != Optional.class) {
                return null;
            }
            Type valueType = typeToken.getType() instanceof ParameterizedType parameterized
                    ? parameterized.getActualTypeArguments()[0]
                    : Object.class;
            if (valueType instanceof WildcardType wildcard) {
                valueType = wildcard.getUpperBounds()[0];
            }
            TypeAdapter<?> valueAdapter = gson.getAdapter(TypeToken.get(valueType));
            return (TypeAdapter<T>) new OptionalAdapter(valueAdapter);
        }
    }

    private static final class OptionalAdapter<V> extends TypeAdapter<Optional<V>> {
        private final TypeAdapter<V> valueAdapter;

        OptionalAdapter(TypeAdapter<V> valueAdapter) {
            this.valueAdapter = valueAdapter;
        }

        @Override
        public void write(JsonWriter out, Optional<V> value) throws IOException {
            if (value == null || value.isEmpty()) {
                out.nullValue();
            } else {
                valueAdapter.write(out, value.get());
            }
        }

        @Override
        public Optional<V> read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return Optional.empty();
            }
            return Optional.ofNullable(valueAdapter.read(in));
        }
    }
}
