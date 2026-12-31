package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Column;
import com.trionesdev.tsdb.api.query.ColumnType;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Row;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.spi.TsdbExecutor;
import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.isession.SessionDataSet;
import org.apache.iotdb.isession.pool.ITableSessionPool;
import org.apache.iotdb.rpc.IoTDBConnectionException;
import org.apache.iotdb.rpc.StatementExecutionException;
import org.apache.iotdb.rpc.TSStatusCode;
import org.apache.iotdb.session.pool.TableSessionPoolBuilder;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 基于表模型会话池的驱动。每个数据库一个会话池，避免会话间互相影响当前数据库。 */
final class IotdbExecutor implements TsdbExecutor {
    private static final Set<Capability> CAPABILITIES = Set.of(
            Capability.FILL_NULL, Capability.FILL_PREVIOUS, Capability.FILL_LINEAR,
            Capability.DELETE, Capability.DELETE_BY_TAG, Capability.TABLE_DDL);
    private static final Set<String> QUERY_KEYWORDS =
            Set.of("SELECT", "WITH", "SHOW", "DESC", "DESCRIBE", "EXPLAIN", "(");
    private static final String NO_DATABASE = "";
    private static final long CLIENT_RETRY_INTERVAL_MS = 100;

    private final TsdbConfig config;
    private final boolean clusterDiscovery;
    private final Map<String, ITableSessionPool> pools = new ConcurrentHashMap<>();
    private final SchemaOperations schema = new Schema();
    private volatile TimePrecision precision;

    IotdbExecutor(TsdbConfig config) {
        this.config = config;
        this.clusterDiscovery = Boolean.parseBoolean(
                config.getProperties().get(Driver.CLUSTER_DISCOVERY));
    }

    @Override
    public Set<Capability> capabilities() {
        return CAPABILITIES;
    }

    /** 时间精度是集群级配置，建库后不可更改，因此只查询一次。 */
    @Override
    public TimePrecision timePrecision(String database) {
        TimePrecision known = precision;
        if (known == null) {
            known = fetchPrecision();
            precision = known;
        }
        return known;
    }

    private TimePrecision fetchPrecision() {
        for (List<Object> row : read(NO_DATABASE, "SHOW VARIABLES", TimePrecision.MILLISECONDS).rows()) {
            if ("TimestampPrecision".equalsIgnoreCase(String.valueOf(row.get(0)))) {
                return switch (String.valueOf(row.get(1)).toLowerCase(Locale.ROOT)) {
                    case "ms" -> TimePrecision.MILLISECONDS;
                    case "us" -> TimePrecision.MICROSECONDS;
                    case "ns" -> TimePrecision.NANOSECONDS;
                    default -> throw new TsdbException("Unknown IoTDB timestamp precision: " + row.get(1));
                };
            }
        }
        throw new TsdbException("IoTDB did not report its timestamp precision");
    }

    @Override
    public WriteResult write(String database, List<Point> points) {
        List<IotdbTablets.Batch> batches = IotdbTablets.of(points, timePrecision(database));
        List<WriteFailure> failures = new ArrayList<>();
        withSession(database, session -> {
            for (IotdbTablets.Batch batch : batches) {
                try {
                    session.insert(batch.tablet());
                } catch (StatementExecutionException e) {
                    boolean retryable = IotdbErrors.isRetryable(e);
                    batch.indexes().forEach(index -> failures.add(
                            new WriteFailure(index, points.get(index), e.getMessage(), retryable)));
                }
            }
            return null;
        });
        return new WriteResult(points.size(), failures);
    }

