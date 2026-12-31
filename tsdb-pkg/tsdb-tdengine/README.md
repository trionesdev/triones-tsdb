# tsdb-tdengine

[tsdb](../../README.md) 的 TDengine 3.x 驱动，通过 taosAdapter 的 WebSocket 连接，不需要安装 TDengine 本地客户端。客户端版本为 `taos-jdbcdriver 3.10.1`。

## 使用

### 引入依赖

```xml
<dependency>
    <groupId>com.trionesdev.tsdb</groupId>
    <artifactId>tsdb-tdengine</artifactId>
    <version>1.0-SNAPSHOT</version>
</dependency>
```

### 连接

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("tdengine")
        .url("127.0.0.1:6041")
        .username(System.getenv("TDENGINE_USERNAME"))
        .password(System.getenv("TDENGINE_PASSWORD"))
        .database("factory")
        .property("string.length", "128")
        .build());
client.schema().createDatabase("factory");              // 使用服务端默认的精度，通常是毫秒
```

客户端应全局复用一个，应用停止时调用 `client.close()`。

`driver` 也可以写驱动类的完整类名 `com.trionesdev.tsdb.tdengine.Driver`，效果相同，见[指定驱动](../../README.md#指定驱动)。

需要微秒或纳秒精度时，改用原生语句建库。精度在建库后不能更改：

```java
client.nativeQuery("CREATE DATABASE IF NOT EXISTS factory PRECISION 'us'");
```

### 建表、写入和查询

**写入前必须先建表，且至少有一个标签**：

```java
@TsTable("sensor")
public record SensorData(@TsColumn(tag = true) String device, Double temperature, Instant time) {
}

public record HourlyAverage(Instant time, String device, Double avgTemp) {
}
```

```java
TsdbTemplate template = new TsdbTemplate(client);
template.createTable("factory", SensorData.class);

Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
WriteResult saved = template.saveAll(List.of(
        new SensorData("d1", 21.5, now),
        new SensorData("d2", 23.0, now)));
if (!saved.isSuccess()) {
    saved.failures().forEach(f -> System.err.println(f.point() + ": " + f.message()));
}

TimeRange lastDay = new TimeRange(now.minus(Duration.ofDays(1)), now.plusSeconds(1));
List<SensorData> data = template.find(SensorData.class, lastDay, TagFilter.eq("device", "d1"));

List<HourlyAverage> averages = template.list(new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .avg(SensorData::temperature, HourlyAverage::avgTemp)
        .groupBy(SensorData::device)
        .window(Duration.ofHours(1)), HourlyAverage.class);
```

时间戳须截断到数据库的精度，微秒库用 `ChronoUnit.MICROS`，纳秒库不需要截断。聚合窗口不能短于 10 毫秒。

动态条件、返回 `Map`、按字段过滤、批量写入等用法与数据库无关，见[根目录 README](../../README.md#使用-tsdbtemplate)。

### 删除数据

```java
client.delete(new DeleteRequest("sensor", lastDay, TagFilter.eq("device", "d1")));
client.schema().dropTable("factory", "sensor");         // 删除整个表
```

### 原生 SQL

表中的时间列名为 `ts`，映射到 `time` 属性时须起别名，并加反引号：

```java
List<SensorData> latest = template.nativeQuery("""
        SELECT ts AS `time`, device, temperature
        FROM sensor
        ORDER BY ts DESC
        LIMIT 10
        """, SensorData.class);

List<HourlyAverage> hourly = template.nativeQuery("""
        SELECT _wstart AS `time`, device, AVG(temperature) AS avgTemp
        FROM sensor
        PARTITION BY device INTERVAL(1h)
        """, HourlyAverage.class);
```

### 接入已有的超级表

时间列不叫 `ts` 时，用 `time.column` 指定实际名称。实体中仍用 `time`，不需要改动：

```java
TsdbClient existing = TsdbClients.create(TsdbConfig.builder()
        .driver("tdengine")
        .url("127.0.0.1:6041?time.column=collected_at")
        .username(System.getenv("TDENGINE_USERNAME"))
        .password(System.getenv("TDENGINE_PASSWORD"))
        .database("factory")
        .build());
```

该设置对这个客户端访问的所有表生效。其他限制见[数据映射](#数据映射)。

### 使用 JDBC

```java
DataSource dataSource = client.unwrap(DataSource.class);
try (Connection connection = dataSource.getConnection();
     Statement statement = connection.createStatement();
     ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM factory.sensor")) {
    while (rows.next()) {
        System.out.println(rows.getLong(1));
    }
}
```

连接没有当前数据库，语句中需写明库名。连接用完须关闭，连接池由 `client` 管理，不要关闭。

### 在 Spring Boot 中使用

同时引入本驱动和 [starter](../tsdb-spring-boot-starter/README.md)，配置后直接注入 `TsdbTemplate` 或 `TsdbClient`：

```yaml
triones:
  tsdb:
    driver: tdengine
    url: 127.0.0.1:6041
    username: ${TDENGINE_USERNAME}
    password: ${TDENGINE_PASSWORD}
    database: factory
