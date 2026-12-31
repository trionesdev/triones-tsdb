package com.trionesdev.tsdb.spi;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;

import java.util.List;
import java.util.Set;

/**
 * 数据库操作的执行器，由 {@link TsdbDriver} 创建，持有连接池并执行读写。只负责翻译和收发，校验、分批、重试由 core 完成，因此应关闭官方客户端自带的重试和异步攒批。
 *
 * <p>实现约定：
 * <ul>
 *   <li>线程安全。</li>
 *   <li>原生异常须转换为 {@link com.trionesdev.tsdb.api.exception.TsdbException}，并正确设置 retryable。</li>
 *   <li>除 {@link #nativeQuery} 外，传入的数据库名不为 null，标识符已通过 core 的格式校验，
 *       但仍须按方言加引号，以免与关键字冲突；标签值和字段值未经处理，须使用参数绑定或转义。</li>
 *   <li>查询语义见 {@link TsQuery}。</li>
 * </ul>
 */
public interface TsdbExecutor extends AutoCloseable {
    /** 支持的能力，在执行器生命周期内不变。 */
    Set<Capability> capabilities();

    /** 指定数据库的时间精度。每次写入和查询都会调用，需要远程获取时应缓存。 */
    TimePrecision timePrecision(String database);

    /**
     * 写入一批点，时间戳已符合 {@link #timePrecision} 的精度。
     *
     * @return 部分失败时，失败下标相对于传入的列表
     * @throws com.trionesdev.tsdb.api.exception.TsdbException 整批失败或结果未知
     */
    WriteResult write(String database, List<Point> points);

    QueryResult query(TsQuery query);

    /** 仅在声明了 {@link Capability#DELETE} 时才会被调用。 */
    void delete(DeleteRequest request);

    /** @param database 可能为 null，表示不指定数据库 */
    QueryResult nativeQuery(String database, String statement);

    SchemaOperations schema();

    /** @throws IllegalArgumentException 不提供该类型 */
    <T> T unwrap(Class<T> type);

    @Override
    void close();
}
