package com.trionesdev.tsdb.mapping;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.FakeExecutor;
import com.trionesdev.tsdb.core.TsdbClients;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TsdbTemplateTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final TimeRange RANGE = new TimeRange(T0, T0.plusSeconds(60));

    private final RecordingExecutor executor = new RecordingExecutor();
    private final TsdbTemplate template = new TsdbTemplate(TsdbClients.create(executor,
            TsdbConfig.builder().driver("fake").url("x").database("main").build(), ClientOptions.DEFAULT));

    enum Status { OK, BROKEN { } }

    static class Base {
        @TsColumn(timestamp = true)
        private Date at;
        @TsColumn(name = "device_id", tag = true)
        private String device;
    }

    @TsTable("sensor")
    static class Sensor extends Base {
        static final String CONSTANT = "x";
        @TsColumn(tag = true)
        private Integer line;
        private Double temperature;
        @TsColumn(name = "state")
        private Status status;
        private short level = 7;
        private transient Object cache = new Object();
        @TsColumn(ignore = true)
        private Object ignored = new Object();

        private Sensor() {
        }
    }

    @TsTable(value = "meter", database = "other")
    record Meter(Instant time, @TsColumn(tag = true) String device, Long total,
                 @TsColumn(ignore = true) Object extra) {
    }

    record Average(long time, String device, double avgTemp, int count) {
    }

    private static Sensor sensor(String device) {
        Sensor sensor = new Sensor();
        ((Base) sensor).at = Date.from(T0);
        ((Base) sensor).device = device;
        sensor.status = Status.BROKEN;
        return sensor;
    }

    @Test
    void savesClassWithInheritedPropertiesAndSkipsNulls() {
        Sensor sensor = sensor("d1");
        assertTrue(template.save(sensor).isSuccess());
        assertEquals("main", executor.database);
        assertEquals(new Point("sensor", Map.of("device_id", "d1"), Map.of("state", "BROKEN", "level", 7), T0),
                executor.points.get(0));
        sensor.line = 3;
        assertEquals(Map.of("device_id", "d1", "line", "3"), template.toPoint(sensor).tags());
    }

    @Test
    void savesRecordToItsDatabase() {
        template.save(new Meter(T0, "d1", 5L, "ignored"));
        assertEquals("other", executor.database);
        assertEquals(Map.of("total", 5L), executor.points.get(0).fields());
    }

    @Test
    void writesNothingWhenAnyEntityIsInvalid() {
        for (List<?> entities : List.of(Arrays.asList(sensor("a"), null), List.of(sensor("a"), new Object()),
                List.of(sensor("a"), new Meter(T0, "d", 1L, null)))) {
            assertThrows(IllegalArgumentException.class, () -> template.saveAll(entities));
        }
        String message = assertThrows(IllegalArgumentException.class, () -> template.saveAll(
                List.of(new Meter(T0, "d", 1L, null), new Meter(null, "d", 1L, null)))).getMessage();
        assertTrue(message.startsWith("Entity 1:"), message);
        assertThrows(IllegalArgumentException.class, () -> template.save(new Meter(T0, "d", null, null)));
        assertNull(executor.points);
    }

    @Test
    void findsLastEntity() {
        executor.result = QueryResult.of(List.of("time", "device_id", "level"), List.of(List.of(T0, "d1", 4)));
        TagFilter filter = TagFilter.eq("device_id", "d1");
        Sensor last = template.findLast(Sensor.class, RANGE, filter, TagFilter.eq(false, "line", null)).orElseThrow();
        assertEquals("d1", ((Base) last).device);
        assertEquals(template.selectFrom(Sensor.class).range(RANGE).where(filter).orderByTime(Order.DESC).limit(1)
                .build().selections(), executor.query.selections());
        assertEquals(List.of(filter), executor.query.filters());
        assertEquals(Order.DESC, executor.query.order());
        assertEquals(1, executor.query.limit());

        executor.result = QueryResult.empty();
        assertEquals(Optional.empty(), template.findLast(Sensor.class, RANGE));
    }

    @Test
    void findsEntities() {
        executor.result = QueryResult.of(List.of("time", "device_id", "line", "temperature", "state", "level"),
                List.of(Arrays.asList(T0, "d1", "3", 1.5, "OK", 4), Arrays.asList(T0, "d2", null, null, null, 5)));
        List<Sensor> found = template.find(Sensor.class, RANGE, TagFilter.eq("device_id", "d1"));
        assertEquals(List.of("device_id", "line"), executor.query.selectTags());
        assertEquals(List.of("temperature", "state", "level"),
                executor.query.selections().stream().map(Selection::field).toList());
        Sensor first = found.get(0);
        assertEquals(Date.from(T0), ((Base) first).at);
        assertEquals("d1", ((Base) first).device);
        assertEquals(3, first.line);
        assertEquals(1.5, first.temperature);
        assertEquals(Status.OK, first.status);
        assertEquals(4, first.level);
        assertNotNull(first.cache);
        assertNull(found.get(1).temperature);
        assertNull(found.get(1).line);
    }

    @Test
    void mapsAggregatesToPlainRecordIgnoringCase() {
        executor.result = QueryResult.of(List.of("time", "device", "AVGTEMP", "count", "unknown"),
                List.of(Arrays.asList(T0, "d1", 1.5f, 2.0, "x")));
        TsQuery query = template.from(Meter.class).range(RANGE).select(Selection.avg("total")).build();
        assertEquals("other", query.database());
        assertEquals(List.of(new Average(T0.toEpochMilli(), "d1", 1.5, 2)), template.query(query, Average.class));
    }

    @Test
    void mapsNativeQueryResults() {
        executor.result = QueryResult.of(List.of("device", "TOTAL"), List.of(List.of("d1", 5), List.of("d2", 6L)));
        List<Meter> expected = List.of(new Meter(null, "d1", 5L, null), new Meter(null, "d2", 6L, null));
        assertEquals(expected, template.nativeQuery("SELECT 1", Meter.class));
        assertEquals("main", executor.database);
        assertEquals("SELECT 1", executor.statement);

        assertEquals(expected, template.nativeQuery("another", "SELECT 2", Meter.class));
        assertEquals("another", executor.database);

        executor.result = QueryResult.empty();
        assertEquals(List.of(), template.nativeQuery("SELECT 1", Meter.class));

        // 类型不合法时不执行语句
        executor.statement = null;
        assertThrows(IllegalArgumentException.class, () -> template.nativeQuery("SELECT 1", BadType.class));
        assertNull(executor.statement);
    }

    @Test
    void refusesLossyOrMissingValues() {
        TsQuery query = template.from(Meter.class).range(RANGE).select("total").build();
        List<String> columns = List.of("time", "avgTemp", "count");
        for (List<Object> row : List.of(Arrays.<Object>asList(T0, 1.0, 2.5), Arrays.<Object>asList(T0, 1.0, 1L << 40),
                Arrays.<Object>asList(T0, null, 1), Arrays.<Object>asList(T0, "text", 1))) {
            executor.result = QueryResult.of(columns, List.of(row));
            assertThrows(IllegalArgumentException.class, () -> template.query(query, Average.class), row.toString());
        }
        executor.result = QueryResult.of(List.of("time"), List.of(List.of(T0)));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> template.query(query, Average.class))
                .getMessage().contains("avgTemp"));
    }

    @Test
    void derivesSchema() {
        assertEquals(List.of("device_id", "line"), EntityMapping.of(Sensor.class).schema().tags());
        assertEquals(Map.of("temperature", DataType.DOUBLE, "state", DataType.STRING, "level", DataType.INT32),
                EntityMapping.of(Sensor.class).schema().fields());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> template.createTable(Sensor.class))
                .getMessage().contains("database"));
    }

    @TsTable("t")
    record NoTime(int v) {
    }

    @TsTable("t")
    record NoField(Instant time) {
    }

    @TsTable("t")
    record BadType(Instant time, List<String> v) {
    }

    @TsTable("t")
    record Duplicate(Instant time, int v, @TsColumn(name = "V") int w) {
    }

    @TsTable("t")
    record TwoTimes(@TsColumn(timestamp = true) Instant a, @TsColumn(timestamp = true) Instant b, int v) {
    }

    @TsTable("t")
    record Conflicting(Instant time, @TsColumn(tag = true, ignore = true) String v, int w) {
    }

    @TsTable("t")
    record RenamedTime(@TsColumn(name = "ts", timestamp = true) Instant at, int v) {
    }

    @Test
    void rejectsInvalidEntities() {
        for (Class<?> type : List.of(NoTime.class, NoField.class, BadType.class, Duplicate.class, TwoTimes.class,
                Conflicting.class, RenamedTime.class, Average.class)) {
            assertTrue(assertThrows(IllegalArgumentException.class, () -> template.from(type), type.getName())
                    .getMessage().contains(type.getName()));
        }
    }

    private static final class RecordingExecutor extends FakeExecutor {
        private String database;
        private List<Point> points;
        private TsQuery query;
        private String statement;
        private QueryResult result = QueryResult.empty();

        @Override
        public WriteResult write(String database, List<Point> points) {
            this.database = database;
            this.points = points;
            return super.write(database, points);
        }

        @Override
        public QueryResult query(TsQuery query) {
            this.query = query;
            return result;
        }

        @Override
        public QueryResult nativeQuery(String database, String statement) {
            this.database = database;
            this.statement = statement;
            return result;
        }
    }
}
