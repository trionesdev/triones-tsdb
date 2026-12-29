package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/** 发送前的校验，不合法时抛出 {@link IllegalArgumentException}。 */
final class Validator {
    private final ClientOptions options;

    Validator(ClientOptions options) {
        this.options = options;
    }

    String database(String name) {
        return match(options.databasePattern(), name, "database");
    }

    String identifier(String name) {
        return match(options.identifierPattern(), name, "identifier");
    }

    /** 校验标识符，并使时间戳符合数据库精度。 */
    Point point(Point point, TimePrecision precision) {
        identifier(point.table());
        point.tags().keySet().forEach(this::identifier);
        point.fields().keySet().forEach(this::identifier);

        Instant timestamp = point.timestamp();
        try {
            precision.toEpoch(timestamp);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Timestamp out of range for " + precision + ": " + timestamp, e);
        }
        if (precision.isExact(timestamp)) {
            return point;
        }
        if (options.precisionLoss() == PrecisionLoss.REJECT) {
            throw new IllegalArgumentException("Timestamp " + timestamp + " is finer than database precision "
                    + precision + "; truncate it or use PrecisionLoss.TRUNCATE");
        }
        return point.withTimestamp(precision.floor(timestamp));
    }

    void query(TsQuery query) {
        identifier(query.table());
        filters(query.filters());
        query.fieldFilters().forEach(filter -> identifier(filter.field()));
        query.selectTags().forEach(this::identifier);
        query.groupByTags().forEach(this::identifier);
        query.selections().forEach(selection -> {
            identifier(selection.field());
            identifier(selection.alias());
        });
    }

    void filters(List<TagFilter> filters) {
        filters.forEach(filter -> identifier(filter.tag()));
    }

    void schema(TableSchema schema) {
        identifier(schema.table());
        schema.tags().forEach(this::identifier);
        schema.fields().keySet().forEach(this::identifier);
    }

    private static String match(Pattern pattern, String name, String kind) {
        if (name == null || !pattern.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid " + kind + " '" + name + "', expected " + pattern);
        }
        return name;
    }
}
