package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.spi.TsdbDriver;
import com.trionesdev.tsdb.spi.TsdbDriverProvider;

/**
 * IoTDB 2.x 表模型驱动，名称为 {@value #NAME}。
 *
 * <p>URL 为 {@code host:port}，多个节点用逗号分隔。支持的专有属性：
 * <ul>
 *   <li>{@value #SESSION_POOL_SIZE}：每个数据库的最大会话数，默认 8。</li>
 *   <li>{@value #CLUSTER_DISCOVERY}：是否改用服务端上报的节点地址，默认 false，即只连接 URL 中的节点。
 *       开启后可自动发现节点，并把写入直接发往数据所在节点；但上报的地址必须能从客户端直接访问，
 *       经公网、NAT 或 Docker 访问时通常不满足，会导致断线后无法重连。</li>
 * </ul>
 */
public final class IotdbDriverProvider implements TsdbDriverProvider {
    public static final String NAME = "iotdb";
    public static final String SESSION_POOL_SIZE = "session.pool.size";
    public static final String CLUSTER_DISCOVERY = "cluster.discovery";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public TsdbDriver create(TsdbConfig config) {
        return new IotdbDriver(config);
    }
}
