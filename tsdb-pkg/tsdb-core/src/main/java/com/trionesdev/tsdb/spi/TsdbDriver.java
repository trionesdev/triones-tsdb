package com.trionesdev.tsdb.spi;

import com.trionesdev.tsdb.api.TsdbConfig;

/**
 * 驱动入口，通过 {@link java.util.ServiceLoader} 发现。驱动需提供文件
 * {@code META-INF/services/com.trionesdev.tsdb.spi.TsdbDriver}；未登记的实现也可以用完整类名指定。
 */
public interface TsdbDriver {
    /** 驱动名称，全局唯一，匹配时忽略大小写。 */
    String name();

    /** 创建执行器。失败时须自行释放已获取的资源。 */
    TsdbExecutor create(TsdbConfig config);
}
