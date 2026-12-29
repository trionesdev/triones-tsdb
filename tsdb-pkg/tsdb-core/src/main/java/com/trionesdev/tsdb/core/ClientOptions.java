package com.trionesdev.tsdb.core;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 与具体数据库无关的客户端行为。用 {@link #DEFAULT} 加 with 方法定制。
 *
 * @param maxBatchSize      单次请求的最大点数，超过时自动拆分
 * @param identifierPattern 表名、标签名、字段名须完整匹配的格式
 * @param databasePattern   数据库名须完整匹配的格式
 */
public record ClientOptions(int maxBatchSize, RetryPolicy retryPolicy, PrecisionLoss precisionLoss,
                            Pattern identifierPattern, Pattern databasePattern) {
    public static final ClientOptions DEFAULT = new ClientOptions(1000, RetryPolicy.DEFAULT, PrecisionLoss.REJECT,
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}"), Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}"));

    public ClientOptions {
        if (maxBatchSize < 1) {
            throw new IllegalArgumentException("maxBatchSize must be positive");
        }
        Objects.requireNonNull(retryPolicy, "retryPolicy");
        Objects.requireNonNull(precisionLoss, "precisionLoss");
        Objects.requireNonNull(identifierPattern, "identifierPattern");
        Objects.requireNonNull(databasePattern, "databasePattern");
    }

    public ClientOptions withMaxBatchSize(int value) {
        return new ClientOptions(value, retryPolicy, precisionLoss, identifierPattern, databasePattern);
    }

    public ClientOptions withRetryPolicy(RetryPolicy value) {
        return new ClientOptions(maxBatchSize, value, precisionLoss, identifierPattern, databasePattern);
    }

    public ClientOptions withPrecisionLoss(PrecisionLoss value) {
        return new ClientOptions(maxBatchSize, retryPolicy, value, identifierPattern, databasePattern);
    }

    public ClientOptions withIdentifierPattern(Pattern value) {
        return new ClientOptions(maxBatchSize, retryPolicy, precisionLoss, value, databasePattern);
    }

    public ClientOptions withDatabasePattern(Pattern value) {
        return new ClientOptions(maxBatchSize, retryPolicy, precisionLoss, identifierPattern, value);
    }
}
