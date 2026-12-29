package com.trionesdev.tsdb.api.model;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 写入结果。写入可能部分成功，调用方应检查 {@link #isSuccess()}。
 *
 * @param total    提交的点数
 * @param failures 失败的点，每个下标最多出现一次
 */
public record WriteResult(int total, List<WriteFailure> failures) {
    public WriteResult {
        failures = List.copyOf(failures);
        Set<Integer> seen = new HashSet<>();
        for (WriteFailure failure : failures) {
            if (failure.index() < 0 || failure.index() >= total || !seen.add(failure.index())) {
                throw new IllegalArgumentException("Invalid or duplicate failure index: " + failure.index());
            }
        }
    }

    public static WriteResult success(int total) {
        return new WriteResult(total, List.of());
    }

    public boolean isSuccess() {
        return failures.isEmpty();
    }

    public int successCount() {
        return total - failures.size();
    }
}
