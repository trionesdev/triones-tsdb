package com.trionesdev.tsdb.api;

/** 并非所有数据库都具备的能力。基础写入、查询和聚合是必备功能，不在此列。 */
public enum Capability {
    FILL_NULL,
    FILL_PREVIOUS,
    FILL_LINEAR,
    /** 按时间范围删除。 */
    DELETE,
    /** 删除时可附加标签条件。 */
    DELETE_BY_TAG,
    /** 显式建表和删表。 */
    TABLE_DDL,
    /** 写入前必须先建表，即不会自动创建。 */
    SCHEMA_REQUIRED
}
