package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbWriteException;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.RetryPolicy;
import com.trionesdev.tsdb.core.TsdbClients;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** 用假 JDBC 连接检验写入的分组、坏点定位和错误处理。 */
class TdengineExecutorTest {
    private static final int SYNTAX_ERROR = 0x80000216;

    private final FakeConnections connections = new FakeConnections();
    private final TsdbClient client = TsdbClients.create(
            new TdengineExecutor(connections, new TdengineSql("ts", 255)),
            TsdbConfig.builder().driver("tdengine").url("fake").database("db").build(),
            ClientOptions.DEFAULT.withRetryPolicy(RetryPolicy.NONE));

    private static Point point(int i, Object value) {
        return Point.builder("sensor").tag("device", "a").field("v", value)
                .timestamp(Instant.ofEpochSecond(i)).build();
    }

    private static List<Integer> failed(WriteResult result) {
        return result.failures().stream().map(WriteFailure::index).toList();
    }

    @Test
    void canBeSpecifiedByClassName() {
        TsdbConfig config = TsdbConfig.builder().driver("com.trionesdev.tsdb.tdengine.Driver").url("127.0.0.1:1").build();
        try (TsdbClient byClassName = TsdbClients.create(config)) {
            assertFalse(byClassName.capabilities().isEmpty());
        }
    }

    @Test
    void locatesTheBadPointAndWritesTheRest() {
        connections.onUpdate = sql -> {
            if (sql.contains("'bad'")) {
                throw new SQLException("value too long", "", SYNTAX_ERROR);
            }
        };
        List<Point> points = IntStream.range(0, 1000).mapToObj(i -> point(i, i == 637 ? "bad" : "ok")).toList();
        WriteResult result = client.write(points);
        assertEquals(List.of(637), failed(result));
        assertFalse(result.failures().get(0).retryable());
        assertTrue(connections.updates.size() <= 21, "statements: " + connections.updates.size());
    }

    @Test
    void boundsStatementsWhenEverythingFails() {
        connections.onUpdate = sql -> {
            throw new SQLException("bad", "", SYNTAX_ERROR);
        };
        assertEquals(1000, client.write(IntStream.range(0, 1000).mapToObj(i -> point(i, i)).toList())
                .failures().size());
        assertTrue(connections.updates.size() <= 2 * TdengineWriter.MAX_SPLITS + 1);

        connections.updates.clear();
        connections.onUpdate = sql -> {
            throw new SQLException("Table does not exist", "", 0x80002603);
        };
        assertEquals(100, client.write(IntStream.range(0, 100).mapToObj(i -> point(i, i)).toList())
                .failures().size());
        assertEquals(1, connections.updates.size());
    }

    @Test
    void separatesTypesAndRejectsPointsWithoutTags() {
        Point untagged = Point.builder("sensor").field("v", 1).timestamp(Instant.EPOCH).build();
        assertEquals(List.of(1), failed(client.write(List.of(point(0, 1), untagged, point(2, 1.5)))));
        assertEquals(2, connections.updates.size());
    }

    @Test
    void splitsOversizedStatements() {
        String text = "x".repeat(200);
        assertTrue(client.write(IntStream.range(0, 1000).mapToObj(i -> point(i, text + i)).toList()).isSuccess());
        assertEquals(1, connections.updates.size());
        connections.updates.clear();
        String longText = "x".repeat(1000);
        assertTrue(client.write(IntStream.range(0, 1000).mapToObj(i -> point(i, longText)).toList()).isSuccess());
        assertTrue(connections.updates.stream().allMatch(sql -> sql.length() <= TdengineWriter.MAX_SQL_CHARS));
    }

    @Test
    void busyServerIsRetryablePerPoint() {
        connections.onUpdate = sql -> {
            throw new SQLException("Sync leader is restoring", "", 0x80000914);
        };
        assertTrue(client.write(List.of(point(0, 1))).failures().get(0).retryable());
        assertEquals(0, connections.lost);
    }

    @Test
    void lostConnectionAbortsAndEvictsThePool() {
        connections.onUpdate = sql -> {
            throw new SQLException("connection closed", "", 0x2301);
        };
        assertTrue(assertThrows(TsdbWriteException.class, () -> client.write(List.of(point(0, 1)))).isRetryable());
        assertEquals(1, connections.lost);
    }

    @Test
    void databaseStatementsDoNotConnectToTheDefaultDatabase() {
        client.nativeQuery("CREATE DATABASE db PRECISION 'ns'");
        client.nativeQuery(" drop\n database IF EXISTS db");
        client.nativeQuery("CREATE TABLE t (ts TIMESTAMP, v INT)");
        client.nativeQuery("SHOW TABLES");
        assertEquals(Arrays.asList(null, null, "db", "db"), connections.databases);
    }

    private interface Update {
        void run(String sql) throws SQLException;
    }

    /** 查询一律返回一行一列的 "ms"，足以回答时间精度。 */
    private static final class FakeConnections implements ConnectionSource {
        private final List<String> updates = new ArrayList<>();
        private Update onUpdate = sql -> { };
        private final List<String> databases = new ArrayList<>();
        private int lost;

        @Override
        public Connection get(String database) {
            databases.add(database);
            return fake(Connection.class, (method, args) -> method.equals("createStatement") ? statement() : null);
        }

        private Statement statement() {
            return fake(Statement.class, (method, args) -> switch (method) {
                case "executeUpdate" -> {
                    updates.add((String) args[0]);
                    onUpdate.run((String) args[0]);
                    yield 1;
                }
                case "executeQuery" -> resultSet();
                default -> null;
            });
        }

        private static ResultSet resultSet() {
            int[] position = {0};
            ResultSetMetaData meta = fake(ResultSetMetaData.class,
                    (method, args) -> method.equals("getColumnCount") ? (Object) 1 : "precision");
            return fake(ResultSet.class, (method, args) -> switch (method) {
                case "getMetaData" -> meta;
                case "next" -> position[0]++ == 0;
                case "getObject" -> "ms";
                default -> null;
            });
        }

        @Override
        public void connectionLost(String database) {
            lost++;
        }

        @Override
        public DataSource dataSource() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
        }

        private interface Handler {
            Object call(String method, Object[] args) throws SQLException;
        }

        private static <T> T fake(Class<T> type, Handler handler) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (proxy, method, args) -> handler.call(method.getName(), args)));
        }
    }
}
