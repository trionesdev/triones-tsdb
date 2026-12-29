package com.trionesdev.tsdb.api.model;

import java.util.Objects;

/**
 * 单个点的写入失败信息。
 *
 * @param index     该点在本次写入列表中的下标
 * @param retryable 稍后重试是否可能成功
 */
public record WriteFailure(int index, Point point, String message, boolean retryable) {
    public WriteFailure {
        Objects.requireNonNull(point, "point");
    }
}
