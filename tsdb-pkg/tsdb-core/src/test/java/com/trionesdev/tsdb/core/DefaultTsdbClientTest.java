package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.exception.TsdbWriteException;
import com.trionesdev.tsdb.api.exception.UnsupportedCapabilityException;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class DefaultTsdbClientTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final TsdbConfig CONFIG = TsdbConfig.builder().driver("FAKE").url("fake").database("iot").build();
    private static final ClientOptions OPTIONS = ClientOptions.DEFAULT.withMaxBatchSize(2)
            .withRetryPolicy(new RetryPolicy(3, Duration.ofMillis(1), Duration.ofMillis(2)));

    private final FakeExecutor executor = new FakeExecutor();
    private final TsdbClient client = TsdbClients.create(executor, CONFIG, OPTIONS);

    private static Point point(int i) {
        return Point.builder("sensor").field("v", i).timestamp(T0.plusSeconds(i)).build();
    }

    private static List<Point> points(int count) {
        return IntStream.range(0, count).mapToObj(DefaultTsdbClientTest::point).toList();
    }

    private static List<Integer> failedIndexes(WriteResult result) {
        return result.failures().stream().map(WriteFailure::index).toList();
    }

    @Test
    void loadsDriverByNameIgnoringCase() {
        try (TsdbClient loaded = TsdbClients.create(CONFIG)) {
            assertNotNull(loaded.unwrap(FakeExecutor.class));
        }
        TsdbConfig unknown = TsdbConfig.builder().driver("nope").url("x").build();
        assertTrue(assertThrows(IllegalArgumentException.class, () -> TsdbClients.create(unknown))
                .getMessage().contains("fake"));
    }

    private static TsdbClient createByClass(Class<?> type) {
        return TsdbClients.create(TsdbConfig.builder().driver(type.getName()).url("x").build());
    }

    @Test
    void loadsUnregisteredDriverByClassName() {
        try (TsdbClient loaded = createByClass(UnregisteredDriver.class)) {
            assertNotNull(loaded.unwrap(FakeExecutor.class));
        }
        // 上下文类加载器看不到驱动时，改用 core 自身的类加载器
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        try (TsdbClient loaded = createByClass(UnregisteredDriver.class)) {
            assertNotNull(loaded.unwrap(FakeExecutor.class));
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test
    void rejectsClassesThatCannotBeDrivers() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> createByClass(String.class))
                .getMessage().contains("does not implement"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> createByClass(NoDefaultConstructor.class))
                .getMessage().contains("constructor"));
    }

    public static class UnregisteredDriver extends FakeExecutor.Driver {
        @Override
        public String name() {
            return "unregistered";
        }
    }

    public static class NoDefaultConstructor extends UnregisteredDriver {
        public NoDefaultConstructor(String argument) {
        }
    }

    @Test
    void splitsBatches() {
        assertTrue(client.write(points(5)).isSuccess());
        assertEquals(List.of(2, 2, 1), executor.writes.stream().map(List::size).toList());
    }

    @Test
    void invalidPointsDoNotBlockValidOnes() {
        Point badName = Point.builder("sensor; drop").field("v", 1).timestamp(T0).build();
        Point tooFine = point(1).withTimestamp(T0.plusNanos(1));
        Point outOfRange = point(1).withTimestamp(Instant.MAX);
        WriteResult result = client.write(List.of(badName, point(7), tooFine, outOfRange));
        assertEquals(List.of(0, 2, 3), failedIndexes(result));
        assertEquals(List.of(List.of(point(7))), executor.writes);
    }

    @Test
    void truncatesWhenConfigured() {
        TsdbClient truncating = TsdbClients.create(executor, CONFIG, OPTIONS.withPrecisionLoss(PrecisionLoss.TRUNCATE));
        assertTrue(truncating.write(List.of(point(0).withTimestamp(T0.plusNanos(1)))).isSuccess());
        assertEquals(T0, executor.writes.get(0).get(0).timestamp());
    }

    @Test
    void retriesOnlyRetryablePointsAndKeepsOriginalIndexes() {
        // 第二批（点 2、3）：点 2 永久失败，点 3 首次瞬时失败
        executor.onWrite = batch -> {
            if (batch.size() == 2 && batch.get(0).equals(point(2))) {
                return new WriteResult(2, List.of(new WriteFailure(0, batch.get(0), "type conflict", false),
                        new WriteFailure(1, batch.get(1), "busy", true)));
            }
            return WriteResult.success(batch.size());
        };
        WriteResult result = client.write(points(4));
        assertEquals(List.of(2), failedIndexes(result));
        assertEquals(List.of(point(3)), executor.writes.get(2));
        assertEquals(3, executor.writes.size());
    }

    @Test
    void reportsRetryablePointsAfterAttemptsAreExhausted() {
        executor.onWrite = batch -> new WriteResult(batch.size(),
                List.of(new WriteFailure(batch.size() - 1, batch.get(batch.size() - 1), "busy", true)));
        WriteResult result = client.write(points(2));
        assertEquals(List.of(1), failedIndexes(result));
        assertTrue(result.failures().get(0).retryable());
        assertEquals(3, executor.writes.size());
    }

    @Test
    void abortsWithRemainingPointsWhenWholeBatchFails() {
        executor.onWrite = batch -> {
            if (batch.get(0).equals(point(0))) {
                return WriteResult.success(2);
            }
            throw new TsdbException("down", null, true);
        };
        TsdbWriteException e = assertThrows(TsdbWriteException.class, () -> client.write(points(6)));
        assertEquals(List.of(2, 3, 4, 5), failedIndexes(e.getResult()));
        assertTrue(e.isRetryable());
        assertEquals(1 + 3, executor.writes.size());
    }

    @Test
    void doesNotRetryUnexpectedErrorsOrNativeStatements() {
        executor.onWrite = batch -> {
            throw new IllegalStateException("bug");
        };
        assertThrows(TsdbWriteException.class, () -> client.write(points(1)));
        assertEquals(1, executor.writes.size());

        executor.nativeError = new TsdbException("timeout", null, true);
        assertThrows(TsdbException.class, () -> client.nativeQuery("INSERT ..."));
        assertEquals(1, executor.nativeCalls);
    }

    @Test
    void interruptStopsRetrying() {
        executor.onWrite = batch -> {
            throw new TsdbException("down", null, true);
        };
        Thread.currentThread().interrupt();
        assertThrows(TsdbWriteException.class, () -> client.write(points(1)));
        assertTrue(Thread.interrupted());
        assertEquals(1, executor.writes.size());
    }

    @Test
    void limitsRangeToWhatThePrecisionCanRepresent() {
        executor.precision = TimePrecision.NANOSECONDS;
        client.query(TsQuery.from("sensor").range(Instant.MIN, Instant.MAX).select("v").build());
        TimeRange sent = executor.queries.get(0).range();
        assertTrue(TimePrecision.NANOSECONDS.toEpoch(sent.start()) < TimePrecision.NANOSECONDS.toEpoch(T0));
        assertEquals(Long.MAX_VALUE, TimePrecision.NANOSECONDS.toEpoch(sent.end()));

        Instant far = Instant.parse("3000-01-01T00:00:00Z");
        assertTrue(client.query(TsQuery.from("sensor").range(far, far.plusSeconds(1)).select("v").build()).isEmpty());
        assertEquals(1, executor.queries.size());
    }

    @Test
    void queryResolvesDatabaseAndAlignsRange() {
        client.query(TsQuery.from("sensor").range(T0.plusNanos(1), T0.plusSeconds(1).plusNanos(1)).select("v").build());
        TsQuery sent = executor.queries.get(0);
        assertEquals("iot", sent.database());
        assertEquals(new TimeRange(T0.plusMillis(1), T0.plusMillis(1001)), sent.range());

        assertTrue(client.query(TsQuery.from("sensor").range(T0.plusNanos(1), T0.plusNanos(2)).select("v").build())
                .isEmpty());
        assertEquals(1, executor.queries.size());
    }

    @Test
    void rejectsUnsupportedCapabilitiesAndUnsafeIdentifiers() {
        assertThrows(UnsupportedCapabilityException.class, () -> client.query(TsQuery.from("sensor")
                .range(T0, T0.plusSeconds(60)).select(Selection.avg("v"))
                .window(Duration.ofSeconds(10)).fill(Fill.LINEAR).build()));
        assertThrows(UnsupportedCapabilityException.class, () -> client.delete(new DeleteRequest("sensor",
                new TimeRange(T0, T0.plusSeconds(1)), TagFilter.eq("device", "d1"))));
        assertThrows(UnsupportedCapabilityException.class, () -> client.schema().dropTable("iot", "sensor"));
        assertThrows(IllegalArgumentException.class, () -> client.query(TsQuery.from("sensor")
                .range(T0, T0.plusSeconds(60)).select("v\" OR 1=1").build()));

        client.delete(new DeleteRequest("sensor", new TimeRange(T0, T0.plusSeconds(1))));
        assertEquals("iot", executor.deletes.get(0).database());
    }

    @Test
    void closeIsIdempotentAndBlocksFurtherUse() {
        client.close();
        client.close();
        assertEquals(1, executor.closeCalls);
        assertThrows(IllegalStateException.class, () -> client.write(points(1)));
    }
}
