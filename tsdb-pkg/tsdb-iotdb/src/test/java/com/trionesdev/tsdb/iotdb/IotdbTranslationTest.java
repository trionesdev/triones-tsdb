package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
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
    void translatesWindowedFillPerGroup() {
        String sql = IotdbSql.query(query().select(Selection.avg("v")).groupByTag("device")
                .window(Duration.ofMillis(100)).fill(Fill.LINEAR).build(), TimePrecision.MILLISECONDS);
        assertEquals("SELECT date_bin_gapfill(100ms, time) AS \"time\", \"device\", avg(\"v\") AS \"avg_v\""
                + " FROM \"db\".\"sensor\" WHERE time >= 1000 AND time < 2000 GROUP BY 1, 2"
                + " FILL METHOD LINEAR TIME_COLUMN 1 FILL_GROUP 2 ORDER BY 1 ASC", sql);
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
}
