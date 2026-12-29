package com.trionesdev.tsdb.api.query;

import com.trionesdev.tsdb.api.model.Point;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 与数据库无关的查询。复杂查询请使用原生语句。
 *
 * <p>各驱动必须遵守的语义：
 * <ul>
 *   <li>时间范围为 {@code [start, end)}，多个过滤条件之间为 AND。</li>
 *   <li>输出列依次为：{@code time}（原始查询和窗口查询才有）、标签列、选择列。</li>
 *   <li>窗口按 UTC epoch 对齐，{@code time} 为窗口起始时间，因此首个窗口的起始时间可能早于 start。</li>
 *   <li>有 {@code time} 列时按时间排序，相同时间的行顺序不定；没有时整体顺序不定。</li>
 *   <li>limit 和 offset 作用于排序后的整个结果集，而不是每个分组。</li>
 * </ul>
 *
 * @param database     null 表示使用客户端的默认数据库
 * @param filters      标签过滤条件
 * @param fieldFilters 字段过滤条件，在聚合之前作用于原始数据
 * @param window       null 表示不按时间开窗
 * @param selectTags   原始查询附带输出的标签
 * @param groupByTags  聚合查询的分组标签
 * @param limit        null 表示不限制
 */
public record TsQuery(String database, String table, TimeRange range, List<TagFilter> filters,
                      List<FieldFilter> fieldFilters, List<Selection> selections, List<String> selectTags,
                      List<String> groupByTags, Duration window, Fill fill, Order order, Integer limit, long offset) {
    public TsQuery {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(fill, "fill");
        Objects.requireNonNull(order, "order");
        filters = List.copyOf(filters);
        fieldFilters = List.copyOf(fieldFilters);
        selections = List.copyOf(selections);
        selectTags = List.copyOf(selectTags);
        groupByTags = List.copyOf(groupByTags);

        check(!selections.isEmpty(), "At least one selection is required");
        boolean aggregated = selections.get(0).isAggregated();
        check(selections.stream().allMatch(s -> s.isAggregated() == aggregated),
                "Raw and aggregated selections cannot be mixed");
        check(aggregated || (window == null && groupByTags.isEmpty()),
                "window and groupByTag require aggregated selections");
        check(!aggregated || selectTags.isEmpty(), "Use groupByTag instead of selectTag in aggregated queries");
        check(window == null || (!window.isZero() && !window.isNegative()), "window must be positive");
        check(fill == Fill.NONE || window != null, "fill requires a window");
        check(limit == null || limit > 0, "limit must be positive");
        check(offset >= 0, "offset must not be negative");
        check(offset == 0 || limit != null, "offset requires a limit");

        Set<String> columns = new HashSet<>();
        columns.add(Point.TIME);
        List<String> outputs = new ArrayList<>(selectTags);
        outputs.addAll(groupByTags);
        selections.forEach(s -> outputs.add(s.alias()));
        for (String column : outputs) {
            check(columns.add(column.toLowerCase(Locale.ROOT)), "Duplicate or reserved output column: " + column);
        }
    }

    public static Builder from(String table) {
        return new Builder(null, table);
    }

    public static Builder from(String database, String table) {
        return new Builder(database, table);
    }

    public boolean isAggregated() {
        return selections.get(0).isAggregated();
    }

    public TsQuery withDatabase(String newDatabase) {
        return new TsQuery(newDatabase, table, range, filters, fieldFilters, selections, selectTags, groupByTags,
                window, fill, order, limit, offset);
    }

    public TsQuery withRange(TimeRange newRange) {
        return new TsQuery(database, table, newRange, filters, fieldFilters, selections, selectTags, groupByTags,
                window, fill, order, limit, offset);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    public static final class Builder {
        private final String database;
        private final String table;
        private final List<TagFilter> filters = new ArrayList<>();
        private final List<FieldFilter> fieldFilters = new ArrayList<>();
        private final List<Selection> selections = new ArrayList<>();
        private final List<String> selectTags = new ArrayList<>();
        private final List<String> groupByTags = new ArrayList<>();
        private TimeRange range;
        private Duration window;
        private Fill fill = Fill.NONE;
        private Order order = Order.ASC;
        private Integer limit;
        private long offset;

        private Builder(String database, String table) {
            this.database = database;
            this.table = table;
        }

        /** 必填，避免无意的全表扫描。 */
        public Builder range(TimeRange range) {
            this.range = range;
            return this;
        }

        public Builder range(Instant start, Instant end) {
            return range(new TimeRange(start, end));
        }

        /**
         * 添加过滤条件，标签和字段条件可以混合传入，与已有的条件之间都是 AND。字段条件在聚合之前过滤原始数据。
         * 不生效的条件被忽略；没有任何生效的条件时，查询时间范围内的全部数据。
         */
        public Builder where(Filter... conditions) {
            for (Filter condition : List.of(conditions)) {
                if (condition instanceof TagFilter filter) {
                    filters.add(filter);
                } else if (condition instanceof FieldFilter filter) {
                    fieldFilters.add(filter);
                }
            }
            return this;
        }

        public Builder select(String... fields) {
            for (String field : fields) {
                selections.add(Selection.raw(field));
            }
            return this;
        }

        public Builder select(Selection... items) {
            selections.addAll(List.of(items));
            return this;
        }

        public Builder selectTag(String... tags) {
            selectTags.addAll(List.of(tags));
            return this;
        }

        public Builder groupByTag(String... tags) {
            groupByTags.addAll(List.of(tags));
            return this;
        }

        public Builder window(Duration window) {
            this.window = window;
            return this;
        }

        public Builder fill(Fill fill) {
            this.fill = fill;
            return this;
        }

        public Builder orderByTime(Order order) {
            this.order = order;
            return this;
        }

        public Builder limit(int limit) {
            this.limit = limit;
            return this;
        }

        public Builder offset(long offset) {
            this.offset = offset;
            return this;
        }

        public TsQuery build() {
            return new TsQuery(database, table, range, filters, fieldFilters, selections, selectTags, groupByTags,
                    window, fill, order, limit, offset);
        }
    }
}
