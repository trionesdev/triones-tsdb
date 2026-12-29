package com.trionesdev.tsdb.influxdb3;

import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TsQuery;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** 生成 InfluxDB 3 SQL（DataFusion 方言）。 */
final class InfluxSql {
    private InfluxSql() {
    }

    static String identifier(String name) {
        return '"' + LineProtocol.lower(name).replace("\"", "\"\"") + '"';
    }

    static String literal(Object value) {
        if (value instanceof String text) {
            return "'" + text.replace("'", "''") + "'";
        }
        // 与写入时一致，使用 FLOAT 的精确值
        return value instanceof Float number ? String.valueOf(number.doubleValue()) : String.valueOf(value);
    }

    static String query(TsQuery query) {
        boolean windowed = query.window() != null;
        List<String> tags = query.isAggregated() ? query.groupByTags() : query.selectTags();

        List<String> columns = new ArrayList<>();
        if (windowed) {
            columns.add((query.fill() == Fill.NONE ? "date_bin(" : "date_bin_gapfill(")
                    + interval(query.window()) + ", time) AS " + identifier(Point.TIME));
        } else if (!query.isAggregated()) {
            columns.add("time");
        }
        tags.forEach(tag -> columns.add(identifier(tag)));
        query.selections().forEach(selection -> columns.add(selection(selection, query.fill())));

        StringBuilder sql = new StringBuilder("SELECT ").append(String.join(", ", columns))
                .append(" FROM ").append(identifier(query.table()))
                .append(" WHERE ").append(where(query));
        int groupColumns = tags.size() + (windowed ? 1 : 0);
        if (query.isAggregated() && groupColumns > 0) {
            sql.append(" GROUP BY ").append(IntStream.rangeClosed(1, groupColumns).mapToObj(String::valueOf)
                    .collect(Collectors.joining(", ")));
        }
        if (windowed || !query.isAggregated()) {
            sql.append(" ORDER BY 1 ").append(query.order());
        }
        if (query.limit() != null) {
            sql.append(" LIMIT ").append(query.limit());
        }
        if (query.offset() > 0) {
            sql.append(" OFFSET ").append(query.offset());
        }
        return sql.toString();
    }

    private static String selection(Selection selection, Fill fill) {
        String field = identifier(selection.field());
        String alias = " AS " + identifier(selection.alias());
        if (!selection.isAggregated()) {
            return field + alias;
        }
        String value = switch (selection.aggregation()) {
            case COUNT -> "count(" + field + ")";
            case SUM -> "sum(" + field + ")";
            case AVG -> "avg(" + field + ")";
            case MIN -> "min(" + field + ")";
            case MAX -> "max(" + field + ")";
            // 与 first_value 不同，selector 函数忽略空值
            case FIRST -> "selector_first(" + field + ", time)";
            case LAST -> "selector_last(" + field + ", time)";
        };
        String filled = switch (fill) {
            case NONE, NULL -> value;
            case PREVIOUS -> "locf(" + value + ")";
            case LINEAR -> "interpolate(" + value + ")";
        };
        // selector 函数返回结构体。填充函数只接受聚合结果本身，因此填充之后才能取值
        return switch (selection.aggregation()) {
            case FIRST, LAST -> filled + "['value']" + alias;
            default -> filled + alias;
        };
    }

    private static String where(TsQuery query) {
        List<String> conditions = new ArrayList<>();
        conditions.add("time >= '" + query.range().start() + "'");
        conditions.add("time < '" + query.range().end() + "'");
        query.filters().forEach(filter -> conditions.add(condition(filter)));
        query.fieldFilters().forEach(filter -> conditions.add(condition(filter)));
        return String.join(" AND ", conditions);
    }

    private static String condition(TagFilter filter) {
        String tag = identifier(filter.tag());
        return switch (filter.operator()) {
            case EQ -> tag + " = " + literal(filter.values().get(0));
            case NE -> tag + " <> " + literal(filter.values().get(0));
            case IN -> tag + " IN (" + literals(filter.values()) + ")";
        };
    }

    private static String condition(FieldFilter filter) {
        String field = identifier(filter.field());
        String first = literal(filter.values().get(0));
        return switch (filter.operator()) {
            case EQ -> field + " = " + first;
            case NE -> field + " <> " + first;
            case GT -> field + " > " + first;
            case GE -> field + " >= " + first;
            case LT -> field + " < " + first;
            case LE -> field + " <= " + first;
            case IN -> field + " IN (" + literals(filter.values()) + ")";
        };
    }

    private static String literals(List<?> values) {
        return values.stream().map(InfluxSql::literal).collect(Collectors.joining(", "));
    }

    /** date_bin 默认以 UTC epoch 为起点对齐。 */
    private static String interval(Duration window) {
        long nanos = window.toNanos();
        long[] sizes = {1_000_000_000, 1_000_000, 1_000, 1};
        String[] units = {"seconds", "milliseconds", "microseconds", "nanoseconds"};
        int unit = 0;
        while (nanos % sizes[unit] != 0) {
            unit++;
        }
        return "INTERVAL '" + nanos / sizes[unit] + " " + units[unit] + "'";
    }
}
