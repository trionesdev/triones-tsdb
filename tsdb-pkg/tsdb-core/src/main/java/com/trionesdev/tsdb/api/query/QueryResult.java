package com.trionesdev.tsdb.api.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 已全部载入内存的查询结果。 */
public final class QueryResult implements Iterable<Row> {
    private final List<Column> columns;
    private final List<Row> rows;

    /**
     * @param columns 各列；原生查询可能有重名列，此时按名取值返回第一个
     * @param rows    每行的值，数量须与列数一致，允许 null
     */
    public QueryResult(List<Column> columns, List<? extends List<?>> rows) {
        this.columns = List.copyOf(columns);
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < this.columns.size(); i++) {
            index.putIfAbsent(this.columns.get(i).name(), i);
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

    /** 由列名和值创建，各列的类型由值推断，见 {@link ColumnType#infer}。 */
    public static QueryResult of(List<String> names, List<? extends List<?>> rows) {
        List<Column> columns = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            int position = i;
            columns.add(new Column(names.get(i),
                    ColumnType.infer(rows.stream().map(row -> (Object) row.get(position)).toList())));
        }
        return new QueryResult(columns, rows);
    }

    public static QueryResult empty() {
        return new QueryResult(List.of(), List.of());
    }

    /** 各列的名称和类型，与 {@link Row#values()} 的顺序一致。没有访问数据库就能确定结果为空时，列表也为空。 */
    public List<Column> columns() {
        return columns;
    }

    public List<Row> rows() {
        return rows;
    }

    /** 把每一行转为 Map，见 {@link Row#toMap()}。返回的列表不可修改。 */
    public List<Map<String, Object>> toMaps() {
        return rows.stream().map(Row::toMap).toList();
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
