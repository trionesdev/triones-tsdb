package com.trionesdev.tsdb.influxdb3;

import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;

import java.util.Locale;

/** 把点转换为行协议，时间戳为纳秒。 */
final class LineProtocol {
    private LineProtocol() {
    }

    /** @throws IllegalArgumentException 含有行协议无法表示的内容 */
    static String line(Point point) {
        StringBuilder line = new StringBuilder(name(point.table()));
        point.tags().forEach((name, value) -> {
            // 服务端不允许标签值以反斜杠结尾
            if (hasLineBreakOrTab(value) || value.endsWith("\\")) {
                throw new IllegalArgumentException("InfluxDB does not support line breaks, tabs"
                        + " or a trailing backslash in tag values: tag '" + name + "'");
            }
            line.append(',').append(name(name)).append('=').append(escape(value));
        });
        char separator = ' ';
        for (var field : point.fields().entrySet()) {
            line.append(separator).append(name(field.getKey())).append('=').append(value(field.getValue()));
            separator = ',';
        }
        return line.append(' ').append(TimePrecision.NANOSECONDS.toEpoch(point.timestamp())).toString();
    }

    /** InfluxDB 区分大小写，因此统一转为小写。 */
    static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /** 标识符已由 core 校验，但其格式可由用户放宽。行首的 # 表示注释。 */
    private static String name(String name) {
        if (hasLineBreakOrTab(name) || name.startsWith("#") || name.endsWith("\\")) {
            throw new IllegalArgumentException("Name not supported by InfluxDB: " + name);
        }
        return escape(lower(name));
    }

    private static boolean hasLineBreakOrTab(String text) {
        return text.indexOf('\n') >= 0 || text.indexOf('\t') >= 0;
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace(",", "\\,").replace("=", "\\=").replace(" ", "\\ ");
    }

    private static String value(Object value) {
        if (value instanceof String text) {
            return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
        }
        if (value instanceof Integer || value instanceof Long) {
            return value + "i";
        }
        // 字段以 DOUBLE 存储，写出 FLOAT 的精确值，读取后转换回 FLOAT 不变
        return value instanceof Float number ? String.valueOf(number.doubleValue()) : String.valueOf(value);
    }
}
