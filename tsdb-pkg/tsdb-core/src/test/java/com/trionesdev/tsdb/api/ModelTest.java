package com.trionesdev.tsdb.api;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.query.Column;
import com.trionesdev.tsdb.api.query.ColumnType;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Filter;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModelTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private static Point.Builder point() {
        return Point.builder("sensor").timestamp(T0);
    }

    private static TsQuery.Builder query() {
        return TsQuery.from("sensor").range(T0, T0.plusSeconds(60));
    }

    @Test
    void pointNormalizesAndSkipsNullFields() {
        Point point = point().field("a", (short) 1).field("b", null).build();
        assertEquals(1, point.fields().get("a"));
        assertFalse(point.fields().containsKey("b"));
        assertThrows(UnsupportedOperationException.class, () -> point.fields().put("x", 1));
    }

    @Test
    void pointRejectsInvalidContent() {
        assertThrows(IllegalArgumentException.class, () -> point().build());
        assertThrows(IllegalArgumentException.class, () -> point().field("a", Double.NaN).build());
        assertThrows(IllegalArgumentException.class, () -> point().field("a", BigDecimal.ONE).build());
        assertThrows(IllegalArgumentException.class, () -> point().field("Time", 1).build());
        assertThrows(IllegalArgumentException.class, () -> point().tag("id", "x").field("ID", 1).build());
        assertThrows(IllegalArgumentException.class, () -> point().tag("id", null).field("a", 1).build());
    }

    @Test
    void tagsAndFieldsMergeWithExistingOnes() {
        Map<String, Object> fields = new HashMap<>();
        fields.put("a", 2);
        fields.put("b", 1.5);
        fields.put("c", null);
        Map<String, Integer> integers = Map.of("d", 3);
        Point point = point().tag("device", "d1").tags(Map.of("device", "d2", "region", "east"))
                .field("a", 1).fields(fields).fields(integers).field("b", "2.5", DataType.DOUBLE).build();
        assertEquals(Map.of("device", "d2", "region", "east"), point.tags());
        assertEquals(Map.of("a", 2, "b", 2.5, "d", 3), point.fields());

        // 之后修改传入的 Map 不影响数据点
        fields.put("a", 9);
        assertEquals(2, point.fields().get("a"));

        Map<String, String> missing = new HashMap<>();
        missing.put("device", null);
        assertThrows(IllegalArgumentException.class, () -> point().tags(missing).field("a", 1).build());
    }

    @Test
    void fieldsConvertToTheGivenTypes() {
        Map<String, Object> values = new HashMap<>();
        values.put("temperature", 21);
        values.put("Count", "42");
        values.put("online", true);
        values.put("missing", null);
        Map<String, DataType> types = Map.of("temperature", DataType.DOUBLE, "count", DataType.INT64,
                "missing", DataType.DOUBLE, "unused", DataType.STRING);
        assertEquals(Map.of("temperature", 21.0, "Count", 42L, "online", true),
                point().fields(values, types).build().fields());

        String message = assertThrows(IllegalArgumentException.class,
                () -> point().fields(Map.of("a", "x"), Map.of("a", DataType.INT32))).getMessage();
        assertTrue(message.startsWith("Field 'a'"), message);
    }

    @Test
    void fieldConvertsToTheGivenType() {
        assertEquals(21.0, typed(21, DataType.DOUBLE));
        assertEquals(21.5, typed(new BigDecimal("21.5"), DataType.DOUBLE));
        assertEquals(21.5, typed("21.5", DataType.DOUBLE));
        assertEquals(1.5f, typed(1.5, DataType.FLOAT));
        assertEquals(7, typed(7L, DataType.INT32));
        assertEquals(7, typed(7.0, DataType.INT32));
        assertEquals(7L, typed((short) 7, DataType.INT64));
        assertEquals(Long.MAX_VALUE, typed(BigInteger.valueOf(Long.MAX_VALUE), DataType.INT64));
        assertEquals(Long.MIN_VALUE, typed(String.valueOf(Long.MIN_VALUE), DataType.INT64));
        assertEquals(true, typed("TRUE", DataType.BOOLEAN));
        assertEquals(false, typed(false, DataType.BOOLEAN));
        assertEquals("42", typed(42, DataType.STRING));
        assertEquals("true", typed(true, DataType.STRING));
        assertEquals(Map.of("a", 1), point().field("a", 1).field("b", null, DataType.DOUBLE).build().fields());
    }

    @Test
    void fieldRejectsValuesThatDoNotFitTheGivenType() {
        assertNotConvertible(DataType.INT32, 1.5, 1L << 31, "x", "", true, Double.NaN, new BigDecimal("1e999999999"));
        assertNotConvertible(DataType.INT64, 0x1p63, "9223372036854775808");
        assertNotConvertible(DataType.FLOAT, 1e300, "NaN", Float.NaN);
        assertNotConvertible(DataType.DOUBLE, new BigDecimal("1e400"), Double.POSITIVE_INFINITY, false, T0);
        assertNotConvertible(DataType.BOOLEAN, 1, "yes");
        assertNotConvertible(DataType.STRING, T0);
        assertThrows(NullPointerException.class, () -> point().field("a", 1, null));
    }

    private static Object typed(Object value, DataType type) {
        return point().field("a", value, type).build().fields().get("a");
    }

    private static void assertNotConvertible(DataType type, Object... values) {
        for (Object value : values) {
            String message = assertThrows(IllegalArgumentException.class, () -> point().field("a", value, type),
                    () -> value + " to " + type).getMessage();
            assertTrue(message.startsWith("Field 'a'"), message);
        }
    }

    @Test
    void precisionConvertsIncludingBeforeEpoch() {
        for (Instant instant : List.of(T0.plusMillis(123), Instant.ofEpochMilli(-1), Instant.ofEpochMilli(-1500))) {
            for (TimePrecision precision : TimePrecision.values()) {
                assertEquals(instant, precision.fromEpoch(precision.toEpoch(instant)));
            }
        }
        Instant fine = Instant.ofEpochMilli(-1).plusNanos(1);
        assertEquals(Instant.ofEpochMilli(-1), TimePrecision.MILLISECONDS.floor(fine));
        assertEquals(Instant.EPOCH, TimePrecision.MILLISECONDS.ceil(fine));
        assertEquals(-1, TimePrecision.MILLISECONDS.toEpoch(fine));
    }

    @Test
    void queryRejectsInconsistentCombinations() {
        assertThrows(NullPointerException.class, () -> TsQuery.from("sensor").select("a").build());
        assertThrows(IllegalArgumentException.class, () -> query().build());
        assertThrows(IllegalArgumentException.class,
                () -> query().select("a").select(Selection.avg("a")).build());
        assertThrows(IllegalArgumentException.class,
                () -> query().select("a").window(Duration.ofMinutes(1)).build());
        assertThrows(IllegalArgumentException.class,
                () -> query().select(Selection.avg("a")).fill(Fill.LINEAR).build());
        assertThrows(IllegalArgumentException.class,
                () -> query().select(Selection.avg("a"), Selection.avg("a")).build());
        assertEquals("avg_a", query().select(Selection.avg("a")).build().selections().get(0).alias());
    }

    @Test
    void fieldFilterNormalizesAndRejectsInvalidValues() {
        assertEquals(List.of(1, 2L), FieldFilter.in("v", List.of((short) 1, 2L)).values());
        assertThrows(IllegalArgumentException.class, () -> FieldFilter.eq("v", null));
        assertThrows(IllegalArgumentException.class, () -> FieldFilter.eq("v", T0));
        assertThrows(IllegalArgumentException.class, () -> FieldFilter.gt("v", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> FieldFilter.in("v", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new FieldFilter("v", FieldFilter.Operator.LT, List.of("a")));
    }

    @Test
    void deleteRejectsNotEqualFilters() {
        assertThrows(IllegalArgumentException.class, () -> new DeleteRequest("sensor",
                new TimeRange(T0, T0.plusSeconds(1)), TagFilter.ne("device", "a")));
    }

    @Test
    void rowSupportsNullsAndNumericConversion() {
        QueryResult result = QueryResult.of(List.of("time", "a", "b"), List.of(Arrays.asList(T0, 3, null)));
        assertEquals(T0, result.rows().get(0).getTime());
        assertEquals(3.0, result.rows().get(0).getDouble("a"));
        assertNull(result.rows().get(0).getLong("b"));
        assertThrows(IllegalArgumentException.class, () -> result.rows().get(0).get("missing"));
    }

    @Test
    void columnTypesAreInferredFromValues() {
        QueryResult result = QueryResult.of(List.of("time", "a", "b", "mixed", "other"), List.of(
                Arrays.asList(T0, null, null, 1L, BigInteger.ONE), Arrays.asList(T0, 1.5f, null, 1.5, null)));
        assertEquals(List.of(new Column("time", ColumnType.TIMESTAMP), new Column("a", ColumnType.FLOAT),
                new Column("b", ColumnType.UNKNOWN), new Column("mixed", ColumnType.UNKNOWN),
                new Column("other", ColumnType.UNKNOWN)), result.columns());
    }

    @Test
    void rowToMapKeepsOrderNullsAndFirstDuplicate() {
        Map<String, Object> map = QueryResult.of(List.of("z", "a", "z"), List.of(Arrays.asList(1, null, 2)))
                .rows().get(0).toMap();
        assertEquals(List.of("z", "a"), List.copyOf(map.keySet()));
        assertEquals(1, map.get("z"));
        assertNull(map.get("a"));
        assertThrows(UnsupportedOperationException.class, () -> map.put("b", 1));
    }

    @Test
    void resultToMapsKeepsRowOrder() {
        List<Map<String, Object>> maps = QueryResult.of(List.of("time", "v"),
                List.of(List.of(T0, 1.5), Arrays.asList(T0.plusSeconds(1), null))).toMaps();
        assertEquals(2, maps.size());
        assertEquals(Map.of("time", T0, "v", 1.5), maps.get(0));
        assertEquals(T0.plusSeconds(1), maps.get(1).get("time"));
        assertTrue(maps.get(1).containsKey("v"));
        assertNull(maps.get(1).get("v"));
        assertEquals(List.of(), QueryResult.empty().toMaps());
    }

    @Test
    void whereMixesFiltersAndSkipsDisabledOnes() {
        TsQuery query = query().select("v").where(TagFilter.eq("device", "a"), FieldFilter.gt("v", 1),
                TagFilter.in(true, "region", List.of("x", "y")), FieldFilter.le(true, "v", 5)).build();
        assertEquals(List.of(TagFilter.eq("device", "a"), TagFilter.in("region", List.of("x", "y"))), query.filters());
        assertEquals(List.of(FieldFilter.gt("v", 1), FieldFilter.le("v", 5)), query.fieldFilters());

        // 不生效的条件不检查值
        TsQuery unfiltered = query().select("v").where(TagFilter.eq(false, "t", null), TagFilter.ne(false, "t", null),
                TagFilter.in(false, "t", null), FieldFilter.eq(false, "f", null), FieldFilter.ne(false, "f", null),
                FieldFilter.gt(false, "f", null), FieldFilter.ge(false, "f", null), FieldFilter.lt(false, "f", null),
                FieldFilter.le(false, "f", null), FieldFilter.in(false, "f", null)).build();
        assertEquals(query().select("v").build(), unfiltered);

        // 生效的条件照常检查
        assertThrows(IllegalArgumentException.class, () -> TagFilter.in(true, "t", List.of()));
        assertThrows(IllegalArgumentException.class, () -> FieldFilter.eq(true, "f", null));
        assertThrows(NullPointerException.class, () -> query().where((Filter) null));
    }

    @Test
    void enabledFiltersKeepTheirOperator() {
        assertEquals(List.of(TagFilter.eq("t", "a"), TagFilter.ne("t", "a"), FieldFilter.eq("f", 1),
                        FieldFilter.ne("f", 1), FieldFilter.gt("f", 1), FieldFilter.ge("f", 1),
                        FieldFilter.lt("f", 1), FieldFilter.in("f", List.of(1))),
                List.of(TagFilter.eq(true, "t", "a"), TagFilter.ne(true, "t", "a"), FieldFilter.eq(true, "f", 1),
                        FieldFilter.ne(true, "f", 1), FieldFilter.gt(true, "f", 1), FieldFilter.ge(true, "f", 1),
                        FieldFilter.lt(true, "f", 1), FieldFilter.in(true, "f", List.of(1))));
    }

    @Test
    void configToStringHidesSecrets() {
        String text = TsdbConfig.builder().driver("x").url("jdbc:x://root:s3cret@h?secret=s3cret").password("s3cret")
                .token("s3cret").property("key", "s3cret").build().toString();
        assertFalse(text.contains("s3cret"));
    }

    private static TsdbConfig.Builder url(String url) {
        return TsdbConfig.builder().driver("x").url(url);
    }

    @Test
    void readsPropertiesFromUrl() {
        TsdbConfig config = url("h1:1,h2:2?a=1&zone=UTC+8&text=x%26y%3D%25&empty=&b=url&")
                .property("b", "explicit").property("c", "3").build();
        assertEquals("h1:1,h2:2", config.getUrl());
        assertEquals(Map.of("a", "1", "zone", "UTC+8", "text", "x&y=%", "empty", "", "b", "explicit", "c", "3"),
                config.getProperties());
        assertEquals("h:1", url("h:1?").build().getUrl());
    }

    @Test
    void rejectsInvalidUrlParametersWithoutLeakingValues() {
        for (String query : List.of("s3cret", "=s3cret", "a=1&a=s3cret", "a=%zzs3cret", "password=s3cret",
                "user=s3cret", "max-pool-size=s3cret", "connectTimeout=s3cret")) {
            String message = assertThrows(IllegalArgumentException.class, () -> url("h?" + query).build(), query)
                    .getMessage();
            assertFalse(message.contains("s3cret"), message);
        }
    }

    @Test
    void validatesPoolSize() {
        TsdbConfig.Builder builder = TsdbConfig.builder().driver("x").url("x");
        assertEquals(8, builder.build().getMaxPoolSize());
        assertEquals(20, builder.maxPoolSize(20).build().getMaxPoolSize());
        assertThrows(IllegalArgumentException.class, () -> builder.maxPoolSize(0).build());
    }
}
