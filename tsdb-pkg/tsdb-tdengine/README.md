# tsdb-tdengine

[tsdb](../../README.md) 的 TDengine 3.x 驱动，通过 taosAdapter 的 WebSocket 连接，不需要安装 TDengine 本地客户端。客户端版本为 `taos-jdbcdriver 3.10.1`。

## 使用

```xml
<dependency>
    <groupId>com.trionesdev.tsdb</groupId>
    <artifactId>tsdb-tdengine</artifactId>
    <version>1.0-SNAPSHOT</version>
</dependency>
```

写入前必须先建表，且至少有一个标签：

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("tdengine")
        .url("127.0.0.1:6041")
        .username(System.getenv("TDENGINE_USERNAME"))
        .password(System.getenv("TDENGINE_PASSWORD"))
        .database("factory")
        .property("string.length", "128")
        .build());
client.schema().createDatabase("factory");
client.schema().createTable("factory", new TableSchema("sensor",
        List.of("device"),
        Map.of("temperature", DataType.DOUBLE)));
```

读写方法见[根目录 README](../../README.md)。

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
