package com.trionesdev.tsdb.api.query;

import java.util.List;

/**
 * 标签过滤条件。没有该标签的数据不匹配任何条件，包括 {@link Operator#NE}。
 *
 * @param values EQ、NE 恰有一个值，IN 至少一个值
 */
public record TagFilter(String tag, Operator operator, List<String> values) implements Filter {
    public enum Operator {
        EQ, NE, IN
    }

    public TagFilter {
        values = List.copyOf(values);
        if (values.isEmpty() || (operator != Operator.IN && values.size() != 1)) {
            throw new IllegalArgumentException("Invalid number of values for " + operator + ": " + values.size());
        }
    }

    public static TagFilter eq(String tag, String value) {
        return new TagFilter(tag, Operator.EQ, List.of(value));
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter eq(boolean condition, String tag, String value) {
        return condition ? eq(tag, value) : DisabledFilter.INSTANCE;
    }

    public static TagFilter ne(String tag, String value) {
        return new TagFilter(tag, Operator.NE, List.of(value));
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter ne(boolean condition, String tag, String value) {
        return condition ? ne(tag, value) : DisabledFilter.INSTANCE;
    }

    public static TagFilter in(String tag, List<String> values) {
        return new TagFilter(tag, Operator.IN, values);
    }

    /** condition 为 false 时该条件不生效。 */
    public static Filter in(boolean condition, String tag, List<String> values) {
        return condition ? in(tag, values) : DisabledFilter.INSTANCE;
    }
}
