package com.trionesdev.tsdb.influxdb3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.RetryPolicy;
import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.exception.UnsupportedCapabilityException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Column;
import com.trionesdev.tsdb.api.query.ColumnType;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.Row;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.core.TcpProxy;
import com.trionesdev.tsdb.core.TsdbClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 用本地 HTTP 服务检验请求内容和对响应的处理，响应格式取自官方文档和服务端源码。 */
@Timeout(30)
class InfluxdbExecutorTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Request(String method, String uri, String authorization, String body) {
    }

    private record Reply(int status, String body) {
    }

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger maxActive = new AtomicInteger();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private volatile long delayMillis;
    private HttpServer server;
    private TsdbClient client;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            maxActive.accumulateAndGet(active.incrementAndGet(), Math::max);
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("Authorization"), body));
                Thread.sleep(delayMillis);
                Reply reply = replies.isEmpty() ? new Reply(200, "") : replies.poll();
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                active.decrementAndGet();
                exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        client = create(config(address()));
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
        executor.shutdownNow();
    }

    private String address() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    private static TsdbConfig.Builder config(String url) {
        return TsdbConfig.builder().driver("influxdb3").url(url).token("secret-token").database("Factory");
    }

    private static TsdbClient create(TsdbConfig.Builder config) {
        return TsdbClients.create(config.build(), ClientOptions.DEFAULT
                .withRetryPolicy(new RetryPolicy(3, Duration.ofMillis(1), Duration.ofMillis(5))));
    }

    private void reply(int status, String body) {
        replies.add(new Reply(status, body));
    }

    private static Point point(int second, Object value) {
        return Point.builder("sensor").tag("device", "a").field("v", value).timestamp(T0.plusSeconds(second)).build();
    }

    private static TsQuery query() {
        return TsQuery.from("sensor").range(T0, T0.plusSeconds(60)).selectTag("Device").select("V", "w").build();
    }

    @Test
    void canBeSpecifiedByClassName() {
        TsdbConfig config = TsdbConfig.builder().driver("com.trionesdev.tsdb.influxdb3.Driver").url("127.0.0.1:1").build();
        try (TsdbClient byClassName = TsdbClients.create(config)) {
            assertFalse(byClassName.capabilities().isEmpty());
        }
    }

    @Test
    void writesLineProtocol() {
        reply(204, "");
        assertTrue(client.write(List.of(point(0, 1), point(1, 2))).isSuccess());
        Request request = requests.get(0);
        assertEquals("POST", request.method());
        assertEquals("Bearer secret-token", request.authorization());
        assertTrue(request.uri().startsWith("/api/v3/write_lp?"), request.uri());
        for (String parameter : List.of("db=factory", "precision=nanosecond", "accept_partial=true", "no_sync=false")) {
            assertTrue(request.uri().contains(parameter), request.uri());
        }
        assertEquals("sensor,device=a v=1i 1767225600000000000\nsensor,device=a v=2i 1767225601000000000",
                request.body());
    }

    @Test
    void mapsRejectedLinesToPoints() {
        // 第 0 个点在本地就被拒绝，因此服务端的行号与点的序号不同
        Point invalid = Point.builder("sensor").tag("device", "a\nb").field("v", 1.0).timestamp(T0).build();
        reply(400, """
                {"error":"partial write of line protocol occurred","data":[
                {"original_line":"sensor","line_number":2,"error_message":"invalid column type"}]}""");
        WriteResult result = client.write(List.of(invalid, point(0, 1.0), point(1, "text"), point(2, 3.0)));
        assertEquals(List.of(0, 2), result.failures().stream().map(WriteFailure::index).sorted().toList());
        assertTrue(result.failures().stream().noneMatch(WriteFailure::retryable));
        assertTrue(result.failures().stream().anyMatch(f -> f.message().contains("invalid column type")));
        assertEquals(1, requests.size());
    }

    @Test
    void retriesWritesWhenOverloaded() {
        reply(429, "wal buffer is full");
        reply(503, "");
        reply(204, "");
        assertTrue(client.write(List.of(point(0, 1))).isSuccess());
        assertEquals(3, requests.size());
    }

    @Test
    void readsRowsWithMissingColumns() throws Exception {
        reply(200, """
                {"time":"2026-01-01T00:00:00.123456789","device":"a","v":1.5}
                {"time":"2026-01-01T00:00:01","w":9007199254740993}
                """);
        QueryResult result = client.query(query());
        assertEquals(List.of(new Column("time", ColumnType.TIMESTAMP), new Column("Device", ColumnType.STRING),
                new Column("V", ColumnType.DOUBLE), new Column("w", ColumnType.INT64)), result.columns());
        assertEquals(List.of(Arrays.asList(T0.plusNanos(123456789), "a", 1.5, null),
                        Arrays.asList(T0.plusSeconds(1), null, null, 9007199254740993L)),
                result.rows().stream().map(Row::values).toList());
        Request request = requests.get(0);
        assertEquals("/api/v3/query_sql", request.uri());
        JsonNode body = JSON.readTree(request.body());
        assertEquals("factory", body.get("db").asText());
        assertEquals("jsonl", body.get("format").asText());
        assertTrue(body.get("q").asText().startsWith("SELECT "));
    }

    @Test
    void keepsColumnsOfEmptyResults() {
        QueryResult result = client.query(query());
        assertTrue(result.isEmpty());
        assertEquals(List.of(new Column("time", ColumnType.TIMESTAMP), new Column("Device", ColumnType.STRING),
                new Column("V", ColumnType.UNKNOWN), new Column("w", ColumnType.UNKNOWN)), result.columns());
    }

    @Test
    void nativeQueryCollectsColumnsOfAllRows() {
        reply(200, "{\"a\":1}\n{\"a\":2,\"B\":\"x\"}\n");
        QueryResult result = client.nativeQuery("SELECT 1");
        assertEquals(List.of(new Column("a", ColumnType.INT64), new Column("B", ColumnType.STRING)), result.columns());
        assertEquals(List.of(Arrays.asList(1L, null), List.of(2L, "x")),
                result.rows().stream().map(Row::values).toList());
    }

    @Test
    void reportsErrorsWithoutRetrying() {
        reply(400, "Error during planning: table not found");
        TsdbException planning = assertThrows(TsdbException.class, () -> client.query(query()));
        assertTrue(planning.getMessage().contains("table not found"));
        reply(401, "");
        TsdbException unauthorized = assertThrows(TsdbException.class, () -> client.query(query()));
        assertTrue(unauthorized.getMessage().contains("token"));
        assertFalse(unauthorized.toString().contains("secret-token"));
        assertEquals(2, requests.size());
    }

    @Test
    void timesOutAsRetryable() {
        delayMillis = 1000;
        try (TsdbClient impatient = create(config(address()).requestTimeout(Duration.ofMillis(100)))) {
            TsdbException e = assertThrows(TsdbException.class, () -> impatient.query(query()));
            assertTrue(e.isRetryable());
        }
    }

    @Test
    void limitsConcurrentRequests() throws Exception {
        delayMillis = 50;
        try (TsdbClient limited = create(config(address()).maxPoolSize(2))) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(executor.submit(() -> limited.query(query())));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }
        assertEquals(2, maxActive.get());
    }

    @Test
    void recoversFromDisconnection() throws Exception {
        try (TcpProxy proxy = new TcpProxy("127.0.0.1", server.getAddress().getPort());
             TsdbClient proxied = create(config(proxy.url()))) {
            proxied.query(query());
            proxy.disconnect(false);
            proxied.query(query());
            proxy.disconnect(true);
            assertTrue(assertThrows(TsdbException.class, () -> proxied.query(query())).isRetryable());
            proxy.restore();
            proxied.query(query());
        }
    }

    @Test
    void managesSchema() throws Exception {
        reply(201, "");
        client.schema().createDatabase("Factory");
        reply(409, "already exists");
        client.schema().createTable("factory", new TableSchema("Sensor", List.of("Device"), Map.of("V", DataType.FLOAT)));
        reply(404, "not found");
        client.schema().dropTable("factory", "Sensor");

        assertEquals(new Request("POST", "/api/v3/configure/database", "Bearer secret-token", "{\"db\":\"factory\"}"),
                requests.get(0));
        assertEquals(JSON.readTree("""
                {"db":"factory","table":"sensor","tags":["device"],"fields":[{"name":"v","type":"float64"}]}"""),
                JSON.readTree(requests.get(1).body()));
        assertEquals("DELETE", requests.get(2).method());
        for (String parameter : List.of("db=factory", "table=sensor", "hard_delete_at=now")) {
            assertTrue(requests.get(2).uri().contains(parameter), requests.get(2).uri());
        }

        reply(403, "");
        assertThrows(TsdbException.class, () -> client.schema().dropTable("factory", "sensor"));
    }

    @Test
    void describesTables() {
        reply(200, """
                {"column_name":"device","data_type":"Dictionary(Int32, Utf8)"}
                {"column_name":"online","data_type":"Boolean"}
                {"column_name":"time","data_type":"Timestamp(Nanosecond, None)"}
                {"column_name":"v","data_type":"Float64"}
                """);
        assertEquals(new TableSchema("sensor", List.of("device"),
                        Map.of("online", DataType.BOOLEAN, "v", DataType.DOUBLE)),
                client.schema().describeTable("factory", "Sensor").orElseThrow());
        assertTrue(client.schema().describeTable("factory", "missing").isEmpty());
    }

    @Test
    void cannotDeleteRows() {
        assertFalse(client.capabilities().contains(Capability.DELETE));
        assertThrows(UnsupportedCapabilityException.class,
                () -> client.delete(new DeleteRequest("sensor", new TimeRange(T0, T0.plusSeconds(1)))));
    }

    @Test
    void validatesConfiguration() {
        assertNotNull(client.unwrap(HttpClient.class));
        assertThrows(IllegalArgumentException.class, () -> create(config("ftp://host")));
        assertThrows(IllegalArgumentException.class, () -> create(config(address()).username("root")));
    }
}
