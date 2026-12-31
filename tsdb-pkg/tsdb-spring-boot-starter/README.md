# tsdb-spring-boot-starter

[tsdb](../../README.md) 的 Spring Boot 自动配置，基于 Spring Boot 3.5，需要 Java 17。所有数据库共用这一个 starter，由 `triones.tsdb.driver` 决定使用哪个驱动。

## 使用

starter 不包含任何驱动，需同时引入所用数据库的驱动：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.trionesdev.tsdb</groupId>
            <artifactId>tsdb-dependencies</artifactId>
            <version>1.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>com.trionesdev.tsdb</groupId>
        <artifactId>tsdb-spring-boot-starter</artifactId>
    </dependency>
    <!-- 使用 TDengine 时换成 tsdb-tdengine，使用 InfluxDB 3 时换成 tsdb-influxdb3 -->
    <dependency>
        <groupId>com.trionesdev.tsdb</groupId>
        <artifactId>tsdb-iotdb</artifactId>
    </dependency>
</dependencies>
```

```yaml
triones:
    tsdb:
      driver: iotdb
      url: 127.0.0.1:6667
      username: ${TSDB_USERNAME}
      password: ${TSDB_PASSWORD}
      database: factory
```

然后直接注入 `TsdbClient`：

```java
@Service
public class SensorService {
    private final TsdbClient client;

    public SensorService(TsdbClient client) {
        this.client = client;
    }
}
```

需要实体映射时改为注入 `TsdbTemplate`，用法见[根目录 README](../../README.md#使用-tsdbtemplate)。

应用停止时会自动关闭客户端。

## 配置

| 配置 | 默认值 | 说明 |
|---|---|---|
| `triones.tsdb.driver` | | 驱动名称（如 `iotdb`）或驱动类的完整类名（如 `com.trionesdev.tsdb.iotdb.Driver`），见[指定驱动](../../README.md#指定驱动)；未设置时不创建客户端 |
| `triones.tsdb.url` | | 服务地址，集群的多个节点用逗号分隔，设置了 `triones.tsdb.driver` 时必填；可用 `?name=value` 附带驱动专有属性 |
| `triones.tsdb.username` / `triones.tsdb.password` | | 用户名和密码 |
| `triones.tsdb.token` | | 访问令牌，仅部分驱动支持 |
| `triones.tsdb.database` | | 默认数据库，不会自动创建 |
| `triones.tsdb.connect-timeout` | `10s` | 连接超时 |
| `triones.tsdb.request-timeout` | `30s` | 请求超时 |
| `triones.tsdb.max-pool-size` | `8` | 每个连接池的最大连接数 |
| `triones.tsdb.properties.*` | | 驱动专有属性，见各驱动的 README |

驱动专有属性示例：

```yaml
triones:
  tsdb:
    properties:
      cluster.discovery: false
```

也可以写成 `url: 127.0.0.1:6667?cluster.discovery=false`；两处都设置时，以 `triones.tsdb.properties` 为准。

启动时不会连接数据库，地址或密码错误要到首次操作时才会报告。

## 定制

调整分批、重试等行为时，声明一个 `ClientOptions` Bean：

```java
@Bean
ClientOptions tsdbClientOptions() {
    return ClientOptions.DEFAULT.withMaxBatchSize(5000);
}
```

自己声明了 `TsdbClient` Bean 时，自动配置不再生效。需要连接多个数据库时，所有客户端都要自己声明，并用 `@Qualifier` 区分；此时不会自动创建 `TsdbTemplate`，除非其中一个客户端标记为 `@Primary`。
