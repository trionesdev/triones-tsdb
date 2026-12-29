package com.trionesdev.tsdb.api;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 拆出 URL 中 {@code ?} 之后的参数，形如 {@code host:port?a=1&b=2}。
 *
 * @param address    {@code ?} 之前的部分
 * @param parameters 已做百分号解码
 */
record UrlParameters(String address, Map<String, String> parameters) {
    /** 通用配置有专门的设置方法。放在 URL 中会被当作专有属性而不起作用，因此拒绝。键忽略大小写和连字符。 */
    private static final Map<String, String> COMMON_SETTINGS = Map.of(
            "user", "username", "username", "username", "password", "password", "token", "token",
            "database", "database", "connecttimeout", "connectTimeout", "requesttimeout", "requestTimeout",
            "maxpoolsize", "maxPoolSize");

    /** 错误信息中只出现参数名，不出现可能敏感的值。 */
    static UrlParameters parse(String url) {
        int mark = url.indexOf('?');
        if (mark < 0) {
            return new UrlParameters(url, Map.of());
        }
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : url.substring(mark + 1).split("&")) {
            if (pair.isBlank()) {
                continue;
            }
            int equals = pair.indexOf('=');
            if (equals < 0) {
                throw new IllegalArgumentException("URL parameters must have the form name=value");
            }
            String name = decode(pair.substring(0, equals)).strip();
            if (name.isEmpty()) {
                throw new IllegalArgumentException("URL parameter without a name");
            }
            String setting = COMMON_SETTINGS.get(name.toLowerCase(Locale.ROOT).replace("-", ""));
            if (setting != null) {
                throw new IllegalArgumentException("Set '" + setting + "' in the configuration instead of the URL");
            }
            if (parameters.putIfAbsent(name, decode(pair.substring(equals + 1))) != null) {
                throw new IllegalArgumentException("Duplicate URL parameter: " + name);
            }
        }
        return new UrlParameters(url.substring(0, mark), parameters);
    }

    /** 加号保持原样，否则 timezone=UTC+8 之类的值会被改成空格。 */
    private static String decode(String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid percent-encoding in URL parameters");
        }
    }
}
