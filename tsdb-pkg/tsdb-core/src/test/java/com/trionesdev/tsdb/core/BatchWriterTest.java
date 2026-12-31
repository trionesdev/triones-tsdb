package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BatchWriterTest {
    private static final Duration NEVER = Duration.ofHours(1);

    private final FakeExecutor executor = new FakeExecutor();
    private final TsdbClient client = TsdbClients.create(executor,
            TsdbConfig.builder().driver("fake").url("fake").database("iot").build(),
            ClientOptions.DEFAULT.withRetryPolicy(RetryPolicy.NONE));
    private final List<WriteFailure> failures = Collections.synchronizedList(new ArrayList<>());

    private static Point point(int i) {
        return Point.builder("sensor").field("v", i).timestamp(Instant.ofEpochSecond(i)).build();
    }

    private int written() {
        synchronized (executor.writes) {
            return executor.writes.stream().mapToInt(List::size).sum();
        }
    }

    @Test
    void writesWhenBatchIsFull() throws Exception {
        CountDownLatch written = new CountDownLatch(1);
        executor.onWrite = batch -> {
            written.countDown();
            return WriteResult.success(batch.size());
        };
        try (BatchWriter writer = BatchWriter.builder(client, failures::addAll)
                .batchSize(2).flushInterval(NEVER).build()) {
            writer.add(point(0));
            assertFalse(written.await(100, TimeUnit.MILLISECONDS));
            writer.add(point(1));
            assertTrue(written.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void writesPartialBatchAfterInterval() throws Exception {
        CountDownLatch written = new CountDownLatch(1);
        executor.onWrite = batch -> {
            written.countDown();
            return WriteResult.success(batch.size());
        };
        try (BatchWriter writer = BatchWriter.builder(client, failures::addAll)
                .flushInterval(Duration.ofMillis(50)).build()) {
            writer.add(point(0));
            assertTrue(written.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void flushAndCloseDrainTheBuffer() throws Exception {
        BatchWriter writer = BatchWriter.builder(client, failures::addAll).batchSize(2).flushInterval(NEVER).build();
        for (int i = 0; i < 5; i++) {
            writer.add(point(i));
        }
        writer.flush();
        assertEquals(5, written());
        writer.add(point(5));
        writer.close();
        assertEquals(6, written());
        assertThrows(IllegalStateException.class, () -> writer.add(point(6)));
    }

    @Test
    void survivesWriteAndHandlerFailures() throws Exception {
        executor.onWrite = batch -> {
            throw new TsdbException("down", null, true);
        };
        try (BatchWriter writer = BatchWriter.builder(client, failed -> {
            failures.addAll(failed);
            throw new IllegalStateException("handler bug");
        }).batchSize(2).flushInterval(NEVER).build()) {
            for (int i = 0; i < 3; i++) {
                writer.add(point(i));
            }
            writer.flush();
            assertEquals(List.of(point(0), point(1), point(2)),
                    failures.stream().map(WriteFailure::point).toList());
        }
    }

    @Test
    void concurrentProducersLoseNothingUnderBackpressure() throws Exception {
        int producers = 8;
        int perProducer = 2000;
        List<Thread> threads = new ArrayList<>();
        try (BatchWriter writer = BatchWriter.builder(client, failures::addAll)
                .batchSize(7).capacity(20).flushInterval(NEVER).build()) {
            for (int p = 0; p < producers; p++) {
                int base = p * perProducer;
                Thread thread = new Thread(() -> {
                    try {
                        for (int i = 0; i < perProducer; i++) {
                            writer.add(point(base + i));
                        }
                        writer.flush();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
        }
        assertEquals(producers * perProducer, written());
        assertEquals(producers * perProducer, executor.writes.stream().flatMap(List::stream).distinct().count());
        assertTrue(failures.isEmpty());
    }
}
