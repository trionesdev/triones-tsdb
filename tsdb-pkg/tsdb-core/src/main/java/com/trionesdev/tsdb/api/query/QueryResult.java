package com.trionesdev.tsdb.api.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** 已全部载入内存的查询结果。 */
public final class QueryResult implements Iterable<Row> {
    private final List<String> columns;
    private final List<Row> rows;

    /**
     * @param columns 列名；原生查询可能有重名列，此时按名取值返回第一个
     * @param rows    每行的值，数量须与列数一致，允许 null
     */
    public QueryResult(List<String> columns, List<? extends List<?>> rows) {
        this.columns = List.copyOf(columns);
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < this.columns.size(); i++) {
            index.putIfAbsent(this.columns.get(i), i);
        }
        List<Row> copy = new ArrayList<>(rows.size());
        for (List<?> values : rows) {
            if (values.size() != this.columns.size()) {
                throw new IllegalArgumentException("Expected " + this.columns.size()
                        + " values but got " + values.size());
            }
            copy.add(new Row(index, values));
        }
        this.rows = Collections.unmodifiableList(copy);
    }

    public static QueryResult empty() {
        return new QueryResult(List.of(), List.of());
    }

    public List<String> columns() {
        return columns;
    }

    public List<Row> rows() {
        return rows;
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    @Override
    public Iterator<Row> iterator() {
        return rows.iterator();
    }

    @Override
    public String toString() {
        return "QueryResult{columns=" + columns + ", rows=" + rows.size() + "}";
    }
}
