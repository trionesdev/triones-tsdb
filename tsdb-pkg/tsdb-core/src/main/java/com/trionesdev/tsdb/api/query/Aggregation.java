package com.trionesdev.tsdb.api.query;

/** 所有驱动都必须支持的聚合函数，均忽略空值。 */
public enum Aggregation {
    COUNT, SUM, AVG, MIN, MAX,
    /** 时间最早的值。 */
    FIRST,
    /** 时间最晚的值。 */
    LAST
}
