package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteFailure;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 执行一次写入。INSERT 整条成功或失败，且不指明是哪一行出错，因此先按表和字段类型分组，
 * 组内仍失败时二分查找出错的点。
 */
final class TdengineWriter {
    /** SQL 上限为 1MB；一个字符最多占 3 字节，留有余量。 */
    static final int MAX_SQL_CHARS = 300_000;
    /** 为定位坏点最多拆分的次数，用尽后剩余的点整组报告失败。1000 个点中定位一个约需 10 次。 */
    static final int MAX_SPLITS = 40;

    private record Signature(String table, Map<String, DataType> fields) {
    }

    private final TdengineSql sql;
    private final String database;
    private final List<Point> points;
    private final TimePrecision precision;
    private final Statement statement;
    private final List<WriteFailure> failures = new ArrayList<>();
    private int splits;

    TdengineWriter(TdengineSql sql, String database, List<Point> points, TimePrecision precision,
                   Statement statement) {
        this.sql = sql;
        this.database = database;
        this.points = points;
        this.precision = precision;
        this.statement = statement;
    }

    /** @throws SQLException 连接已断开；此前的部分可能已写入，重复写入是安全的 */
    List<WriteFailure> write() throws SQLException {
        Map<Signature, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < points.size(); i++) {
            Point point = points.get(i);
            if (point.tags().isEmpty()) {
                fail(List.of(i), "TDengine requires at least one tag", false);
                continue;
            }
            Map<String, DataType> types = new TreeMap<>();
            point.fields().forEach((name, value) -> types.put(TdengineSql.lower(name), DataType.of(value)));
            groups.computeIfAbsent(new Signature(TdengineSql.lower(point.table()), types),
                    key -> new ArrayList<>()).add(i);
        }
        for (List<Integer> indexes : groups.values()) {
            splits = 0;
            insert(indexes);
        }
        return failures;
    }

    private void insert(List<Integer> indexes) throws SQLException {
        String insert = sql.insert(database, indexes.stream().map(points::get).toList(), precision);
        if (insert.length() > MAX_SQL_CHARS && indexes.size() > 1) {
            insertHalves(indexes);
            return;
        }
        try {
            statement.executeUpdate(insert);
        } catch (SQLException e) {
            if (TdengineErrors.isConnectionLost(e)) {
                throw e;
            }
            boolean retryable = TdengineErrors.isRetryable(e);
            int code = TdengineErrors.code(e);
            boolean affectsAll = retryable || code == TdengineErrors.TABLE_NOT_EXIST
                    || code == TdengineErrors.DATABASE_NOT_EXIST;
            if (affectsAll || indexes.size() == 1 || splits >= MAX_SPLITS) {
                fail(indexes, e.getMessage(), retryable);
            } else {
                splits++;
                insertHalves(indexes);
            }
        }
    }

    private void insertHalves(List<Integer> indexes) throws SQLException {
        int middle = indexes.size() / 2;
        insert(indexes.subList(0, middle));
        insert(indexes.subList(middle, indexes.size()));
    }

    private void fail(List<Integer> indexes, String message, boolean retryable) {
        indexes.forEach(index -> failures.add(new WriteFailure(index, points.get(index), message, retryable)));
    }
}
