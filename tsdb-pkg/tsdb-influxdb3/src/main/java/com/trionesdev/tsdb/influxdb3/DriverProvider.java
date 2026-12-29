package com.trionesdev.tsdb.influxdb3;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.spi.TsdbDriver;
import com.trionesdev.tsdb.spi.TsdbDriverProvider;

/**
 * InfluxDB 3 Core 和 Enterprise 驱动，名称为 {@value #NAME}，使用其 HTTP API。
 *
 * <p>URL 为 {@code host:port}，端口默认配置下是 8181；使用 TLS 时写成 {@code https://host:port}。
 * 以 token 认证，不支持用户名和密码；服务端关闭认证时可不设置。
 *
 * <p>多个节点用逗号分隔，请求在各节点间轮询，连不上时自动换用其他节点。没写协议的节点沿用第一个节点的协议。
 *
 * <p>支持的专有属性：
 * <ul>
 *   <li>{@value #QUERY_NODES}：负责查询的节点，逗号分隔。集群把写入和查询分给不同节点时需要设置，
 *       此时 URL 中只写负责写入的节点；默认与 URL 相同。</li>
 *   <li>{@value #NO_SYNC}：为 true 时写入不等待落盘即返回，延迟更低，但服务端崩溃时可能丢失数据，默认 false。</li>
 * </ul>
 */
public final class DriverProvider implements TsdbDriverProvider {
    public static final String NAME = "influxdb3";
    public static final String QUERY_NODES = "query.nodes";
    public static final String NO_SYNC = "no.sync";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public TsdbDriver create(TsdbConfig config) {
        if (config.getUsername() != null || config.getPassword() != null) {
            throw new IllegalArgumentException("InfluxDB 3 uses a token instead of username and password");
        }
        return new Driver(new InfluxHttp(config),
                Boolean.parseBoolean(config.getProperties().getOrDefault(NO_SYNC, "false")));
    }
}
