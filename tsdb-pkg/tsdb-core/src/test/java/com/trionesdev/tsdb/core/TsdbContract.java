package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Row;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.mapping.TsColumn;
import com.trionesdev.tsdb.mapping.TsTable;
import com.trionesdev.tsdb.mapping.TsdbTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 所有驱动都要通过的接口约定，在真实数据库上运行。子类提供连接配置，并用环境变量控制是否启用。
 * 只使用自己新建的随机名数据库，结束后将其删除。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class TsdbContract {
    /** 5 分钟的整数倍，便于验证窗口对齐。 */
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final String database = "tsdb_it_" + UUID.randomUUID().toString().substring(0, 8);
    private TsdbClient client;

    /** 连接配置，默认数据库由本类设置。 */
    protected abstract TsdbConfig.Builder config();

    @BeforeAll
    void connect() {
        client = TsdbClients.create(config().database(database).build());
        client.schema().createDatabase(database);
    }

    @AfterAll
    void cleanUp() {
        if (client != null) {
            try {
                client.nativeQuery("DROP DATABASE IF EXISTS " + database);
            } finally {
                client.close();
            }
        }
    }

    /** 数据库不会自动建表时先建表；会自动建表的则借此检验自动建表。 */
    private void table(String name, List<String> tags, Map<String, DataType> fields) {
        if (client.capabilities().contains(Capability.SCHEMA_REQUIRED)) {
            client.schema().createTable(database, new TableSchema(name, tags, fields));
        }
    }

    private void table(String name, DataType type) {
        table(name, List.of("device"), Map.of("v", type));
    }

    private static Point point(String table, String device, long second, Object value) {
        return Point.builder(table).tag("device", device).field("v", value)
                .timestamp(T0.plusSeconds(second)).build();
    }

    private void write(Point... points) {
        assertEquals(List.of(), client.write(List.of(points)).failures());
    }

    private static TsQuery.Builder query(String table) {
        return TsQuery.from(table).range(T0, T0.plusSeconds(3600));
    }

    private static List<List<Object>> values(QueryResult result) {
        return result.rows().stream().map(Row::values).toList();
    }

    private static Instant at(long second) {
        return T0.plusSeconds(second);
    }

    @Test
    void roundTripsAllTypesAndSpecialCharacters() {
        Map<String, DataType> fields = new LinkedHashMap<>();
        fields.put("b", DataType.BOOLEAN);
        fields.put("i", DataType.INT32);
        fields.put("l", DataType.INT64);
        fields.put("f", DataType.FLOAT);
        fields.put("d", DataType.DOUBLE);
        fields.put("s", DataType.STRING);
        table("types", List.of("device"), fields);
        String text = "it's \"中文\" \\ ; -- \n end";
        write(Point.builder("types").tag("device", text).timestamp(T0.plusMillis(123))
                .field("b", true).field("i", 42).field("l", Long.MAX_VALUE).field("f", 1.5f)
                .field("d", Math.PI).field("s", text).build());
        QueryResult result = client.query(query("types").selectTag("device")
                .select("b", "i", "l", "f", "d", "s").where(TagFilter.eq("device", text)).build());
        assertEquals(List.of("time", "device", "b", "i", "l", "f", "d", "s"), result.columns());
        assertEquals(List.of(List.of(T0.plusMillis(123), text, true, 42, Long.MAX_VALUE, 1.5f, Math.PI, text)),
                values(result));
    }

    @Test
    void keepsRequestedColumnCaseAndReservedWords() {
        table("Select", List.of("Group"), Map.of("Order", DataType.INT32));
        write(Point.builder("Select").tag("Group", "g").field("Order", 1).timestamp(T0).build());
        QueryResult result = client.query(query("Select").selectTag("Group").select("Order").build());
        assertEquals(1, result.rows().get(0).get("Order"));
        assertEquals("g", result.rows().get(0).get("Group"));
    }

    @Test
    void rangeIsHalfOpenAndResultIsOrderedAndPaged() {
        table("paging", DataType.INT32);
        write(point("paging", "a", 0, 0), point("paging", "b", 1, 1), point("paging", "a", 2, 2),
                point("paging", "b", 3, 3));
        QueryResult range = client.query(TsQuery.from("paging").range(at(1), at(3)).select("v").build());
        assertEquals(List.of(List.of(at(1), 1), List.of(at(2), 2)), values(range));
        QueryResult page = client.query(query("paging").select("v").orderByTime(Order.DESC)
                .limit(2).offset(1).build());
        assertEquals(List.of(List.of(at(2), 2), List.of(at(1), 1)), values(page));
    }

    @Test
    void tagFiltersIgnoreRowsWithoutTheTag() {
        table("filters", List.of("device", "other"), Map.of("v", DataType.INT32));
        write(point("filters", "a", 0, 0), point("filters", "b", 1, 1), point("filters", "c", 2, 2),
                Point.builder("filters").tag("other", "x").field("v", 3).timestamp(at(3)).build());
        assertEquals(List.of(List.of(at(1), 1), List.of(at(2), 2)),
                values(client.query(query("filters").select("v").where(TagFilter.ne("device", "a")).build())));
        assertEquals(List.of(List.of(at(0), 0), List.of(at(2), 2)), values(client.query(query("filters")
                .select("v").where(TagFilter.in("device", List.of("a", "c"))).build())));
    }

    @Test
    void aggregatesPerTag() {
        table("aggs", DataType.DOUBLE);
        write(point("aggs", "a", 0, 1.0), point("aggs", "a", 10, 3.0), point("aggs", "a", 20, 2.0),
                point("aggs", "b", 5, 10.0));
        QueryResult result = client.query(query("aggs").groupByTag("device").select(Selection.count("v"),
                Selection.sum("v"), Selection.avg("v"), Selection.min("v"), Selection.max("v"),
                Selection.first("v"), Selection.last("v")).build());
        assertEquals(Set.of(List.of("a", 3L, 6.0, 2.0, 1.0, 3.0, 1.0, 2.0),
                List.of("b", 1L, 10.0, 10.0, 10.0, 10.0, 10.0, 10.0)), Set.copyOf(values(result)));
    }

    @Test
    void windowsAlignToEpoch() {
        table("windows", DataType.DOUBLE);
        write(point("windows", "a", 299, 1.0), point("windows", "a", 300, 2.0), point("windows", "a", 900, 4.0));
        QueryResult result = client.query(TsQuery.from("windows").range(at(100), at(1000))
                .select(Selection.sum("v")).window(Duration.ofMinutes(5)).build());
        assertEquals(List.of(List.of(at(0), 1.0), List.of(at(300), 2.0), List.of(at(900), 4.0)), values(result));

        // 7 分钟不能整除一天，可区分按 epoch 对齐与按起始时间对齐
        long window = 420;
        long expected = Math.floorDiv(at(299).getEpochSecond(), window) * window;
        Row first = client.query(TsQuery.from("windows").range(at(299), at(300)).select(Selection.sum("v"))
                .window(Duration.ofSeconds(window)).build()).rows().get(0);
        assertEquals(Instant.ofEpochSecond(expected), first.getTime());
    }

    @Test
    void limitAppliesToWholeResultNotEachGroup() {
        table("limits", DataType.DOUBLE);
        write(point("limits", "a", 0, 1.0), point("limits", "a", 60, 2.0),
                point("limits", "b", 0, 3.0), point("limits", "b", 60, 4.0));
        QueryResult result = client.query(query("limits").groupByTag("device").select(Selection.max("v"))
                .window(Duration.ofMinutes(1)).orderByTime(Order.DESC).limit(3).build());
        assertEquals(List.of(at(60), at(60), at(0)), result.rows().stream().map(Row::getTime).toList());
    }

    @TsTable("entities")
    public record Entity(@TsColumn(tag = true) String device, @TsColumn(tag = true) Integer line,
                         Double temperature, Boolean online, Instant time) {
    }

    @Test
    void savesAndFindsEntities() {
        TsdbTemplate template = new TsdbTemplate(client);
        template.createTable(database, Entity.class);
        List<Entity> entities = List.of(new Entity("a", 1, 1.5, true, T0),
                new Entity("a", 1, null, false, T0.plusSeconds(1)));
        assertEquals(List.of(), template.saveAll(entities).failures());
        assertEquals(entities, template.find(Entity.class, new TimeRange(T0, T0.plusSeconds(60)),
                TagFilter.eq("line", "1")));
    }

    @Test
    void namesAreCaseInsensitive() {
        table("Cases", List.of("Device"), Map.of("Value", DataType.INT32));
        write(Point.builder("cases").tag("device", "a").field("value", 1).timestamp(T0).build());
        QueryResult result = client.query(query("CASES").select("VALUE").where(TagFilter.eq("DEVICE", "a")).build());
        assertEquals(1, result.rows().get(0).get("VALUE"));
    }

    @Test
    void fillsGapsWithinEachGroup() {
        table("fills", DataType.DOUBLE);
        write(point("fills", "a", 0, 1.0), point("fills", "a", 120, 3.0),
                point("fills", "b", 0, 10.0), point("fills", "b", 120, 30.0));
        for (Fill fill : List.of(Fill.NULL, Fill.PREVIOUS, Fill.LINEAR)) {
            QueryResult result = client.query(TsQuery.from("fills").range(at(0), at(180)).groupByTag("device")
                    .select(Selection.avg("v")).window(Duration.ofMinutes(1)).fill(fill).build());
            Double a = switch (fill) {
                case PREVIOUS -> 1.0;
                case LINEAR -> 2.0;
                default -> null;
            };
            Double b = a == null ? null : Double.valueOf(a * 10);
            assertEquals(Set.of(List.of(at(0), "a", 1.0), Arrays.asList(at(60), "a", a), List.of(at(120), "a", 3.0),
                            List.of(at(0), "b", 10.0), Arrays.asList(at(60), "b", b), List.of(at(120), "b", 30.0)),
                    values(result).stream().collect(Collectors.toSet()), fill.name());
        }
    }

    @Test
    void reportsOnlyTheConflictingPoints() {
        table("conflict", DataType.DOUBLE);
        write(point("conflict", "a", 0, 1.0));
        WriteResult result = client.write(List.of(point("conflict", "a", 1, 2.0),
                point("conflict", "a", 2, "text"), point("conflict", "a", 3, 3.0)));
        assertEquals(List.of(1), result.failures().stream().map(WriteFailure::index).toList());
        assertFalse(result.failures().get(0).retryable());
        assertEquals(3, client.query(query("conflict").select("v").build()).rows().size());
    }

    @Test
    void sparsePointsAndRewritesMerge() {
        table("sparse", List.of("device"), Map.of("x", DataType.INT32, "y", DataType.INT32));
        write(Point.builder("sparse").tag("device", "a").field("x", 1).timestamp(T0).build(),
                Point.builder("sparse").tag("device", "a").field("y", 2).timestamp(T0).build());
        assertEquals(List.of(List.of(T0, 1, 2)), values(client.query(query("sparse").select("x", "y").build())));
    }

    @Test
    void deletesByRangeAndTag() {
        table("deletes", DataType.INT32);
        write(point("deletes", "a", 0, 0), point("deletes", "a", 1, 1), point("deletes", "b", 1, 2),
                point("deletes", "c", 1, 3), point("deletes", "d", 1, 4));
        TimeRange range = new TimeRange(at(1), at(2));
        client.delete(new DeleteRequest("deletes", range, TagFilter.eq("device", "a")));
        assertEquals(4, client.query(query("deletes").select("v").build()).rows().size());
        client.delete(new DeleteRequest("deletes", range, TagFilter.in("device", List.of("b", "c"))));
        assertEquals(2, client.query(query("deletes").select("v").build()).rows().size());
        client.delete(new DeleteRequest("deletes", range));
        assertEquals(1, client.query(query("deletes").select("v").build()).rows().size());
    }

    @Test
    void managesTables() {
        Map<String, DataType> fields = new LinkedHashMap<>();
        for (DataType type : DataType.values()) {
            fields.put("f_" + type.name().toLowerCase(), type);
        }
        TableSchema schema = new TableSchema("managed", List.of("region", "device"), fields);
        client.schema().createTable(database, schema);
        client.schema().createTable(database, schema);
        assertEquals(schema, client.schema().describeTable(database, "managed").orElseThrow());
        assertTrue(client.schema().listTables(database).contains("managed"));
        client.schema().dropTable(database, "managed");
        client.schema().dropTable(database, "managed");
        assertTrue(client.schema().describeTable(database, "managed").isEmpty());
    }

    @Test
    void statementErrorsAreNotRetryable() {
        TsdbException e = assertThrows(TsdbException.class,
                () -> client.query(query("no_such_table").select("v").build()));
        assertFalse(e.isRetryable());
    }

    @Test
    void batchWriterPersistsEverything() throws Exception {
        table("bulk", DataType.INT32);
        List<WriteFailure> failures = new ArrayList<>();
        try (BatchWriter writer = BatchWriter.builder(client, failures::addAll).batchSize(500).build()) {
            for (int i = 0; i < 3000; i++) {
                writer.add(point("bulk", "d" + i % 10, i, i));
            }
        }
        assertEquals(List.of(), failures);
        assertEquals(3000L, client.query(query("bulk").select(Selection.count("v")).build())
                .rows().get(0).getLong("count_v"));
    }
}
