package com.trionesdev.tsdb.api.query;

import java.time.Instant;
import java.util.Collection;

/** 查询结果中一列的类型，决定该列非空值的 Java 类型。 */
public enum ColumnType {
    /** {@link Boolean} */
    BOOLEAN,
    /** {@link Integer} */
    INT32,
    /** {@link Long} */
    INT64,
    /** {@link Float} */
    FLOAT,
    /** {@link Double} */
    DOUBLE,
    /** {@link String} */
    STRING,
    /** {@link Instant} */
    TIMESTAMP,
    /** 数据库没有提供类型，或是本接口无法表示的类型，值的 Java 类型不确定。 */
    UNKNOWN;

    /** 返回值对应的类型，null 和其他类型的值为 {@link #UNKNOWN}。 */
    public static ColumnType of(Object value) {
        if (value instanceof Boolean) return BOOLEAN;
        if (value instanceof Integer) return INT32;
        if (value instanceof Long) return INT64;
        if (value instanceof Float) return FLOAT;
        if (value instanceof Double) return DOUBLE;
        if (value instanceof String) return STRING;
        if (value instanceof Instant) return TIMESTAMP;
        return UNKNOWN;
    }

    /** 由一列的值推断类型。没有非空值，或各值的类型不同时为 {@link #UNKNOWN}。 */
    public static ColumnType infer(Collection<?> values) {
        ColumnType result = null;
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            ColumnType type = of(value);
            if (result != null && result != type) {
                return UNKNOWN;
            }
            result = type;
        }
        return result == null ? UNKNOWN : result;
    }
}
