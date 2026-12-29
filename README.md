# tsdb

多种时序数据库的统一 Java 接口。业务代码只依赖一套 API，换数据库时更换驱动依赖和连接配置即可。需要 Java 17。

| 模块 | 说明 | 状态 |
|---|---|---|
| `tsdb-pkg/tsdb-core` | 统一接口、驱动 SPI、校验、分批、重试；无第三方运行时依赖 | 可用 |
| [`tsdb-pkg/tsdb-iotdb`](tsdb-pkg/tsdb-iotdb/README.md) | Apache IoTDB 2.x（表模型）驱动，可通过视图只读查询树模型数据 | 已在真实数据库上验证 |
| [`tsdb-pkg/tsdb-tdengine`](tsdb-pkg/tsdb-tdengine/README.md) | TDengine 3.x 驱动 | 已在真实数据库上验证 |
| [`tsdb-pkg/tsdb-influxdb3`](tsdb-pkg/tsdb-influxdb3/README.md) | InfluxDB 3 Core / Enterprise 驱动 | 已在真实数据库上验证 |
| [`tsdb-pkg/tsdb-spring-boot-starter`](tsdb-pkg/tsdb-spring-boot-starter/README.md) | Spring Boot 3.5 自动配置，各数据库共用 | 可用 |
| `tsdb-dependencies` | 统一管理各模块版本的 BOM | 可用 |

## 快速开始

Spring Boot 项目请直接看 [starter 的 README](tsdb-pkg/tsdb-spring-boot-starter/README.md)。

先在本仓库执行 `mvn install`，再引入所需的驱动，它会带入 `tsdb-core`：

```xml
<dependency>
    <groupId>com.trionesdev.tsdb</groupId>
    <artifactId>tsdb-iotdb</artifactId>
    <version>1.0-SNAPSHOT</version>
</dependency>
```

客户端线程安全，应复用同一实例，用完后关闭。

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("iotdb")
        .url("127.0.0.1:6667")
        .username(System.getenv("TSDB_USERNAME"))
        .password(System.getenv("TSDB_PASSWORD"))
        .database("factory")
        .build());

// 建库建表，已存在时不做任何事
client.schema().createDatabase("factory");
client.schema().createTable("factory", new TableSchema("sensor",
        List.of("device"),
        Map.of("temperature", DataType.DOUBLE)));

// 写入
WriteResult result = client.write(List.of(Point.builder("sensor")
        .tag("device", "d1")
        .field("temperature", 21.5)
        .timestamp(Instant.now().truncatedTo(ChronoUnit.MILLIS))
        .build()));
if (!result.isSuccess()) {
    result.failures().forEach(f -> System.err.println(f.point() + ": " + f.message()));
}

// 最近 1 小时，每台设备每 5 分钟的平均温度
QueryResult rows = client.query(TsQuery.from("sensor")
        .range(TimeRange.last(Duration.ofHours(1)))
        .where(TagFilter.in("device", List.of("d1", "d2")))
        .select(Selection.avg("temperature").as("avg_temp"))
        .groupByTag("device")
        .window(Duration.ofMinutes(5))
        .build());
for (Row row : rows) {
    System.out.println(row.getTime() + " " + row.getString("device") + " " + row.getDouble("avg_temp"));
}
```

做通用表格或导出等事先不知道有哪些列时，用 `columns()` 取得各列的名称和类型，用 `toMaps()` 把结果转为 `Map` 列表（单行用 `row.toMap()`）：

```java
for (Column column : rows.columns()) {
    System.out.println(column.name() + " " + column.type());
}
List<Map<String, Object>> maps = rows.toMaps();
```

`Map` 的键是列名，顺序与列相同，值可能为 `null`，时间列是 `Instant`。`Map` 不可修改。

类型为 `UNKNOWN` 表示数据库没有提供类型，或是接口无法表示的类型。InfluxDB 3 的字段类型由值推断，全为空的列是 `UNKNOWN`。

按字段过滤用 `FieldFilter`，可与 `TagFilter` 组合，条件之间为 AND：

```java
QueryResult hot = client.query(TsQuery.from("sensor")
        .range(TimeRange.last(Duration.ofHours(1)))
        .where(TagFilter.eq("device", "d1"))
        .where(FieldFilter.gt("temperature", 30))
        .select("temperature")
        .build());
