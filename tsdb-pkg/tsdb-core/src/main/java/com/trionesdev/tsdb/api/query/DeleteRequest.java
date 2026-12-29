package com.trionesdev.tsdb.api.query;

import java.util.List;
import java.util.Objects;

/**
 * 按时间范围删除数据，可附加标签条件（AND）。条件只能是 EQ 或 IN：多数时序数据库删除时不支持不等于。
 *
 * @param database null 表示使用客户端的默认数据库
 */
public record DeleteRequest(String database, String table, TimeRange range, List<TagFilter> filters) {
    public DeleteRequest {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(range, "range");
        filters = List.copyOf(filters);
        if (filters.stream().anyMatch(filter -> filter.operator() == TagFilter.Operator.NE)) {
            throw new IllegalArgumentException("Delete supports only EQ and IN tag filters");
        }
    }

    public DeleteRequest(String table, TimeRange range, TagFilter... filters) {
        this(null, table, range, List.of(filters));
    }
}