```

## 配置

`url` 为 taosAdapter 的 `host:port`，默认端口 6041，不是原生连接的 6030。多个节点用逗号分隔，如 `10.0.0.1:6041,10.0.0.2:6041`，各节点都要运行 taosAdapter。新连接优先选择连接数最少的节点，连不上时换下一个。用用户名和密码认证，或设置 `token`。

所有数据库共用一个连接池，上限为 `maxPoolSize`；只有指定了数据库的原生语句，才会为该数据库另建同样大小的池。池满或无法连接时，最多等待 `connectTimeout` 乘以节点数，以便把各节点都试一遍。

专有属性也可以写在 URL 中，如 `127.0.0.1:6041?string.length=128&useSSL=true`：

| 专有属性 | 默认值 | 说明 |
|---|---|---|
| `time.column` | `ts` | 主键时间列的实际名称，区分大小写；在接口中始终叫 `time` |
| `string.length` | `255` | 建表时字符串字段和标签的最大字符数 |

其他属性会原样传给官方 JDBC 客户端，如 `useSSL`、`enableCompression`、`timezone`，可用的参数见 TDengine 官方文档。它们会覆盖本驱动的默认设置，请不要开启 `enableAutoReconnect`：重连和重试已由连接池和 core 负责。

`string.length` 只影响之后新建的表。TDengine 限制一个表的标签总长不超过 16KB，而每个字符占 4 字节，标签较多时应调小。

## 数据映射

| 统一模型 | TDengine |
|---|---|
| 表 | 超级表 |
| 一种标签组合 | 一个子表，名称为 `s_` 加表名与标签的哈希 |
| 标签、`STRING` 字段 | `NCHAR(string.length)` |
| `BOOLEAN` / `INT32` / `INT64` | `BOOL` / `INT` / `BIGINT` |
| `FLOAT` / `DOUBLE` | `FLOAT` / `DOUBLE` |

接入已有的超级表时注意：

- 表名和列名须为小写。
- 时间列不叫 `ts` 时设置 `time.column`。
- 如果其他程序已按别的规则创建子表，同一标签组合的新数据会写入另一个子表，相同时间戳的数据不会相互覆盖。

## 行为说明

- **部分失败**：TDengine 的 INSERT 整条成功或失败，驱动会二分查找出错的点并写入其余的点。查找次数有上限，坏点很多时，个别正常的点可能一并报告失败，以 `WriteResult` 为准。
- **断线**：自动重连并重试。持续断网时，每次尝试最多等待 `connectTimeout` 乘以节点数，默认尝试 3 次后抛出可重试的异常。
- **没有标签的点**会逐个报告失败。
- **重复写入**：同一时间线、同一时间戳再次写入时，只覆盖这次写入的字段，保留其他字段。
- **时间精度**：由各数据库建库时决定，驱动自动读取。`createDatabase` 使用服务端默认精度，需要其他精度时用 `nativeQuery` 建库，如 `CREATE DATABASE factory PRECISION 'ns'`。
- **窗口**：TDengine 要求不短于 10 毫秒。
- **元数据**：`listTables` 只列出超级表；`describeTable` 遇到接口无法表示的字段类型时抛出异常。
- **底层对象**：`client.unwrap(DataSource.class)` 返回连接池，其连接没有当前数据库，语句中需写明库名。

## 在真实数据库上测试

设置以下环境变量后测试才会启用，在仓库根目录运行（PowerShell）：

```powershell
$env:TDENGINE_TEST_URL = "127.0.0.1:6041"
$env:TDENGINE_TEST_USERNAME = "<用户名>"
$env:TDENGINE_TEST_PASSWORD = "<密码>"
mvn test -pl tsdb-pkg/tsdb-tdengine -am "-Dtest=Tdengine*IT" "-Dsurefire.failIfNoSpecifiedTests=false"
```

接口约定会在毫秒、微秒、纳秒精度的数据库上各测一遍。测试只使用自己新建的 `tsdb_it_` 开头的随机名数据库，结束后删除，账号需要有建库和删库权限。

尚未验证：

- 时间范围首尾没有数据的窗口如何填充。
- 向整数字段写入小数时，是报错还是取整。
- 真实的多节点集群。
