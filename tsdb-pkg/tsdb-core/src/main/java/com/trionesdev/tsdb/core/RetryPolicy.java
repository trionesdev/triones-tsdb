package com.trionesdev.tsdb.core;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 指数退避重试策略，只对标记为 retryable 的失败生效。
 *
 * @param maxAttempts 总尝试次数，含首次；1 表示不重试
 */
public record RetryPolicy(int maxAttempts, Duration initialBackoff, Duration maxBackoff) {
    public static final RetryPolicy DEFAULT = new RetryPolicy(3, Duration.ofMillis(200), Duration.ofSeconds(5));
    public static final RetryPolicy NONE = new RetryPolicy(1, Duration.ZERO, Duration.ZERO);

    public RetryPolicy {
        if (maxAttempts < 1 || initialBackoff.isNegative() || maxBackoff.compareTo(initialBackoff) < 0) {
            throw new IllegalArgumentException("Invalid retry policy");
        }
    }

    /**
     * 第 attempt 次尝试失败后等待。
     *
     * @return 是否可以再次尝试；次数用尽或线程被中断时返回 false（保留中断标志）
     */
    boolean awaitNext(int attempt) {
        if (attempt >= maxAttempts) {
            return false;
        }
        long ceiling = initialBackoff.toMillis();
        for (int i = 1; i < attempt && ceiling < maxBackoff.toMillis(); i++) {
            ceiling *= 2;
        }
        ceiling = Math.min(ceiling, maxBackoff.toMillis());
        try {
            // 在 [ceiling/2, ceiling] 内随机，避免多个客户端同时重试
            Thread.sleep(ThreadLocalRandom.current().nextLong(ceiling / 2, ceiling + 1));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
