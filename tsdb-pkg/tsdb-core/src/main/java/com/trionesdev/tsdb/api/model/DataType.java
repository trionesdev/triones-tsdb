package com.trionesdev.tsdb.api.model;

/** 各数据库都能表达的字段类型。 */
public enum DataType {
    BOOLEAN, INT32, INT64, FLOAT, DOUBLE, STRING;

    /**
     * 返回字段值对应的类型。
     *
     * @throws IllegalArgumentException 值为 null 或类型不受支持
     */
    public static DataType of(Object value) {
        if (value instanceof Boolean) return BOOLEAN;
        if (value instanceof Integer) return INT32;
        if (value instanceof Long) return INT64;
        if (value instanceof Float) return FLOAT;
        if (value instanceof Double) return DOUBLE;
        if (value instanceof String) return STRING;
        throw new IllegalArgumentException("Unsupported field type: "
                + (value == null ? "null" : value.getClass().getName()));
    }
}
