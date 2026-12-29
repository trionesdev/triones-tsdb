package com.trionesdev.tsdb.api.model;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** 数据库存储时间戳的精度。 */
public enum TimePrecision {
    MILLISECONDS(ChronoUnit.MILLIS, 1_000L),
    MICROSECONDS(ChronoUnit.MICROS, 1_000_000L),
    NANOSECONDS(ChronoUnit.NANOS, 1_000_000_000L);

    private final ChronoUnit unit;
    private final long unitsPerSecond;
    private final long nanosPerUnit;

    TimePrecision(ChronoUnit unit, long unitsPerSecond) {
        this.unit = unit;
        this.unitsPerSecond = unitsPerSecond;
        this.nanosPerUnit = 1_000_000_000L / unitsPerSecond;
    }

    /** 该精度能否无损表示给定时间。 */
    public boolean isExact(Instant instant) {
        return instant.getNano() % nanosPerUnit == 0;
    }

    /** 向过去方向截断到该精度。 */
    public Instant floor(Instant instant) {
        return instant.truncatedTo(unit);
    }

    /** 向未来方向取整到该精度，用于换算查询边界。 */
    public Instant ceil(Instant instant) {
        return isExact(instant) ? instant : floor(instant).plus(1, unit);
    }

    /** 把超出该精度可表示范围（见 {@link #toEpoch}）的时间换成最接近的边界，用于换算查询边界。 */
    public Instant clamp(Instant instant) {
        Instant min = Instant.ofEpochSecond(Long.MIN_VALUE / unitsPerSecond);
        Instant max = fromEpoch(Long.MAX_VALUE);
        return instant.isBefore(min) ? min : instant.isAfter(max) ? max : instant;
    }

    /**
     * 转换为该精度的 epoch 值，多余的精度被截断。
     *
     * @throws ArithmeticException 超出 long 范围（纳秒精度约为 1677 至 2262 年）
     */
    public long toEpoch(Instant instant) {
        return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), unitsPerSecond),
                instant.getNano() / nanosPerUnit);
    }

    public Instant fromEpoch(long epoch) {
        return Instant.ofEpochSecond(Math.floorDiv(epoch, unitsPerSecond),
                Math.floorMod(epoch, unitsPerSecond) * nanosPerUnit);
    }
}
