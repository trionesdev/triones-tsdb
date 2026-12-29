package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** 生成 TDengine 3.x SQL。 */
final class TdengineSql {
    private final String timeColumn;
    private final int stringLength;

    TdengineSql(String timeColumn, int stringLength) {
        this.timeColumn = '`' + timeColumn + '`';
        this.stringLength = stringLength;
    }

    /** 反引号内区分大小写，因此统一转为小写。标识符已由 core 校验，但其格式可由用户放宽，故仍须拒绝反引号。 */
    static String identifier(String name) {
        if (name.indexOf('`') >= 0) {
            throw new IllegalArgumentException("Identifier must not contain a backtick: " + name);
        }
        return '`' + lower(name) + '`';
    }

    static String literal(Object value) {
        return value instanceof String text
                ? "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'" : String.valueOf(value);
    }

    static String table(String database, String table) {
        return identifier(database) + "." + identifier(table);
    }

    static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    String query(TsQuery query, TimePrecision precision) {
        boolean windowed = query.window() != null;
        boolean timed = windowed || !query.isAggregated();
        List<String> tags = query.isAggregated() ? query.groupByTags() : query.selectTags();

        List<String> columns = new ArrayList<>();
        if (timed) {
            columns.add((windowed ? "_wstart" : timeColumn) + " AS " + identifier(Point.TIME));
        }
        tags.forEach(tag -> columns.add(identifier(tag)));
        query.selections().forEach(selection -> columns.add(selection(selection)));

        StringBuilder sql = new StringBuilder("SELECT ").append(String.join(", ", columns))
                .append(" FROM ").append(table(query.database(), query.table()))
                .append(" WHERE ").append(where(query.range(), query.filters(), query.fieldFilters(), precision));
        if (!query.groupByTags().isEmpty()) {
            sql.append(" PARTITION BY ").append(identifiers(query.groupByTags()));
        }
        if (windowed) {
            sql.append(" INTERVAL(").append(duration(query.window(), precision)).append(")");
            if (query.fill() != Fill.NONE) {
                sql.append(" FILL(").append(query.fill() == Fill.PREVIOUS ? "PREV" : query.fill()).append(")");
            }
        }
        if (!query.groupByTags().isEmpty() && query.limit() != null) {
            // 与 PARTITION BY 同级的 LIMIT 作用于每个分组，放到外层才作用于整个结果
            sql.insert(0, "SELECT * FROM (").append(")");
        }
        if (timed) {
            sql.append(" ORDER BY ").append(identifier(Point.TIME)).append(" ").append(query.order());
        }
        if (query.limit() != null) {
            sql.append(" LIMIT ").append(query.limit());
            if (query.offset() > 0) {
                sql.append(" OFFSET ").append(query.offset());
            }
        }
        return sql.toString();
    }

    String delete(DeleteRequest request, TimePrecision precision) {
        return "DELETE FROM " + table(request.database(), request.table())
                + " WHERE " + where(request.range(), request.filters(), List.of(), precision);
    }

    String createTable(String database, TableSchema schema) {
        if (schema.tags().isEmpty()) {
            throw new IllegalArgumentException("TDengine requires at least one tag: " + schema.table());
        }
        List<String> fields = new ArrayList<>();
        fields.add(timeColumn + " TIMESTAMP");
        schema.fields().forEach((name, type) -> fields.add(identifier(name) + " " + typeName(type)));
        return "CREATE STABLE IF NOT EXISTS " + table(database, schema.table())
                + " (" + String.join(", ", fields) + ") TAGS ("
                + schema.tags().stream().map(tag -> identifier(tag) + " " + typeName(DataType.STRING))
                .collect(Collectors.joining(", ")) + ")";
    }

    /** 一条写入多个子表的 INSERT。所有点须属于同一个表，且各有至少一个标签。 */
    String insert(String database, List<Point> points, TimePrecision precision) {
        // 子表和列都相同的点合并为一段
        Map<String, StringBuilder> segments = new LinkedHashMap<>();
        for (Point point : points) {
            Map<String, Object> fields = lowerKeys(point.fields());
            Map<String, Object> tags = lowerKeys(point.tags());
            String columns = fields.keySet().stream().map(TdengineSql::identifier)
                    .collect(Collectors.joining(", "));
            String head = table(database, subTable(point.table(), tags))
                    + " USING " + table(database, point.table())
                    + " (" + identifiers(tags.keySet()) + ") TAGS (" + literals(tags) + ")"
                    + " (" + timeColumn + ", " + columns + ") VALUES";
            segments.computeIfAbsent(head, StringBuilder::new)
                    .append(" (").append(precision.toEpoch(point.timestamp())).append(", ")
                    .append(literals(fields)).append(")");
        }
        return "INSERT INTO " + String.join(" ", segments.values());
    }

