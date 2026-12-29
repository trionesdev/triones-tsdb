package com.trionesdev.tsdb.mapping;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 指定字段的列名。未加注解的属性默认就是字段，因此只在列名与属性名不同时需要。 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface TsField {
    /** 列名。 */
    String value();
}
