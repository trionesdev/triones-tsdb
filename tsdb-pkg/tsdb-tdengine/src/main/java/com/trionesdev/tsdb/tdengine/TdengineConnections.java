package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.taosdata.jdbc.TSDBDriver;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 HikariCP 的连接池。驱动自身的语句都带数据库名，共用不指定数据库的池；
 * 只有指定了数据库的原生语句才使用该数据库专属的池，以免连接间互相影响当前数据库。
 */
final class TdengineConnections implements ConnectionSource {
    private static final String NO_DATABASE = "";

    private final TsdbConfig config;
    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();

    TdengineConnections(TsdbConfig config) {
        this.config = config;
    }

    @Override
    public Connection get(String database) throws SQLException {
        return pool(database).getConnection();
    }

    @Override
    public void connectionLost(String database) {
        HikariPoolMXBean pool = pool(database).getHikariPoolMXBean();
        if (pool != null) {
            pool.softEvictConnections();
        }
    }

    @Override
    public DataSource dataSource() {
        return pool(null);
    }

    @Override
    public void close() {
        pools.values().forEach(HikariDataSource::close);
        pools.clear();
    }

    private HikariDataSource pool(String database) {
        return pools.computeIfAbsent(database == null ? NO_DATABASE : database, this::createPool);
    }

    private HikariDataSource createPool(String database) {
        List<String> nodes = Arrays.stream(config.getUrl().split(",")).map(String::strip).toList();
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("tsdb-tdengine");
        hikari.setDriverClassName("com.taosdata.jdbc.ws.WebSocketDriver");
        hikari.setJdbcUrl("jdbc:TAOS-WS://" + String.join(",", nodes) + "/" + database);
        if (config.getUsername() != null) {
            hikari.setUsername(config.getUsername());
        }
        if (config.getPassword() != null) {
            hikari.setPassword(config.getPassword());
        }
        if (config.getToken() != null) {
            hikari.addDataSourceProperty(TSDBDriver.PROPERTY_KEY_BEARER_TOKEN, config.getToken());
        }
        hikari.addDataSourceProperty("httpConnectTimeout", String.valueOf(config.getConnectTimeout().toMillis()));
        hikari.addDataSourceProperty(TSDBDriver.PROPERTY_KEY_MESSAGE_WAIT_TIMEOUT,
                String.valueOf(config.getRequestTimeout().toMillis()));
        // 重连由连接池负责，重试由 core 负责
        hikari.addDataSourceProperty(TSDBDriver.PROPERTY_KEY_ENABLE_AUTO_RECONNECT, "false");
        // 其余属性原样交给官方客户端，可覆盖以上默认值
        config.getProperties().forEach((name, value) -> {
            if (!DriverProvider.OWN_PROPERTIES.contains(name)) {
                hikari.addDataSourceProperty(name, value);
            }
        });
        hikari.setMaximumPoolSize(config.getMaxPoolSize());
        hikari.setMinimumIdle(0);
        // 官方客户端建立连接时逐个尝试各节点，须留出全部试一遍的时间
        hikari.setConnectionTimeout(config.getConnectTimeout().toMillis() * nodes.size());
        hikari.setConnectionTestQuery("SELECT 1");
        // 与其他驱动一致：创建客户端时不连接，首次使用时才报告连接错误
        hikari.setInitializationFailTimeout(-1);
        return new HikariDataSource(hikari);
    }
}
