package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.exception.TsdbWriteException;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteFailure;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 异步攒批写入：攒够 batchSize 个点，或最早的点等待超过 flushInterval 时，由后台线程写入。
 *
 * <p>线程安全。缓冲区满时 {@link #add} 阻塞，形成背压。缓冲只在内存中，进程崩溃会丢失未写入的点。
 * 关闭时会写完缓冲中的点，但不关闭传入的 {@link TsdbClient}，因此应先关闭本对象再关闭客户端。
 */
public final class BatchWriter implements AutoCloseable {
    private static final System.Logger LOGGER = System.getLogger(BatchWriter.class.getName());

    private final TsdbClient client;
    private final String database;
    private final int batchSize;
    private final int capacity;
    private final long flushIntervalNanos;
    private final Consumer<List<WriteFailure>> failureHandler;
    private final Thread worker;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition workAvailable = lock.newCondition();
    private final Condition spaceAvailable = lock.newCondition();
    private final Condition progress = lock.newCondition();
    // 以下字段由 lock 保护
    private final ArrayDeque<Entry> buffer = new ArrayDeque<>();
    private long added;
    private long completed;
    private long flushTarget;
    private boolean closed;

    private BatchWriter(Builder builder) {
        this.client = builder.client;
        this.database = builder.database;
        this.batchSize = builder.batchSize;
        this.capacity = builder.capacity;
        this.flushIntervalNanos = builder.flushInterval.toNanos();
        this.failureHandler = builder.failureHandler;
        this.worker = new Thread(this::runWorker, "tsdb-batch-writer");
        this.worker.setDaemon(true);
    }

    /**
     * @param failureHandler 接收最终写入失败的点，在后台线程中调用，应尽快返回；
     *                       失败下标相对于内部批次，请使用 {@link WriteFailure#point()}
     */
    public static Builder builder(TsdbClient client, Consumer<List<WriteFailure>> failureHandler) {
        return new Builder(client, failureHandler);
    }

    /**
     * 放入缓冲区，满时阻塞。
     *
     * @throws IllegalStateException 已关闭，或在失败回调中调用时缓冲区已满（等待会造成死锁）
     */
    public void add(Point point) throws InterruptedException {
        Objects.requireNonNull(point, "point");
        lock.lockInterruptibly();
        try {
            while (!closed && buffer.size() >= capacity) {
                if (Thread.currentThread() == worker) {
                    throw new IllegalStateException("Buffer is full");
                }
                spaceAvailable.await();
            }
            if (closed) {
                throw new IllegalStateException("BatchWriter is closed");
            }
            buffer.add(new Entry(point, System.nanoTime()));
            added++;
            if (buffer.size() == 1 || buffer.size() >= batchSize) {
                workAvailable.signal();
            }
        } finally {
            lock.unlock();
        }
    }

    /** 等待调用前已加入的点处理完毕（成功，或已交给失败回调）。不能在失败回调中调用。 */
    public void flush() throws InterruptedException {
        if (Thread.currentThread() == worker) {
            throw new IllegalStateException("flush() must not be called from the failure handler");
        }
        lock.lockInterruptibly();
        try {
            long target = added;
            flushTarget = Math.max(flushTarget, target);
            workAvailable.signal();
            while (completed < target) {
                progress.await();
            }
        } finally {
            lock.unlock();
        }
    }

    /** 停止接收新的点，并等待缓冲写完。等待时若被中断则提前返回，后台线程会继续写完。 */
    @Override
    public void close() {
        lock.lock();
        try {
            closed = true;
            workAvailable.signal();
            spaceAvailable.signalAll();
        } finally {
            lock.unlock();
        }
        if (Thread.currentThread() != worker) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runWorker() {
        List<Point> batch;
        while (!(batch = nextBatch()).isEmpty()) {
            try {
                writeBatch(batch);
            } catch (Throwable e) {
                // 后台线程一旦退出，add 和 flush 会永久阻塞，因此回调的异常只记录
                LOGGER.log(System.Logger.Level.ERROR, "Batch failure handler threw an exception", e);
            } finally {
                lock.lock();
                try {
                    completed += batch.size();
                    progress.signalAll();
                } finally {
                    lock.unlock();
                }
            }
        }
    }

    /** 等待并取出下一批；返回空列表表示已关闭且缓冲已清空。 */
    private List<Point> nextBatch() {
        lock.lock();
        try {
            while (!closed && buffer.size() < batchSize && completed >= flushTarget) {
                if (buffer.isEmpty()) {
                    workAvailable.awaitUninterruptibly();
                    continue;
                }
                long remaining = flushIntervalNanos - (System.nanoTime() - buffer.peek().addedAt());
                if (remaining <= 0) {
                    break;
                }
                try {
                    workAvailable.awaitNanos(remaining);
                } catch (InterruptedException e) {
                    // 只通过 close() 停止；忽略中断，以免丢弃缓冲中的点
                }
            }
            List<Point> batch = new ArrayList<>(Math.min(batchSize, buffer.size()));
            while (batch.size() < batchSize && !buffer.isEmpty()) {
                batch.add(buffer.poll().point());
            }
            spaceAvailable.signalAll();
            return batch;
        } finally {
            lock.unlock();
        }
    }

    private void writeBatch(List<Point> batch) {
        List<WriteFailure> failures;
        try {
            failures = client.write(database, batch).failures();
        } catch (TsdbWriteException e) {
            failures = e.getResult().failures();
        } catch (Throwable e) {
            List<WriteFailure> all = new ArrayList<>(batch.size());
            for (int i = 0; i < batch.size(); i++) {
                all.add(new WriteFailure(i, batch.get(i), e.toString(), false));
            }
            failures = all;
        }
        if (!failures.isEmpty()) {
            failureHandler.accept(failures);
        }
    }

    private record Entry(Point point, long addedAt) {
    }

    public static final class Builder {
        private final TsdbClient client;
        private final Consumer<List<WriteFailure>> failureHandler;
        private String database;
        private int batchSize = 1000;
        private int capacity = 10_000;
        private Duration flushInterval = Duration.ofSeconds(1);

        private Builder(TsdbClient client, Consumer<List<WriteFailure>> failureHandler) {
            this.client = Objects.requireNonNull(client, "client");
            this.failureHandler = Objects.requireNonNull(failureHandler, "failureHandler");
        }

        /** 目标数据库，默认使用客户端的默认数据库。 */
        public Builder database(String database) {
            this.database = database;
            return this;
        }

        public Builder batchSize(int batchSize) {
            this.batchSize = batchSize;
            return this;
        }

        /** 缓冲区最多容纳的点数，不能小于 batchSize。 */
        public Builder capacity(int capacity) {
            this.capacity = capacity;
            return this;
        }

        public Builder flushInterval(Duration flushInterval) {
            this.flushInterval = flushInterval;
            return this;
        }

        public BatchWriter build() {
            if (batchSize < 1 || capacity < batchSize || flushInterval.isZero() || flushInterval.isNegative()) {
                throw new IllegalArgumentException("Require 1 <= batchSize <= capacity and a positive flushInterval");
            }
            BatchWriter writer = new BatchWriter(this);
            writer.worker.start();
            return writer;
        }
    }
}
