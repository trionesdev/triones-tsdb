package com.trionesdev.tsdb.tdengine;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/** 按数据库提供连接。 */
interface ConnectionSource extends AutoCloseable {
    /** @param database 连接的当前数据库，可为 null */
    Connection get(String database) throws SQLException;

    /** 某个连接已断开，其余空闲连接很可能同样失效，应全部淘汰。 */
    void connectionLost(String database);

    DataSource dataSource();

    @Override
    void close();
}
