# tsdb-influxdb3

[tsdb](../../README.md) 的 InfluxDB 3 驱动，适用于 Core 和 Enterprise。使用 JDK 自带的 HTTP 客户端访问其 HTTP API，不依赖官方客户端，唯一的第三方依赖是 Jackson。

不支持 InfluxDB 1.x 和 2.x；云服务版本的查询接口不同，没有适配。

## 使用

```xml
<dependency>
    <groupId>com.trionesdev.tsdb</groupId>
    <artifactId>tsdb-influxdb3</artifactId>
    <version>1.0-SNAPSHOT</version>
</dependency>
```

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("influxdb3")
        .url("127.0.0.1:8181")
        .token(System.getenv("INFLUXDB3_TOKEN"))
        .database("factory")
        .build());
client.schema().createDatabase("factory");
```

写入时会自动建表，也可以先用 `createTable` 建表，此时至少要有一个标签。读写方法见[根目录 README](../../README.md)。

## 配置

`url` 为 `host:port`，使用 TLS 时写成 `https://host:port`。只支持用 `token` 认证，设置用户名或密码会报错；服务端关闭认证时可不设置 token。建库、建表、删表需要管理员 token。

### 集群

Enterprise 集群的多个节点用逗号分隔，如 `10.0.0.1:8181,10.0.0.2:8181`。请求在各节点间轮询；连不上的节点会立即换下一个，之后 30 秒内优先使用其他节点。没写协议的节点沿用第一个节点的协议，因此全部使用 TLS 时只需写成 `https://host1:8181,host2:8181`。

如果集群把写入和查询分给不同的节点，`url` 中只写负责写入的节点，用 `query.nodes` 指定负责查询的节点，否则查询会报 HTTP 405：

```java
.url("10.0.0.1:8181,10.0.0.2:8181")
.property("query.nodes", "10.0.0.3:8181,10.0.0.4:8181")
```

节点之间的数据同步有延迟，刚写入的数据或刚建的表，可能要稍后才能从其他节点查到。Core 只能单节点运行，不要把多个独立的 Core 写在一起。

### 连接数和专有属性

所有数据库共用连接，并发请求数上限为 `maxPoolSize`；达到上限时最多等待 `connectTimeout`。

| 专有属性 | 默认值 | 说明 |
|---|---|---|
| `query.nodes` | 与 `url` 相同 | 负责查询的节点，多个用逗号分隔 |
| `no.sync` | `false` | 为 `true` 时写入不等待落盘即返回，延迟更低，但服务端崩溃时可能丢失数据 |

默认每次写入要等服务端落盘，约需 1 秒，因此应攒批写入，例如使用 `BatchWriter`。

## 数据映射

| 统一模型 | InfluxDB 3 |
|---|---|
| 表、标签 | 表、标签 |
| `BOOLEAN` / `STRING` | `Boolean` / `Utf8` |
| `INT32`、`INT64` | `Int64`，读取结果为 `Long` |
| `FLOAT`、`DOUBLE` | `Float64`，读取结果为 `Double` |

`TsdbTemplate` 会把结果转换为实体属性的类型。直接使用 `Row` 时用 `getLong`、`getDouble` 等方法读取，不要强转。

InfluxDB 的名称区分大小写，而驱动总是使用小写，因此接入已有的数据时，库名、表名和列名须为小写。

## 行为说明

- **不要依赖覆盖写入**：同一时间线、同一时间戳的多次写入会合并为一个点，但重复写入同一字段时，InfluxDB 不保证保留哪个值，与写入先后和间隔无关。需要更新时应使用新的时间戳。
- **不支持删除数据**：`delete` 抛出 `UnsupportedCapabilityException`。可以删除整个表，或在建库时设置保留期限。`createDatabase` 不设置保留期限，需要时用官方工具建库。
- **部分失败**：服务端写入正确的点，并报告其余的点，如字段类型与已有的列不一致。
- **标签值**不能含换行符、制表符，也不能以反斜杠结尾，这样的点会报告失败。字符串字段没有这些限制。
- **断线、超时和限流**会自动重试。
- **时间精度**为纳秒。
- **查询范围**：Core 限制一次查询读取的文件数，按默认配置约为 72 小时的数据，超出时报错。可用服务端的 `query-file-limit` 调整。
- **数量限制**：Core 最多 5 个数据库、共 2000 个表。
- **请求大小**：服务端默认限制为 10MB，单个点很大时应调小 `maxBatchSize`。
- **删表**会立即清除数据，不能恢复。
- **元数据**：`describeTable` 返回的标签和字段按名称排序。
- **列类型**：查询结果不含类型信息，`columns()` 中的字段类型由值推断，没有数据或全为空的列是 `UNKNOWN`。时间和标签列的类型始终准确。
- **原生语句**：`nativeQuery` 执行 SQL 查询，必须指定数据库。结果中不含值全为空的列，且只有名为 `time` 的列转换为 `Instant`，其他时间列为字符串。
- **底层对象**：`client.unwrap(HttpClient.class)` 返回 JDK 的 HTTP 客户端，使用时需自行设置地址和 token。

## 在真实数据库上测试

设置以下环境变量后测试才会启用，在仓库根目录运行（PowerShell）：

```powershell
$env:INFLUXDB3_TEST_URL = "127.0.0.1:8181"
$env:INFLUXDB3_TEST_TOKEN = Read-Host "Token" -MaskInput
mvn test -pl tsdb-pkg/tsdb-influxdb3 -am "-Dtest=Influxdb*IT" "-Dsurefire.failIfNoSpecifiedTests=false"
```

测试只使用自己新建的 `tsdb_it_` 开头的随机名数据库，结束后删除。需要管理员 token，并且 Core 上已有的数据库少于 5 个。断线恢复测试只支持 http 地址。

写入、查询、按标签和字段过滤、聚合、窗口填充、建表删表和断线恢复已在真实数据库上通过。尚未验证：真实的多节点集群、https 地址，以及 `no.sync`。
