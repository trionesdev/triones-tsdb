package com.trionesdev.tsdb.influxdb3;

import com.sun.net.httpserver.HttpServer;
import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.RetryPolicy;
import com.trionesdev.tsdb.core.TcpProxy;
import com.trionesdev.tsdb.core.TsdbClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** 用本地 HTTP 服务模拟多个节点。关闭 core 的重试，以确认换节点在一次尝试内完成。 */
@Timeout(30)
class ClusterTest {
    private static final class Node implements AutoCloseable {
        final List<String> paths = new CopyOnWriteArrayList<>();
        final HttpServer server;

        Node() throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    paths.add(exchange.getRequestURI().getPath());
                    exchange.sendResponseHeaders(200, -1);
                }
            });
            server.start();
        }

        String url() {
            return "127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private Node first;
    private Node second;

    @BeforeEach
    void start() throws IOException {
        first = new Node();
        second = new Node();
    }

    @AfterEach
    void stop() {
        first.close();
        second.close();
    }

    private static TsdbClient client(String url) {
        return TsdbClients.create(TsdbConfig.builder().driver("influxdb3").url(url).database("db").build(),
                ClientOptions.DEFAULT.withRetryPolicy(RetryPolicy.NONE));
    }

    private static String unusedAddress() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return "127.0.0.1:" + socket.getLocalPort();
        }
    }

    private static void query(TsdbClient client) {
        client.nativeQuery("SELECT 1");
    }

    private static void write(TsdbClient client) {
        assertTrue(client.write(List.of(Point.builder("t").tag("a", "b").field("v", 1)
                .timestamp(Instant.EPOCH).build())).isSuccess());
    }

    @Test
    void spreadsRequestsOverNodes() {
        try (TsdbClient client = client(first.url() + " , http://" + second.url() + "/")) {
            for (int i = 0; i < 4; i++) {
                query(client);
            }
        }
        assertEquals(2, first.paths.size());
        assertEquals(2, second.paths.size());
    }

    @Test
    void skipsUnreachableNode() throws Exception {
        try (TsdbClient client = client(unusedAddress() + "," + first.url())) {
            for (int i = 0; i < 3; i++) {
                query(client);
                write(client);
            }
        }
        assertEquals(6, first.paths.size());
    }

    @Test
    void switchesNodeWhenConnectionIsLostAndReportsTotalOutage() throws Exception {
        try (TcpProxy one = new TcpProxy("127.0.0.1", first.server.getAddress().getPort());
             TcpProxy two = new TcpProxy("127.0.0.1", second.server.getAddress().getPort());
             TsdbClient client = client(one.url() + "," + two.url())) {
            query(client);
            query(client);
            one.disconnect(true);
            query(client);
            query(client);
            two.disconnect(true);
            assertTrue(assertThrows(TsdbException.class, () -> query(client)).isRetryable());
            // 全部节点都被标记为不可用时仍会尝试，因此恢复后立即可用
            one.restore();
            query(client);
        }
    }

    @Test
    void sendsQueriesToQueryNodes() {
        try (TsdbClient client = client(first.url() + "?query.nodes=" + second.url())) {
            write(client);
            query(client);
            client.schema().createDatabase("db");
            client.schema().listTables("db");
        }
        assertEquals(List.of("/api/v3/write_lp", "/api/v3/configure/database"), first.paths);
        assertEquals(List.of("/api/v3/query_sql", "/api/v3/query_sql"), second.paths);
    }

    @Test
    void nodesWithoutSchemeFollowTheFirst() {
        InfluxNodes nodes = InfluxNodes.parse("https://a:1,b:2,http://c:3", "http");
        assertEquals(List.of("https://a:1", "https://b:2", "http://c:3"),
                nodes.candidates().stream().map(node -> node.baseUrl).toList());
        assertEquals("https", nodes.scheme());
        assertThrows(IllegalArgumentException.class, () -> InfluxNodes.parse("a:1,,b:2", "http"));
    }
}