    /** 名称只取决于表名和标签，与标签顺序无关；带上长度以避免不同组合拼接后相同。 */
    static String subTable(String table, Map<String, ?> lowerCaseTags) {
        StringBuilder key = new StringBuilder(lower(table));
        new TreeMap<>(lowerCaseTags).forEach((name, value) ->
                key.append('|').append(name).append('=').append(String.valueOf(value).length())
                        .append(':').append(value));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.toString().getBytes(StandardCharsets.UTF_8));
            return "s_" + HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> lowerKeys(Map<String, ?> values) {
        Map<String, Object> result = new TreeMap<>();
        values.forEach((name, value) -> result.put(lower(name), value));
        return result;
    }

    private static String literals(Map<String, Object> values) {
        return values.values().stream().map(TdengineSql::literal).collect(Collectors.joining(", "));
    }

    private static String identifiers(Iterable<String> names) {
        List<String> quoted = new ArrayList<>();
        names.forEach(name -> quoted.add(identifier(name)));
        return String.join(", ", quoted);
    }

    private String typeName(DataType type) {
        return switch (type) {
            case BOOLEAN -> "BOOL";
            case INT32 -> "INT";
            case INT64 -> "BIGINT";
            case FLOAT -> "FLOAT";
            case DOUBLE -> "DOUBLE";
            case STRING -> "NCHAR(" + stringLength + ")";
        };
    }

    private static String selection(Selection selection) {
        String field = identifier(selection.field());
        return (selection.isAggregated() ? selection.aggregation() + "(" + field + ")" : field)
                + " AS " + identifier(selection.alias());
    }

    private String where(TimeRange range, List<TagFilter> filters, List<FieldFilter> fieldFilters,
                         TimePrecision precision) {
        List<String> conditions = new ArrayList<>();
        conditions.add(timeColumn + " >= " + precision.toEpoch(range.start()));
        conditions.add(timeColumn + " < " + precision.toEpoch(range.end()));
        filters.forEach(filter -> conditions.add(condition(filter)));
        fieldFilters.forEach(filter -> conditions.add(condition(filter)));
        return String.join(" AND ", conditions);
    }

    private static String condition(TagFilter filter) {
        String tag = identifier(filter.tag());
        return switch (filter.operator()) {
            case EQ -> tag + " = " + literal(filter.values().get(0));
            case NE -> tag + " <> " + literal(filter.values().get(0));
            case IN -> tag + " IN (" + filter.values().stream().map(TdengineSql::literal)
                    .collect(Collectors.joining(", ")) + ")";
        };
    }

    private static String condition(FieldFilter filter) {
        String field = identifier(filter.field());
        String operator = switch (filter.operator()) {
            case EQ, IN -> " = ";
            case NE -> " <> ";
            case GT -> " > ";
            case GE -> " >= ";
            case LT -> " < ";
            case LE -> " <= ";
        };
        String condition = filter.values().stream().map(value -> field + operator + fieldLiteral(value))
                .collect(Collectors.joining(" OR "));
        return filter.values().size() == 1 ? condition : "(" + condition + ")";
    }

    private static String fieldLiteral(Object value) {
        // 数据库按 DOUBLE 解析小数，因此要写出 FLOAT 的精确值，否则 0.1f 与 0.1 不相等
        return literal(value instanceof Float number ? (Object) number.doubleValue() : value);
    }

    /** 用数据库自身的精度作单位：窗口因此按 UTC 0 点对齐，不受服务端时区影响。 */
    private static String duration(Duration window, TimePrecision precision) {
        long nanosPerUnit = switch (precision) {
            case MILLISECONDS -> 1_000_000;
            case MICROSECONDS -> 1_000;
            case NANOSECONDS -> 1;
        };
        long nanos = window.toNanos();
        if (nanos % nanosPerUnit != 0) {
            throw new IllegalArgumentException("Window " + window + " is finer than database precision " + precision);
        }
        return nanos / nanosPerUnit + switch (precision) {
            case MILLISECONDS -> "a";
            case MICROSECONDS -> "u";
            case NANOSECONDS -> "b";
        };
    }
}