```

这里不检查字段的实际类型，整数字段须使用其范围内的整数。IoTDB 对整数字段与小数比较会报错，与超出 `INT32` 范围的整数比较则可能返回错误的结果。使用 `TsQueryWrapper` 时会自动检查。

### URL 参数

驱动专有属性可以写在 URL 的 `?` 之后，效果与 `property(name, value)` 相同，所有驱动都支持：

```java
TsdbConfig config = TsdbConfig.builder()
        .driver("tdengine")
        .url("127.0.0.1:6041?string.length=128&useSSL=true")
        .build();
```

- 两处都设置了同一属性时，以 `property` 为准。
- 值中的 `&`、`%`、`#` 等特殊字符须做百分号编码，如 `%26`；`+` 保持原样。
- 用户名、密码、token、数据库、超时和 `maxPoolSize` 是通用配置，写在 URL 中会报错。
- 参数名区分大小写。驱动不认识的参数不会报错，请核对拼写。

### 集群

`url` 中可写多个节点，用逗号分隔，参数写在最后：

```java
TsdbConfig config = TsdbConfig.builder()
        .driver("iotdb")
        .url("10.0.0.1:6667,10.0.0.2:6667,10.0.0.3:6667")
        .build();
```

- 连接失败时自动换用其他节点，节点恢复后会重新使用。
- 所有节点须属于同一个集群，并使用相同的凭据。不能用来连接多个独立的数据库。
- 只连接写出的节点，不会自动发现其他节点。IoTDB 可用 `cluster.discovery` 开启自动发现。
- InfluxDB 3 只有 Enterprise 支持集群。写入和查询由不同节点负责时，用 `query.nodes` 指定查询节点。

各数据库的细节见各驱动的 README。

### 连接池

连接池已内置在驱动中，操作时自动借还连接，不需要另外创建。`TsdbClient` 相当于 JDBC 的 `DataSource`，不要为每次请求创建新实例。每个池的最大连接数用 `TsdbConfig` 的 `maxPoolSize` 设置，默认 8；池的划分方式见各驱动的 README。

### 指定驱动

`driver` 可以是驱动名称，也可以是驱动入口类的完整类名，不需要 `Class.forName`：

| 驱动 | 名称 | 完整类名 |
|---|---|---|
| IoTDB | `iotdb` | `com.trionesdev.tsdb.iotdb.DriverProvider` |
| TDengine | `tdengine` | `com.trionesdev.tsdb.tdengine.DriverProvider` |
| InfluxDB 3 | `influxdb3` | `com.trionesdev.tsdb.influxdb3.DriverProvider` |

通常用名称即可。名称依赖 `META-INF/services` 中的登记，打成单个 fat jar 时多个驱动的同名文件可能互相覆盖，导致找不到驱动；这时可改用完整类名，或在 maven-shade-plugin 中配置 `ServicesResourceTransformer`。

## 数据模型

一个点由表名、标签、字段和时间戳组成：

- **标签**是字符串，用于标识和筛选时间线。每个点至少应有一个标签，TDengine 强制要求。
- **字段**是测量值，类型为 `BOOLEAN`、`INT32`、`INT64`、`FLOAT`、`DOUBLE` 或 `STRING`。
- 名称不区分大小写，按小写存储；查询结果的列名与查询中的写法一致。`time` 是保留名。
- 默认只允许字母、数字和下划线组成的名称，可通过 `ClientOptions` 放宽。

## 约定

**写入**不是原子操作。个别点不合法或被数据库拒绝时不抛异常，**必须检查 `WriteResult`**；整批失败（如连接中断）且重试无效时抛出 `TsdbWriteException`。

**重复写入**同一时间线、同一时间戳时，只覆盖这次写入的字段。InfluxDB 3 例外：重复写入同一字段时，不保证保留哪个值。

**时间戳**精度高于数据库精度时，该点默认会被拒绝。`Instant.now()` 通常高于毫秒，需要先截断，或把 `ClientOptions` 设为 `PrecisionLoss.TRUNCATE`。

纳秒精度只能表示 1677 至 2262 年：写入超出范围的点会失败，查询范围则自动收缩到这个区间。

**查询**
- 时间范围为 `[start, end)`，多个过滤条件之间为 AND。
- 窗口按 UTC epoch 对齐，`time` 是窗口起始时间。
- `limit` 和 `offset` 作用于整个结果，而不是每个分组。
- 聚合结果的数值类型因数据库而异，用 `getDouble`、`getLong` 读取，不要强转。
- InfluxDB 3 没有 `INT32` 和 `FLOAT`，这两种字段读取时为 `Long` 和 `Double`。

