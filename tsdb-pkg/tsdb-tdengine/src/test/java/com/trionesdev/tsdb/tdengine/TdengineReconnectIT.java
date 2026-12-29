package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.Selection;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.core.TcpProxy;
import com.trionesdev.tsdb.core.TsdbClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/** 在真实 TDengine 上检验断线恢复，环境变量同 {@link TdengineContractIT}。只切断本地代理，不影响数据库。 */
@EnabledIfEnvironmentVariable(named = "TDENGINE_TEST_URL", matches = ".+")
@Timeout(60)
class TdengineReconnectIT {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final int CONNECTIONS = 6;

    private final String database = "tsdb_it_" + UUID.randomUUID().toString().substring(0, 8);
    private String host;
    private int port;
    private String parameters;
    private TcpProxy proxy;
    private TsdbClient client;

    private static TsdbConfig.Builder config(String url) {
        return TsdbConfig.builder().driver("tdengine").url(url)
                .username(System.getenv("TDENGINE_TEST_USERNAME"))
                .password(System.getenv("TDENGINE_TEST_PASSWORD"));
    }

    @BeforeEach
    void connect() throws Exception {
        // URL 可带参数，如 host:6041?useSSL=true
        String[] url = System.getenv("TDENGINE_TEST_URL").strip().split("\\?", 2);
        url[0] = url[0].split(",")[0].strip();
        int colon = url[0].lastIndexOf(':');
        host = url[0].substring(0, colon);
        port = Integer.parseInt(url[0].substring(colon + 1));
        parameters = url.length > 1 ? "?" + url[1] : "";
        proxy = new TcpProxy(host, port);
        client = TsdbClients.create(config(proxy.url() + parameters)
                .database(database).connectTimeout(Duration.ofSeconds(3)).build());
        client.schema().createDatabase(database);
        client.schema().createTable(database,
                new TableSchema("reconnect", List.of("device"), Map.of("v", DataType.INT32)));
        write(0);
    }

    @AfterEach
    void cleanUp() {
        // 用直连的客户端删库，不受断线测试的影响
        try (TsdbClient direct = TsdbClients.create(config(System.getenv("TDENGINE_TEST_URL")).build())) {
            direct.nativeQuery("DROP DATABASE IF EXISTS " + database);
        } finally {
            if (client != null) {
                client.close();
            }
            if (proxy != null) {
                proxy.close();
            }
        }
    }

    private void write(int second) {
        write(client, second);
    }

    private static void write(TsdbClient client, int second) {
        WriteResult result = client.write(List.of(Point.builder("reconnect").tag("device", "a").field("v", second)
                .timestamp(T0.plusSeconds(second)).build()));
        assertEquals(List.of(), result.failures());
    }

    private long count() {
        return count(client);
    }

    private static long count(TsdbClient client) {
        return client.query(TsQuery.from("reconnect").range(T0, T0.plusSeconds(3600))
                .select(Selection.count("v")).build()).rows().get(0).getLong("count_v");
    }

    /** 并发查询，使连接池中建立多个连接。 */
    private void warmUpPool() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(CONNECTIONS);
        try {
            CyclicBarrier barrier = new CyclicBarrier(CONNECTIONS);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < CONNECTIONS; i++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int n = 0; n < 20; n++) {
                        count();
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }
        // 失效连接须多于重试次数，否则测不出逐个取到坏连接的问题
        assertTrue(proxy.openConnections() > 3, "pool did not grow: " + proxy.openConnections());
    }

    @Test
    void recoversWhenAllPooledConnectionsAreCut() throws Exception {
        warmUpPool();
        proxy.disconnect(false);
        assertEquals(1, count());
        write(1);
        assertEquals(2, count());
    }

    @Test
    void writesRecoverWhenAllPooledConnectionsAreCut() throws Exception {
        warmUpPool();
        proxy.disconnect(false);
        write(1);
        assertEquals(2, count());
    }

    @Test
    void reportsOutageAsRetryableAndRecoversAfterwards() throws Exception {
        warmUpPool();
        proxy.disconnect(true);
        TsdbException e = assertThrows(TsdbException.class, this::count);
        assertTrue(e.isRetryable(), e.toString());
        proxy.restore();
        assertEquals(1, count());
        write(1);
        assertEquals(2, count());
    }

    /** 两个代理指向同一个数据库，模拟两个节点。 */
    @Test
    void switchesToAnotherNode() throws Exception {
        try (TcpProxy other = new TcpProxy(host, port);
             TsdbClient cluster = TsdbClients.create(config(proxy.url() + "," + other.url() + parameters)
                     .database(database).connectTimeout(Duration.ofSeconds(3)).build())) {
            for (TcpProxy down : List.of(proxy, other)) {
                for (int i = 0; i < 5; i++) {
                    assertEquals(1, count(cluster));
                }
                down.disconnect(true);
                for (int i = 0; i < 5; i++) {
                    assertEquals(1, count(cluster));
                }
                write(cluster, 0);
                down.restore();
            }
        }
    }
}
