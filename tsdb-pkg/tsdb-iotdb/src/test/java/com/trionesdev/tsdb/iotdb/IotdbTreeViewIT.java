package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.FieldFilter;
import com.trionesdev.tsdb.api.query.Fill;
import com.trionesdev.tsdb.api.query.Order;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Row;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TagFilter;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.core.TsdbClients;
import com.trionesdev.tsdb.mapping.TsColumn;
import com.trionesdev.tsdb.mapping.TsQueryWrapper;
import com.trionesdev.tsdb.mapping.TsTable;
import com.trionesdev.tsdb.mapping.TsdbTemplate;
import org.apache.iotdb.session.Session;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 在真实 IoTDB（2.0.5 及以上）上检验：树模型数据经“树转表视图”后，能否用现有驱动查询。环境变量同 {@link IotdbContractIT}。
 *
 * <p>数据由官方客户端的树模型会话写入。只使用自己新建的随机名树库 {@code root.tsdb_it_x} 和表库 {@code tsdb_it_x}，
 * 结束后将两者删除。
 */
@EnabledIfEnvironmentVariable(named = "IOTDB_TEST_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
class IotdbTreeViewIT {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final TimeRange RANGE = new TimeRange(T0, T0.plusSeconds(240));

    private final String database = "tsdb_it_" + UUID.randomUUID().toString().substring(0, 8);
    private final String root = "root." + database;
    private Session tree;
    private TsdbClient client;

    @TsTable("sensor")
    public record Reading(Instant time, @TsColumn(tag = true) String region, @TsColumn(tag = true) String device,
                          Double temperature, Integer level, Boolean online, String note, Double humidity) {
    }

    @BeforeAll
    void prepare() throws Exception {
        String url = System.getenv("IOTDB_TEST_URL");
        String username = System.getenv("IOTDB_TEST_USERNAME");
        String password = System.getenv("IOTDB_TEST_PASSWORD");
        tree = new Session.Builder().nodeUrls(Arrays.stream(url.split(",")).map(String::strip).toList())
                .username(username).password(password).enableAutoFetch(false).enableRedirection(false).build();
        tree.open();
        client = TsdbClients.create(TsdbConfig.builder().driver("iotdb").url(url)
                .username(username).password(password).database(database).build());

        tree("CREATE DATABASE " + root);
        // 普通设备。Humidity 含大写，视图中须用 FROM 指明
        for (String series : List.of("temperature DOUBLE", "level INT32", "online BOOLEAN", "note TEXT",
                "Humidity DOUBLE")) {
            series("sensor.north.d1", series);
        }
        series("sensor.north.d2", "temperature DOUBLE");
        // 对齐设备
        tree("CREATE ALIGNED TIMESERIES " + root + ".sensor.south.d3(temperature DOUBLE, level INT32)");
        // 层级比标签少一级的设备
        series("sensor.west", "temperature DOUBLE");

        insert("sensor.north.d1", 0, "temperature, level, online, note, Humidity", "20.0, 1, true, '温度 it''s', 0.5");
        insert("sensor.north.d1", 60, "temperature", "22.0");
        insert("sensor.north.d1", 180, "temperature", "26.0");
        insert("sensor.north.d2", 0, "temperature", "10.0");
        tree("INSERT INTO " + root + ".sensor.south.d3(timestamp, temperature, level) ALIGNED VALUES ("
                + at(0) + ", 5.0, 9)");
        insert("sensor.west", 0, "temperature", "99.0");

        client.schema().createDatabase(database);
        // 带 FROM 的列必须写明类型，否则服务端会把 FIELD 当成类型名
        client.nativeQuery("CREATE OR REPLACE VIEW " + database + ".sensor (region TAG, device TAG, "
                + "temperature DOUBLE FIELD, level INT32 FIELD, online FIELD, note FIELD, "
                + "humidity DOUBLE FIELD FROM \"Humidity\") AS " + root + ".sensor.**");
    }

    @AfterAll
    void cleanUp() throws Exception {
        try {
            if (client != null) {
                client.nativeQuery("DROP DATABASE IF EXISTS " + database);
            }
        } finally {
            if (client != null) {
                client.close();
            }
            if (tree != null) {
                try {
                    // 建库之前就失败时，树库不存在
                    if (treeDatabaseExists()) {
                        tree("DELETE DATABASE " + root);
                    }
                } finally {
                    tree.close();
                }
            }
        }
    }

    private boolean treeDatabaseExists() throws Exception {
        try (var data = tree.executeQueryStatement("SHOW DATABASES " + root)) {
            return data.hasNext();
        }
    }

    private void tree(String sql) throws Exception {
        tree.executeNonQueryStatement(sql);
    }

    private void series(String device, String nameAndType) throws Exception {
        String[] parts = nameAndType.split(" ");
        tree("CREATE TIMESERIES " + root + "." + device + "." + parts[0] + " WITH DATATYPE=" + parts[1]);
    }

    private void insert(String device, int second, String measurements, String values) throws Exception {
        tree("INSERT INTO " + root + "." + device + "(timestamp, " + measurements + ") VALUES ("
                + at(second) + ", " + values + ")");
    }

    /** 用带时区的时间文本，不受服务端时区和时间精度影响。 */
    private static String at(int second) {
        return T0.plusSeconds(second).toString().replace("Z", ".000+00:00");
    }

    private static TsQuery.Builder query() {
        return TsQuery.from("sensor").range(RANGE);
    }

    private Set<String> devices(TagFilter filter) {
        return client.query(query().select("temperature").selectTag("device").where(filter).build()).rows().stream()
                .map(row -> row.getString("device")).collect(Collectors.toSet());
    }

    @Test
    void describesTheView() {
        assertTrue(client.schema().listTables(database).contains("sensor"));
        TableSchema schema = client.schema().describeTable(database, "sensor").orElseThrow();
        assertEquals(List.of("region", "device"), schema.tags());
        assertEquals(Map.of("temperature", DataType.DOUBLE, "level", DataType.INT32, "online", DataType.BOOLEAN,
                "note", DataType.STRING, "humidity", DataType.DOUBLE), schema.fields());
    }

    @Test
    void mapsRowsToEntities() {
        List<Reading> readings = new TsdbTemplate(client).find(Reading.class, RANGE);
        assertEquals(Set.of(
                new Reading(T0, "north", "d1", 20.0, 1, true, "温度 it's", 0.5),
                new Reading(T0.plusSeconds(60), "north", "d1", 22.0, null, null, null, null),
                new Reading(T0.plusSeconds(180), "north", "d1", 26.0, null, null, null, null),
                new Reading(T0, "north", "d2", 10.0, null, null, null, null),
                new Reading(T0, "south", "d3", 5.0, 9, null, null, null),
                new Reading(T0, "west", null, 99.0, null, null, null, null)), Set.copyOf(readings));
        assertEquals(6, readings.size());
    }

    @Test
    void filtersByTag() {
        assertEquals(Set.of("d1", "d2"), devices(TagFilter.eq("region", "north")));
        assertEquals(Set.of("d1", "d3"), devices(TagFilter.in("device", List.of("d1", "d3"))));
        // 层级不足的设备没有 device 标签，按约定不匹配
        assertEquals(Set.of("d2", "d3"), devices(TagFilter.ne("device", "d1")));
    }

    /** 每行表示为“设备@秒”，没有 device 标签的设备为 null@秒。 */
    private Set<String> matching(FieldFilter... filters) {
        List<Row> rows = client.query(query().select("temperature").selectTag("device").where(filters).build()).rows();
        Set<String> result = rows.stream().map(row -> row.getString("device") + "@"
                + Duration.between(T0, row.getTime()).toSeconds()).collect(Collectors.toSet());
        assertEquals(rows.size(), result.size(), rows.toString());
        return result;
    }

    @Test
    void filtersByField() {
        assertEquals(Set.of("d1@60", "d1@180", "null@0"), matching(FieldFilter.gt("temperature", 20)));
        assertEquals(Set.of("d1@0", "d1@60"),
                matching(FieldFilter.ge("temperature", 20.0), FieldFilter.le("temperature", 22.0)));
        assertEquals(Set.of("d3@0"), matching(FieldFilter.lt("temperature", 10)));
        // 其余类型；没有该测点的设备，以及该时刻没有值的行，都不匹配
        assertEquals(Set.of("d3@0"), matching(FieldFilter.gt("level", 1)));
        assertEquals(Set.of("d1@0", "d3@0"), matching(FieldFilter.in("level", List.of(1, 9))));
        assertEquals(Set.of("d1@0"), matching(FieldFilter.ne("level", 9)));
        assertEquals(Set.of("d1@0"), matching(FieldFilter.eq("online", true)));
        assertEquals(Set.of("d1@0"), matching(FieldFilter.eq("note", "温度 it's")));
        // 用 FROM 改名的测点
        assertEquals(Set.of("d1@0"), matching(FieldFilter.gt("humidity", 0.4)));
        assertEquals(Set.of(), matching(FieldFilter.gt("humidity", 0.5)));
    }

    @Test
    void combinesFieldAndTagFilters() {
        TsQueryWrapper<Reading> wrapper = new TsQueryWrapper<>(Reading.class).range(RANGE)
                .eq(Reading::region, "north").between(Reading::temperature, 10, 22);
        assertEquals(Set.of(new Reading(T0, "north", "d1", 20.0, 1, true, "温度 it's", 0.5),
                new Reading(T0.plusSeconds(60), "north", "d1", 22.0, null, null, null, null),
                new Reading(T0, "north", "d2", 10.0, null, null, null, null)),
                Set.copyOf(new TsdbTemplate(client).list(wrapper)));

        // 字段条件在聚合之前生效
        Map<String, Double> sums = new HashMap<>();
        client.query(query().select(Selection.sum("temperature")).groupByTag("region")
                .where(FieldFilter.lt("temperature", 25)).build())
                .forEach(row -> sums.put(row.getString("region"), row.getDouble("sum_temperature")));
        assertEquals(Map.of("north", 52.0, "south", 5.0), sums);
    }

    @Test
    void appliesRangeOrderAndPaging() {
        QueryResult halfOpen = client.query(TsQuery.from("sensor").range(T0, T0.plusSeconds(60))
                .select("temperature").where(TagFilter.eq("device", "d1")).build());
        assertEquals(List.of(T0), halfOpen.rows().stream().map(Row::getTime).toList());
        QueryResult page = client.query(query().select("temperature").where(TagFilter.eq("device", "d1"))
                .orderByTime(Order.DESC).limit(2).offset(1).build());
        assertEquals(List.of(22.0, 20.0), page.rows().stream().map(row -> row.getDouble("temperature")).toList());
    }

    @Test
    void aggregatesPerTag() {
        Map<String, Double> averages = new HashMap<>();
        client.query(query().select(Selection.avg("temperature")).groupByTag("region").build())
                .forEach(row -> averages.put(row.getString("region"), row.getDouble("avg_temperature")));
        assertEquals(Map.of("north", 19.5, "south", 5.0, "west", 99.0), averages);

        Row row = client.query(query().where(TagFilter.eq("device", "d1")).select(Selection.count("temperature"),
                Selection.sum("temperature"), Selection.min("temperature"), Selection.max("temperature"),
                Selection.first("temperature"), Selection.last("temperature")).build()).rows().get(0);
        assertEquals(3L, row.getLong("count_temperature"));
        assertEquals(68.0, row.getDouble("sum_temperature"));
        assertEquals(20.0, row.getDouble("min_temperature"));
        assertEquals(26.0, row.getDouble("max_temperature"));
        assertEquals(20.0, row.getDouble("first_temperature"));
        assertEquals(26.0, row.getDouble("last_temperature"));
    }

    @Test
    void aggregatesByWindowAndFillsGaps() {
        Map<Fill, List<Double>> expected = Map.of(
                Fill.NONE, List.of(20.0, 22.0, 26.0),
                Fill.NULL, Arrays.asList(20.0, 22.0, null, 26.0),
                Fill.PREVIOUS, List.of(20.0, 22.0, 22.0, 26.0),
                Fill.LINEAR, List.of(20.0, 22.0, 24.0, 26.0));
        expected.forEach((fill, values) -> {
            QueryResult result = client.query(query().select(Selection.avg("temperature"))
                    .where(TagFilter.eq("device", "d1")).groupByTag("region", "device")
                    .window(Duration.ofMinutes(1)).fill(fill).build());
            assertEquals(values, result.rows().stream().map(row -> row.getDouble("avg_temperature")).toList(),
                    fill.name());
            assertEquals(T0, result.rows().get(0).getTime());
        });
    }

    @Test
    void seesDataWrittenAfterTheViewWasCreated() throws Exception {
        series("live.d1", "v INT32");
        client.nativeQuery("CREATE VIEW " + database + ".live (device TAG, v INT32 FIELD) AS " + root + ".live.**");
        TsQuery query = TsQuery.from("live").range(RANGE).select("v").selectTag("device").build();
        assertTrue(client.query(query).isEmpty());

        insert("live.d1", 0, "v", "1");
        series("live.d2", "v INT32");
        insert("live.d2", 1, "v", "2");
        assertEquals(List.of(List.of(T0, "d1", 1), List.of(T0.plusSeconds(1), "d2", 2)),
                client.query(query).rows().stream().map(Row::values).toList());
    }

    /** 官方文档：测点类型与视图声明不一致的设备，该列的值永远为空。 */
    @Test
    void hidesValuesOfADifferentType() throws Exception {
        series("mixed.d1", "v DOUBLE");
        series("mixed.d2", "v TEXT");
        insert("mixed.d1", 0, "v", "1.5");
        insert("mixed.d2", 0, "v", "'text'");
        client.nativeQuery("CREATE VIEW " + database + ".mixed (device TAG, v DOUBLE FIELD) AS " + root + ".mixed.**");
        List<Row> rows = client.query(TsQuery.from("mixed").range(RANGE).select("v").selectTag("device").build()).rows();
        assertEquals(List.of(1.5), rows.stream().filter(row -> "d1".equals(row.getString("device")))
                .map(row -> row.getDouble("v")).toList());
        assertTrue(rows.stream().filter(row -> "d2".equals(row.getString("device")))
                .allMatch(row -> row.get("v") == null), rows.toString());
        // 类型不一致的设备视为没有该字段，不匹配，也不应使查询报错
        assertEquals(List.of("d1"), client.query(TsQuery.from("mixed").range(RANGE).select("v").selectTag("device")
                .where(FieldFilter.gt("v", 1)).build()).rows().stream().map(row -> row.getString("device")).toList());
    }

    /** 视图只读：写入和删除都应被拒绝、不重试，并且不影响树模型中的数据。 */
    @Test
    void rejectsWritesAndDeletes() throws Exception {
        series("frozen.d1", "v INT32");
        insert("frozen.d1", 0, "v", "1");
        client.nativeQuery("CREATE VIEW " + database + ".frozen (device TAG, v INT32 FIELD) AS " + root + ".frozen.**");

        WriteResult result = client.write(List.of(
                Point.builder("frozen").tag("device", "d1").field("v", 2).timestamp(T0).build()));
        assertEquals(1, result.failures().size());
        assertFalse(result.failures().get(0).retryable(), result.failures().get(0).message());
        TsdbException e = assertThrows(TsdbException.class,
                () -> client.delete(new DeleteRequest("frozen", RANGE, TagFilter.eq("device", "d1"))));
        assertFalse(e.isRetryable(), e.getMessage());

        assertEquals(List.of(1), client.query(TsQuery.from("frozen").range(RANGE).select("v").build())
                .rows().stream().map(row -> row.get("v")).toList());
    }
}
