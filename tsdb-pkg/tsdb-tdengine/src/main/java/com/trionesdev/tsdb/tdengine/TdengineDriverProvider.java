package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.spi.TsdbDriver;
import com.trionesdev.tsdb.spi.TsdbDriverProvider;

/**
 * TDengine 3.x 驱动，名称为 {@value #NAME}，通过 taosAdapter 的 WebSocket 连接，不需要本地原生客户端。
 *
 * <p>URL 为 {@code host:port}，端口默认配置下是 6041。每个表对应一个超级表，每种标签组合对应一个子表，
 * 子表名由表名和标签的哈希生成；如果超级表中已有其他程序以别的规则创建的子表，同一标签组合的数据会分属两个子表。
 *
 * <p>支持的专有属性：
 * <ul>
 *   <li>{@value #CONNECTION_POOL_SIZE}：最大连接数，默认 8。</li>
 *   <li>{@value #TIME_COLUMN}：主键时间列的实际名称，默认 ts。</li>
 *   <li>{@value #STRING_LENGTH}：建表时字符串列和标签的最大字符数，默认 255。</li>
 * </ul>
 */
public final class TdengineDriverProvider implements TsdbDriverProvider {
    public static final String NAME = "tdengine";
    public static final String CONNECTION_POOL_SIZE = "connection.pool.size";
    public static final String TIME_COLUMN = "time.column";
    public static final String STRING_LENGTH = "string.length";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public TsdbDriver create(TsdbConfig config) {
        return new TdengineDriver(new TdengineConnections(config), new TdengineSql(
                config.getProperties().getOrDefault(TIME_COLUMN, "ts"),
                Integer.parseInt(config.getProperties().getOrDefault(STRING_LENGTH, "255"))));
    }
}
