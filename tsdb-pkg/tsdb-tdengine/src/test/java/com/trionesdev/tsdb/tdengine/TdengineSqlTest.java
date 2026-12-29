package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TdengineSqlTest {
    private static final Instant T0 = Instant.ofEpochSecond(1);
    private static final TimeRange RANGE = new TimeRange(T0, T0.plusSeconds(1));

    private final TdengineSql sql = new TdengineSql("ts", 64);

    private static TsQuery.Builder query() {
        return TsQuery.from("db", "Sensor").range(RANGE);
    }

    @Test
    void translatesRawQueryAndEscapesValues() {
        assertEquals("SELECT `ts` AS `time`, `device`, `v` AS `v` FROM `db`.`sensor`"
                        + " WHERE `ts` >= 1000000 AND `ts` < 2000000 AND `device` = 'a\\\\\\' OR 1=1'"
                        + " AND `region` IN ('x', 'y') ORDER BY `time` DESC LIMIT 10 OFFSET 5",
                sql.query(query().select("V").selectTag("Device")
                        .where(TagFilter.eq("Device", "a\\' OR 1=1"), TagFilter.in("region", List.of("x", "y")))
                        .orderByTime(Order.DESC).limit(10).offset(5).build(), TimePrecision.MICROSECONDS));
    }

    @Test
    void translatesFieldFilters() {
        String statement = sql.query(query().select("v").where(TagFilter.eq("device", "a"))
                .where(FieldFilter.eq("s", "it's"), FieldFilter.ne("b", true), FieldFilter.gt("i", -5),
                        FieldFilter.ge("f", 0.5f), FieldFilter.lt("d", 1e-7), FieldFilter.le("l", Long.MAX_VALUE),
                        FieldFilter.in("i", List.of(1, 2)), FieldFilter.eq("f", 0.1f)).build(), TimePrecision.MILLISECONDS);
        assertEquals("SELECT `ts` AS `time`, `v` AS `v` FROM `db`.`sensor` WHERE `ts` >= 1000 AND `ts` < 2000"
                + " AND `device` = 'a' AND `s` = 'it\\'s' AND `b` <> true AND `i` > -5"
                + " AND `f` >= 0.5 AND `d` < 1.0E-7 AND `l` <= 9223372036854775807"
                + " AND (`i` = 1 OR `i` = 2) AND `f` = 0.10000000149011612 ORDER BY `time` ASC", statement);
    }

    @Test
    void appliesLimitOutsideOfPartitions() {
        assertEquals("SELECT * FROM (SELECT _wstart AS `time`, `device`, AVG(`v`) AS `avg_v` FROM `db`.`sensor`"
                        + " WHERE `ts` >= 1000 AND `ts` < 2000 PARTITION BY `device` INTERVAL(100a) FILL(PREV))"
                        + " ORDER BY `time` ASC LIMIT 3",
                sql.query(query().select(Selection.avg("v")).groupByTag("device").window(Duration.ofMillis(100))
                        .fill(Fill.PREVIOUS).limit(3).build(), TimePrecision.MILLISECONDS));
    }

    @Test
    void translatesAggregateWithoutWindow() {
        assertEquals("SELECT `device`, LAST(`v`) AS `last_v` FROM `db`.`sensor`"
                        + " WHERE `ts` >= 1000 AND `ts` < 2000 PARTITION BY `device`",
                sql.query(query().select(Selection.last("v")).groupByTag("device").build(),
                        TimePrecision.MILLISECONDS));
    }

    @Test
    void translatesDeleteAndCreateTable() {
        assertEquals("DELETE FROM `db`.`sensor` WHERE `ts` >= 1000 AND `ts` < 2000 AND `device` = 'a'",
                sql.delete(new DeleteRequest("db", "sensor", RANGE, List.of(TagFilter.eq("device", "a"))),
                        TimePrecision.MILLISECONDS));
        assertEquals("CREATE STABLE IF NOT EXISTS `db`.`sensor` (`ts` TIMESTAMP, `v` NCHAR(64))"
                        + " TAGS (`device` NCHAR(64))",
                sql.createTable("db", new TableSchema("sensor", List.of("device"), Map.of("v", DataType.STRING))));
        assertThrows(IllegalArgumentException.class, () -> sql.createTable("db",
                new TableSchema("sensor", List.of(), Map.of("v", DataType.STRING))));
    }

    @Test
    void insertsIntoOneSubTablePerTagSet() {
        Point a1 = Point.builder("Sensor").tag("Device", "a").field("v", 1.5).timestamp(T0).build();
        Point a2 = Point.builder("sensor").tag("device", "a").field("V", 2.5).timestamp(T0.plusSeconds(1)).build();
        Point b = Point.builder("sensor").tag("device", "b").field("v", true).timestamp(T0).build();
        String subA = TdengineSql.subTable("sensor", Map.of("device", "a"));
        String subB = TdengineSql.subTable("sensor", Map.of("device", "b"));
        assertEquals("INSERT INTO `db`.`" + subA + "` USING `db`.`sensor` (`device`) TAGS ('a') (`ts`, `v`) VALUES"
                        + " (1000, 1.5) (2000, 2.5) `db`.`" + subB
                        + "` USING `db`.`sensor` (`device`) TAGS ('b') (`ts`, `v`) VALUES (1000, true)",
                sql.insert("db", List.of(a1, a2, b), TimePrecision.MILLISECONDS));
    }

    @Test
    void subTableNamesAreStableAndUnambiguous() {
        assertEquals("s_", TdengineSql.subTable("t", Map.of("a", "1")).substring(0, 2));
        assertEquals(TdengineSql.subTable("t", new java.util.TreeMap<>(Map.of("a", "1", "b", "2"))),
                TdengineSql.subTable("T", Map.of("b", "2", "a", "1")));
        assertNotEquals(TdengineSql.subTable("t", Map.of("a", "1|b=1:2")),
                TdengineSql.subTable("t", Map.of("a", "1", "b", "2")));
    }

    @Test
    void rejectsBackticksInIdentifiers() {
        assertThrows(IllegalArgumentException.class, () -> TdengineSql.identifier("a` or `b"));
    }

    @Test
    void usesDatabasePrecision() {
        TimeRange range = new TimeRange(T0.plusNanos(1000), T0.plusNanos(2000));
        TsQuery query = TsQuery.from("db", "sensor").range(range).select(Selection.avg("v"))
                .window(Duration.ofMillis(20)).build();
        assertEquals("SELECT _wstart AS `time`, AVG(`v`) AS `avg_v` FROM `db`.`sensor`"
                + " WHERE `ts` >= 1000001 AND `ts` < 1000002 INTERVAL(20000u) ORDER BY `time` ASC",
                sql.query(query, TimePrecision.MICROSECONDS));
        assertEquals("SELECT _wstart AS `time`, AVG(`v`) AS `avg_v` FROM `db`.`sensor`"
                + " WHERE `ts` >= 1000001000 AND `ts` < 1000002000 INTERVAL(20000000b) ORDER BY `time` ASC",
                sql.query(query, TimePrecision.NANOSECONDS));

        List<Point> points = List.of(Point.builder("sensor").tag("device", "a").field("v", 1)
                .timestamp(range.start()).build());
        assertTrue(sql.insert("db", points, TimePrecision.MICROSECONDS).endsWith(" VALUES (1000001, 1)"));
        assertTrue(sql.insert("db", points, TimePrecision.NANOSECONDS).endsWith(" VALUES (1000001000, 1)"));
    }
}
