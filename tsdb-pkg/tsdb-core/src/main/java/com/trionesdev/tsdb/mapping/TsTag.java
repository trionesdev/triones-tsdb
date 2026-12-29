package com.trionesdev.tsdb.mapping;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明标签。支持 String、枚举、整数和 Boolean，均以字符串存储；值为 null 时不写入该标签。 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface TsTag {
    /** 列名，默认与属性名相同。 */
    String value() default "";
}
