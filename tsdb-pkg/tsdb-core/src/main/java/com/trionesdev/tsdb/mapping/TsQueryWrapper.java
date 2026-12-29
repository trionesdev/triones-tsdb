package com.trionesdev.tsdb.mapping;

import com.trionesdev.tsdb.api.query.Aggregation;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * 按实体构造查询，由 {@link TsdbTemplate#list(TsQueryWrapper)} 执行。可以分步添加条件，非线程安全。
 *
 * <pre>{@code
 * new TsQueryWrapper<>(SensorData.class)
 *         .range(TimeRange.last(Duration.ofDays(1)))
 *         .eq(deviceId != null, SensorData::getDeviceId, deviceId)
 *         .orderByTimeDesc()
 *         .limit(100);
 * }</pre>
 *
 * <ul>
 *   <li>必须设置时间范围。</li>
 *   <li>条件之间为 AND。标签和字段都支持 eq、ne、in；gt、ge、lt、le、between 只支持数值字段。
 *       字段条件在聚合之前作用于原始数据。</li>
 *   <li>字段的值会转换为属性的类型，整数属性遇到小数或超出范围的值时报错。值为 null 或集合为空时报错，而不是忽略该条件；
 *       需要忽略时使用带 {@code condition} 参数的方法，它为 false 时不添加条件。</li>
 *   <li>列可以用方法引用指定，也可以用列名（不是属性名，忽略大小写）指定。
 *       只接受实体中声明的列，因此列名可以来自外部输入。</li>
 *   <li>没有指定选择列和聚合时，查询实体的全部列。</li>
 * </ul>
 */
public final class TsQueryWrapper<T> {
    private final Class<T> entityType;
    private final EntityMapping<T> mapping;
    private final List<TagFilter> filters = new ArrayList<>();
    private final List<FieldFilter> fieldFilters = new ArrayList<>();
    private final List<Selection> selections = new ArrayList<>();
    private final List<String> selectTags = new ArrayList<>();
    private final List<String> groupByTags = new ArrayList<>();
    private boolean selected;
    private TimeRange range;
    private Duration window;
    private Fill fill = Fill.NONE;
    private Order order = Order.ASC;
    private Integer limit;
    private long offset;

    /** @param entityType 带有 {@link TsTable} 的实体类 */
    public TsQueryWrapper(Class<T> entityType) {
        this.entityType = entityType;
        this.mapping = EntityMapping.of(entityType);
        mapping.schema();
    }

    Class<T> entityType() {
        return entityType;
    }

    /** 时间范围，包含开始、不包含结束。 */
    public TsQueryWrapper<T> range(TimeRange range) {
        this.range = Objects.requireNonNull(range, "range");
        return this;
    }

    /** 时间范围 {@code [start, end)}。 */
    public TsQueryWrapper<T> range(Instant start, Instant end) {
        return range(new TimeRange(start, end));
    }

    /** 等于指定值。 */
    public TsQueryWrapper<T> eq(PropertyRef<T, ?> column, Object value) {
        return eq(true, column, value);
    }

    public TsQueryWrapper<T> eq(String column, Object value) {
        return eq(true, column, value);
    }

    public TsQueryWrapper<T> eq(boolean condition, PropertyRef<T, ?> column, Object value) {
        return condition ? equal(TagFilter.Operator.EQ, FieldFilter.Operator.EQ, column(column), value) : this;
    }

    public TsQueryWrapper<T> eq(boolean condition, String column, Object value) {
        return condition ? equal(TagFilter.Operator.EQ, FieldFilter.Operator.EQ, column(column), value) : this;
    }

    /** 不等于指定值。没有该列的数据不匹配。 */
    public TsQueryWrapper<T> ne(PropertyRef<T, ?> column, Object value) {
        return ne(true, column, value);
    }

    public TsQueryWrapper<T> ne(String column, Object value) {
        return ne(true, column, value);
    }

    public TsQueryWrapper<T> ne(boolean condition, PropertyRef<T, ?> column, Object value) {
        return condition ? equal(TagFilter.Operator.NE, FieldFilter.Operator.NE, column(column), value) : this;
    }

    public TsQueryWrapper<T> ne(boolean condition, String column, Object value) {
        return condition ? equal(TagFilter.Operator.NE, FieldFilter.Operator.NE, column(column), value) : this;
    }

    /** 等于其中任意一个值。 */
    public TsQueryWrapper<T> in(PropertyRef<T, ?> column, Collection<?> values) {
        return in(true, column, values);
    }

    public TsQueryWrapper<T> in(String column, Collection<?> values) {
        return in(true, column, values);
    }

    public TsQueryWrapper<T> in(boolean condition, PropertyRef<T, ?> column, Collection<?> values) {
        return condition ? in(column(column), values) : this;
    }

    public TsQueryWrapper<T> in(boolean condition, String column, Collection<?> values) {
        return condition ? in(column(column), values) : this;
    }

    /** 字段大于指定值。 */
    public TsQueryWrapper<T> gt(PropertyRef<T, ?> column, Number value) {
        return gt(true, column, value);
    }

    public TsQueryWrapper<T> gt(String column, Number value) {
        return gt(true, column, value);
    }

    public TsQueryWrapper<T> gt(boolean condition, PropertyRef<T, ?> column, Number value) {
        return condition ? compare(FieldFilter.Operator.GT, column(column), value) : this;
    }

    public TsQueryWrapper<T> gt(boolean condition, String column, Number value) {
        return condition ? compare(FieldFilter.Operator.GT, column(column), value) : this;
    }

    /** 字段大于等于指定值。 */
    public TsQueryWrapper<T> ge(PropertyRef<T, ?> column, Number value) {
        return ge(true, column, value);
    }

    public TsQueryWrapper<T> ge(String column, Number value) {
        return ge(true, column, value);
    }

    public TsQueryWrapper<T> ge(boolean condition, PropertyRef<T, ?> column, Number value) {
        return condition ? compare(FieldFilter.Operator.GE, column(column), value) : this;
    }

    public TsQueryWrapper<T> ge(boolean condition, String column, Number value) {
        return condition ? compare(FieldFilter.Operator.GE, column(column), value) : this;
    }

    /** 字段小于指定值。 */
    public TsQueryWrapper<T> lt(PropertyRef<T, ?> column, Number value) {
        return lt(true, column, value);
    }

    public TsQueryWrapper<T> lt(String column, Number value) {
        return lt(true, column, value);
    }

    public TsQueryWrapper<T> lt(boolean condition, PropertyRef<T, ?> column, Number value) {
        return condition ? compare(FieldFilter.Operator.LT, column(column), value) : this;
    }

    public TsQueryWrapper<T> lt(boolean condition, String column, Number value) {
        return condition ? compare(FieldFilter.Operator.LT, column(column), value) : this;
    }

    /** 字段小于等于指定值。 */
    public TsQueryWrapper<T> le(PropertyRef<T, ?> column, Number value) {
        return le(true, column, value);
    }

    public TsQueryWrapper<T> le(String column, Number value) {
        return le(true, column, value);
    }

    public TsQueryWrapper<T> le(boolean condition, PropertyRef<T, ?> column, Number value) {
        return condition ? compare(FieldFilter.Operator.LE, column(column), value) : this;
    }

    public TsQueryWrapper<T> le(boolean condition, String column, Number value) {
        return condition ? compare(FieldFilter.Operator.LE, column(column), value) : this;
    }

    /** 字段在 {@code [min, max]} 内，包含两端。 */
    public TsQueryWrapper<T> between(PropertyRef<T, ?> column, Number min, Number max) {
        return between(true, column, min, max);
    }

    public TsQueryWrapper<T> between(String column, Number min, Number max) {
        return between(true, column, min, max);
    }

    public TsQueryWrapper<T> between(boolean condition, PropertyRef<T, ?> column, Number min, Number max) {
        return condition ? between(column(column), min, max) : this;
    }

    public TsQueryWrapper<T> between(boolean condition, String column, Number min, Number max) {
        return condition ? between(column(column), min, max) : this;
    }

    /** 选择部分标签和字段，至少要有一个字段。时间总是包含在结果中。 */
    @SafeVarargs
    public final TsQueryWrapper<T> select(PropertyRef<T, ?>... columns) {
        for (PropertyRef<T, ?> column : columns) {
            select(column(column));
        }
        return this;
    }

    public TsQueryWrapper<T> select(String... columns) {
        for (String column : columns) {
            select(column(column));
        }
        return this;
    }

    /** 字段的非空值的个数，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> count(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.COUNT, field, result);
    }

    /** 字段的总和，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> sum(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.SUM, field, result);
    }

    /** 字段的平均值，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> avg(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.AVG, field, result);
    }

    /** 字段的最小值，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> min(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.MIN, field, result);
    }

    /** 字段的最大值，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> max(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.MAX, field, result);
    }

    /** 字段的时间最早的值，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> first(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.FIRST, field, result);
    }

    /** 字段的时间最晚的值，结果放入 result 指定的属性。 */
    public <R> TsQueryWrapper<T> last(PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(Aggregation.LAST, field, result);
    }

    public <R> TsQueryWrapper<T> aggregate(Aggregation function, PropertyRef<T, ?> field, PropertyRef<R, ?> result) {
        return aggregate(function, column(field), PropertyRefs.resolve(result).column());
    }

    /** @param result 结果的列名，对应结果类型中的同名列 */
    public TsQueryWrapper<T> aggregate(Aggregation function, String field, String result) {
        return aggregate(function, column(field), result);
    }

    /** 聚合查询的分组标签。 */
    @SafeVarargs
    public final TsQueryWrapper<T> groupBy(PropertyRef<T, ?>... tags) {
        for (PropertyRef<T, ?> tag : tags) {
            groupByTags.add(tagName(column(tag)));
        }
        return this;
    }

    public TsQueryWrapper<T> groupBy(String... tags) {
        for (String tag : tags) {
            groupByTags.add(tagName(column(tag)));
        }
        return this;
    }

    /** 按时间窗口聚合，见 {@link TsQuery}。 */
    public TsQueryWrapper<T> window(Duration window) {
        this.window = window;
        return this;
    }

    /** 没有数据的窗口如何填充，默认不输出。 */
    public TsQueryWrapper<T> fill(Fill fill) {
        this.fill = Objects.requireNonNull(fill, "fill");
        return this;
    }

    /** 默认顺序。 */
    public TsQueryWrapper<T> orderByTimeAsc() {
        this.order = Order.ASC;
        return this;
    }

    public TsQueryWrapper<T> orderByTimeDesc() {
        this.order = Order.DESC;
        return this;
    }

    /** 整个结果的最大行数，而不是每个分组的。 */
    public TsQueryWrapper<T> limit(int limit) {
        this.limit = limit;
        return this;
    }

    /** 跳过的行数，须同时设置 limit。 */
    public TsQueryWrapper<T> offset(long offset) {
        this.offset = offset;
        return this;
    }

    /**
     * 转换为通用查询。之后仍可继续修改本对象，不影响已转换的查询。
     *
     * @throws IllegalArgumentException 没有设置时间范围，或各项设置互相矛盾
     */
    public TsQuery toQuery() {
        if (range == null) {
            throw new IllegalArgumentException("A query on " + entityType.getName() + " needs a time range");
        }
        List<Selection> queried = selections;
        List<String> tags = selectTags;
        if (!selected) {
            TableSchema schema = mapping.schema();
            queried = schema.fields().keySet().stream().map(Selection::raw).toList();
            tags = schema.tags();
        }
        return new TsQuery(mapping.database(), mapping.schema().table(), range, filters, fieldFilters, queried, tags,
                groupByTags, window, fill, order, limit, offset);
    }

    private EntityMapping.Property column(PropertyRef<T, ?> reference) {
        // 引用写明的类可能是实体的父类，统一按实体自身的映射查找
        return mapping.propertyOfColumn(PropertyRefs.resolve(reference).column());
    }

    private EntityMapping.Property column(String name) {
        return mapping.propertyOfColumn(name);
    }

    private TsQueryWrapper<T> equal(TagFilter.Operator tagOperator, FieldFilter.Operator fieldOperator,
                                    EntityMapping.Property column, Object value) {
        if (column.role() == EntityMapping.Role.FIELD) {
            fieldFilters.add(new FieldFilter(column.column(), fieldOperator, List.of(fieldValue(column, value))));
        } else {
            filters.add(new TagFilter(tagName(column), tagOperator, List.of(tagValue(column, value))));
        }
        return this;
    }

    private TsQueryWrapper<T> in(EntityMapping.Property column, Collection<?> values) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("No values for column '" + column.column() + "'");
        }
        if (column.role() == EntityMapping.Role.FIELD) {
            fieldFilters.add(FieldFilter.in(column.column(),
                    values.stream().map(value -> fieldValue(column, value)).toList()));
        } else {
            filters.add(TagFilter.in(tagName(column), values.stream().map(value -> tagValue(column, value)).toList()));
        }
        return this;
    }

    private TsQueryWrapper<T> compare(FieldFilter.Operator operator, EntityMapping.Property field, Number value) {
        if (field.role() != EntityMapping.Role.FIELD) {
            throw new IllegalArgumentException("Only fields can be compared by size, '" + field.column()
                    + "' is not a field" + (field.role() == EntityMapping.Role.TIME ? ", use range() instead" : ""));
        }
        fieldFilters.add(new FieldFilter(field.column(), operator, List.of(fieldValue(field, value))));
        return this;
    }

    private TsQueryWrapper<T> between(EntityMapping.Property field, Number min, Number max) {
        // 先检查两端，避免 max 不合法时已经加入了一半条件
        TsQueryWrapper<T> checked = new TsQueryWrapper<>(entityType)
                .compare(FieldFilter.Operator.GE, field, min).compare(FieldFilter.Operator.LE, field, max);
        fieldFilters.addAll(checked.fieldFilters);
        return this;
    }

    private void select(EntityMapping.Property column) {
        selected = true;
        switch (column.role()) {
            case TAG -> selectTags.add(column.column());
            case FIELD -> selections.add(Selection.raw(column.column()));
            case TIME -> { }
        }
    }

    private TsQueryWrapper<T> aggregate(Aggregation function, EntityMapping.Property field, String result) {
        if (field.role() != EntityMapping.Role.FIELD) {
            throw new IllegalArgumentException("Only fields can be aggregated, '" + field.column() + "' is not a field");
        }
        selected = true;
        selections.add(Selection.of(function, field.column()).as(result));
        return this;
    }

    private static String tagName(EntityMapping.Property column) {
        if (column.role() != EntityMapping.Role.TAG) {
            throw new IllegalArgumentException("Only tags can be used to group, and only tags and fields to filter, '"
                    + column.column() + "' is not a tag");
        }
        return column.column();
    }

    /** 按属性类型精确转换：整数字段与超出范围或带小数的值比较时，有的数据库会返回错误的结果。 */
    private static Object fieldValue(EntityMapping.Property field, Object value) {
        if (value == null) {
            throw new IllegalArgumentException("The value of field '" + field.column() + "' is null");
        }
        if (ValueConverter.fieldType(value.getClass()) == null) {
            throw new IllegalArgumentException("Unsupported value type for field '" + field.column() + "': "
                    + value.getClass().getName());
        }
        try {
            return ValueConverter.toField(ValueConverter.fromDatabase(value, field.field().getType()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid value for field '" + field.column() + "': "
                    + e.getMessage(), e);
        }
    }

    private static String tagValue(EntityMapping.Property tag, Object value) {
        if (value == null) {
            throw new IllegalArgumentException("The value of tag '" + tag.column() + "' is null");
        }
        if (!(value instanceof Enum<?>) && !ValueConverter.isTagType(value.getClass())) {
            throw new IllegalArgumentException("Unsupported value type for tag '" + tag.column() + "': "
                    + value.getClass().getName());
        }
        return ValueConverter.toTag(value);
    }
}