    @Override
    public QueryResult query(TsQuery query) {
        TimePrecision current = timePrecision(query.database());
        Table table = read(query.database(), IotdbSql.query(query, current), current);
        // IoTDB 可能把列名转为小写，因此使用查询中的名称
        List<String> names = new ArrayList<>();
        if (query.window() != null || !query.isAggregated()) {
            names.add(Point.TIME);
        }
        names.addAll(query.selectTags());
        names.addAll(query.groupByTags());
        query.selections().forEach(selection -> names.add(selection.alias()));
        List<Column> columns = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            columns.add(new Column(names.get(i), table.columns().get(i).type()));
        }
        return new QueryResult(columns, table.rows());
    }

    @Override
    public void delete(DeleteRequest request) {
        execute(request.database(), IotdbSql.delete(request, timePrecision(request.database())));
    }

    @Override
    public QueryResult nativeQuery(String database, String statement) {
        String target = database == null ? NO_DATABASE : database;
        String trimmed = statement.strip();
        String keyword = trimmed.startsWith("(") ? "(" : trimmed.split("\\s", 2)[0].toUpperCase(Locale.ROOT);
        if (!QUERY_KEYWORDS.contains(keyword)) {
            execute(target, statement);
            return QueryResult.empty();
        }
        Table table = read(target, statement, timePrecision(target));
        return new QueryResult(table.columns(), table.rows());
    }

    @Override
    public SchemaOperations schema() {
        return schema;
    }

    /** 支持 {@link ITableSessionPool}，返回未绑定数据库的会话池。 */
    @Override
    public <T> T unwrap(Class<T> type) {
        if (type.isAssignableFrom(ITableSessionPool.class)) {
            return type.cast(pool(NO_DATABASE));
        }
        throw new IllegalArgumentException("Cannot unwrap to " + type.getName());
    }

    @Override
    public void close() {
        pools.values().forEach(ITableSessionPool::close);
        pools.clear();
    }

    private ITableSessionPool pool(String database) {
        return pools.computeIfAbsent(database, this::createPool);
    }

    private ITableSessionPool createPool(String database) {
        TableSessionPoolBuilder builder = new TableSessionPoolBuilder()
                .nodeUrls(Arrays.stream(config.getUrl().split(",")).map(String::strip).toList())
                .maxSize(config.getMaxPoolSize())
                .zoneId(ZoneOffset.UTC)
                .connectionTimeoutInMs(Math.toIntExact(config.getConnectTimeout().toMillis()))
                .queryTimeoutInMs(config.getRequestTimeout().toMillis())
                .waitToGetSessionTimeoutInMs(config.getRequestTimeout().toMillis())
                .enableAutoFetch(clusterDiscovery)
                .enableRedirection(clusterDiscovery)
                // 重试由 core 负责。但客户端的查询路径固定重试 10 次，只能缩短其间隔
                .maxRetryCount(0)
                .retryIntervalInMs(CLIENT_RETRY_INTERVAL_MS);
        if (config.getUsername() != null) {
            builder.user(config.getUsername());
        }
        if (config.getPassword() != null) {
            builder.password(config.getPassword());
        }
        if (!database.equals(NO_DATABASE)) {
            builder.database(database);
        }
        return builder.build();
    }

    private void execute(String database, String statement) {
        withSession(database, session -> {
            session.executeNonQueryStatement(statement);
            return null;
        });
    }

    private Table read(String database, String statement, TimePrecision timePrecision) {
        return withSession(database, session -> {
            try (SessionDataSet data = openQuery(session, statement)) {
                List<String> names = data.getColumnNames();
                List<String> types = data.getColumnTypes();
                List<Column> columns = new ArrayList<>(names.size());
                for (int i = 0; i < names.size(); i++) {
                    columns.add(new Column(names.get(i), columnType(types.get(i))));
                }
                List<List<Object>> rows = new ArrayList<>();
                SessionDataSet.DataIterator iterator = data.iterator();
                while (iterator.next()) {
                    List<Object> row = new ArrayList<>(columns.size());
                    for (int i = 0; i < columns.size(); i++) {
                        row.add(value(iterator, i + 1, types.get(i), timePrecision));
                    }
                    rows.add(row);
                }
                return new Table(columns, rows);
            }
        });
    }

    private static SessionDataSet openQuery(ITableSession session, String statement)
            throws IoTDBConnectionException, StatementExecutionException {
        try {
            return session.executeQueryStatement(statement);
        } catch (NullPointerException e) {
            // 客户端 2.0.12 在重试用尽后不检查空响应，以空指针代替连接异常
            discardIfBroken(session);
            throw new IoTDBConnectionException("No response from server, connection lost", e);
        }
    }

    /**
     * 会话池只在捕获到连接异常时才淘汰会话，空指针会让坏会话回到池中；而客户端 2.0.12 在关闭重定向时，第二次重连
     * 会误关自己刚建立的连接，这样的会话无法自愈。执行一条无副作用且不走查询路径的语句，由会话池淘汰它。
     */
    private static void discardIfBroken(ITableSession session) throws StatementExecutionException {
        try {
            session.executeNonQueryStatement("set sql_dialect=table");
        } catch (IoTDBConnectionException e) {
            // 会话已被会话池淘汰
        }
    }

    /** 与 {@link #value} 返回的 Java 类型对应。 */
    private static ColumnType columnType(String type) {
        return switch (type) {
            case "BOOLEAN" -> ColumnType.BOOLEAN;
            case "INT32" -> ColumnType.INT32;
            case "INT64" -> ColumnType.INT64;
            case "FLOAT" -> ColumnType.FLOAT;
            case "DOUBLE" -> ColumnType.DOUBLE;
            case "TIMESTAMP" -> ColumnType.TIMESTAMP;
            case "TEXT", "STRING" -> ColumnType.STRING;
            default -> ColumnType.UNKNOWN;
        };
    }

    private static Object value(SessionDataSet.DataIterator iterator, int column, String type,
                                TimePrecision timePrecision) throws StatementExecutionException {
        if (iterator.isNull(column)) {
            return null;
        }
        return switch (type) {
            case "BOOLEAN" -> iterator.getBoolean(column);
            case "INT32" -> iterator.getInt(column);
            case "INT64" -> iterator.getLong(column);
            case "FLOAT" -> iterator.getFloat(column);
            case "DOUBLE" -> iterator.getDouble(column);
            case "TIMESTAMP" -> timePrecision.fromEpoch(iterator.getLong(column));
            case "TEXT", "STRING" -> iterator.getString(column);
            default -> iterator.getObject(column);
        };
    }

    private <T> T withSession(String database, SessionCall<T> call) {
        try (ITableSession session = pool(database).getSession()) {
            return call.run(session);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw IotdbErrors.translate(e);
        }
    }

    private interface SessionCall<T> {
        T run(ITableSession session) throws Exception;
    }

    private record Table(List<Column> columns, List<List<Object>> rows) {
    }

    private final class Schema implements SchemaOperations {
        @Override
        public void createDatabase(String database) {
            execute(NO_DATABASE, "CREATE DATABASE IF NOT EXISTS " + IotdbSql.identifier(database));
        }

        @Override
        public void createTable(String database, TableSchema table) {
            execute(NO_DATABASE, IotdbSql.createTable(database, table));
        }

        @Override
        public void dropTable(String database, String table) {
            execute(NO_DATABASE, "DROP TABLE IF EXISTS " + IotdbSql.table(database, table));
        }

        @Override
        public List<String> listTables(String database) {
            return nativeQuery(null, "SHOW TABLES FROM " + IotdbSql.identifier(database)).rows().stream()
                    .map(row -> (String) row.values().get(0)).toList();
        }

        /** 表名和列名为小写。忽略 ATTRIBUTE 列；含有 {@link DataType} 无法表示的字段类型时抛出异常。 */
        @Override
        public Optional<TableSchema> describeTable(String database, String table) {
            QueryResult description;
            try {
                description = nativeQuery(null, "DESC " + IotdbSql.table(database, table));
            } catch (TsdbException e) {
                if (e.getCause() instanceof StatementExecutionException s
                        && s.getStatusCode() == TSStatusCode.TABLE_NOT_EXISTS.getStatusCode()) {
                    return Optional.empty();
                }
                throw e;
            }
            List<String> tags = new ArrayList<>();
            Map<String, DataType> fields = new LinkedHashMap<>();
            for (Row row : description) {
                String name = (String) row.values().get(0);
                String type = (String) row.values().get(1);
                switch ((String) row.values().get(2)) {
                    case "TAG" -> tags.add(name);
                    case "FIELD" -> fields.put(name, dataType(name, type));
                    default -> { }
                }
            }
            return Optional.of(new TableSchema(table.toLowerCase(Locale.ROOT), tags, fields));
        }

        private DataType dataType(String column, String type) {
            return switch (type) {
                case "TEXT" -> DataType.STRING;
                case "BOOLEAN", "INT32", "INT64", "FLOAT", "DOUBLE", "STRING" -> DataType.valueOf(type);
                default -> throw new TsdbException("Column '" + column + "' has unsupported type " + type);
            };
        }
    }
}
