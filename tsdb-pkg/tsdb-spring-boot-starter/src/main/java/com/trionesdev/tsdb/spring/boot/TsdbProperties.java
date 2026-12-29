package com.trionesdev.tsdb.spring.boot;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code triones.tsdb.*} 配置，含义同 {@link com.trionesdev.tsdb.api.TsdbConfig}。 */
@ConfigurationProperties("triones.tsdb")
public class TsdbProperties {
    /** 驱动名称（如 iotdb、tdengine），或驱动入口类的完整类名。未设置时不创建客户端。 */
    private String driver;
    /** 服务地址，格式由驱动决定，通常为 host:port，可用 ?name=value 附带驱动专有属性。 */
    private String url;
    /** 用户名。 */
    private String username;
    /** 密码。 */
    private String password;
    /** 访问令牌，仅部分驱动支持。 */
    private String token;
    /** 默认数据库。 */
    private String database;
    /** 连接超时，默认 10 秒。 */
    private Duration connectTimeout;
    /** 请求超时，默认 30 秒。 */
    private Duration requestTimeout;
    /** 每个连接池的最大连接数，默认 8。 */
    private Integer maxPoolSize;
    /** 驱动专有属性，见各驱动的说明。 */
    private Map<String, String> properties = new LinkedHashMap<>();

    public String getDriver() {
        return driver;
    }

    public void setDriver(String driver) {
        this.driver = driver;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getDatabase() {
        return database;
    }

    public void setDatabase(String database) {
        this.database = database;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public Integer getMaxPoolSize() {
        return maxPoolSize;
    }

    public void setMaxPoolSize(Integer maxPoolSize) {
        this.maxPoolSize = maxPoolSize;
    }

    public Map<String, String> getProperties() {
        return properties;
    }

    public void setProperties(Map<String, String> properties) {
        this.properties = properties;
    }
}
