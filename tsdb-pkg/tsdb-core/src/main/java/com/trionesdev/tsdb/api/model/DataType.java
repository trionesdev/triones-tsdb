package com.trionesdev.tsdb.api.model;

import java.math.BigDecimal;

/** 各数据库都能表达的字段类型。 */
public enum DataType {
    BOOLEAN, INT32, INT64, FLOAT, DOUBLE, STRING;

    /**
     * 返回字段值对应的类型。
     *
     * @throws IllegalArgumentException 值为 null 或类型不受支持
     */
    public static DataType of(Object value) {
        if (value instanceof Boolean) return BOOLEAN;
        if (value instanceof Integer) return INT32;
        if (value instanceof Long) return INT64;
        if (value instanceof Float) return FLOAT;
        if (value instanceof Double) return DOUBLE;
        if (value instanceof String) return STRING;
        throw new IllegalArgumentException("Unsupported field type: "
                + (value == null ? "null" : value.getClass().getName()));
    }

    /**
     * 校验字段值，并把 Byte、Short 转为 Integer。
     *
     * @throws IllegalArgumentException 值为 null、类型不受支持或不是有限的浮点数
     */
    public static Object normalize(String field, Object value) {
        Object result = value instanceof Byte || value instanceof Short ? ((Number) value).intValue() : value;
        try {
            of(result);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Field '" + field + "': " + e.getMessage(), e);
        }
        if ((result instanceof Double d && !Double.isFinite(d)) || (result instanceof Float f && !Float.isFinite(f))) {
            throw new IllegalArgumentException("Field '" + field + "' must be a finite number");
        }
        return result;
    }

    /**
     * 把字段值转换为本类型。
     *
     * <ul>
     *   <li>数值类型接受任意 {@link Number} 和数字字符串。转为整数时不能有小数部分或超出范围，转为浮点数时可能损失精度。</li>
     *   <li>BOOLEAN 接受布尔值和字符串 true、false（忽略大小写）。</li>
     *   <li>STRING 接受字符串、数值和布尔值。</li>
     * </ul>
     *
     * @throws IllegalArgumentException 值为 null 或不能转换
     */
    public Object convert(String field, Object value) {
        Object result;
        try {
            result = switch (this) {
                case BOOLEAN -> toBoolean(value);
                case INT32 -> toDecimal(value).intValueExact();
                case INT64 -> toDecimal(value).longValueExact();
                case FLOAT -> toNumber(value).floatValue();
                case DOUBLE -> toNumber(value).doubleValue();
                case STRING -> toText(value);
            };
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new IllegalArgumentException("Field '" + field + "': cannot convert "
                    + (value == null ? "null" : value.getClass().getSimpleName() + " '" + value + "'") + " to " + this, e);
        }
        return normalize(field, result);
    }

    private static Boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value instanceof String text && text.equalsIgnoreCase("true")) return true;
        if (value instanceof String text && text.equalsIgnoreCase("false")) return false;
        throw new IllegalArgumentException("Not a boolean");
    }

    private static Number toNumber(Object value) {
        return value instanceof Number number ? number : toDecimal(value);
    }

    private static BigDecimal toDecimal(Object value) {
        if (value instanceof Number || value instanceof String) {
            return new BigDecimal(value.toString());
        }
        throw new IllegalArgumentException("Not a number");
    }

    private static String toText(Object value) {
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        throw new IllegalArgumentException("Not a string, number or boolean");
    }
}
