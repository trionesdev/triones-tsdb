# tsdb-iotdb

[tsdb](../../README.md) 的 Apache IoTDB 驱动，使用 2.x 的**表模型**。已有的树模型数据可以[通过视图只读查询](#查询树模型数据)，不支持写入树模型。客户端版本为 `iotdb-session 2.0.12`。

## 使用

### 引入依赖

```xml
<dependency>
    <groupId>com.trionesdev.tsdb</groupId>
    <artifactId>tsdb-iotdb</artifactId>
    <version>1.0-SNAPSHOT</version>
</dependency>
```

### 连接

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("iotdb")
        .url("127.0.0.1:6667")
        .username(System.getenv("IOTDB_USERNAME"))
        .password(System.getenv("IOTDB_PASSWORD"))
        .database("factory")
        .maxPoolSize(16)
        .build());
client.schema().createDatabase("factory");              // 数据库须先创建
```

客户端应全局复用一个，应用停止时调用 `client.close()`。

`driver` 也可以写驱动类的完整类名 `com.trionesdev.tsdb.iotdb.Driver`，效果相同，见[指定驱动](../../README.md#指定驱动)。

### 建表、写入和查询

```java
@TsTable("sensor")
public record SensorData(@TsColumn(tag = true) String device, Double temperature, Instant time) {
}

public record HourlyAverage(Instant time, String device, Double avgTemp) {
}
```

```java
TsdbTemplate template = new TsdbTemplate(client);
template.createTable("factory", SensorData.class);      // 可省略，写入时会自动建表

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

时间戳须截断到服务端的精度，默认是毫秒。

动态条件、返回 `Map`、按字段过滤、批量写入等用法与数据库无关，见[根目录 README](../../README.md#使用-tsdbtemplate)。

### 删除数据

```java
client.delete(new DeleteRequest("sensor", lastDay, TagFilter.eq("device", "d1")));
client.schema().dropTable("factory", "sensor");         // 删除整个表
```

### 原生 SQL

使用表模型的 SQL，结果可以映射到类：

```java
List<HourlyAverage> hourly = template.nativeQuery("""
        SELECT date_bin(1h, time) AS time, device, avg(temperature) AS avgTemp
        FROM sensor
        GROUP BY 1, 2
        ORDER BY 1
        """, HourlyAverage.class);
QueryResult databases = client.nativeQuery("SHOW DATABASES");
```

### 使用官方客户端

```java
ITableSessionPool pool = client.unwrap(ITableSessionPool.class);
try (ITableSession session = pool.getSession();
     SessionDataSet tables = session.executeQueryStatement("SHOW TABLES FROM factory")) {
    System.out.println(tables.getColumnNames());
}
```

会话池未绑定数据库，语句中需写明库名。会话用完须关闭，会话池由 `client` 管理，不要关闭。

### 在 Spring Boot 中使用

同时引入本驱动和 [starter](../tsdb-spring-boot-starter/README.md)，配置后直接注入 `TsdbTemplate` 或 `TsdbClient`：

```yaml
triones:
  tsdb:
    driver: iotdb
    url: 127.0.0.1:6667
    username: ${IOTDB_USERNAME}
    password: ${IOTDB_PASSWORD}
    database: factory
```

## 配置

`url` 为 `host:port`，多个节点用逗号分隔，如 `10.0.0.1:6667,10.0.0.2:6667`。每个会话随机选择一个节点，断线时自动换到其他节点。用用户名和密码认证，不支持 `token`。

每个数据库使用一个会话池，`maxPoolSize` 是每个池的上限。访问的数据库很多时，总会话数最多约为“数据库数 × `maxPoolSize`”，应相应调小。池满时最多等待 `requestTimeout`。

专有属性也可以写在 URL 中，如 `127.0.0.1:6667?cluster.discovery=true`；多个节点时写在最后一个节点之后。只支持下表中的属性：

| 专有属性 | 默认值 | 说明 |
|---|---|---|
| `cluster.discovery` | `false` | 是否改用服务端上报的节点地址 |

`cluster.discovery` 开启后可自动发现节点，并把写入直接发往数据所在节点，但上报的地址必须能从客户端直接访问。经公网、NAT 或 Docker 访问时通常不满足，会导致断线后无法重连，应保持关闭。

## 行为说明

- **自动建表**：写入时表或列不存在会自动创建，但数据库须先创建。
- **字段类型**：与已有列类型冲突的点会写入失败，同批中表和列类型都相同的点会一起失败。
- **时间精度**：由服务端的 `timestamp_precision` 决定，整个集群相同，首次启动后不能更改。驱动自动读取。
- **表结构**：`describeTable` 忽略 ATTRIBUTE 列，遇到接口无法表示的字段类型时抛出异常。
- **断线**：自动重连。官方客户端的查询固定重试 10 次，网络无响应（而非拒绝连接）时，查询可能要等数分钟才失败。
- **底层对象**：`client.unwrap(ITableSessionPool.class)` 返回未绑定数据库的会话池。

## 查询树模型数据

IoTDB 2.0.5 及以上可以用“树转表视图”把树模型数据映射成只读的表，之后的查询与普通表相同。视图只需创建一次，所在的数据库须先存在：

```java
client.schema().createDatabase("factory");
client.nativeQuery("""
        CREATE OR REPLACE VIEW factory.sensor
          (region TAG, device TAG, temperature DOUBLE FIELD, humidity DOUBLE FIELD FROM "Humidity")
        AS root.factory.sensor.**
        """);
```

- 标签按顺序对应路径中 `**` 开始的各个层级，例如 `root.factory.sensor.north.d1` 的 `region` 是 north，`device` 是 d1。层级不足的设备，缺少的标签为空。
- 测点名含大写字母时，须用 `FROM "原名"` 指明，此时必须写出类型，否则会报 `Unknown type: FIELD`。
- 标签和字段都可以用来过滤，包括用 `FROM` 改名的测点。没有该测点的设备不匹配任何字段条件。
- 测点类型与视图中声明的不一致时，该列的值为空，按该列过滤时也不匹配。
- 视图只读，写入和删除都会被拒绝，数据仍由原来的树模型程序写入。
- 创建视图后新增的数据和设备可以直接查到，不需要重建视图。

以上行为已在真实数据库上验证，见 `IotdbTreeViewIT`。

## 在真实数据库上测试

设置以下环境变量后测试才会启用，在仓库根目录运行（PowerShell）：

```powershell
$env:IOTDB_TEST_URL = "127.0.0.1:6667"
$env:IOTDB_TEST_USERNAME = "<用户名>"
$env:IOTDB_TEST_PASSWORD = "<密码>"
mvn test -pl tsdb-pkg/tsdb-iotdb -am "-Dtest=Iotdb*IT" "-Dsurefire.failIfNoSpecifiedTests=false"
```

测试只使用自己新建的 `tsdb_it_` 开头的随机名数据库（视图测试还有同名的树库 `root.tsdb_it_…`），结束后删除，账号需要有建库和删库权限。

`IotdbContractIT` 按所连服务端的精度测试，要测微秒或纳秒，须另建一个该精度的 IoTDB。

尚未验证：真实的多节点集群与 `cluster.discovery=true`、微秒和纳秒精度。
