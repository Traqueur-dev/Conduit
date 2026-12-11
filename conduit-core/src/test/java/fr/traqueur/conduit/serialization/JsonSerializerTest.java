package fr.traqueur.conduit.serialization;

import com.google.gson.TypeAdapter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class JsonSerializerTest {

    private final JsonSerializer serializer = new JsonSerializer();

    public record Times(Instant instant, Duration duration, Period period, LocalDate date, LocalTime time,
                        LocalDateTime dateTime, OffsetTime offsetTime, OffsetDateTime offsetDateTime,
                        ZonedDateTime zonedDateTime, Year year, YearMonth yearMonth, MonthDay monthDay,
                        ZoneId zone, ZoneId offsetZone, ZoneOffset offset) {}

    public record Profile(String name, Optional<String> nickname, Optional<Instant> lastSeen) {}

    public record Blob(byte[] data) {}

    public record Holder(Optional<? extends Number> value) {}

    private <T> T roundTrip(T value, java.lang.reflect.Type type) throws IOException {
        return serializer.deserialize(serializer.serialize(value, type), type);
    }

    private String json(Object value) throws IOException {
        return new String(serializer.serialize(value, value.getClass()), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("java.time types round-trip as ISO-8601 text")
    void javaTime() throws IOException {
        Times times = new Times(
                Instant.parse("2026-12-11T10:15:30.123456789Z"),
                Duration.ofMinutes(90).plusMillis(5),
                Period.of(1, 2, 3),
                LocalDate.of(2026, 12, 11),
                LocalTime.of(10, 15, 30),
                LocalDateTime.of(2026, 12, 11, 10, 15),
                OffsetTime.of(10, 15, 0, 0, ZoneOffset.ofHours(2)),
                OffsetDateTime.of(2026, 12, 11, 10, 15, 0, 0, ZoneOffset.ofHours(-5)),
                ZonedDateTime.of(2026, 12, 11, 10, 15, 0, 0, ZoneId.of("Europe/Paris")),
                Year.of(2026),
                YearMonth.of(2026, 12),
                MonthDay.of(12, 11),
                ZoneId.of("Europe/Paris"),
                ZoneId.of("+02:00"),
                ZoneOffset.UTC);

        assertThat(roundTrip(times, Times.class)).isEqualTo(times);
        assertThat(json(times))
                .contains("\"instant\":\"2026-12-11T10:15:30.123456789Z\"")
                .contains("\"duration\":\"PT1H30M0.005S\"")
                .contains("\"zonedDateTime\":\"2026-12-11T10:15+01:00[Europe/Paris]\"")
                .contains("\"zone\":\"Europe/Paris\"")
                .contains("\"offset\":\"Z\"");
    }

    @Test
    @DisplayName("Optional is written as its value, or null, and an empty one is read back as empty")
    void optional() throws IOException {
        Profile full = new Profile("Steve", Optional.of("st"), Optional.of(Instant.EPOCH));
        Profile empty = new Profile("Alex", Optional.empty(), Optional.empty());

        assertThat(json(full)).isEqualTo("{\"name\":\"Steve\",\"nickname\":\"st\",\"lastSeen\":\"1970-01-01T00:00:00Z\"}");
        assertThat(json(empty)).isEqualTo("{\"name\":\"Alex\",\"nickname\":null,\"lastSeen\":null}");
        assertThat(roundTrip(full, Profile.class)).isEqualTo(full);
        assertThat(roundTrip(empty, Profile.class)).isEqualTo(empty);
        assertThat(roundTrip(new Holder(Optional.of(3L)), Holder.class).value().map(Number::longValue)).contains(3L);

        java.lang.reflect.Type listOfOptionals = new TypeToken<List<Optional<Integer>>>() {}.getType();
        List<Optional<Integer>> list = new ArrayList<>(List.of(Optional.of(1), Optional.empty()));
        assertThat(this.<List<Optional<Integer>>>roundTrip(list, listOfOptionals)).isEqualTo(list);
    }

    @Test
    @DisplayName("byte[] is written as Base64")
    void bytes() throws IOException {
        Blob blob = new Blob(new byte[] {0, 1, 2, (byte) 255});

        assertThat(json(blob)).isEqualTo("{\"data\":\"AAEC/w==\"}");
        assertThat(roundTrip(blob, Blob.class).data()).containsExactly(0, 1, 2, 255);
    }

    @Test
    @DisplayName("Integral numbers read into Object stay integral")
    void numbersInObjects() throws IOException {
        java.lang.reflect.Type mapType = new TypeToken<Map<String, Object>>() {}.getType();
        Map<String, Object> map = roundTrip(Map.of("count", 3, "ratio", 0.5, "id", UUID.fromString(
                "123e4567-e89b-12d3-a456-426614174000").toString()), mapType);

        assertThat(map).containsEntry("count", 3L).containsEntry("ratio", 0.5)
                .containsEntry("id", "123e4567-e89b-12d3-a456-426614174000");
    }

    @Test
    @DisplayName("An adapter registered by the user replaces the built-in one")
    void userAdapterWins() throws IOException {
        serializer.registerTypeAdapter(Instant.class, new TypeAdapter<>() {
            @Override
            public void write(JsonWriter out, Instant value) throws IOException {
                out.value(value.toEpochMilli());
            }

            @Override
            public Instant read(JsonReader in) throws IOException {
                return Instant.ofEpochMilli(in.nextLong());
            }
        });

        assertThat(new String(serializer.serialize(Instant.ofEpochMilli(42), Instant.class), StandardCharsets.UTF_8))
                .isEqualTo("42");
        assertThat(roundTrip(new Profile("Steve", Optional.empty(), Optional.of(Instant.ofEpochMilli(7))), Profile.class)
                .lastSeen()).contains(Instant.ofEpochMilli(7));
    }

    public record Point(int x, int y) {}

    @Test
    @DisplayName("Adapters can be registered while other threads serialize")
    void concurrentRegistration() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int n = 0; n < 2_000; n++) {
                        Point point = new Point(n, -n);
                        assertThat(roundTrip(point, Point.class)).isEqualTo(point);
                    }
                    return null;
                }));
            }
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int n = 0; n < 200; n++) {
                        serializer.registerTypeAdapter(Year.class, new TypeAdapter<>() {
                            @Override
                            public void write(JsonWriter out, Year value) throws IOException {
                                out.value(value.getValue());
                            }

                            @Override
                            public Year read(JsonReader in) throws IOException {
                                return Year.of(in.nextInt());
                            }
                        });
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(new String(serializer.serialize(Year.of(2026), Year.class), StandardCharsets.UTF_8)).isEqualTo("2026");
    }
}
