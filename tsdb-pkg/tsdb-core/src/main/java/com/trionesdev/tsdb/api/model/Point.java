package com.trionesdev.tsdb.api.model;

import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 一个数据点。{@code table + tags} 确定一条时间线，同一时间线上每个时间戳对应一行。
 *
 * <p>约束：至少一个字段；字段值类型见 {@link DataType}（Byte、Short 自动转为 Integer）；
 * 浮点数必须有限；列名在 tags 和 fields 之间忽略大小写后必须唯一，且不能为 {@value #TIME}。
 */
public record Point(String table, Map<String, String> tags, Map<String, Object> fields, Instant timestamp) {
    /** 统一的时间列名，保留使用。 */
    public static final String TIME = "time";

    public Point {
        requireName(table, "table");
        Objects.requireNonNull(timestamp, "timestamp");
        Set<String> names = new HashSet<>();
        names.add(TIME);

        Map<String, String> tagCopy = new LinkedHashMap<>();
        tags.forEach((name, value) -> {
            addName(names, name);
            if (value == null || value.isEmpty()) {
                throw new IllegalArgumentException("Tag '" + name + "' must have a non-empty value");
            }
            tagCopy.put(name, value);
        });

        if (fields.isEmpty()) {
            throw new IllegalArgumentException("A point needs at least one field");
        }
        Map<String, Object> fieldCopy = new LinkedHashMap<>();
        fields.forEach((name, value) -> {
            addName(names, name);
            fieldCopy.put(name, normalize(name, value));
        });

        tags = Collections.unmodifiableMap(tagCopy);
        fields = Collections.unmodifiableMap(fieldCopy);
    }

    public static Builder builder(String table) {
        return new Builder(table);
    }

    public Point withTimestamp(Instant newTimestamp) {
        return new Point(table, tags, fields, newTimestamp);
    }

    private static void requireName(String name, String kind) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(kind + " name must not be blank");
        }
    }

    private static void addName(Set<String> names, String name) {
        requireName(name, "column");
        if (!names.add(name.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Duplicate or reserved column name: " + name);
        }
    }

    private static Object normalize(String name, Object value) {
        Object result = value instanceof Byte || value instanceof Short ? ((Number) value).intValue() : value;
        try {
            DataType.of(result);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Field '" + name + "': " + e.getMessage(), e);
        }
        if ((result instanceof Double d && !Double.isFinite(d)) || (result instanceof Float f && !Float.isFinite(f))) {
            throw new IllegalArgumentException("Field '" + name + "' must be a finite number");
        }
        return result;
    }

    public static final class Builder {
        private final String table;
        private final Map<String, String> tags = new LinkedHashMap<>();
        private final Map<String, Object> fields = new LinkedHashMap<>();
        private Instant timestamp;

        private Builder(String table) {
            this.table = table;
        }

        public Builder tag(String name, String value) {
            tags.put(name, value);
            return this;
        }

        /** 添加字段；值为 null 表示该时刻没有此字段，会被忽略。 */
        public Builder field(String name, Object value) {
            if (value != null) {
                fields.put(name, value);
            }
            return this;
        }

        public Builder timestamp(Instant timestamp) {
            this.timestamp = timestamp;
            return this;
        }

        public Point build() {
            return new Point(table, tags, fields, timestamp);
        }
    }
}
