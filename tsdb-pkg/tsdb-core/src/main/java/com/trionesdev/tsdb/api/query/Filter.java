package com.trionesdev.tsdb.api.query;

/**
 * 查询的过滤条件：{@link TagFilter}、{@link FieldFilter}，或不生效的条件。
 *
 * <p>创建条件时可传入是否生效，如 {@code TagFilter.eq(device != null, "device", device)}。不生效的条件会被忽略，
 * 也不检查它的值。它不是 {@link TagFilter}，因此不能用于 {@link DeleteRequest}，以免漏掉条件时误删全部数据。
 */
public sealed interface Filter permits TagFilter, FieldFilter, DisabledFilter {
}
