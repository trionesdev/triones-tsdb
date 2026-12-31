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

```java
public class Quickstart {
    @TsTable("sensor")
    public record SensorData(@TsColumn(tag = true) String device, Double temperature, Instant time) {
    }

    public static void main(String[] args) {
        TsdbConfig config = TsdbConfig.builder()
                .driver("iotdb")
                .url("127.0.0.1:6667")
                .username(System.getenv("TSDB_USERNAME"))
                .password(System.getenv("TSDB_PASSWORD"))
                .database("factory")
                .build();
        try (TsdbClient client = TsdbClients.create(config)) {
            TsdbTemplate template = new TsdbTemplate(client);
            client.schema().createDatabase("factory");
            template.createTable("factory", SensorData.class);

            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            template.save(new SensorData("d1", 21.5, now));

            TimeRange range = new TimeRange(now.minusSeconds(3600), now.plusSeconds(1));
            template.find(SensorData.class, range).forEach(System.out::println);
        }
    }
}
```

## 选择合适的类

| 类 | 适用场景 |
|---|---|
| [`TsdbTemplate`](#使用-tsdbtemplate) | 有实体类，读写都用对象。**多数业务代码用它** |
| [`TsQueryWrapper`](#动态查询) | 配合 `TsdbTemplate`，用方法引用按需拼接查询条件 |
| [`TsdbClient`](#使用-tsdbclient) | 表名、列名在运行时才确定，或需要建库、删除数据、执行原生语句 |
| [`BatchWriter`](#批量写入) | 持续大量写入，由后台线程攒批 |

`TsdbTemplate` 建立在 `TsdbClient` 之上，两者可以同时使用；用 `template.client()` 取得它使用的客户端。

## 数据模型

一个点由表名、标签、字段和时间戳组成：

- **标签**是字符串，用于标识和筛选时间线。每个点至少应有一个标签，TDengine 强制要求。
- **字段**是测量值，类型为 `BOOLEAN`、`INT32`、`INT64`、`FLOAT`、`DOUBLE` 或 `STRING`。
- 名称不区分大小写，按小写存储；查询结果的列名与查询中的写法一致。`time` 是保留名。
- 默认只允许字母、数字和下划线组成的名称，可通过 `ClientOptions` 放宽。

## 使用 TsdbClient

### 创建和关闭

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("iotdb")
        .url("127.0.0.1:6667")
        .username(System.getenv("TSDB_USERNAME"))
        .password(System.getenv("TSDB_PASSWORD"))
        .database("factory")      // 默认数据库，不会自动创建
        .build());
```

客户端线程安全，整个应用复用同一个实例，停止时调用 `client.close()`。创建时不会连接数据库，地址或密码错误要到首次操作时才会报告。全部配置见[配置连接](#配置连接)。

### 建库和建表

```java
SchemaOperations schema = client.schema();
schema.createDatabase("factory");                       // 已存在时不做任何事
schema.createTable("factory", new TableSchema("sensor",
        List.of("device"),                              // 标签
        Map.of("temperature", DataType.DOUBLE,          // 字段
                "online", DataType.BOOLEAN)));

List<String> tables = schema.listTables("factory");
Optional<TableSchema> sensor = schema.describeTable("factory", "sensor");
schema.dropTable("factory", "old_sensor");              // 同时删除表中的全部数据
```

- 这些方法都要写明数据库，不使用默认数据库。
- 表已存在时不比较结构，也不会修改已有的列。
- 时间列由驱动自动创建，不需要声明。

### 写入

```java
Point point = Point.builder("sensor")
        .tag("device", "d1")
        .field("temperature", 21.5)
        .field("online", true)
        .timestamp(Instant.now().truncatedTo(ChronoUnit.MILLIS))
        .build();
WriteResult result = client.write(List.of(point));      // 写入其他数据库：client.write("other", points)
if (!result.isSuccess()) {
    for (WriteFailure failure : result.failures()) {
        System.err.println(failure.point() + ": " + failure.message());
    }
}
```

写入可能部分成功，**个别点失败时不抛异常，必须检查返回值**。`failure.index()` 是该点在列表中的下标，`failure.retryable()` 表示稍后重试是否可能成功。点数很多时会自动分批。

标签和字段已经在 `Map` 中时，用 `tags` 和 `fields` 一次添加，也可以和 `tag`、`field` 混用：

```java
Map<String, String> tags = Map.of("device", "d1", "region", "east");
Map<String, Object> fields = Map.of("temperature", 21.5, "online", true);
Point fromMaps = Point.builder("sensor")
        .tags(tags)
        .fields(fields)
        .field("humidity", 60.0)
        .timestamp(Instant.now().truncatedTo(ChronoUnit.MILLIS))
        .build();
```

同名时后添加的覆盖先添加的。值为 null 的字段会被忽略，值为 null 或空字符串的标签会报错。

字段类型默认由值的 Java 类型决定，如 `21` 是 `INT32`，`21.5` 是 `DOUBLE`。值的类型不固定时（如来自 JSON 或设备报文），应指定类型，避免与列的类型冲突，或自动建出类型错误的列：

```java
Point typed = Point.builder("sensor")
        .tag("device", "d1")
        .field("temperature", 21, DataType.DOUBLE)      // 写入 21.0
        .field("count", "42", DataType.INT64)           // 字符串也可以转换
        .timestamp(Instant.now().truncatedTo(ChronoUnit.MILLIS))
        .build();
```

批量添加时，把各字段的类型作为 `fields` 的第二个参数传入：

```java
Map<String, DataType> types = Map.of("temperature", DataType.DOUBLE, "count", DataType.INT64);
Map<String, Object> payload = Map.of("temperature", 21, "count", "42", "online", true);
Point typedFields = Point.builder("sensor")
        .tag("device", "d1")
        .fields(payload, types)                         // online 没有指定类型，由值决定
        .timestamp(Instant.now().truncatedTo(ChronoUnit.MILLIS))
        .build();
```

`types` 中的字段名忽略大小写，多出的字段会被忽略，因此可以直接传入表结构的 `TableSchema.fields()`。

- 转为整数时，值有小数部分或超出范围会报错，不会截断；转为浮点数时可能损失精度。
- `BOOLEAN` 只接受布尔值和 `"true"`、`"false"`，不接受 0 和 1。
- 值为 null 时忽略该字段。不能转换时，`field` 立即抛出 `IllegalArgumentException`。

### 查询原始数据

```java
TsQuery query = TsQuery.from("sensor")                  // 其他数据库：TsQuery.from("other", "sensor")
        .range(TimeRange.last(Duration.ofHours(1)))     // 必填，也可以用 range(start, end)
        .selectTag("device")                            // 需要输出的标签
        .select("temperature", "online")                // 需要输出的字段，至少一个
        .where(TagFilter.in("device", List.of("d1", "d2")),
                FieldFilter.gt("temperature", 30))      // 可以混合传入多个条件
        .orderByTime(Order.DESC)                        // 默认升序
        .limit(100)
        .offset(200)                                    // 须同时设置 limit
        .build();
QueryResult rows = client.query(query);
```

| 条件 | 可用的方法 |
|---|---|
| 标签 `TagFilter` | `eq`、`ne`、`in` |
| 字段 `FieldFilter` | `eq`、`ne`、`in`，数值字段还有 `gt`、`ge`、`lt`、`le` |

条件之间都为 AND，可以在一个 `where` 中传入多个，也可以多次调用 `where`。

每个方法的第一个参数都可以传入是否生效，为 `false` 时忽略该条件，适合参数可选的查询：

```java
String region = null;                                   // 来自请求参数
Double lowest = 30.0;
TsQuery optional = TsQuery.from("sensor")
        .range(TimeRange.last(Duration.ofHours(1)))
        .select("temperature")
        .where(TagFilter.eq(region != null, "region", region),
                FieldFilter.ge(lowest != null, "temperature", lowest))
        .build();
```

- 不生效的条件不检查值，可以为 null。所有条件都不生效时，会查询时间范围内的全部数据。
- 生效的条件值为 null 时报错，不会自动忽略。
- 删除数据时不能使用这种写法（编译报错），以免漏掉条件而误删全部数据。

`FieldFilter` 不检查字段的实际类型，整数字段须使用其范围内的整数：IoTDB 对整数字段与小数比较会报错，与超出 `INT32` 范围的整数比较则可能返回错误的结果。使用 `TsQueryWrapper` 时会自动检查。

### 聚合和时间窗口

```java
// 每台设备每 5 分钟的平均值和最大值
QueryResult averages = client.query(TsQuery.from("sensor")
        .range(TimeRange.last(Duration.ofHours(1)))
        .select(Selection.avg("temperature").as("avg_temp"), Selection.max("temperature"))
        .groupByTag("device")
        .window(Duration.ofMinutes(5))
        .fill(Fill.PREVIOUS)
        .build());
```

- 聚合函数有 `count`、`sum`、`avg`、`min`、`max`、`first`、`last`。不用 `as` 起别名时，列名为 `函数_字段`，如 `max_temperature`。
- 按标签分组用 `groupByTag`，不能用 `selectTag`；同一个查询不能既选原始字段又选聚合。
- 不设 `window` 时对整个时间范围聚合，结果没有 `time` 列。
- `fill` 决定没有数据的窗口如何处理，须同时设置 `window`：`NONE`（默认，不输出）、`NULL`（值为空）、`PREVIOUS`（取前一个窗口的值）、`LINEAR`（线性插值）。

### 读取结果

```java
for (Row row : averages) {
    Instant time = row.getTime();
    String device = row.getString("device");
    Double avg = row.getDouble("avg_temp");             // 没有值时为 null
}

for (Column column : averages.columns()) {              // 各列的名称和类型
    System.out.println(column.name() + " " + column.type());
}

List<Map<String, Object>> maps = averages.toMaps();     // 单行用 row.toMap()
```

- 数值用 `getDouble`、`getLong` 读取，不要强转 `get(...)` 的结果：数值类型因数据库而异。`getLong` 会舍去小数部分。
- 按列名取值时区分大小写，写法与查询中一致；列不存在时抛出 `IllegalArgumentException`。
- `Map` 的键是列名，顺序与列相同，值可能为 `null`，时间列是 `Instant`。`Map` 不可修改。
- 列类型为 `UNKNOWN` 表示数据库没有提供类型，或是接口无法表示的类型。InfluxDB 3 的字段类型由值推断，全为空的列是 `UNKNOWN`。
- 结果全部载入内存，数据量大时应缩小时间范围或设置 `limit`。

### 删除数据

```java
if (client.capabilities().contains(Capability.DELETE_BY_TAG)) {
    client.delete(new DeleteRequest("sensor",
            new TimeRange(Instant.parse("2025-01-01T00:00:00Z"), Instant.parse("2025-02-01T00:00:00Z")),
            TagFilter.eq("device", "d1")));             // 不写条件时删除该时间范围内的全部数据
}
```

标签条件只支持 `eq` 和 `in`，不能按字段删除。InfluxDB 3 不支持删除数据，会抛出 `UnsupportedCapabilityException`。

### 原生语句

```java
QueryResult top = client.nativeQuery("SELECT * FROM sensor LIMIT 10");
QueryResult other = client.nativeQuery("factory", "SELECT COUNT(temperature) AS total FROM sensor");
```

- 语句原样执行，没有参数绑定，**不要拼接不可信的输入**。失败时不会自动重试。
- 非查询语句（如 `CREATE`、`ALTER`）返回空结果。InfluxDB 3 只能执行查询。
- 需要使用官方客户端的其他功能时，用 `client.unwrap(类型)` 取得底层对象，支持的类型见各驱动的 README。

## 使用 TsdbTemplate

### 定义实体

```java
@TsTable("sensor")
public record SensorData(@TsColumn(tag = true) String device, Double temperature, Boolean online, Instant time) {
}
```

普通类也可以，须有无参构造方法（可以是私有的）：

```java
@TsTable(value = "meter", database = "factory")
public class Meter {
    @TsColumn(name = "device_id", tag = true)
    private String deviceId;
    private Long total;
    @TsColumn(timestamp = true)
    private Instant readAt;

    public String getDeviceId() {
        return deviceId;
    }

    public Long getTotal() {
        return total;
    }
}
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

### 创建

```java
TsdbTemplate template = new TsdbTemplate(client);
```

`TsdbTemplate` 线程安全，不需要关闭，关闭 `client` 即可。Spring Boot 项目引入 starter 后直接注入：

```java
@Service
public class SensorService {
    private final TsdbTemplate template;

    public SensorService(TsdbTemplate template) {
        this.template = template;
    }
}
```

### 方法一览

| 方法 | 用途 |
|---|---|
| `createTable(实体类)` / `createTable(数据库, 实体类)` | 按实体建表，前者要求 `@TsTable` 指定了数据库 |
| `save(实体)` / `saveAll(集合)` | 写入，返回 `WriteResult` |
| `find(实体类, 时间范围, 条件...)` | 查询整个实体，按时间升序，条件可以是 `TagFilter` 和 `FieldFilter` |
| `findLast(实体类, 时间范围, 条件...)` | 查询时间最晚的一个实体，返回 `Optional` |
| `list(wrapper)` / `list(wrapper, 结果类)` | 用 `TsQueryWrapper` 查询，聚合结果须指定结果类 |
| `listMaps(wrapper)` | 同上，返回 `Map` |
| `query(query, 结果类)` / `queryMaps(query)` | 用 `TsQuery` 查询 |
| `from(实体类)` / `selectFrom(实体类)` | 开始构造 `TsQuery`；后者已选择实体的全部列 |
| `nativeQuery(sql, 结果类)` / `nativeQuery(数据库, sql, 结果类)` | 执行原生查询 |
| `toPoint(实体)` | 转换为 `Point`，用于 `BatchWriter` |
| `client()` | 底层客户端，用于删除数据等未覆盖的操作 |

### 建表和写入

```java
template.createTable("factory", SensorData.class);      // 已存在时不做任何事

Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
WriteResult saved = template.saveAll(List.of(
        new SensorData("d1", 21.5, true, now),
        new SensorData("d2", null, false, now)));       // 值为 null 的字段不写入
if (!saved.isSuccess()) {
    saved.failures().forEach(f -> System.err.println(f.point() + ": " + f.message()));
}
```

- 与 `client.write` 一样，**必须检查返回值**。
- `saveAll` 可以包含不同的实体类，但须属于同一个数据库。有实体不能转换（如时间为 null，或所有字段都为 null）时抛出异常，一个都不写入。

### 简单查询

```java
TimeRange lastDay = TimeRange.last(Duration.ofDays(1));
List<SensorData> all = template.find(SensorData.class, lastDay);
List<SensorData> d1 = template.find(SensorData.class, lastDay, TagFilter.eq("device", "d1"));
```

`find` 会把结果全部载入内存，数据量大时改用 `TsQueryWrapper` 加 `limit`。

### 查询最新数据

查询一个设备的最后一条数据，没有数据时返回空的 `Optional`：

```java
Optional<SensorData> last = template.findLast(SensorData.class, lastDay, TagFilter.eq("device", "d1"));
```

`findLast` 总共只返回一条。要查询每个设备的最新值，用 `last` 聚合并按设备分组：

```java
public record LatestData(String device, Double temperature, Boolean online) {
}

List<LatestData> latestByDevice = template.list(new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .last(SensorData::temperature, LatestData::temperature)
        .last(SensorData::online, LatestData::online)
        .groupBy(SensorData::device), LatestData.class);
```

- `last` 分别取各字段最新的非空值，它们可能来自不同时刻，结果中也没有时间。
- 只查询时间范围内的数据，设备离线较久时可能查不到，应按上报频率选择范围。

### 动态查询

`TsQueryWrapper` 用方法引用指定列，可以按需添加条件，用法接近 MyBatis-Plus 的 `LambdaQueryWrapper`：

```java
String device = null;                                   // 来自请求参数
Double minimum = 30.0;
boolean latestFirst = true;

TsQueryWrapper<SensorData> wrapper = new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .eq(device != null, SensorData::device, device) // 第一个参数为 false 时忽略该条件
        .ge(minimum != null, SensorData::temperature, minimum)
        .limit(100);
if (latestFirst) {
    wrapper.orderByTimeDesc();
}
List<SensorData> latest = template.list(wrapper);
```

只查询部分列时用 `select`，其余属性为 null：

```java
List<SensorData> partial = template.list(new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .select(SensorData::device, SensorData::temperature));
```

- 必须设置时间范围。
- 条件之间为 AND。标签和字段都支持 `eq`、`ne`、`in`；`gt`、`ge`、`lt`、`le`、`between`（包含两端）只支持数值字段，如 `.gt(SensorData::temperature, 30)`。
- 字段条件在聚合之前过滤原始数据，不能用来过滤聚合结果。没有该字段的数据不匹配任何条件，包括 `ne`。
- 字段的值会转换为属性的类型；整数属性遇到小数或超出范围的值时报错。浮点数有误差，应避免对其使用 `eq`、`ne`、`in`。
- 时序数据库通常不为字段建索引，只按字段过滤会扫描时间范围内的全部数据，应同时用标签缩小范围。
- 值为 null 或集合为空时报错，不会忽略该条件，以免漏传参数时查出全部数据。需要忽略时用第一个参数控制。条件为 false 时，值的表达式仍会先计算。
- 列也可以用字符串指定，如 `.eq("device", "d1")`。这里是列名而不是属性名，且只接受实体中声明的列，可以来自外部输入。
- 只能用方法引用（`SensorData::device`），不能写成 `x -> x.device()`。

### 聚合查询

结果用另一个类接收，它不需要 `@TsTable`。聚合方法的第一个参数是字段，第二个参数是接收结果的属性：

```java
public record HourlyStats(Instant time, String device, Double avgTemp, Long samples) {
}
```

```java
List<HourlyStats> stats = template.list(new TsQueryWrapper<>(SensorData.class)
        .range(lastDay)
        .avg(SensorData::temperature, HourlyStats::avgTemp)
        .count(SensorData::temperature, HourlyStats::samples)
        .groupBy(SensorData::device)
        .window(Duration.ofHours(1))
        .fill(Fill.NULL), HourlyStats.class);
```

聚合支持 `count`、`sum`、`avg`、`min`、`max`、`first`、`last`。结果类没有对应的属性时报错。

### 使用 TsQuery

```java
TsQuery hot = template.selectFrom(SensorData.class)     // 已设置表、数据库和全部列
        .range(lastDay)
        .where(FieldFilter.gt("temperature", 30))
        .build();
List<SensorData> hotData = template.query(hot, SensorData.class);
```

这里的条件使用列名，不检查字段类型。

### 返回 Map

列不固定，或不想为结果定义类时，用 `listMaps` 代替 `list`。聚合结果的列名用字符串指定：

```java
List<Map<String, Object>> hourly = template.listMaps(new TsQueryWrapper<>(SensorData.class)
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

### 删除数据

```java
template.client().delete(new DeleteRequest("sensor", lastDay, TagFilter.eq("device", "d1")));
```

## 批量写入

`BatchWriter` 在后台攒批写入：攒够 `batchSize` 个点，或最早的点等待超过 `flushInterval` 时写入一次。

```java
try (BatchWriter writer = BatchWriter.builder(client,
                failures -> failures.forEach(f -> System.err.println(f.point() + ": " + f.message())))
        .batchSize(1000)                                // 默认 1000
        .capacity(10_000)                               // 缓冲区最多容纳的点数，默认 10000
        .flushInterval(Duration.ofSeconds(1))           // 默认 1 秒
        .build()) {
    writer.add(point);
    writer.add(template.toPoint(new SensorData("d1", 21.5, true, now)));
    writer.flush();                                     // 需要时等待已加入的点处理完
}
```

- 线程安全，应长期复用一个实例，不要每次写入都创建。
- 缓冲区满时 `add` 会阻塞。`add` 和 `flush` 会抛出 `InterruptedException`。
- 失败的点只交给回调，不抛异常。回调在后台线程中执行，应尽快返回，其中不能调用 `flush`。
- 关闭时会写完缓冲中的点。应先关闭它，再关闭客户端。
- 缓冲只在内存中，进程崩溃会丢失未写入的点。

## 配置连接

| `TsdbConfig` 的配置 | 默认值 | 说明 |
|---|---|---|
| `driver` | | 必填，驱动名称或驱动类的完整类名，见[指定驱动](#指定驱动) |
| `url` | | 必填，服务地址，不带 `jdbc:` 前缀 |
| `username` / `password` | | 用户名和密码 |
| `token` | | 访问令牌，仅部分驱动支持 |
| `database` | | 默认数据库 |
| `connectTimeout` | 10 秒 | 连接超时 |
| `requestTimeout` | 30 秒 | 请求超时 |
| `maxPoolSize` | 8 | 每个连接池的最大连接数 |
| `property(name, value)` | | 驱动专有属性，见各驱动的 README |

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

`driver` 可以是驱动名称，也可以像 JDBC 那样写驱动类 `Driver` 的完整类名，不需要 `Class.forName`：

| 驱动 | 名称 | 完整类名 |
|---|---|---|
| IoTDB | `iotdb` | `com.trionesdev.tsdb.iotdb.Driver` |
| TDengine | `tdengine` | `com.trionesdev.tsdb.tdengine.Driver` |
| InfluxDB 3 | `influxdb3` | `com.trionesdev.tsdb.influxdb3.Driver` |

```java
TsdbConfig byClassName = TsdbConfig.builder()
        .driver("com.trionesdev.tsdb.iotdb.Driver")     // 等同于 .driver("iotdb")
        .url("127.0.0.1:6667")
        .build();
```

在 Spring Boot 中写法相同：

```yaml
triones:
  tsdb:
    driver: com.trionesdev.tsdb.iotdb.Driver
```

- 两种写法创建的客户端完全相同，都需要引入对应的驱动依赖。名称忽略大小写，完整类名区分大小写。
- 自己实现的驱动也可以用完整类名指定，该类须实现 `TsdbDriver`，并有 public 无参构造方法。
- 找不到驱动时抛出 `IllegalArgumentException`，信息中会列出可用的驱动名称。

通常用名称即可。名称依赖 `META-INF/services` 中的登记，打成单个 fat jar 时多个驱动的同名文件可能互相覆盖，导致找不到驱动；这时可改用完整类名，或在 maven-shade-plugin 中配置 `ServicesResourceTransformer`。

### 客户端选项

分批、重试和时间戳精度等行为用 `ClientOptions` 调整，默认每次请求最多 1000 个点，可重试的失败最多尝试 3 次：

```java
ClientOptions options = ClientOptions.DEFAULT
        .withMaxBatchSize(5000)
        .withRetryPolicy(new RetryPolicy(5, Duration.ofMillis(200), Duration.ofSeconds(5)))
        .withPrecisionLoss(PrecisionLoss.TRUNCATE);     // 截断过细的时间戳，而不是拒绝
TsdbClient tuned = TsdbClients.create(config, options);
```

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

1. 实现入口 `TsdbDriver` 和执行读写的 `TsdbExecutor`。执行器只负责翻译和传输；校验、分批、重试由 core 完成。
2. 在 `META-INF/services/com.trionesdev.tsdb.spi.TsdbDriver` 中登记；未登记的驱动只能用完整类名指定。
3. 继承 `tsdb-core` 测试包中的 `TsdbContract`，在真实数据库上检验约定，参考 `IotdbContractIT`。

## 构建与测试

```shell
mvn test
```

默认只运行不依赖数据库的测试，连接真实数据库的测试见各驱动的 README。
