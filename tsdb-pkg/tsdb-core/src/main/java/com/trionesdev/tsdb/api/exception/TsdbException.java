package com.trionesdev.tsdb.api.exception;

/**
 * 时序数据库操作的统一异常。驱动负责把原生异常转换为该类型，并标明是否值得重试。
 */
public class TsdbException extends RuntimeException {
    private final boolean retryable;

    public TsdbException(String message) {
        this(message, null, false);
    }

    public TsdbException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public TsdbException(String message, Throwable cause, boolean retryable) {
        super(message, cause);
        this.retryable = retryable;
    }

    /** 是否为瞬时故障（网络抖动、限流、超时等），重试可能成功。 */
    public boolean isRetryable() {
        return retryable;
    }
}
