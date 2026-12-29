package com.trionesdev.tsdb.api.query;

import java.time.Duration;
import java.time.Instant;

/** 左闭右开的时间范围 {@code [start, end)}。 */
public record TimeRange(Instant start, Instant end) {
    public TimeRange {
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("start must be before end: " + start + ", " + end);
        }
    }

    /** 截至当前时刻的最近一段时间。 */
    public static TimeRange last(Duration duration) {
        Instant now = Instant.now();
        return new TimeRange(now.minus(duration), now);
    }
}
