package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.RetryPolicy;
import com.trionesdev.tsdb.core.TcpProxy;
import com.trionesdev.tsdb.core.TsdbClients;
import org.apache.iotdb.common.rpc.thrift.TSStatus;
import org.apache.iotdb.rpc.StatementExecutionException;
import org.apache.iotdb.service.rpc.thrift.IClientRPCService;
import org.apache.iotdb.service.rpc.thrift.TSExecuteStatementResp;
import org.apache.iotdb.service.rpc.thrift.TSOpenSessionResp;
import org.apache.iotdb.service.rpc.thrift.TSProtocolVersion;
import org.apache.thrift.protocol.TBinaryProtocol;
import org.apache.thrift.server.TServer;
import org.apache.thrift.server.TThreadPoolServer;
import org.apache.thrift.transport.TServerSocket;
import org.apache.thrift.transport.layered.TFramedTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/** 用只会登录和返回固定错误的假服务端检验连接故障的处理，不需要真实数据库。 */
@Timeout(60)
class IotdbConnectionTest {
    private static final int SUCCESS = 200;
    private static final int LOGIN_REJECTED = 801;
    private static final int SEMANTIC_ERROR = 701;

    private static TsdbClient client(String url) {
        return TsdbClients.create(TsdbConfig.builder().driver("iotdb").url(url)
                        .connectTimeout(Duration.ofSeconds(2)).build(),
                ClientOptions.DEFAULT.withRetryPolicy(RetryPolicy.NONE));
    }

    private static TsdbException queryError(TsdbClient client) {
        return assertThrows(TsdbException.class, () -> client.nativeQuery("SHOW DATABASES"));
    }

    /** 假服务端对任何查询都返回语义错误，收到该错误即证明请求到达了服务端。 */
    private static void assertReachesServer(TsdbClient client) {
        TsdbException e = queryError(client);
        assertEquals(SEMANTIC_ERROR,
                assertInstanceOf(StatementExecutionException.class, e.getCause()).getStatusCode());
        assertFalse(e.isRetryable());
    }

    @Test
    void canBeSpecifiedByClassName() {
        TsdbConfig config = TsdbConfig.builder().driver("com.trionesdev.tsdb.iotdb.Driver").url("127.0.0.1:1").build();
        try (TsdbClient byClassName = TsdbClients.create(config)) {
            assertFalse(byClassName.capabilities().isEmpty());
        }
    }

    @Test
    void unreachableServerIsRetryable() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        try (TsdbClient client = client("127.0.0.1:" + port)) {
            assertTrue(queryError(client).isRetryable());
        }
    }

    @Test
    void rejectedLoginIsNotRetryable() throws Exception {
        try (FakeServer server = new FakeServer(LOGIN_REJECTED); TsdbClient client = client(server.url())) {
            TsdbException e = queryError(client);
            assertTrue(e.getMessage().contains("801"), e.getMessage());
            assertFalse(e.isRetryable());
        }
    }

    @Test
    void lostConnectionIsRetryableAndRecovers() throws Exception {
        try (FakeServer server = new FakeServer(SUCCESS);
             TcpProxy proxy = new TcpProxy("127.0.0.1", server.port());
             TsdbClient client = client(proxy.url())) {
            assertReachesServer(client);
            proxy.disconnect(false);
            assertReachesServer(client);
            // 同一会话再次断线时客户端无法自愈，应报可重试错误并淘汰该会话
            proxy.disconnect(false);
            assertTrue(queryError(client).isRetryable());
            assertReachesServer(client);
            proxy.disconnect(true);
            assertTrue(queryError(client).isRetryable());
            proxy.restore();
            assertReachesServer(client);
        }
    }

    @Test
    void switchesToReachableNode() throws Exception {
        int unused;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            unused = socket.getLocalPort();
        }
        // 客户端随机决定节点的先后，多试几次以覆盖先连到坏节点的情况
        for (int i = 0; i < 5; i++) {
            try (FakeServer server = new FakeServer(SUCCESS);
                 TsdbClient client = client("127.0.0.1:" + unused + ", " + server.url())) {
                assertReachesServer(client);
            }
        }
    }

    private static final class FakeServer implements AutoCloseable {
        private final TServerSocket socket;
        private final TServer server;

        FakeServer(int loginStatus) throws Exception {
            socket = new TServerSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            IClientRPCService.Iface handler = (IClientRPCService.Iface) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{IClientRPCService.Iface.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "openSession" -> new TSOpenSessionResp(status(loginStatus),
                                TSProtocolVersion.IOTDB_SERVICE_PROTOCOL_V3).setSessionId(1);
                        case "requestStatementId" -> 1L;
                        case "executeQueryStatementV2" -> new TSExecuteStatementResp(status(SEMANTIC_ERROR));
                        default -> status(SUCCESS);
                    });
            server = new TThreadPoolServer(new TThreadPoolServer.Args(socket)
                    .processor(new IClientRPCService.Processor<>(handler))
                    .transportFactory(new TFramedTransport.Factory())
                    .protocolFactory(new TBinaryProtocol.Factory())
                    .stopTimeoutVal(1));
            Thread thread = new Thread(server::serve, "fake-iotdb");
            thread.setDaemon(true);
            thread.start();
        }

        private static TSStatus status(int code) {
            return new TSStatus(code).setMessage("fake");
        }

        int port() {
            return socket.getServerSocket().getLocalPort();
        }

        String url() {
            return "127.0.0.1:" + port();
        }

        @Override
        public void close() {
            server.stop();
        }
    }
}
