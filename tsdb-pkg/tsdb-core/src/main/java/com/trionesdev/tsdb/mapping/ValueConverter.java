package com.trionesdev.tsdb.mapping;

import com.trionesdev.tsdb.api.model.DataType;

import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Set;

/** 实体属性与数据库值之间的转换。不能精确表示的整数转换一律报错，而不是截断。 */
final class ValueConverter {
    private static final Map<Class<?>, Class<?>> WRAPPERS = Map.of(
            boolean.class, Boolean.class, byte.class, Byte.class, short.class, Short.class, int.class, Integer.class,
            long.class, Long.class, float.class, Float.class, double.class, Double.class, char.class, Character.class);
    private static final Map<Class<?>, DataType> FIELD_TYPES = Map.of(
            Boolean.class, DataType.BOOLEAN, Byte.class, DataType.INT32, Short.class, DataType.INT32,
            Integer.class, DataType.INT32, Long.class, DataType.INT64, Float.class, DataType.FLOAT,
            Double.class, DataType.DOUBLE, String.class, DataType.STRING);
    private static final Set<Class<?>> TAG_TYPES = Set.of(
            String.class, Boolean.class, Byte.class, Short.class, Integer.class, Long.class);

    private ValueConverter() {
    }

    static Class<?> wrap(Class<?> type) {
        return WRAPPERS.getOrDefault(type, type);
    }

    /** @return 不支持作为字段时返回 null */
    static DataType fieldType(Class<?> type) {
        return type.isEnum() ? DataType.STRING : FIELD_TYPES.get(wrap(type));
    }

    static boolean isTagType(Class<?> type) {
        return type.isEnum() || TAG_TYPES.contains(wrap(type));
    }

    static boolean isTimeType(Class<?> type) {
        return type == Instant.class || type == Date.class || wrap(type) == Long.class;
    }

    static Object toField(Object value) {
        return value instanceof Enum<?> constant ? constant.name() : value;
    }

    static String toTag(Object value) {
        return String.valueOf(toField(value));
    }

    static Instant toInstant(Object value) {
        if (value instanceof Date date) return Instant.ofEpochMilli(date.getTime());
        if (value instanceof Long millis) return Instant.ofEpochMilli(millis);
        return (Instant) value;
    }

    /** @param value 不为 null */
    static Object fromDatabase(Object value, Class<?> propertyType) {
        Class<?> type = wrap(propertyType);
        if (type.isInstance(value)) {
            return value;
        }
        if (value instanceof Number number) {
            if (type == Double.class) return number.doubleValue();
            if (type == Float.class) return number.floatValue();
            if (type == Long.class) return exactLong(number);
            if (type == Integer.class) return (int) inRange(number, Integer.MIN_VALUE, Integer.MAX_VALUE);
            if (type == Short.class) return (short) inRange(number, Short.MIN_VALUE, Short.MAX_VALUE);
            if (type == Byte.class) return (byte) inRange(number, Byte.MIN_VALUE, Byte.MAX_VALUE);
        }
        if (value instanceof Instant instant) {
            if (type == Date.class) return new Date(instant.toEpochMilli());
            if (type == Long.class) return instant.toEpochMilli();
        }
        if (value instanceof String text) {
            if (type.isEnum()) return enumConstant(type, text);
            if (type == Long.class) return Long.valueOf(text);
            if (type == Integer.class) return Integer.valueOf(text);
            if (type == Short.class) return Short.valueOf(text);
            if (type == Byte.class) return Byte.valueOf(text);
            if (type == Boolean.class && text.equalsIgnoreCase("true")) return true;
            if (type == Boolean.class && text.equalsIgnoreCase("false")) return false;
        }
        throw new IllegalArgumentException("cannot convert " + value.getClass().getSimpleName()
                + " to " + propertyType.getSimpleName());
    }

    private static long inRange(Number number, long min, long max) {
        long value = exactLong(number);
        if (value < min || value > max) {
            throw new IllegalArgumentException(number + " is out of range");
        }
        return value;
    }

    /** 聚合结果的类型因数据库而异，例如整数求和可能返回 Double，只要数值是整数就接受。 */
    private static long exactLong(Number number) {
        if (number instanceof Double || number instanceof Float) {
            double value = number.doubleValue();
            if (value != Math.rint(value) || value < -0x1p63 || value >= 0x1p63) {
                throw new IllegalArgumentException(number + " is not an integer, use a floating-point property");
            }
        }
        return number.longValue();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumConstant(Class<?> type, String name) {
        return Enum.valueOf((Class) type, name);
    }
}
