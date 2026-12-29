package com.trionesdev.tsdb.iotdb;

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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** 生成 IoTDB 表模型 SQL。 */
final class IotdbSql {
    private IotdbSql() {
    }

    static String identifier(String name) {
        return '"' + name.replace("\"", "\"\"") + '"';
    }

    static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    static String table(String database, String table) {
        return identifier(database) + "." + identifier(table);
    }

    static String query(TsQuery query, TimePrecision precision) {
        boolean windowed = query.window() != null;
        List<String> tags = query.isAggregated() ? query.groupByTags() : query.selectTags();

        List<String> columns = new ArrayList<>();
        if (windowed) {
            columns.add((query.fill() == Fill.NONE ? "date_bin(" : "date_bin_gapfill(")
                    + duration(query.window(), precision) + ", time) AS " + identifier(Point.TIME));
        } else if (!query.isAggregated()) {
            columns.add("time");
        }
        tags.forEach(tag -> columns.add(identifier(tag)));
        query.selections().forEach(selection -> columns.add(selection(selection)));

        StringBuilder sql = new StringBuilder("SELECT ").append(String.join(", ", columns))
                .append(" FROM ").append(table(query.database(), query.table()))
                .append(" WHERE ").append(where(query.range(), query.filters(), query.fieldFilters(), precision));

        int groupColumns = tags.size() + (windowed ? 1 : 0);
        if (query.isAggregated() && groupColumns > 0) {
            sql.append(" GROUP BY ").append(ordinals(1, groupColumns));
        }
        if (query.fill() == Fill.PREVIOUS || query.fill() == Fill.LINEAR) {
            sql.append(" FILL METHOD ").append(query.fill());
            // PREVIOUS 不分组时，IoTDB 不允许指定时间列
            if (query.fill() == Fill.LINEAR || !tags.isEmpty()) {
                sql.append(" TIME_COLUMN 1");
            }
            if (!tags.isEmpty()) {
                sql.append(" FILL_GROUP ").append(ordinals(2, groupColumns));
            }
        }
        if (windowed || !query.isAggregated()) {
            sql.append(" ORDER BY 1 ").append(query.order());
        }
        if (query.offset() > 0) {
            sql.append(" OFFSET ").append(query.offset());
        }
        if (query.limit() != null) {
            sql.append(" LIMIT ").append(query.limit());
        }
        return sql.toString();
    }

    static String delete(DeleteRequest request, TimePrecision precision) {
        return "DELETE FROM " + table(request.database(), request.table())
                + " WHERE " + where(request.range(), request.filters(), List.of(), precision);
    }

    static String createTable(String database, TableSchema schema) {
        List<String> columns = new ArrayList<>();
        schema.tags().forEach(tag -> columns.add(identifier(tag) + " STRING TAG"));
        schema.fields().forEach((name, type) -> columns.add(identifier(name) + " " + typeName(type) + " FIELD"));
        return "CREATE TABLE IF NOT EXISTS " + table(database, schema.table())
                + " (" + String.join(", ", columns) + ")";
    }

    private static String typeName(DataType type) {
        // DataType 与 IoTDB 的类型同名
        return type.name();
    }

    private static String selection(Selection selection) {
        String field = identifier(selection.field());
        String expression = selection.isAggregated()
                ? selection.aggregation().name().toLowerCase(Locale.ROOT) + "(" + field + ")" : field;
        return expression + " AS " + identifier(selection.alias());
    }

    private static String where(TimeRange range, List<TagFilter> filters, List<FieldFilter> fieldFilters,
                                TimePrecision precision) {
        List<String> conditions = new ArrayList<>();
        conditions.add("time >= " + precision.toEpoch(range.start()));
        conditions.add("time < " + precision.toEpoch(range.end()));
        filters.forEach(filter -> conditions.add(condition(filter)));
        fieldFilters.forEach(filter -> conditions.add(condition(filter)));
        return String.join(" AND ", conditions);
    }

    private static String condition(TagFilter filter) {
        String tag = identifier(filter.tag());
        return switch (filter.operator()) {
            case EQ -> tag + " = " + literal(filter.values().get(0));
            case NE -> tag + " <> " + literal(filter.values().get(0));
            case IN -> filter.values().stream().map(value -> tag + " = " + literal(value))
                    .collect(Collectors.joining(" OR ", "(", ")"));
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
        if (value instanceof Float number) {
            return String.valueOf(number.doubleValue());
        }
        return value instanceof String text ? literal(text) : String.valueOf(value);
    }

    private static String ordinals(int from, int to) {
        return IntStream.rangeClosed(from, to).mapToObj(String::valueOf).collect(Collectors.joining(", "));
    }

    private static String duration(Duration window, TimePrecision precision) {
        long nanos = window.toNanos();
        long nanosPerUnit = switch (precision) {
            case MILLISECONDS -> 1_000_000;
            case MICROSECONDS -> 1_000;
            case NANOSECONDS -> 1;
        };
        if (nanos % nanosPerUnit != 0) {
            throw new IllegalArgumentException("Window " + window + " is finer than database precision " + precision);
        }
        String unit = switch (precision) {
            case MILLISECONDS -> "ms";
            case MICROSECONDS -> "us";
            case NANOSECONDS -> "ns";
        };
        return nanos / nanosPerUnit + unit;
    }
}
