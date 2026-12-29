package com.trionesdev.tsdb.mapping;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明属性对应的列。未加此注解的属性默认是同名字段，名为 time 的属性默认是时间戳。
 * {@link #tag}、{@link #timestamp}、{@link #ignore} 最多设置一个，都不设置时为字段。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface TsColumn {
    /** 列名，默认与属性名相同。时间戳的列名固定，不能设置。 */
    String name() default "";

    /** 是否为标签。支持 String、枚举、整数和 Boolean，均以字符串存储；值为 null 时不写入该标签。 */
    boolean tag() default false;

    /** 是否为时间戳，每个实体有且只有一个。支持 Instant、java.util.Date 和毫秒时间戳 long。 */
    boolean timestamp() default false;

    /** 是否不参与映射。普通类也可以使用 {@code transient} 关键字。 */
    boolean ignore() default false;
}
