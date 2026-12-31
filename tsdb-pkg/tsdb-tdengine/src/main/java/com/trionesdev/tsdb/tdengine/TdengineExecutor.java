package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Column;
import com.trionesdev.tsdb.api.query.ColumnType;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.spi.TsdbExecutor;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class TdengineExecutor implements TsdbExecutor {
    private static final Set<Capability> CAPABILITIES = Set.of(
            Capability.FILL_NULL, Capability.FILL_PREVIOUS, Capability.FILL_LINEAR,
            Capability.DELETE, Capability.DELETE_BY_TAG, Capability.TABLE_DDL, Capability.SCHEMA_REQUIRED);
    private static final Set<String> QUERY_KEYWORDS =
            Set.of("SELECT", "SHOW", "DESC", "DESCRIBE", "EXPLAIN", "(");

    private static final Pattern DATABASE_STATEMENT =
            Pattern.compile("(CREATE|DROP|ALTER)\\s+DATABASE\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final ConnectionSource connections;
    private final TdengineSql sql;
    private final Map<String, TimePrecision> precisions = new ConcurrentHashMap<>();
    private final SchemaOperations schema = new Schema();

    TdengineExecutor(ConnectionSource connections, TdengineSql sql) {
        this.connections = connections;
        this.sql = sql;
    }

    @Override
    public Set<Capability> capabilities() {
        return CAPABILITIES;
    }

    /** 时间精度在建库时确定，之后不可更改，因此每个数据库只查询一次。 */
    @Override
    public TimePrecision timePrecision(String database) {
        String name = TdengineSql.lower(database);
        TimePrecision known = precisions.get(name);
        if (known == null) {
            known = fetchPrecision(name);
            precisions.put(name, known);
        }
        return known;
    }

    private TimePrecision fetchPrecision(String database) {
        List<List<Object>> rows = read(null, "SELECT `precision` FROM information_schema.ins_databases WHERE name = "
                + TdengineSql.literal(database)).rows();
        if (rows.isEmpty()) {
            throw new TsdbException("TDengine: database does not exist: " + database);
        }
        String precision = String.valueOf(rows.get(0).get(0));
        return switch (precision) {
            case "ms" -> TimePrecision.MILLISECONDS;
            case "us" -> TimePrecision.MICROSECONDS;
            case "ns" -> TimePrecision.NANOSECONDS;
            default -> throw new TsdbException("Unknown TDengine timestamp precision: " + precision);
        };
    }

    @Override
    public WriteResult write(String database, List<Point> points) {
        TimePrecision precision = timePrecision(database);
        return withStatement(null, statement -> new WriteResult(points.size(),
                new TdengineWriter(sql, database, points, precision, statement).write()));
    }

    @Override
    public QueryResult query(TsQuery query) {
        Table table = read(null, sql.query(query, timePrecision(query.database())));
        // SQL 中的名称已转为小写，结果使用查询中的写法
        List<String> names = new ArrayList<>();
        if (query.window() != null || !query.isAggregated()) {
            names.add(Point.TIME);
        }
        int firstTag = names.size();
        names.addAll(query.selectTags());
        names.addAll(query.groupByTags());
        int afterTags = names.size();
        query.selections().forEach(selection -> names.add(selection.alias()));
        List<Column> columns = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            boolean tag = i >= firstTag && i < afterTags;
            columns.add(new Column(names.get(i), tag ? ColumnType.STRING : table.columns().get(i).type()));
        }
        // 其他程序创建的表可能有非字符串标签，而接口约定标签都是字符串
        for (List<Object> row : table.rows()) {
            for (int i = firstTag; i < afterTags; i++) {
                row.set(i, row.get(i) == null ? null : row.get(i).toString());
            }
        }
        return new QueryResult(columns, table.rows());
    }

    @Override
    public void delete(DeleteRequest request) {
        execute(null, sql.delete(request, timePrecision(request.database())));
    }

    @Override
    public QueryResult nativeQuery(String database, String text) {
        String trimmed = text.strip();
        String keyword = trimmed.startsWith("(") ? "(" : trimmed.split("\\s", 2)[0].toUpperCase(Locale.ROOT);
        if (keyword.equals("DROP")) {
            // 数据库可能被删除后以另一精度重建
            precisions.clear();
        }
        if (!QUERY_KEYWORDS.contains(keyword)) {
            // 库不存在时无法建立以它为当前数据库的连接，因此建库、删库不指定当前数据库
            execute(DATABASE_STATEMENT.matcher(trimmed).matches() ? null : database, text);
            return QueryResult.empty();
        }
        Table table = read(database, text);
        return new QueryResult(table.columns(), table.rows());
    }

    @Override
    public SchemaOperations schema() {
        return schema;
    }

    /** 支持 {@link DataSource}，其连接没有当前数据库。 */
    @Override
    public <T> T unwrap(Class<T> type) {
        if (type.isAssignableFrom(DataSource.class)) {
            return type.cast(connections.dataSource());
        }
        throw new IllegalArgumentException("Cannot unwrap to " + type.getName());
    }

    @Override
    public void close() {
        connections.close();
    }

    private void execute(String database, String text) {
        withStatement(database, statement -> statement.executeUpdate(text));
    }

    private Table read(String database, String text) {
        return withStatement(database, statement -> {
            try (ResultSet data = statement.executeQuery(text)) {
                ResultSetMetaData meta = data.getMetaData();
                List<Column> columns = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    columns.add(new Column(meta.getColumnLabel(i), columnType(meta.getColumnTypeName(i))));
                }
                List<List<Object>> rows = new ArrayList<>();
                while (data.next()) {
                    List<Object> row = new ArrayList<>(columns.size());
                    for (int i = 1; i <= columns.size(); i++) {
                        row.add(value(data.getObject(i)));
                    }
                    rows.add(row);
                }
                return new Table(columns, rows);
            }
        });
    }

    /** 与 {@link #value} 返回的 Java 类型对应。 */
    private static ColumnType columnType(String type) {
        return switch (type) {
            case "BOOL" -> ColumnType.BOOLEAN;
            case "TINYINT", "SMALLINT", "INT", "TINYINT UNSIGNED", "SMALLINT UNSIGNED" -> ColumnType.INT32;
            case "BIGINT", "INT UNSIGNED" -> ColumnType.INT64;
            case "FLOAT" -> ColumnType.FLOAT;
            case "DOUBLE" -> ColumnType.DOUBLE;
            case "TIMESTAMP" -> ColumnType.TIMESTAMP;
            case "NCHAR", "VARCHAR", "BINARY" -> ColumnType.STRING;
            default -> ColumnType.UNKNOWN;
        };
    }

    private static Object value(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof Byte || value instanceof Short) return ((Number) value).intValue();
        if (value instanceof byte[] bytes) return new String(bytes, StandardCharsets.UTF_8);
        return value;
    }

    private <T> T withStatement(String database, StatementCall<T> call) {
        try (Connection connection = connections.get(database); Statement statement = connection.createStatement()) {
            return call.run(statement);
        } catch (SQLException e) {
            if (TdengineErrors.isConnectionLost(e)) {
                connections.connectionLost(database);
            }
            throw TdengineErrors.translate(e);
        }
    }

    private interface StatementCall<T> {
        T run(Statement statement) throws SQLException;
    }

    private record Table(List<Column> columns, List<List<Object>> rows) {
    }

    private final class Schema implements SchemaOperations {
        @Override
        public void createDatabase(String database) {
            execute(null, "CREATE DATABASE IF NOT EXISTS " + TdengineSql.identifier(database));
        }

        @Override
        public void createTable(String database, TableSchema table) {
            execute(null, sql.createTable(database, table));
        }

        @Override
        public void dropTable(String database, String table) {
            execute(null, "DROP STABLE IF EXISTS " + TdengineSql.table(database, table));
        }

        /** 只列出超级表。 */
        @Override
        public List<String> listTables(String database) {
            return read(null, "SELECT stable_name FROM information_schema.ins_stables WHERE db_name = "
                    + TdengineSql.literal(TdengineSql.lower(database))).rows().stream()
                    .map(row -> (String) row.get(0)).toList();
        }

        /** 含有 {@link DataType} 无法表示的字段类型时抛出异常。 */
        @Override
        public Optional<TableSchema> describeTable(String database, String table) {
            String name = TdengineSql.lower(table);
            if (!listTables(database).contains(name)) {
                return Optional.empty();
            }
            // 列依次为：名称、类型、长度、备注（标签为 TAG）；首行是时间列
            List<List<Object>> rows = read(null, "DESCRIBE " + TdengineSql.table(database, table)).rows();
            List<String> tags = new ArrayList<>();
            Map<String, DataType> fields = new LinkedHashMap<>();
            for (List<Object> row : rows.subList(1, rows.size())) {
                String column = (String) row.get(0);
                if ("TAG".equals(row.get(3))) {
                    tags.add(column);
                } else {
                    fields.put(column, dataType(column, (String) row.get(1)));
                }
            }
            return Optional.of(new TableSchema(name, tags, fields));
        }

        private DataType dataType(String column, String type) {
            return switch (type) {
                case "BOOL" -> DataType.BOOLEAN;
                case "TINYINT", "SMALLINT", "INT", "TINYINT UNSIGNED", "SMALLINT UNSIGNED" -> DataType.INT32;
                case "BIGINT", "INT UNSIGNED" -> DataType.INT64;
                case "FLOAT" -> DataType.FLOAT;
                case "DOUBLE" -> DataType.DOUBLE;
                case "NCHAR", "VARCHAR", "BINARY" -> DataType.STRING;
                default -> throw new TsdbException("Column '" + column + "' has unsupported type " + type);
            };
        }
    }
}
