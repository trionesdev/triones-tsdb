package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TsQuery;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IotdbTranslationTest {
    private static final Instant T0 = Instant.ofEpochSecond(1);

    private static TsQuery.Builder query() {
        return TsQuery.from("db", "sensor").range(T0, T0.plusSeconds(1));
    }

    @Test
    void translatesRawQueryAndEscapesValues() {
        String sql = IotdbSql.query(query().select("v").selectTag("device")
                .where(TagFilter.eq("device", "a' OR '1'='1"), TagFilter.in("region", List.of("x", "y")))
                .orderByTime(Order.DESC).limit(10).offset(5).build(), TimePrecision.MICROSECONDS);
        assertEquals("SELECT time, \"device\", \"v\" AS \"v\" FROM \"db\".\"sensor\""
                + " WHERE time >= 1000000 AND time < 2000000 AND \"device\" = 'a'' OR ''1''=''1'"
                + " AND (\"region\" = 'x' OR \"region\" = 'y') ORDER BY 1 DESC OFFSET 5 LIMIT 10", sql);
    }

    @Test
    void translatesFieldFilters() {
        String sql = IotdbSql.query(query().select("v").where(TagFilter.eq("device", "a"))
                .where(FieldFilter.eq("s", "it's"), FieldFilter.ne("b", true), FieldFilter.gt("i", -5),
                        FieldFilter.ge("f", 0.5f), FieldFilter.lt("d", 1e-7), FieldFilter.le("l", Long.MAX_VALUE),
                        FieldFilter.in("i", List.of(1, 2)), FieldFilter.eq("f", 0.1f)).build(), TimePrecision.MILLISECONDS);
        assertEquals("SELECT time, \"v\" AS \"v\" FROM \"db\".\"sensor\" WHERE time >= 1000 AND time < 2000"
                + " AND \"device\" = 'a' AND \"s\" = 'it''s' AND \"b\" <> true AND \"i\" > -5"
                + " AND \"f\" >= 0.5 AND \"d\" < 1.0E-7 AND \"l\" <= 9223372036854775807"
                + " AND (\"i\" = 1 OR \"i\" = 2) AND \"f\" = 0.10000000149011612 ORDER BY 1 ASC", sql);
    }

    @Test
    void translatesWindowedFillPerGroup() {
        String sql = IotdbSql.query(query().select(Selection.avg("v")).groupByTag("device")
                .window(Duration.ofMillis(100)).fill(Fill.LINEAR).build(), TimePrecision.MILLISECONDS);
        assertEquals("SELECT date_bin_gapfill(100ms, time) AS \"time\", \"device\", avg(\"v\") AS \"avg_v\""
                + " FROM \"db\".\"sensor\" WHERE time >= 1000 AND time < 2000 GROUP BY 1, 2"
                + " FILL METHOD LINEAR TIME_COLUMN 1 FILL_GROUP 2 ORDER BY 1 ASC", sql);
    }

    @Test
    void translatesFillWithoutGroups() {
        TsQuery.Builder query = query().select(Selection.avg("v")).window(Duration.ofMillis(100));
        assertTrue(IotdbSql.query(query.fill(Fill.PREVIOUS).build(), TimePrecision.MILLISECONDS)
                .endsWith(" GROUP BY 1 FILL METHOD PREVIOUS ORDER BY 1 ASC"));
        assertTrue(IotdbSql.query(query.fill(Fill.LINEAR).build(), TimePrecision.MILLISECONDS)
                .endsWith(" GROUP BY 1 FILL METHOD LINEAR TIME_COLUMN 1 ORDER BY 1 ASC"));
    }

    @Test
    void rejectsWindowFinerThanPrecision() {
        TsQuery query = query().select(Selection.avg("v")).window(Duration.ofNanos(1500)).build();
        assertThrows(IllegalArgumentException.class, () -> IotdbSql.query(query, TimePrecision.MICROSECONDS));
    }

    @Test
    void groupsPointsByIdenticalColumns() {
        Point.Builder base = Point.builder("Sensor").tag("Device", "d1").timestamp(T0);
        List<Point> points = List.of(
                base.field("V", 1).build(),
                Point.builder("sensor").tag("device", "d2").field("v", 2).timestamp(T0).build(),
                Point.builder("sensor").tag("device", "d3").field("v", 2.5).timestamp(T0).build());
        List<IotdbTablets.Batch> batches = IotdbTablets.of(points, TimePrecision.MILLISECONDS);
        assertEquals(List.of(List.of(0, 1), List.of(2)), batches.stream().map(IotdbTablets.Batch::indexes).toList());
        assertEquals(2, batches.get(0).tablet().getRowSize());
        assertEquals("sensor", batches.get(0).tablet().getTableName());
        assertEquals(1000, batches.get(0).tablet().getTimestamp(1));
    }

    @Test
    void usesDatabasePrecision() {
        TsQuery query = TsQuery.from("db", "sensor").range(T0.plusNanos(1000), T0.plusNanos(2000))
                .select(Selection.avg("v")).window(Duration.ofMillis(20)).build();
        assertEquals("SELECT date_bin(20000us, time) AS \"time\", avg(\"v\") AS \"avg_v\" FROM \"db\".\"sensor\""
                + " WHERE time >= 1000001 AND time < 1000002 GROUP BY 1 ORDER BY 1 ASC",
                IotdbSql.query(query, TimePrecision.MICROSECONDS));
        assertEquals("SELECT date_bin(20000000ns, time) AS \"time\", avg(\"v\") AS \"avg_v\" FROM \"db\".\"sensor\""
                + " WHERE time >= 1000001000 AND time < 1000002000 GROUP BY 1 ORDER BY 1 ASC",
                IotdbSql.query(query, TimePrecision.NANOSECONDS));

        List<Point> points = List.of(Point.builder("sensor").field("v", 1).timestamp(T0.plusNanos(1000)).build());
        assertEquals(1_000_001, IotdbTablets.of(points, TimePrecision.MICROSECONDS).get(0).tablet().getTimestamp(0));
        assertEquals(1_000_001_000, IotdbTablets.of(points, TimePrecision.NANOSECONDS).get(0).tablet().getTimestamp(0));
    }
}
