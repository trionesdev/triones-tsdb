package com.trionesdev.tsdb.api.query;

import com.trionesdev.tsdb.api.model.DataType;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 字段过滤条件。没有该字段的行不匹配任何条件，包括 {@link Operator#NE}。
 *
 * <p>值的类型应与字段一致：整数字段使用其范围内的整数，否则结果取决于数据库，可能报错，也可能不正确。
 * 浮点字段可以使用整数。浮点数有误差，应避免对其使用 EQ、NE 和 IN。
 *
 * @param values 除 IN 外只有一个值，类型见 {@link DataType}（Byte、Short 自动转为 Integer）。
 *               比较大小只支持数值，因为字符串的排序规则因数据库而异
 */
public record FieldFilter(String field, Operator operator, List<Object> values) implements Filter {
    public enum Operator {
        EQ, NE, GT, GE, LT, LE, IN;

        /** 是否为比较大小，只支持数值。 */
        public boolean isOrdering() {
            return this != EQ && this != NE && this != IN;
        }
    }

    public FieldFilter {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(operator, "operator");
        if (values.isEmpty() || (operator != Operator.IN && values.size() != 1)) {
            throw new IllegalArgumentException("Invalid number of values for " + operator + ": " + values.size());
        }
        values = values.stream().map(value -> normalize(field, operator, value)).toList();
    }

    private static Object normalize(String field, Operator operator, Object value) {
        Object result = DataType.normalize(field, value);
        if (operator.isOrdering() && !(result instanceof Number)) {
            throw new IllegalArgumentException("Field '" + field + "': " + operator + " requires a number");
        }
        return result;
    }

    private static FieldFilter of(String field, Operator operator, Object value) {
        // List.of 不接受 null，这里需要给出包含字段名的错误信息
        return new FieldFilter(field, operator, Collections.singletonList(value));
    }

    public static FieldFilter eq(String field, Object value) {
        return of(field, Operator.EQ, value);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter eq(boolean condition, String field, Object value) {
        return condition ? eq(field, value) : DisabledFilter.INSTANCE;
    }

    public static FieldFilter ne(String field, Object value) {
        return of(field, Operator.NE, value);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter ne(boolean condition, String field, Object value) {
        return condition ? ne(field, value) : DisabledFilter.INSTANCE;
    }

    /** 大于。 */
    public static FieldFilter gt(String field, Number value) {
        return of(field, Operator.GT, value);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter gt(boolean condition, String field, Number value) {
        return condition ? gt(field, value) : DisabledFilter.INSTANCE;
    }

    /** 大于等于。 */
    public static FieldFilter ge(String field, Number value) {
        return of(field, Operator.GE, value);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter ge(boolean condition, String field, Number value) {
        return condition ? ge(field, value) : DisabledFilter.INSTANCE;
    }

    /** 小于。 */
    public static FieldFilter lt(String field, Number value) {
        return of(field, Operator.LT, value);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter lt(boolean condition, String field, Number value) {
        return condition ? lt(field, value) : DisabledFilter.INSTANCE;
    }

    /** 小于等于。 */
    public static FieldFilter le(String field, Number value) {
        return of(field, Operator.LE, value);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter le(boolean condition, String field, Number value) {
        return condition ? le(field, value) : DisabledFilter.INSTANCE;
    }

    public static FieldFilter in(String field, List<?> values) {
        return new FieldFilter(field, Operator.IN, Collections.unmodifiableList(values));
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter in(boolean condition, String field, List<?> values) {
        return condition ? in(field, values) : DisabledFilter.INSTANCE;
    }
}
