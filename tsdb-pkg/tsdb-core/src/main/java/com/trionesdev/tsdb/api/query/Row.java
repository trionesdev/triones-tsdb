package com.trionesdev.tsdb.api.query;

import com.trionesdev.tsdb.api.model.Point;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 查询结果中的一行。类型化取值方法对空值返回 null，类型不符时抛出 {@link ClassCastException}。 */
public final class Row {
    private final Map<String, Integer> index;
    private final List<Object> values;

    Row(Map<String, Integer> index, List<?> values) {
        this.index = index;
        this.values = Collections.unmodifiableList(new ArrayList<>(values));
    }

    public List<Object> values() {
        return values;
    }

    /** @throws IllegalArgumentException 列不存在 */
    public Object get(String column) {
        Integer position = index.get(column);
        if (position == null) {
            throw new IllegalArgumentException("No such column: " + column);
        }
        return values.get(position);
    }

    public Instant getTime() {
        return (Instant) get(Point.TIME);
    }

    public String getString(String column) {
        return (String) get(column);
    }

    public Boolean getBoolean(String column) {
        return (Boolean) get(column);
    }

    /** 小数部分会被舍去。 */
    public Long getLong(String column) {
        Number number = (Number) get(column);
        return number == null ? null : number.longValue();
    }

    public Double getDouble(String column) {
        Number number = (Number) get(column);
        return number == null ? null : number.doubleValue();
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
