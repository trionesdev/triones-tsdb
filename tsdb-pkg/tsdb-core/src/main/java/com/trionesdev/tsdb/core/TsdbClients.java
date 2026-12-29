package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.spi.TsdbDriver;
import com.trionesdev.tsdb.spi.TsdbDriverProvider;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.TreeMap;

/** 创建 {@link TsdbClient} 的入口。 */
public final class TsdbClients {
    private TsdbClients() {
    }

    public static TsdbClient create(TsdbConfig config) {
        return create(config, ClientOptions.DEFAULT);
    }

    /**
     * 按 {@link TsdbConfig#getDriver()} 查找类路径上的驱动并创建客户端。
     *
     * @throws IllegalArgumentException 找不到驱动
     */
    public static TsdbClient create(TsdbConfig config, ClientOptions options) {
        Objects.requireNonNull(options, "options");
        Map<String, TsdbDriverProvider> providers = new TreeMap<>();
        // 线程上下文类加载器在应用容器中可能看不到驱动，因此再查本类的加载器
        collect(providers, Thread.currentThread().getContextClassLoader());
        collect(providers, TsdbClients.class.getClassLoader());

        TsdbDriverProvider provider = providers.get(key(config.getDriver()));
        if (provider == null) {
            throw new IllegalArgumentException("No tsdb driver named '" + config.getDriver()
                    + "' on the classpath, available: " + providers.keySet());
        }
        return create(provider.create(config), config, options);
    }

    /** 用已有的驱动实例创建客户端，关闭客户端时会一并关闭驱动。 */
    public static TsdbClient create(TsdbDriver driver, TsdbConfig config, ClientOptions options) {
        return new DefaultTsdbClient(driver, config, options);
    }

    private static void collect(Map<String, TsdbDriverProvider> providers, ClassLoader loader) {
        for (TsdbDriverProvider provider : ServiceLoader.load(TsdbDriverProvider.class, loader)) {
            TsdbDriverProvider existing = providers.putIfAbsent(key(provider.name()), provider);
            if (existing != null && !existing.getClass().getName().equals(provider.getClass().getName())) {
                throw new IllegalStateException("Duplicate tsdb driver name '" + provider.name() + "': "
                        + existing.getClass().getName() + ", " + provider.getClass().getName());
            }
        }
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
