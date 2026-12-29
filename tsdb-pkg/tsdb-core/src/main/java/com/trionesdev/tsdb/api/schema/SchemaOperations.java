package com.trionesdev.tsdb.api.schema;

import java.util.List;
import java.util.Optional;

/** 元数据操作。所有方法都要求显式指定数据库。 */
public interface SchemaOperations {
    /** 创建数据库，已存在时不做任何事。 */
    void createDatabase(String database);

    /** 建表，已存在时不做任何事（不比较结构）。需要 {@code TABLE_DDL} 能力。 */
    void createTable(String database, TableSchema schema);

    /** 删除表及其全部数据，不存在时不做任何事。需要 {@code TABLE_DDL} 能力。 */
    void dropTable(String database, String table);

    List<String> listTables(String database);

    Optional<TableSchema> describeTable(String database, String table);
}
