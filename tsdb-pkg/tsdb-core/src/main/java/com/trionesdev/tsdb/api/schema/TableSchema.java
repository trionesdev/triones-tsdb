package com.trionesdev.tsdb.api.schema;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 表结构。时间列隐含存在，标签均为字符串。为便于移植应至少有一个标签，部分数据库（如 TDengine）强制要求。
 *
 * @param tags   标签名，顺序有意义（如 IoTDB 树模型的路径层级）
 * @param fields 字段名到类型
 */
public record TableSchema(String table, List<String> tags, Map<String, DataType> fields) {
    public TableSchema {
        tags = List.copyOf(tags);
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        if (table == null || table.isBlank() || fields.isEmpty()) {
            throw new IllegalArgumentException("A table needs a name and at least one field");
        }
        Set<String> names = new HashSet<>();
        names.add(Point.TIME);
        List<String> columns = new ArrayList<>(tags);
        columns.addAll(fields.keySet());
        for (String column : columns) {
            if (!names.add(column.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Duplicate or reserved column name: " + column);
            }
        }
    }
}
