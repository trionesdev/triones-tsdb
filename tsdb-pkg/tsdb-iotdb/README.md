# tsdb-iotdb

[tsdb](../../README.md) 的 Apache IoTDB 驱动，使用 2.x 的**表模型**，不支持树模型。客户端版本为 `iotdb-session 2.0.12`。

## 使用

```xml
<dependency>
    <groupId>com.trionesdev.tsdb</groupId>
    <artifactId>tsdb-iotdb</artifactId>
    <version>1.0-SNAPSHOT</version>
</dependency>
```

```java
TsdbClient client = TsdbClients.create(TsdbConfig.builder()
        .driver("iotdb")
        .url("127.0.0.1:6667")
        .username(System.getenv("IOTDB_USERNAME"))
        .password(System.getenv("IOTDB_PASSWORD"))
        .database("factory")
        .maxPoolSize(16)
        .build());
client.schema().createDatabase("factory");
```

读写方法见[根目录 README](../../README.md)。

## 配置

`url` 为 `host:port`，多个节点用逗号分隔。用用户名和密码认证，不支持 `token`。

每个数据库使用一个会话池，`maxPoolSize` 是每个池的上限。访问的数据库很多时，总会话数最多约为“数据库数 × `maxPoolSize`”，应相应调小。池满时最多等待 `requestTimeout`。

专有属性也可以写在 URL 中，如 `127.0.0.1:6667?cluster.discovery=true`；多个节点时写在最后一个节点之后。只支持下表中的属性：

| 专有属性 | 默认值 | 说明 |
|---|---|---|
| `cluster.discovery` | `false` | 是否改用服务端上报的节点地址 |

`cluster.discovery` 开启后可自动发现节点，并把写入直接发往数据所在节点，但上报的地址必须能从客户端直接访问。经公网、NAT 或 Docker 访问时通常不满足，会导致断线后无法重连，应保持关闭。

## 行为说明

- **自动建表**：写入时表或列不存在会自动创建，但数据库须先创建。
- **字段类型**：与已有列类型冲突的点会写入失败，同批中表和列类型都相同的点会一起失败。
- **时间精度**：由集群配置决定，驱动自动读取。
- **表结构**：`describeTable` 忽略 ATTRIBUTE 列，遇到接口无法表示的字段类型时抛出异常。
- **断线**：自动重连。官方客户端的查询固定重试 10 次，网络无响应（而非拒绝连接）时，查询可能要等数分钟才失败。
- **底层对象**：`client.unwrap(ITableSessionPool.class)` 返回未绑定数据库的会话池。

## 在真实数据库上测试

设置以下环境变量后测试才会启用，在仓库根目录运行（PowerShell）：

```powershell
$env:IOTDB_TEST_URL = "127.0.0.1:6667"
$env:IOTDB_TEST_USERNAME = "<用户名>"
$env:IOTDB_TEST_PASSWORD = "<密码>"
mvn test -pl tsdb-pkg/tsdb-iotdb -am "-Dtest=Iotdb*IT" "-Dsurefire.failIfNoSpecifiedTests=false"
```

测试只使用自己新建的 `tsdb_it_` 开头的随机名数据库，结束后删除，账号需要有建库和删库权限。

尚未验证：多节点集群与 `cluster.discovery=true`、微秒和纳秒精度。
