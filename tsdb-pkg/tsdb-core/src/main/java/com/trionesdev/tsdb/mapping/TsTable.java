package com.trionesdev.tsdb.mapping;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明可写入的实体，支持普通类和 record。规则见 {@link TsdbTemplate}。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface TsTable {
    /** 表名。 */
    String value();

    /** 数据库名，默认使用客户端的默认数据库。 */
    String database() default "";
}
