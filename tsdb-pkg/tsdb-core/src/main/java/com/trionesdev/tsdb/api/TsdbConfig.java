package com.trionesdev.tsdb.api;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 连接配置。驱动专有的配置放在 {@link #getProperties()} 中。 */
public final class TsdbConfig {
    private final String driver;
    private final String url;
    private final String username;
    private final String password;
    private final String token;
    private final String database;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final int maxPoolSize;
    private final Map<String, String> properties;

    private TsdbConfig(Builder builder) {
        this.driver = Objects.requireNonNull(builder.driver, "driver");
        UrlParameters parsed = UrlParameters.parse(Objects.requireNonNull(builder.url, "url"));
        this.url = parsed.address();
        this.username = builder.username;
        this.password = builder.password;
        this.token = builder.token;
        this.database = builder.database;
        this.connectTimeout = requirePositive(builder.connectTimeout, "connectTimeout");
        this.requestTimeout = requirePositive(builder.requestTimeout, "requestTimeout");
        if (builder.maxPoolSize < 1) {
            throw new IllegalArgumentException("maxPoolSize must be positive");
        }
        this.maxPoolSize = builder.maxPoolSize;
        Map<String, String> merged = new LinkedHashMap<>(parsed.parameters());
        merged.putAll(builder.properties);
        this.properties = Map.copyOf(merged);
    }

    public static Builder builder() {
        return new Builder();
    }

    private static Duration requirePositive(Duration value, String name) {
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    /** 驱动名称（如 iotdb、tdengine），或 {@link com.trionesdev.tsdb.spi.TsdbDriverProvider} 实现类的完整类名。 */
    public String getDriver() {
        return driver;
    }

    /** 服务地址，多个节点以逗号分隔，不含 {@code ?} 之后的参数。 */
    public String getUrl() {
        return url;
    }

    public String getUsername() {
        return username;
    }

    public String getPassword() {
        return password;
    }

    public String getToken() {
        return token;
    }

    /** 默认数据库，可为 null。 */
    public String getDatabase() {
        return database;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    /** 每个连接池的最大连接数，默认 8。一个客户端可能有多个池，如何划分取决于驱动。 */
    public int getMaxPoolSize() {
        return maxPoolSize;
    }

    /** 驱动专有属性，包含 URL 中的参数；两处都设置了同一属性时，以 {@link Builder#property} 为准。 */
    public Map<String, String> getProperties() {
        return properties;
    }

    /** 不输出 URL、凭据和属性值，它们都可能含有敏感信息。 */
    @Override
    public String toString() {
        return "TsdbConfig{driver=" + driver + ", database=" + database
                + ", properties=" + properties.keySet() + "}";
    }

    public static final class Builder {
        private final Map<String, String> properties = new LinkedHashMap<>();
        private String driver;
        private String url;
        private String username;
        private String password;
        private String token;
        private String database;
        private Duration connectTimeout = Duration.ofSeconds(10);
        private Duration requestTimeout = Duration.ofSeconds(30);
        private int maxPoolSize = 8;

        private Builder() {
        }

        public Builder driver(String driver) {
            this.driver = driver;
            return this;
        }

        /**
         * 服务地址，可附带驱动专有属性，如 {@code host:port?name=value&name2=value2}，
         * 等同于 {@link #property}。集群的多个节点用逗号分隔，参数写在最后，如
         * {@code host1:port,host2:port?name=value}。特殊字符须做百分号编码。用户名、密码、超时等通用配置不能放在这里。
         */
        public Builder url(String url) {
            this.url = url;
            return this;
        }

        public Builder username(String username) {
            this.username = username;
            return this;
        }

        public Builder password(String password) {
            this.password = password;
            return this;
        }

        public Builder token(String token) {
            this.token = token;
            return this;
        }

        public Builder database(String database) {
            this.database = database;
            return this;
        }

        public Builder connectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
            return this;
        }

        /** 每个连接池的最大连接数，见 {@link TsdbConfig#getMaxPoolSize()}。 */
        public Builder maxPoolSize(int maxPoolSize) {
            this.maxPoolSize = maxPoolSize;
            return this;
        }

        public Builder property(String name, String value) {
            properties.put(name, value);
            return this;
        }

        public TsdbConfig build() {
            return new TsdbConfig(this);
        }
    }
}
