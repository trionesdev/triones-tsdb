package com.trionesdev.tsdb.tdengine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.RetryPolicy;
import com.trionesdev.tsdb.core.TsdbClients;
import com.zaxxer.hikari.HikariDataSource;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.sql.DataSource;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/** 用官方客户端库检验连接失败的分类，不需要真实数据库。 */
@Timeout(60)
class TdengineConnectionTest {
    private static TsdbException queryError(int port) {
        try (TsdbClient client = TsdbClients.create(TsdbConfig.builder().driver("tdengine")
                        .url("127.0.0.1:" + port).username("root").password("wrong")
                        .connectTimeout(Duration.ofSeconds(2)).build(),
                ClientOptions.DEFAULT.withRetryPolicy(RetryPolicy.NONE))) {
            return assertThrows(TsdbException.class, () -> client.nativeQuery("SHOW DATABASES"));
        }
    }

    @Test
    void appliesMaxPoolSize() {
        try (TsdbClient client = TsdbClients.create(TsdbConfig.builder().driver("tdengine")
                .url("127.0.0.1:1").maxPoolSize(3).build())) {
            assertEquals(3, ((HikariDataSource) client.unwrap(DataSource.class)).getMaximumPoolSize());
        }
    }

    @Test
    void passesUrlParametersToClient() {
        try (TsdbClient client = TsdbClients.create(TsdbConfig.builder().driver("tdengine")
                .url("127.0.0.1:1?string.length=64&useSSL=true&messageWaitTimeout=7000").build())) {
            HikariDataSource pool = (HikariDataSource) client.unwrap(DataSource.class);
            assertEquals("jdbc:TAOS-WS://127.0.0.1:1/", pool.getJdbcUrl());
            assertEquals("true", pool.getDataSourceProperties().get("useSSL"));
            assertEquals("7000", pool.getDataSourceProperties().get("messageWaitTimeout"));
            assertFalse(pool.getDataSourceProperties().containsKey("string.length"));
        }
    }

    @Test
    void unreachableServerIsRetryable() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        TsdbException e = queryError(port);
        assertTrue(e.isRetryable(), e.toString());
    }

    @Test
    void rejectedLoginIsNotRetryable() throws Exception {
        ObjectMapper json = new ObjectMapper();
        EventLoopGroup group = new NioEventLoopGroup(1);
        try {
            Channel server = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<>() {
                        @Override
                        protected void initChannel(Channel channel) {
                            channel.pipeline().addLast(new HttpServerCodec(), new HttpObjectAggregator(65536),
                                    new WebSocketServerProtocolHandler("/", null, true, 65536, false, true),
                                    new SimpleChannelInboundHandler<TextWebSocketFrame>() {
                                        @Override
                                        protected void channelRead0(ChannelHandlerContext context,
                                                                    TextWebSocketFrame frame) throws Exception {
                                            context.writeAndFlush(new TextWebSocketFrame(reject(json, frame.text())));
                                        }
                                    });
                        }
                    }).bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).sync().channel();
            TsdbException e = queryError(((InetSocketAddress) server.localAddress()).getPort());
            assertTrue(e.getMessage().contains("Authentication failure"), e.toString());
            assertFalse(e.isRetryable(), e.toString());
        } finally {
            group.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static String reject(ObjectMapper json, String request) throws Exception {
        JsonNode message = json.readTree(request);
        ObjectNode response = json.createObjectNode();
        response.set("action", message.get("action"));
        JsonNode id = message.path("args").path("req_id");
        response.put("req_id", id.asLong());
        boolean login = "conn".equals(message.path("action").asText());
        response.put("code", login ? 0x357 : 0);
        response.put("message", login ? "Authentication failure" : "");
        response.put("version", "3.3.6.0");
        return json.writeValueAsString(response);
    }
}
