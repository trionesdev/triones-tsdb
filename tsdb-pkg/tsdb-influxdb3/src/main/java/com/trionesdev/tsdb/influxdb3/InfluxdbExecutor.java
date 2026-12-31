package com.trionesdev.tsdb.influxdb3;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.trionesdev.tsdb.api.Capability;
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
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.spi.TsdbExecutor;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class InfluxdbExecutor implements TsdbExecutor {
    /** 不支持按行删除。写入时自动建库建表。 */
    private static final Set<Capability> CAPABILITIES = Set.of(
            Capability.FILL_NULL, Capability.FILL_PREVIOUS, Capability.FILL_LINEAR, Capability.TABLE_DDL);
    private static final String DATABASE_PATH = "/api/v3/configure/database";
    private static final String TABLE_PATH = "/api/v3/configure/table";
    private static final int NOT_FOUND = 404;
    private static final int CONFLICT = 409;

    private final InfluxHttp http;
    private final boolean noSync;
    private final SchemaOperations schema = new Schema();

    InfluxdbExecutor(InfluxHttp http, boolean noSync) {
        this.http = http;
        this.noSync = noSync;
    }

    @Override
    public Set<Capability> capabilities() {
        return CAPABILITIES;
    }

    @Override
    public TimePrecision timePrecision(String database) {
        return TimePrecision.NANOSECONDS;
    }

    /** 服务端写入正确的行，并按行号报告其余的行。 */
    @Override
    public WriteResult write(String database, List<Point> points) {
        List<WriteFailure> failures = new ArrayList<>();
        List<Integer> indexes = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            try {
                lines.add(LineProtocol.line(points.get(i)));
                indexes.add(i);
            } catch (IllegalArgumentException e) {
                failures.add(new WriteFailure(i, points.get(i), e.getMessage(), false));
            }
        }
        if (lines.isEmpty()) {
            return new WriteResult(points.size(), failures);
        }
        InfluxHttp.Response response = http.post("/api/v3/write_lp", Map.of("db", LineProtocol.lower(database),
                        "precision", "nanosecond", "accept_partial", "true", "no_sync", String.valueOf(noSync)),
                "text/plain; charset=utf-8", String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        if (!response.isSuccess()) {
            JsonNode json = response.json();
            JsonNode rejected = json == null ? null : json.path("data");
            if (rejected == null || !rejected.isArray() || rejected.isEmpty()) {
                throw InfluxHttp.error(response);
            }
            for (JsonNode line : rejected) {
                int number = line.path("line_number").asInt();
                if (number < 1 || number > indexes.size()) {
                    throw InfluxHttp.error(response);
                }
                int index = indexes.get(number - 1);
                failures.add(new WriteFailure(index, points.get(index),
                        line.path("error_message").asText("rejected by InfluxDB"), false));
            }
        }
        return new WriteResult(points.size(), failures);
    }

    @Override
    public QueryResult query(TsQuery query) {
        List<String> names = new ArrayList<>();
        if (query.window() != null || !query.isAggregated()) {
            names.add(Point.TIME);
        }
        int firstTag = names.size();
        names.addAll(query.selectTags());
        names.addAll(query.groupByTags());
        int afterTags = names.size();
        query.selections().forEach(selection -> names.add(selection.alias()));

        List<List<Object>> rows = new ArrayList<>();
        for (JsonNode node : read(query.database(), InfluxSql.query(query))) {
            // SQL 中的名称已转为小写，结果使用查询中的写法；值为空的列不会出现在 JSON 中
            List<Object> row = new ArrayList<>(names.size());
            for (String name : names) {
                row.add(value(LineProtocol.lower(name), node.get(LineProtocol.lower(name))));
            }
            rows.add(row);
        }
        // JSON 不含列的类型，字段只能由值推断
        List<Column> columns = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            int position = i;
            ColumnType type = i < firstTag ? ColumnType.TIMESTAMP : i < afterTags ? ColumnType.STRING
                    : ColumnType.infer(rows.stream().map(row -> row.get(position)).toList());
            columns.add(new Column(names.get(i), type));
        }
        return new QueryResult(columns, rows);
    }

    @Override
    public void delete(DeleteRequest request) {
        throw new UnsupportedOperationException("InfluxDB 3 cannot delete rows");
    }

    /**
     * 执行 SQL 查询。JSON 结果不含类型和值全为空的列，因此只有名为 time 的列转换为 Instant，其他时间列为字符串；列的类型由值推断。
     */
    @Override
    public QueryResult nativeQuery(String database, String statement) {
        if (database == null) {
            throw new TsdbException("InfluxDB: a query needs a database");
        }
        List<JsonNode> nodes = read(database, statement);
        Set<String> columns = new LinkedHashSet<>();
        nodes.forEach(node -> node.fieldNames().forEachRemaining(columns::add));
        List<List<Object>> rows = new ArrayList<>();
        for (JsonNode node : nodes) {
            List<Object> row = new ArrayList<>(columns.size());
            columns.forEach(column -> row.add(value(column, node.get(column))));
            rows.add(row);
        }
        return QueryResult.of(List.copyOf(columns), rows);
    }

    @Override
    public SchemaOperations schema() {
        return schema;
    }

    /** 支持 {@link HttpClient}，使用时需自行设置地址和 token。 */
    @Override
    public <T> T unwrap(Class<T> type) {
        if (type.isAssignableFrom(HttpClient.class)) {
            return type.cast(http.client());
        }
        throw new IllegalArgumentException("Cannot unwrap to " + type.getName());
    }

    /** Java 17 的 HttpClient 没有关闭方法，不再被引用后自动释放，空闲连接会超时断开。 */
    @Override
    public void close() {
    }

    private List<JsonNode> read(String database, String sql) {
        InfluxHttp.Response response = http.query("/api/v3/query_sql",
                Map.of("db", LineProtocol.lower(database), "q", sql, "format", "jsonl"));
        if (!response.isSuccess()) {
            throw InfluxHttp.error(response);
        }
        try (MappingIterator<JsonNode> rows = InfluxHttp.JSON.readerFor(JsonNode.class).readValues(response.body())) {
            return rows.readAll();
        } catch (JsonProcessingException e) {
            // 不附带原因，其消息中含有数据
            throw new TsdbException("InfluxDB: malformed query result");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object value(String column, JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return column.equals(Point.TIME) ? time(node.asText()) : node.asText();
        if (node.isBoolean()) return node.asBoolean();
        if (node.isFloatingPointNumber()) return node.asDouble();
        if (node.isIntegralNumber()) return node.canConvertToLong() ? (Object) node.asLong() : node.bigIntegerValue();
        return node.toString();
    }

    /** 服务端返回不带时区的 UTC 时间。 */
    private static Instant time(String text) {
        try {
            return text.endsWith("Z") ? Instant.parse(text) : LocalDateTime.parse(text).toInstant(ZoneOffset.UTC);
        } catch (DateTimeException e) {
            throw new TsdbException("InfluxDB: unexpected time format: " + text);
        }
    }

    private static void check(InfluxHttp.Response response, Integer... acceptable) {
        if (!response.isSuccess() && !List.of(acceptable).contains(response.status())) {
            throw InfluxHttp.error(response);
        }
    }

    private final class Schema implements SchemaOperations {
        @Override
        public void createDatabase(String database) {
            check(http.postJson(DATABASE_PATH, Map.of("db", LineProtocol.lower(database))), CONFLICT);
        }

        @Override
        public void createTable(String database, TableSchema table) {
            List<Map<String, String>> fields = new ArrayList<>();
            table.fields().forEach((name, type) ->
                    fields.add(Map.of("name", LineProtocol.lower(name), "type", typeName(type))));
            check(http.postJson(TABLE_PATH, Map.of("db", LineProtocol.lower(database),
                    "table", LineProtocol.lower(table.table()),
                    "tags", table.tags().stream().map(LineProtocol::lower).toList(), "fields", fields)), CONFLICT);
        }

        /** 默认只是标记删除，数据保留一段时间，因此要求立即清除。已标记删除的表再次删除时返回 409。 */
        @Override
        public void dropTable(String database, String table) {
            check(http.delete(TABLE_PATH, Map.of("db", LineProtocol.lower(database),
                    "table", LineProtocol.lower(table), "hard_delete_at", "now")), NOT_FOUND, CONFLICT);
        }

        @Override
        public List<String> listTables(String database) {
            return read(database, "SELECT table_name FROM information_schema.tables"
                    + " WHERE table_schema = 'iox' ORDER BY table_name").stream()
                    .map(row -> row.path("table_name").asText()).toList();
        }

        /** 标签按名称排序，而不是建表时的顺序；information_schema 不提供后者。 */
        @Override
        public Optional<TableSchema> describeTable(String database, String table) {
            String name = LineProtocol.lower(table);
            List<String> tags = new ArrayList<>();
            Map<String, DataType> fields = new LinkedHashMap<>();
            for (JsonNode row : read(database, "SELECT column_name, data_type FROM information_schema.columns"
                    + " WHERE table_schema = 'iox' AND table_name = " + InfluxSql.literal(name)
                    + " ORDER BY column_name")) {
                String column = row.path("column_name").asText();
                String type = row.path("data_type").asText();
                if (type.startsWith("Dictionary")) {
                    tags.add(column);
                } else if (!column.equals(Point.TIME)) {
                    fields.put(column, dataType(column, type));
                }
            }
            return fields.isEmpty() ? Optional.empty() : Optional.of(new TableSchema(name, tags, fields));
        }

        /** 整数只有 64 位，浮点数只有双精度。 */
        private String typeName(DataType type) {
            return switch (type) {
                case BOOLEAN -> "bool";
                case INT32, INT64 -> "int64";
                case FLOAT, DOUBLE -> "float64";
                case STRING -> "utf8";
            };
        }

        private DataType dataType(String column, String type) {
            return switch (type) {
                case "Boolean" -> DataType.BOOLEAN;
                case "Int64", "UInt64" -> DataType.INT64;
                case "Float64" -> DataType.DOUBLE;
                case "Utf8" -> DataType.STRING;
                default -> throw new TsdbException("Column '" + column + "' has unsupported type " + type);
            };
        }
    }
}
