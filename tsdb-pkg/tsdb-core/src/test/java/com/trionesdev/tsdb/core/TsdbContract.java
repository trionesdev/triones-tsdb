package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Aggregation;
import com.trionesdev.tsdb.api.query.Column;
import com.trionesdev.tsdb.api.query.ColumnType;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Row;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.mapping.TsColumn;
import com.trionesdev.tsdb.mapping.TsQueryWrapper;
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
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    /** 测试库的时间精度。 */
    protected abstract TimePrecision precision(TsdbClient client);

    protected void createDatabase(TsdbClient client, String database) {
        client.schema().createDatabase(database);
    }

    protected void dropDatabase(TsdbClient client, String database) {
        client.nativeQuery("DROP DATABASE IF EXISTS " + database);
    }

    /** 写入该值后应读到的值。数据库没有对应类型时，由子类转换为更宽的类型。 */
    protected Object stored(Object value) {
        return value;
    }

    /** 按该结构建表后应读到的结构。 */
    protected TableSchema stored(TableSchema schema) {
        return schema;
    }

    /** 标签值是否可以含有换行符。 */
    protected boolean supportsLineBreaksInTags() {
        return true;
    }

    /** 重复写入同一字段时，是否保证保留后写入的值。 */
    protected boolean keepsLastWrite() {
        return true;
    }

    private List<Object> storedAll(Object... values) {
        return Arrays.stream(values).map(this::stored).toList();
    }

    @BeforeAll
    void connect() {
        client = TsdbClients.create(config().database(database).build());
        createDatabase(client, database);
    }

    @AfterAll
    void cleanUp() {
        if (client != null) {
            try {
                dropDatabase(client, database);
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

    private static List<String> names(QueryResult result) {
        return result.columns().stream().map(Column::name).toList();
    }

    /** 同时核对每个非空值都符合该列的类型。 */
    private static List<List<Object>> values(QueryResult result) {
        for (Row row : result) {
            for (int i = 0; i < row.values().size(); i++) {
                if (row.values().get(i) != null) {
                    assertEquals(result.columns().get(i).type(), ColumnType.of(row.values().get(i)),
                            result.columns().get(i).name());
                }
            }
        }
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
        String tag = supportsLineBreaksInTags() ? text : text.replace("\n", "");
        write(Point.builder("types").tag("device", tag).timestamp(T0.plusMillis(123))
                .field("b", true).field("i", "42", DataType.INT32).field("l", Long.MAX_VALUE).field("f", 1.5f)
                .field("d", Math.PI).field("s", text).build());
        QueryResult result = client.query(query("types").selectTag("device")
                .select("b", "i", "l", "f", "d", "s").where(TagFilter.eq("device", tag)).build());
        assertEquals(List.of("time", "device", "b", "i", "l", "f", "d", "s"), names(result));
        assertEquals(List.of(storedAll(T0.plusMillis(123), tag, true, 42, Long.MAX_VALUE, 1.5f, Math.PI, text)),
                values(result));
    }

    @Test
    void describesColumnsOfEmptyResults() {
        table("nothing", DataType.DOUBLE);
        write(point("nothing", "a", 0, 1.0));
        QueryResult result = client.query(TsQuery.from("nothing").range(at(10), at(20))
                .selectTag("device").select("v").build());
        assertTrue(result.isEmpty());
        assertEquals(List.of("time", "device", "v"), names(result));
        assertEquals(List.of(ColumnType.TIMESTAMP, ColumnType.STRING),
                result.columns().subList(0, 2).stream().map(Column::type).toList());
    }

    @Test
    void keepsRequestedColumnCaseAndReservedWords() {
        table("Select", List.of("Group"), Map.of("Order", DataType.INT32));
        write(Point.builder("Select").tag("Group", "g").field("Order", 1).timestamp(T0).build());
        QueryResult result = client.query(query("Select").selectTag("Group").select("Order").build());
        assertEquals(stored(1), result.rows().get(0).get("Order"));
        assertEquals("g", result.rows().get(0).get("Group"));
    }

    @Test
    void rangeIsHalfOpenAndResultIsOrderedAndPaged() {
        table("paging", DataType.INT32);
        write(point("paging", "a", 0, 0), point("paging", "b", 1, 1), point("paging", "a", 2, 2),
                point("paging", "b", 3, 3));
        QueryResult range = client.query(TsQuery.from("paging").range(at(1), at(3)).select("v").build());
        assertEquals(List.of(storedAll(at(1), 1), storedAll(at(2), 2)), values(range));
        QueryResult page = client.query(query("paging").select("v").orderByTime(Order.DESC)
                .limit(2).offset(1).build());
        assertEquals(List.of(storedAll(at(2), 2), storedAll(at(1), 1)), values(page));
    }

    @Test
    void tagFiltersIgnoreRowsWithoutTheTag() {
        table("filters", List.of("device", "other"), Map.of("v", DataType.INT32));
        write(point("filters", "a", 0, 0), point("filters", "b", 1, 1), point("filters", "c", 2, 2),
                Point.builder("filters").tag("other", "x").field("v", 3).timestamp(at(3)).build());
        assertEquals(List.of(storedAll(at(1), 1), storedAll(at(2), 2)),
                values(client.query(query("filters").select("v").where(TagFilter.ne("device", "a")).build())));
        assertEquals(List.of(storedAll(at(0), 0), storedAll(at(2), 2)), values(client.query(query("filters")
                .select("v").where(TagFilter.in("device", List.of("a", "c"))).build())));
    }

    private List<Object> matching(String table, FieldFilter... filters) {
        return client.query(query(table).select("v").where(filters).build()).rows().stream()
                .map(row -> row.get("v")).toList();
    }

    @Test
    void filtersByField() {
        table("field_double", DataType.DOUBLE);
        write(point("field_double", "a", 0, -1.5), point("field_double", "a", 1, 2.0),
                point("field_double", "b", 2, 3.5));
        assertEquals(List.of(3.5), matching("field_double", FieldFilter.gt("v", 2)));
        assertEquals(List.of(2.0, 3.5), matching("field_double", FieldFilter.ge("V", 2.0)));
        assertEquals(List.of(-1.5), matching("field_double", FieldFilter.lt("v", 1e-7)));
        assertEquals(List.of(-1.5, 2.0), matching("field_double", FieldFilter.le("v", 2)));
        assertEquals(List.of(2.0), matching("field_double", FieldFilter.gt("v", -1.5), FieldFilter.lt("v", 3.5)));
        assertEquals(List.of(2.0), values(client.query(query("field_double").select("v")
                .where(TagFilter.eq("device", "a"), FieldFilter.gt("v", 0), TagFilter.eq(false, "device", null))
                        .build())).stream()
                .map(row -> row.get(1)).toList());

        table("field_float", DataType.FLOAT);
        write(point("field_float", "a", 0, 0.1f), point("field_float", "a", 1, 0.2f));
        assertEquals(storedAll(0.1f), matching("field_float", FieldFilter.eq("v", 0.1f)));
        assertEquals(storedAll(0.2f), matching("field_float", FieldFilter.gt("v", 0.1f)));

        table("field_int", DataType.INT32);
        write(point("field_int", "a", 0, -5), point("field_int", "a", 1, 6), point("field_int", "a", 2, 7));
        assertEquals(storedAll(-5, 7), matching("field_int", FieldFilter.in("v", List.of(-5, 7))));
        assertEquals(storedAll(6, 7), matching("field_int", FieldFilter.ne("v", -5)));

        // 相差 1，转换为 DOUBLE 后相等
        long large = (1L << 53) + 1;
        table("field_long", DataType.INT64);
        write(point("field_long", "a", 0, large - 1), point("field_long", "a", 1, large));
        assertEquals(List.of(large), matching("field_long", FieldFilter.eq("v", large)));
        assertEquals(List.of(large), matching("field_long", FieldFilter.gt("v", large - 1)));

        table("field_bool", DataType.BOOLEAN);
        write(point("field_bool", "a", 0, true), point("field_bool", "a", 1, false));
        assertEquals(List.of(false), matching("field_bool", FieldFilter.eq("v", false)));
        assertEquals(List.of(false), matching("field_bool", FieldFilter.ne("v", true)));

        table("field_text", DataType.STRING);
        write(point("field_text", "a", 0, "it's \\ 中文"), point("field_text", "a", 1, "b"));
        assertEquals(List.of("it's \\ 中文"), matching("field_text", FieldFilter.eq("v", "it's \\ 中文")));
        assertEquals(List.of("b"), matching("field_text", FieldFilter.in("v", List.of("b", "c"))));
    }

    @Test
    void fieldFiltersIgnoreRowsWithoutTheFieldAndApplyBeforeAggregation() {
        table("field_sparse", List.of("device"), Map.of("v", DataType.DOUBLE, "w", DataType.DOUBLE));
        for (int second = 0; second < 4; second++) {
            Point.Builder point = Point.builder("field_sparse").tag("device", second < 3 ? "a" : "b")
                    .field("v", (double) second).timestamp(at(second));
            if (second != 1) {
                point.field("w", 10.0 * second);
            }
            write(point.build());
        }
        // 第 1 秒没有 w，不匹配任何条件
        assertEquals(List.of(0.0, 3.0), matching("field_sparse", FieldFilter.ne("w", 20.0)));
        QueryResult result = client.query(query("field_sparse").groupByTag("device").select(Selection.sum("v"),
                Selection.count("v")).window(Duration.ofMinutes(1)).where(FieldFilter.lt("w", 25)).build());
        assertEquals(List.of(List.of(T0, "a", 2.0, 2L)), values(result));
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

    public record EntityCount(String device, Long samples) {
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
        TimeRange minute = new TimeRange(T0, T0.plusSeconds(60));
        assertEquals(Optional.of(entities.get(1)), template.findLast(Entity.class, minute, TagFilter.eq("device", "a")));
        assertEquals(Optional.of(entities.get(0)),
                template.findLast(Entity.class, minute, FieldFilter.gt("temperature", 1)));
        assertEquals(Optional.empty(), template.findLast(Entity.class, minute, TagFilter.eq("device", "none")));
        assertEquals(List.of(new EntityCount("a", 2L)), template.nativeQuery(
                "SELECT device, COUNT(online) AS samples FROM entities GROUP BY device", EntityCount.class));
    }

    @TsTable("wrapped")
    public record Wrapped(Instant time, @TsColumn(name = "device_id", tag = true) String deviceId,
                          @TsColumn(tag = true) String region, @TsColumn(name = "temp") Double temperature) {
    }

    public record WrappedAverage(Instant time, @TsColumn(name = "device_id") String deviceId,
                                 @TsColumn(name = "avg_temp") Double average, Long samples) {
    }

    @Test
    void queriesWithWrapper() {
        TsdbTemplate template = new TsdbTemplate(client);
        template.createTable(database, Wrapped.class);
        Wrapped a0 = new Wrapped(T0, "a", "north", 1.0);
        Wrapped a30 = new Wrapped(T0.plusSeconds(30), "a", "north", 3.0);
        Wrapped a60 = new Wrapped(T0.plusSeconds(60), "a", "north", 5.0);
        Wrapped b0 = new Wrapped(T0, "b", "south", 9.0);
        assertEquals(List.of(), template.saveAll(List.of(a0, a30, a60, b0)).failures());
        TimeRange range = new TimeRange(T0, T0.plusSeconds(120));

        TsQueryWrapper<Wrapped> wrapper = new TsQueryWrapper<>(Wrapped.class).range(range)
                .eq(false, Wrapped::region, null).in(Wrapped::deviceId, List.of("a", "x"));
        assertEquals(List.of(a0, a30, a60), template.list(wrapper));
        assertEquals(List.of(a30), template.list(wrapper.ne("REGION", "south").orderByTimeDesc().limit(1).offset(1)));

        assertEquals(List.of(a30, a60), template.list(new TsQueryWrapper<>(Wrapped.class).range(range)
                .eq(Wrapped::deviceId, "a").between(Wrapped::temperature, 3, 5)));

        List<WrappedAverage> averages = template.list(new TsQueryWrapper<>(Wrapped.class).range(range)
                .avg(Wrapped::temperature, WrappedAverage::average)
                .count(Wrapped::temperature, WrappedAverage::samples)
                .groupBy(Wrapped::deviceId).window(Duration.ofMinutes(1)), WrappedAverage.class);
        assertEquals(Set.of(new WrappedAverage(T0, "a", 2.0, 2L), new WrappedAverage(T0.plusSeconds(60), "a", 5.0, 1L),
                new WrappedAverage(T0, "b", 9.0, 1L)), Set.copyOf(averages));

        assertEquals(List.of(Map.of("time", T0, "device_id", "b", "max_temp", 9.0)),
                template.listMaps(new TsQueryWrapper<>(Wrapped.class).range(range).eq(Wrapped::deviceId, "b")
                        .aggregate(Aggregation.MAX, "temp", "max_temp").groupBy(Wrapped::deviceId)
                        .window(Duration.ofMinutes(1))));
    }

    @Test
    void namesAreCaseInsensitive() {
        table("Cases", List.of("Device"), Map.of("Value", DataType.INT32));
        write(Point.builder("cases").tag("device", "a").field("value", 1).timestamp(T0).build());
        QueryResult result = client.query(query("CASES").select("VALUE").where(TagFilter.eq("DEVICE", "a")).build());
        assertEquals(stored(1), result.rows().get(0).get("VALUE"));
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
    void fillsGapsOfFirstAndLast() {
        table("fills_last", DataType.DOUBLE);
        write(point("fills_last", "a", 0, 1.0), point("fills_last", "a", 30, 2.0), point("fills_last", "a", 120, 5.0));
        for (Fill fill : List.of(Fill.NULL, Fill.PREVIOUS, Fill.LINEAR)) {
            QueryResult result = client.query(TsQuery.from("fills_last").range(at(0), at(180))
                    .select(Selection.first("v"), Selection.last("v"))
                    .window(Duration.ofMinutes(1)).fill(fill).build());
            List<Object> gap = switch (fill) {
                case PREVIOUS -> List.of(at(60), 1.0, 2.0);
                case LINEAR -> List.of(at(60), 3.0, 3.5);
                default -> Arrays.asList(at(60), null, null);
            };
            assertEquals(List.of(List.of(at(0), 1.0, 2.0), gap, List.of(at(120), 5.0, 5.0)), values(result), fill.name());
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
        assertEquals(List.of(storedAll(T0, 1, 2)), values(client.query(query("sparse").select("x", "y").build())));

        // 分多次写入：只覆盖写入的字段，保留其余字段
        write(Point.builder("sparse").tag("device", "a").field("x", 3).timestamp(T0).build());
        List<List<Object>> rewritten = values(client.query(query("sparse").select("x", "y").build()));
        assertTrue(rewritten.equals(List.of(storedAll(T0, 3, 2)))
                || !keepsLastWrite() && rewritten.equals(List.of(storedAll(T0, 1, 2))), rewritten.toString());
    }

    @Test
    void deletesByRangeAndTag() {
        assumeTrue(client.capabilities().contains(Capability.DELETE_BY_TAG));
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
        assertEquals(stored(schema), client.schema().describeTable(database, "managed").orElseThrow());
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

    /** 数据库能区分的最短时间。 */
    private Duration unit() {
        return Duration.between(Instant.EPOCH, precision(client).fromEpoch(1));
    }

    private static Point pointAt(String table, Instant time, Object value) {
        return Point.builder(table).tag("device", "a").field("v", value).timestamp(time).build();
    }

    @Test
    void keepsFinestTimestamps() {
        table("finest", DataType.DOUBLE);
        Duration unit = unit();
        Instant next = T0.plus(unit);
        Instant last = at(1).minus(unit);
        write(pointAt("finest", T0, 1.0), pointAt("finest", next, 2.0), pointAt("finest", next.plus(unit), 3.0),
                pointAt("finest", last, 4.0));
        assertEquals(List.of(List.of(T0, 1.0), List.of(next, 2.0), List.of(next.plus(unit), 3.0), List.of(last, 4.0)),
                values(client.query(query("finest").select("v").build())));

        List<List<Object>> second = List.of(List.of(next, 2.0));
        assertEquals(second, values(client.query(TsQuery.from("finest").range(next, next.plus(unit))
                .select("v").build())));
        // 边界可以比数据库精度更细
        assertEquals(second, values(client.query(TsQuery.from("finest").range(T0.plusNanos(1), next.plusNanos(1))
                .select("v").build())));

        if (unit.toNanos() > 1) {
            assertEquals(1, client.write(List.of(pointAt("finest", next.plusNanos(1), 5.0))).failures().size());
        }
    }

    @Test
    void windowsSeparateFinestTimestamps() {
        table("finest_windows", DataType.DOUBLE);
        Duration window = Duration.ofMillis(20);
        Instant second = T0.plus(window);
        Instant third = second.plus(window);
        write(pointAt("finest_windows", T0, 1.0), pointAt("finest_windows", T0.plus(unit()), 2.0),
                pointAt("finest_windows", second.minus(unit()), 3.0), pointAt("finest_windows", third, 7.0));
        for (Fill fill : List.of(Fill.NONE, Fill.NULL, Fill.LINEAR)) {
            List<List<Object>> expected = new ArrayList<>();
            expected.add(List.of(T0, 6.0, 1.0, 3.0));
            if (fill != Fill.NONE) {
                expected.add(fill == Fill.NULL ? Arrays.asList(second, null, null, null)
                        : List.of(second, 6.5, 4.0, 5.0));
            }
            expected.add(List.of(third, 7.0, 7.0, 7.0));
            assertEquals(expected, values(client.query(TsQuery.from("finest_windows")
                    .range(T0, third.plus(window)).select(Selection.sum("v"), Selection.first("v"), Selection.last("v"))
                    .window(window).fill(fill).build())), fill.name());
        }
    }

    @Test
    void deletesOnlyTheFinestTimestampInRange() {
        assumeTrue(client.capabilities().contains(Capability.DELETE));
        table("finest_deletes", DataType.DOUBLE);
        Instant next = T0.plus(unit());
        write(pointAt("finest_deletes", T0, 1.0), pointAt("finest_deletes", next, 2.0),
                pointAt("finest_deletes", next.plus(unit()), 3.0));
        client.delete(new DeleteRequest("finest_deletes", new TimeRange(next, next.plus(unit()))));
        assertEquals(List.of(1.0, 3.0), matching("finest_deletes"));
    }

    /** 纳秒精度只能表示到 2262 年。 */
    @Test
    void acceptsRangesBeyondPrecision() {
        table("far", DataType.DOUBLE);
        write(point("far", "a", 0, 1.0));
        assertEquals(List.of(List.of(T0, 1.0)), values(client.query(TsQuery.from("far")
                .range(Instant.EPOCH, Instant.parse("9999-01-01T00:00:00Z")).select("v").build())));
    }
}
