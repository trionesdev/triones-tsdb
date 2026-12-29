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
 * <p>支持的专有属性：{@value #NO_SYNC}，为 true 时写入不等待落盘即返回，延迟更低，但服务端崩溃时可能丢失数据，默认 false。
 */
public final class DriverProvider implements TsdbDriverProvider {
    public static final String NAME = "influxdb3";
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
