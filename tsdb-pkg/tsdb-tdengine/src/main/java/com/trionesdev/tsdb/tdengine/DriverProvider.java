package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.spi.TsdbDriver;
import com.trionesdev.tsdb.spi.TsdbDriverProvider;

import java.util.Set;

/**
 * TDengine 3.x 驱动，名称为 {@value #NAME}，通过 taosAdapter 的 WebSocket 连接，不需要本地原生客户端。
 *
 * <p>URL 为 {@code host:port}，端口默认配置下是 6041，多个节点用逗号分隔，连接分散到各节点。每个表对应一个超级表，每种标签组合对应一个子表，
 * 子表名由表名和标签的哈希生成；如果超级表中已有其他程序以别的规则创建的子表，同一标签组合的数据会分属两个子表。
 *
 * <p>支持的专有属性：
 * <ul>
 *   <li>{@value #TIME_COLUMN}：主键时间列的实际名称，默认 ts。</li>
 *   <li>{@value #STRING_LENGTH}：建表时字符串列和标签的最大字符数，默认 255。</li>
 * </ul>
 * 其他属性原样传给官方 JDBC 客户端，如 {@code useSSL}。
 */
public final class DriverProvider implements TsdbDriverProvider {
    public static final String NAME = "tdengine";
    public static final String TIME_COLUMN = "time.column";
    public static final String STRING_LENGTH = "string.length";
    static final Set<String> OWN_PROPERTIES = Set.of(TIME_COLUMN, STRING_LENGTH);

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public TsdbDriver create(TsdbConfig config) {
        return new Driver(new TdengineConnections(config), new TdengineSql(
                config.getProperties().getOrDefault(TIME_COLUMN, "ts"),
                Integer.parseInt(config.getProperties().getOrDefault(STRING_LENGTH, "255"))));
    }
}
