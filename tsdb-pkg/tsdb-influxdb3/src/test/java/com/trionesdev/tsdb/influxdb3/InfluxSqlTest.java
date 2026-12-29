package com.trionesdev.tsdb.influxdb3;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InfluxSqlTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final String RANGE =
            " WHERE time >= '2026-01-01T00:00:00Z' AND time < '2026-01-01T01:00:00Z'";

    private static TsQuery.Builder query() {
        return TsQuery.from("Sensor").range(START, START.plusSeconds(3600));
    }

    @Test
    void rawQuery() {
        assertEquals("SELECT time, \"device\", \"temp\" AS \"temp\" FROM \"sensor\"" + RANGE
                        + " AND \"device\" = 'it''s \\' AND \"region\" IN ('a', 'b') AND \"temp\" > 0.10000000149011612"
                        + " AND \"n\" IN (1, 2) ORDER BY 1 DESC LIMIT 10 OFFSET 5",
                InfluxSql.query(query().selectTag("Device").select("Temp")
                        .where(TagFilter.eq("device", "it's \\"), TagFilter.in("region", List.of("a", "b")))
                        .where(FieldFilter.gt("temp", 0.1f), FieldFilter.in("n", List.of(1, 2)))
                        .orderByTime(Order.DESC).limit(10).offset(5).build()));
    }

    @Test
    void aggregateWithoutWindow() {
        assertEquals("SELECT \"device\", count(\"v\") AS \"count_v\","
                        + " selector_last(\"v\", time)['value'] AS \"last_v\" FROM \"sensor\"" + RANGE + " GROUP BY 1",
                InfluxSql.query(query().groupByTag("device")
                        .select(Selection.count("v"), Selection.last("v")).build()));
        assertEquals("SELECT max(\"v\") AS \"max_v\" FROM \"sensor\"" + RANGE,
                InfluxSql.query(query().select(Selection.max("v")).build()));
    }

    @Test
    void windowsAndFill() {
        TsQuery.Builder query = query().groupByTag("device").select(Selection.avg("v"));
        assertEquals("SELECT date_bin(INTERVAL '300 seconds', time) AS \"time\", \"device\", avg(\"v\") AS \"avg_v\""
                        + " FROM \"sensor\"" + RANGE + " GROUP BY 1, 2 ORDER BY 1 ASC",
                InfluxSql.query(query.window(Duration.ofMinutes(5)).build()));
        assertTrue(InfluxSql.query(query.window(Duration.ofMillis(1500)).fill(Fill.PREVIOUS).build())
                .startsWith("SELECT date_bin_gapfill(INTERVAL '1500 milliseconds', time) AS \"time\", \"device\","
                        + " locf(avg(\"v\")) AS \"avg_v\""));
        assertTrue(InfluxSql.query(query.fill(Fill.LINEAR).build()).contains("interpolate(avg(\"v\")) AS"));
        assertTrue(InfluxSql.query(query.fill(Fill.NULL).build()).contains(", avg(\"v\") AS"));
        assertTrue(InfluxSql.query(query().select(Selection.last("v")).window(Duration.ofMinutes(1))
                .fill(Fill.PREVIOUS).build()).contains("locf(selector_last(\"v\", time))['value'] AS \"last_v\""));
    }
}