**删除**的标签条件只支持等于和 IN。

**异常**：数据库操作失败抛出 `TsdbException`，参数不合法抛出 `IllegalArgumentException`，数据库不支持所需能力时抛出 `UnsupportedCapabilityException`。

## 实体映射

`TsdbTemplate` 在 `TsdbClient` 之上提供实体映射，免去手写 `Point` 和 `Row` 的转换：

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
WriteResult saved = template.save(new SensorData("d1", 21.5, now));   // 同样需要检查结果

// 查询实体
TimeRange lastDay = TimeRange.last(Duration.ofDays(1));
List<SensorData> data = template.find(SensorData.class, lastDay, TagFilter.eq("device", "d1"));

// 聚合结果映射到普通的类
List<HourlyAverage> averages = template.list(new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .avg(SensorData::temperature, HourlyAverage::avgTemp)
        .groupBy(SensorData::device)
        .window(Duration.ofHours(1)), HourlyAverage.class);
```

实体类用 `@TsTable("表名")` 声明，可选 `database`。属性只有一个注解 `@TsColumn`，用它的属性区分用途：

| 写法 | 用途 | 支持的类型 |
|---|---|---|
| 不加注解 | 同名字段；名为 `time` 的属性是时间戳 | 基本类型及包装类、`String`、枚举 |
| `@TsColumn(tag = true)` | 标签 | `String`、枚举、整数、`Boolean` |
| `@TsColumn(timestamp = true)` | 时间戳，有且只有一个；属性名为 `time` 时可省略 | `Instant`、`Date`、毫秒 `long` |
| `@TsColumn(name = "avg_temp")` | 指定列名，可与 `tag` 一起使用 | |
| `@TsColumn(ignore = true)` | 不参与映射；普通类也可用 `transient` | |

- 未指定 `name` 时，列名就是属性名，不会转换成下划线形式。
- 查询条件中使用的是列名，不是属性名。
- 可能缺失的值请用 `Double` 等包装类型：基本类型写入时总是有值，读到 null 会报错。
- 数值不能精确转换成整数属性时报错，不会截断，例如平均值应使用 `Double`。
- `saveAll` 中有实体不能转换时抛出异常，一个都不写入。
- `find` 会把结果全部载入内存，数据量大时用 `template.selectFrom(...)` 加 `limit`。
- 配合 `BatchWriter` 时用 `writer.add(template.toPoint(entity))`。

### 动态查询

`TsQueryWrapper` 用方法引用指定列，可以按需添加条件，用法接近 MyBatis-Plus 的 `LambdaQueryWrapper`：

```java
String device = null;                       // 来自请求参数
List<String> devices = List.of("d1", "d2");
boolean latestFirst = true;

TsQueryWrapper<SensorData> wrapper = new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .eq(device != null, SensorData::device, device)
        .in(!devices.isEmpty(), SensorData::device, devices)
        .limit(100);
if (latestFirst) {
    wrapper.orderByTimeDesc();
}
List<SensorData> latest = template.list(wrapper);
```

- 必须设置时间范围。
- 条件之间为 AND。标签和字段都支持 `eq`、`ne`、`in`；`gt`、`ge`、`lt`、`le`、`between`（包含两端）只支持数值字段，如 `.gt(SensorData::temperature, 30)`。
- 字段条件在聚合之前过滤原始数据，不能用来过滤聚合结果。没有该字段的数据不匹配任何条件，包括 `ne`。
- 字段的值会转换为属性的类型；整数属性遇到小数或超出范围的值时报错。浮点数有误差，应避免对其使用 `eq`、`ne`、`in`。
- 时序数据库通常不为字段建索引，只按字段过滤会扫描时间范围内的全部数据，应同时用标签缩小范围。
- 值为 null 或集合为空时报错，不会忽略该条件，以免漏传参数时查出全部数据。需要忽略时用第一个参数控制。条件为 false 时，值的表达式仍会先计算。
- 聚合支持 `count`、`sum`、`avg`、`min`、`max`、`first`、`last`，第二个参数是接收结果的属性。
- 列也可以用字符串指定，如 `.eq("device", "d1")`。这里是列名而不是属性名，且只接受实体中声明的列，可以来自外部输入。
- 只能用方法引用（`SensorData::device`），不能写成 `x -> x.device()`。
- 没有实体类或需要更多控制时，仍可使用 `TsQuery` 加 `template.query(query, 类型)`。

### 返回 Map

列不固定，或不想为结果定义类时，用 `listMaps` 代替 `list`。聚合结果的列名用字符串指定：

```java
List<Map<String, Object>> maps = template.listMaps(new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .aggregate(Aggregation.AVG, "temperature", "avg_temp")
        .groupBy(SensorData::device)
        .window(Duration.ofHours(1)));
