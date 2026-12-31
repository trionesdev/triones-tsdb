package com.trionesdev.tsdb.mapping;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.query.Aggregation;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.FakeExecutor;
import com.trionesdev.tsdb.core.TsdbClients;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TsQueryWrapperTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final TimeRange RANGE = new TimeRange(T0, T0.plusSeconds(3600));

    enum Region { NORTH, SOUTH { } }

    static class Base {
        private Instant time;
        @TsColumn(name = "device_id", tag = true)
        private String deviceId;

        public Instant getTime() {
            return time;
        }

        public String getDeviceId() {
            return deviceId;
        }
    }

    @TsTable(value = "sensor", database = "factory")
    static class Sensor extends Base {
        @TsColumn(tag = true)
        private Region region;
        private Double temperature;
        private boolean isOnline;
        private boolean active;
        private Integer URL;
        @TsColumn(ignore = true)
        private String remark;

        public Region getRegion() {
            return region;
        }

        public Double getTemperature() {
            return temperature;
        }

        public boolean isOnline() {
            return isOnline;
        }

        public boolean isActive() {
            return active;
        }

        public Integer getURL() {
            return URL;
        }

        public String getRemark() {
            return remark;
        }

        public String describe() {
            return "";
        }
    }

    record Average(Instant time, String device_id, @TsColumn(name = "avg_temp") Double avgTemp, Long count) {
    }

    @TsTable("meter")
    record Meter(Instant time, @TsColumn(tag = true) String device, Long total) {
    }

    private static TsQueryWrapper<Sensor> wrapper() {
        return new TsQueryWrapper<>(Sensor.class).range(RANGE);
    }

    private static void rejects(String expected, Executable action) {
        String message = assertThrows(IllegalArgumentException.class, action).getMessage();
        assertTrue(message.contains(expected), message);
    }

    @Test
    void selectsAllColumnsByDefault() {
        assertEquals(TsQuery.from("factory", "sensor").range(RANGE).selectTag("device_id", "region")
                .select("temperature", "isOnline", "active", "URL").build(), wrapper().toQuery());
    }

    @Test
    void buildsFiltersFromReferencesAndNames() {
        TsQuery query = wrapper().eq(Sensor::getDeviceId, "d1").ne(Sensor::getRegion, Region.SOUTH)
                .in("REGION", List.of(Region.NORTH, "SOUTH")).orderByTimeDesc().limit(10).offset(5).toQuery();
        assertEquals(List.of(TagFilter.eq("device_id", "d1"), TagFilter.ne("region", "SOUTH"),
                TagFilter.in("region", List.of("NORTH", "SOUTH"))), query.filters());
        assertEquals(10, query.limit());
        assertEquals(5, query.offset());
        assertEquals("DESC", query.order().name());
    }

    @Test
    void addsConditionsDynamically() {
        String missing = null;
        TsQueryWrapper<Sensor> wrapper = wrapper().eq(missing != null, Sensor::getDeviceId, missing)
                .ne(false, "device_id", null).in(false, Sensor::getRegion, List.of()).in(false, "region", null);
        TsQuery before = wrapper.toQuery();
        assertEquals(List.of(), before.filters());
        for (String device : List.of("a", "b")) {
            wrapper.ne(true, Sensor::getDeviceId, device);
        }
        assertEquals(2, wrapper.toQuery().filters().size());
        assertEquals(List.of(), before.filters());
    }

    @Test
    void refusesMissingValuesInsteadOfWideningTheQuery() {
        rejects("null", () -> wrapper().eq(Sensor::getDeviceId, null));
        rejects("null", () -> wrapper().in(Sensor::getDeviceId, Arrays.asList("a", null)));
        rejects("No values", () -> wrapper().in(Sensor::getDeviceId, List.of()));
        rejects("No values", () -> wrapper().in("device_id", null));
        rejects("Unsupported value type", () -> wrapper().eq(Sensor::getDeviceId, 1.0));
        rejects("time range", () -> new TsQueryWrapper<>(Sensor.class).toQuery());
    }

    @Test
    void refusesUnknownColumnsAndWrongRoles() {
        rejects("no column", () -> wrapper().eq("x' OR '1'='1", "a"));
        rejects("no column", () -> wrapper().eq("remark", "a"));
        rejects("not a tag", () -> wrapper().groupBy(Sensor::getTime));
        rejects("not a field", () -> wrapper().count(Sensor::getRegion, Average::count));
        rejects("getRemark", () -> wrapper().select(Sensor::getRemark));
        rejects("describe", () -> wrapper().select(Sensor::describe));
        rejects("lambda expression", () -> wrapper().eq(sensor -> sensor.getDeviceId(), "a"));
        rejects("@TsTable", () -> new TsQueryWrapper<>(Average.class));
    }

    @Test
    void buildsFieldFilters() {
        TsQuery query = wrapper().eq(Sensor::getDeviceId, "d1").gt(Sensor::getTemperature, 30).le("URL", 5L)
                .ne(Sensor::isActive, true).in(Sensor::getURL, List.of(1, 2)).between(Sensor::getTemperature, 1, 2.5)
                .ge(false, Sensor::getTemperature, null).between(false, "temperature", null, null).toQuery();
        assertEquals(List.of(TagFilter.eq("device_id", "d1")), query.filters());
        assertEquals(List.of(FieldFilter.gt("temperature", 30.0), FieldFilter.le("URL", 5),
                FieldFilter.ne("active", true), FieldFilter.in("URL", List.of(1, 2)),
                FieldFilter.ge("temperature", 1.0), FieldFilter.le("temperature", 2.5)), query.fieldFilters());
    }

    @Test
    void refusesInvalidFieldValues() {
        rejects("not an integer", () -> wrapper().gt(Sensor::getURL, 1.5));
        rejects("out of range", () -> wrapper().lt(Sensor::getURL, 3_000_000_000L));
        rejects("cannot convert", () -> wrapper().eq(Sensor::getTemperature, "hot"));
        rejects("Unsupported value type", () -> wrapper().gt(Sensor::getTemperature, new java.math.BigDecimal("1")));
        rejects("null", () -> wrapper().eq(Sensor::getTemperature, null));
        rejects("null", () -> wrapper().lt(Sensor::getTemperature, null));
        rejects("null", () -> wrapper().in(Sensor::getURL, Arrays.asList(1, null)));
        rejects("not a field", () -> wrapper().gt(Sensor::getDeviceId, 1));
        rejects("range()", () -> wrapper().ge(Sensor::getTime, 1));
        rejects("cannot convert", () -> wrapper().gt(Sensor::isActive, 1));

        TsQueryWrapper<Sensor> wrapper = wrapper();
        rejects("null", () -> wrapper.between(Sensor::getTemperature, 1, null));
        assertEquals(List.of(), wrapper.toQuery().fieldFilters());
    }

    @Test
    void selectsSomeColumns() {
        TsQuery query = wrapper().select(Sensor::getTime, Sensor::getRegion, Sensor::isOnline, Sensor::isActive,
                Sensor::getURL).select("temperature").toQuery();
        assertEquals(List.of("region"), query.selectTags());
        assertEquals(List.of("isOnline", "active", "URL", "temperature"),
                query.selections().stream().map(Selection::field).toList());
        assertThrows(IllegalArgumentException.class, () -> wrapper().select(Sensor::getRegion).toQuery());
    }

    @Test
    void buildsAggregates() {
        TsQuery query = wrapper().avg(Sensor::getTemperature, Average::avgTemp)
                .aggregate(Aggregation.COUNT, "TEMPERATURE", "count")
                .groupBy(Sensor::getDeviceId).groupBy("region").window(Duration.ofMinutes(5)).fill(Fill.LINEAR).toQuery();
        assertEquals(TsQuery.from("factory", "sensor").range(RANGE)
                .select(Selection.avg("temperature").as("avg_temp"), Selection.count("temperature").as("count"))
                .groupByTag("device_id", "region").window(Duration.ofMinutes(5)).fill(Fill.LINEAR).build(), query);

        List<Aggregation> functions = wrapper().count(Sensor::getURL, Average::count)
                .sum(Sensor::getURL, Meter::total).avg(Sensor::getURL, Average::avgTemp)
                .aggregate(Aggregation.MIN, "url", "a").aggregate(Aggregation.MAX, "url", "b")
                .aggregate(Aggregation.FIRST, "url", "c").aggregate(Aggregation.LAST, "url", "d")
                .toQuery().selections().stream().map(Selection::aggregation).toList();
        assertEquals(List.of(Aggregation.values()), functions);
        assertEquals(List.of(Aggregation.MIN), wrapper().min(Sensor::getURL, Meter::total).toQuery()
                .selections().stream().map(Selection::aggregation).toList());
        assertEquals(List.of(Aggregation.MAX, Aggregation.FIRST), wrapper().max(Sensor::getURL, Meter::total)
                .first(Sensor::getURL, Average::count).toQuery().selections().stream().map(Selection::aggregation).toList());
        assertEquals(Aggregation.LAST, wrapper().last(Sensor::getURL, Meter::total).toQuery()
                .selections().get(0).aggregation());
        assertThrows(IllegalArgumentException.class,
                () -> wrapper().select(Sensor::getURL).avg(Sensor::getURL, Average::avgTemp).toQuery());
    }

    @Test
    void executesThroughTemplate() {
        List<TsQuery> queries = new ArrayList<>();
        QueryResult[] result = new QueryResult[1];
        TsdbTemplate template = new TsdbTemplate(TsdbClients.create(new FakeExecutor() {
            @Override
            public QueryResult query(TsQuery query) {
                queries.add(query);
                return result[0];
            }
        }, TsdbConfig.builder().driver("fake").url("x").database("main").build(), ClientOptions.DEFAULT));

        result[0] = QueryResult.of(List.of("time", "device", "total"), List.of(List.of(T0, "d1", 5L)));
        assertEquals(List.of(new Meter(T0, "d1", 5L)), template.list(
                new TsQueryWrapper<>(Meter.class).range(RANGE).eq(Meter::device, "d1")));
        assertEquals("main", queries.get(0).database());

        result[0] = QueryResult.of(List.of("time", "device_id", "avg_temp"), List.of(List.of(T0, "d1", 1.5)));
        TsQueryWrapper<Sensor> average = wrapper().avg(Sensor::getTemperature, Average::avgTemp)
                .groupBy(Sensor::getDeviceId).window(Duration.ofHours(1));
        assertEquals(List.of(new Average(T0, "d1", 1.5, null)), template.list(average, Average.class));

        // 结果类型接收不了聚合值时，不能悄悄返回空属性
        rejects("avg_temp", () -> template.list(average, Meter.class));
        rejects("avg_temp", () -> template.list(average));
        assertEquals(2, queries.size());

        // Map 不需要对应的属性，键是列名
        List<Map<String, Object>> maps = List.of(Map.of("time", T0, "device_id", "d1", "avg_temp", 1.5));
        assertEquals(maps, template.listMaps(average));
        assertEquals(maps, template.queryMaps(average.toQuery()));
        assertEquals(queries.get(1), queries.get(2));
        assertEquals(queries.get(1), queries.get(3));
    }
}
