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
     * 按 {@link TsdbConfig#getDriver()} 查找类路径上的驱动并创建客户端。先按驱动名称匹配，
     * 找不到时视为 {@link TsdbDriverProvider} 实现类的完整类名，该类不必登记为服务，但须有 public 无参构造方法。
     *
     * @throws IllegalArgumentException 找不到驱动，或指定的类不能作为驱动
     */
    public static TsdbClient create(TsdbConfig config, ClientOptions options) {
        Objects.requireNonNull(options, "options");
        Map<String, TsdbDriverProvider> providers = new TreeMap<>();
        // 线程上下文类加载器在应用容器中可能看不到驱动，因此再查本类的加载器
        collect(providers, Thread.currentThread().getContextClassLoader());
        collect(providers, TsdbClients.class.getClassLoader());

        TsdbDriverProvider provider = providers.get(key(config.getDriver()));
        if (provider == null) {
            provider = instantiate(config.getDriver());
        }
        if (provider == null) {
            throw new IllegalArgumentException("No tsdb driver with name or class '" + config.getDriver()
                    + "' on the classpath, available: " + providers.keySet());
        }
        return create(provider.create(config), config, options);
    }

    /** 用已有的驱动实例创建客户端，关闭客户端时会一并关闭驱动。 */
    public static TsdbClient create(TsdbDriver driver, TsdbConfig config, ClientOptions options) {
        return new DefaultTsdbClient(driver, config, options);
    }

    /** 类不存在时返回 null。 */
    private static TsdbDriverProvider instantiate(String className) {
        Class<?> type = load(className, Thread.currentThread().getContextClassLoader());
        if (type == null || !TsdbDriverProvider.class.isAssignableFrom(type)) {
            Class<?> own = load(className, TsdbClients.class.getClassLoader());
            type = own == null ? type : own;
        }
        if (type == null) {
            return null;
        }
        if (!TsdbDriverProvider.class.isAssignableFrom(type)) {
            throw new IllegalArgumentException(className + " does not implement " + TsdbDriverProvider.class.getName());
        }
        try {
            return (TsdbDriverProvider) type.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Cannot instantiate tsdb driver " + className
                    + ", it needs a public no-argument constructor", e);
        }
    }

    private static Class<?> load(String className, ClassLoader loader) {
        try {
            // 确认类型之前不执行静态初始化
            return Class.forName(className, false, loader);
        } catch (ClassNotFoundException e) {
            return null;
        }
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