```

使用 `TsQuery` 时对应的方法是 `template.queryMaps(query)`。键是列名而不是属性名；值是数据库返回的类型，不会转换为实体属性的类型，例如枚举是字符串，标签都是字符串。

### 原生 SQL

统一接口表达不了的查询，可以直接写数据库自己的 SQL，结果按列名映射到实体或普通类：

```java
public record DeviceCount(String device, Long samples) {
}

List<DeviceCount> counts = template.nativeQuery(
        "SELECT device, COUNT(temperature) AS samples FROM sensor GROUP BY device", DeviceCount.class);
```

- 默认在客户端的默认数据库上执行，也可以指定：`template.nativeQuery("factory", sql, 类型)`。不使用结果类的 `@TsTable` 中的数据库。
- 列名须与属性的列名一致（忽略大小写），不一致时用 `AS` 起别名。没有对应列的属性为空，不会报错。TDengine 由驱动创建的表，时间列名为 `ts`，要映射到 `time` 须写成 ``SELECT ts AS `time` ``。
- 语句原样执行，没有参数绑定，**不要拼接不可信的输入**。失败时不会自动重试。
- 需要 `Map` 时用 `client.nativeQuery(sql).toMaps()`。

## 批量写入

`BatchWriter` 在后台攒批写入，缓冲区满时 `add` 会阻塞。缓冲只在内存中，进程崩溃会丢失未写入的点。应先关闭它，再关闭客户端。

```java
try (BatchWriter writer = BatchWriter.builder(client,
                failures -> failures.forEach(f -> System.err.println(f.message())))
        .batchSize(1000)
        .flushInterval(Duration.ofSeconds(1))
        .build()) {
    writer.add(Point.builder("sensor").tag("device", "d1").field("temperature", 21.5)
            .timestamp(Instant.now().truncatedTo(ChronoUnit.MILLIS)).build());
}
```

## 客户端选项

默认每次请求最多 1000 个点，可重试的失败最多尝试 3 次，用 `ClientOptions` 调整：

```java
ClientOptions options = ClientOptions.DEFAULT
        .withMaxBatchSize(5000)
        .withRetryPolicy(new RetryPolicy(5, Duration.ofMillis(200), Duration.ofSeconds(5)))
        .withPrecisionLoss(PrecisionLoss.TRUNCATE);
```

将其作为第二个参数传给 `TsdbClients.create(config, options)`。

## 数据库差异

用 `client.capabilities()` 判断当前数据库的能力：

| 能力 | 含义 | IoTDB | TDengine | InfluxDB 3 |
|---|---|:---:|:---:|:---:|
| `FILL_NULL` / `FILL_PREVIOUS` / `FILL_LINEAR` | 窗口填充 | ✓ | ✓ | ✓ |
| `DELETE` / `DELETE_BY_TAG` | 按时间、标签删除 | ✓ | ✓ | |
| `TABLE_DDL` | 显式建表、删表 | ✓ | ✓ | ✓ |
| `SCHEMA_REQUIRED` | 写入前必须先建表 | | ✓ | |

为便于切换数据库，建议总是先建表。统一接口覆盖不到的功能，可用 `client.nativeQuery(...)` 执行原生语句（不要拼接不可信的输入），或用 `client.unwrap(...)` 取得底层对象。

## 新增驱动

1. 实现 `TsdbDriverProvider` 和 `TsdbDriver`，只负责翻译和传输；校验、分批、重试由 core 完成。
2. 在 `META-INF/services/com.trionesdev.tsdb.spi.TsdbDriverProvider` 中登记；未登记的驱动只能用完整类名指定。
3. 继承 `tsdb-core` 测试包中的 `TsdbContract`，在真实数据库上检验约定，参考 `IotdbContractIT`。

## 构建与测试

```shell
mvn test
```

默认只运行不依赖数据库的测试，连接真实数据库的测试见各驱动的 README。
