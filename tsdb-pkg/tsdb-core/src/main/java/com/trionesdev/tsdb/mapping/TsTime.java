package com.trionesdev.tsdb.mapping;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明时间戳，每个实体有且只有一个。支持 Instant、java.util.Date 和毫秒时间戳 long。名为 time 的属性可省略此注解。 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface TsTime {
}
