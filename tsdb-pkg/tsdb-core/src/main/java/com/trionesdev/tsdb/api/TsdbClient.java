package com.trionesdev.tsdb.api;

import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;

import java.util.List;
import java.util.Set;

/**
 * 时序数据库统一客户端，线程安全，应复用同一实例。
 *
 * <p>表名、标签名、字段名不区分大小写，驱动一律按小写存储；查询结果的列名与查询中的写法一致。
 *
 * <p>未指定数据库时使用 {@link TsdbConfig#getDatabase()}。数据库操作失败时抛出
 * {@link com.trionesdev.tsdb.api.exception.TsdbException}，参数不合法时抛出 {@link IllegalArgumentException}。
 */
public interface TsdbClient extends AutoCloseable {
    /** 写入默认数据库，语义同 {@link #write(String, List)}。 */
    default WriteResult write(List<Point> points) {
        return write(null, points);
    }

    /**
     * 批量写入，非原子操作。相同时间线和时间戳的重复写入是覆盖还是合并字段，取决于数据库。
     *
     * @return 个别点不合法或被数据库拒绝时不抛异常，而是记录在结果中，调用方需要检查
     * @throws com.trionesdev.tsdb.api.exception.TsdbWriteException 整批请求失败（如连接中断），重试后仍未恢复
     */
    WriteResult write(String database, List<Point> points);

    QueryResult query(TsQuery query);

    /** 需要 {@link Capability#DELETE}；带标签条件时还需要 {@link Capability#DELETE_BY_TAG}。 */
    void delete(DeleteRequest request);

    /** 在默认数据库上执行原生语句。 */
    default QueryResult nativeQuery(String statement) {
        return nativeQuery(null, statement);
    }

    /**
     * 执行数据库的原生语句，不做校验、转义或自动重试。切勿拼接不可信的输入。
     */
    QueryResult nativeQuery(String database, String statement);

    SchemaOperations schema();

    Set<Capability> capabilities();

    /**
     * 获取底层官方客户端。
     *
     * @throws IllegalArgumentException 驱动不提供该类型
     */
    <T> T unwrap(Class<T> type);

    @Override
    void close();
}
