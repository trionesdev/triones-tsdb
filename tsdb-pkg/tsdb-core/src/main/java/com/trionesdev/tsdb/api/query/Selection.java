package com.trionesdev.tsdb.api.query;

import java.util.Locale;
import java.util.Objects;

/**
 * 查询的一个输出列。
 *
 * @param aggregation 聚合函数；null 表示返回原始值
 * @param alias       输出列名
 */
public record Selection(String field, Aggregation aggregation, String alias) {
    public Selection {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(alias, "alias");
    }

    public static Selection raw(String field) {
        return new Selection(field, null, field);
    }

    /** 聚合列，默认列名形如 {@code avg_temperature}。 */
    public static Selection of(Aggregation aggregation, String field) {
        return new Selection(field, aggregation, aggregation.name().toLowerCase(Locale.ROOT) + "_" + field);
    }

    public static Selection count(String field) {
        return of(Aggregation.COUNT, field);
    }

    public static Selection sum(String field) {
        return of(Aggregation.SUM, field);
    }

    public static Selection avg(String field) {
        return of(Aggregation.AVG, field);
    }

    public static Selection min(String field) {
        return of(Aggregation.MIN, field);
    }

    public static Selection max(String field) {
        return of(Aggregation.MAX, field);
    }

    public static Selection first(String field) {
        return of(Aggregation.FIRST, field);
    }

    public static Selection last(String field) {
        return of(Aggregation.LAST, field);
    }

    public Selection as(String newAlias) {
        return new Selection(field, aggregation, newAlias);
    }

    public boolean isAggregated() {
        return aggregation != null;
    }
}
