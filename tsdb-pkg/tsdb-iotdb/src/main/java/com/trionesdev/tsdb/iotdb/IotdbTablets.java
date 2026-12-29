package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import org.apache.tsfile.enums.ColumnCategory;
import org.apache.tsfile.enums.TSDataType;
import org.apache.tsfile.write.record.Tablet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 把点转换为 Tablet。只有表名、列和类型完全相同的点才放在一起：IoTDB 按列报告错误，
 * 这样某列写入失败时，同一 Tablet 中的点都确实受影响。
 */
final class IotdbTablets {
    /** @param indexes 每一行对应的点在原列表中的下标 */
    record Batch(Tablet tablet, List<Integer> indexes) {
    }

    private record Column(ColumnCategory category, TSDataType type) {
    }

    private record Signature(String table, Map<String, Column> columns) {
    }

    private IotdbTablets() {
    }

    static List<Batch> of(List<Point> points, TimePrecision precision) {
        Map<Signature, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < points.size(); i++) {
            groups.computeIfAbsent(signature(points.get(i)), key -> new ArrayList<>()).add(i);
        }
        List<Batch> batches = new ArrayList<>(groups.size());
        groups.forEach((signature, indexes) ->
                batches.add(new Batch(tablet(signature, indexes, points, precision), indexes)));
        return batches;
    }

    /** IoTDB 的表名和列名不区分大小写，统一用小写。 */
    private static Signature signature(Point point) {
        Map<String, Column> columns = new TreeMap<>();
        point.tags().keySet().forEach(name ->
                columns.put(lower(name), new Column(ColumnCategory.TAG, TSDataType.STRING)));
        point.fields().forEach((name, value) ->
                columns.put(lower(name), new Column(ColumnCategory.FIELD, type(value))));
        return new Signature(lower(point.table()), columns);
    }

    private static Tablet tablet(Signature signature, List<Integer> indexes, List<Point> points,
                                 TimePrecision precision) {
        List<Column> columns = List.copyOf(signature.columns().values());
        Tablet tablet = new Tablet(signature.table(), List.copyOf(signature.columns().keySet()),
                columns.stream().map(Column::type).toList(),
                columns.stream().map(Column::category).toList(), indexes.size());
        for (int row = 0; row < indexes.size(); row++) {
            Point point = points.get(indexes.get(row));
            tablet.addTimestamp(row, precision.toEpoch(point.timestamp()));
            for (Map.Entry<String, String> tag : point.tags().entrySet()) {
                tablet.addValue(lower(tag.getKey()), row, tag.getValue());
            }
            for (Map.Entry<String, Object> field : point.fields().entrySet()) {
                tablet.addValue(lower(field.getKey()), row, field.getValue());
            }
        }
        tablet.setRowSize(indexes.size());
        return tablet;
    }

    private static TSDataType type(Object value) {
        return TSDataType.valueOf(DataType.of(value).name());
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
