package com.trionesdev.tsdb.api.query;

import java.util.Objects;

/** 查询结果中的一列。 */
public record Column(String name, ColumnType type) {
    public Column {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
    }
}
