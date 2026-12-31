package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;
import com.trionesdev.tsdb.api.exception.TsdbWriteException;
import com.trionesdev.tsdb.api.exception.UnsupportedCapabilityException;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteFailure;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.TimeRange;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.spi.TsdbExecutor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** 在驱动之上统一实现校验、分批、重试和能力检查。 */
final class DefaultTsdbClient implements TsdbClient {
    private final TsdbExecutor executor;
    private final TsdbConfig config;
    private final ClientOptions options;
    private final Validator validator;
    private final Set<Capability> capabilities;
    private final SchemaOperations schema = new GuardedSchema();
    private final AtomicBoolean closed = new AtomicBoolean();

    DefaultTsdbClient(TsdbExecutor executor, TsdbConfig config, ClientOptions options) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.config = Objects.requireNonNull(config, "config");
        this.options = Objects.requireNonNull(options, "options");
        this.validator = new Validator(options);
        this.capabilities = Set.copyOf(executor.capabilities());
    }

    @Override
    public WriteResult write(String database, List<Point> points) {
        ensureOpen();
        String target = resolveDatabase(database);
        if (points.isEmpty()) {
            return WriteResult.success(0);
        }
        TimePrecision precision = withRetry(() -> executor.timePrecision(target));

        List<WriteFailure> failures = new ArrayList<>();
        List<Pending> valid = new ArrayList<>(points.size());
        for (int i = 0; i < points.size(); i++) {
            Point point = Objects.requireNonNull(points.get(i), "point");
            try {
                valid.add(new Pending(i, validator.point(point, precision)));
            } catch (IllegalArgumentException e) {
                failures.add(new WriteFailure(i, point, e.getMessage(), false));
            }
        }

        for (int from = 0; from < valid.size(); from += options.maxBatchSize()) {
            int to = Math.min(from + options.maxBatchSize(), valid.size());
            List<Pending> unwritten = new ArrayList<>(valid.subList(from, to));
            try {
                writeBatch(target, unwritten, failures);
            } catch (TsdbException e) {
                // 整批失败通常意味着数据库不可用，不再尝试后续批次
                unwritten.addAll(valid.subList(to, valid.size()));
                unwritten.forEach(p -> failures.add(p.failure(e.getMessage(), e.isRetryable())));
                throw new TsdbWriteException(result(points.size(), failures), e);
            }
        }
        return result(points.size(), failures);
    }

    /** 写入一批并重试。抛出异常时，pending 中为尚未写入的点。 */
    private void writeBatch(String database, List<Pending> pending, List<WriteFailure> failures) {
        for (int attempt = 1; ; attempt++) {
            List<WriteFailure> rejected;
            try {
                List<Point> batch = pending.stream().map(Pending::point).toList();
                rejected = executor.write(database, batch).failures();
                if (rejected.stream().anyMatch(f -> f.index() >= batch.size())) {
                    throw new TsdbException("Driver reported a failure index outside the batch");
                }
            } catch (RuntimeException e) {
                TsdbException failure = translate(e);
                if (failure.isRetryable() && options.retryPolicy().awaitNext(attempt)) {
                    continue;
                }
                throw failure;
            }

            List<WriteFailure> transientFailures = rejected.stream().filter(WriteFailure::retryable).toList();
            rejected.stream().filter(f -> !f.retryable())
                    .forEach(f -> failures.add(pending.get(f.index()).failure(f.message(), false)));
            List<Pending> next = new ArrayList<>(
                    transientFailures.stream().map(f -> pending.get(f.index())).toList());
            if (next.isEmpty()) {
                return;
            }
            if (!options.retryPolicy().awaitNext(attempt)) {
                transientFailures.forEach(f -> failures.add(pending.get(f.index()).failure(f.message(), true)));
                return;
            }
            pending.clear();
            pending.addAll(next);
        }
    }

    private static WriteResult result(int total, List<WriteFailure> failures) {
        failures.sort(Comparator.comparingInt(WriteFailure::index));
        return new WriteResult(total, failures);
    }

    @Override
    public QueryResult query(TsQuery query) {
        ensureOpen();
        String database = resolveDatabase(query.database());
        validator.query(query);
        switch (query.fill()) {
            case NONE -> { }
            case NULL -> require(Capability.FILL_NULL);
            case PREVIOUS -> require(Capability.FILL_PREVIOUS);
            case LINEAR -> require(Capability.FILL_LINEAR);
        }
        Optional<TimeRange> range = alignRange(database, query.range());
        if (range.isEmpty()) {
            return QueryResult.empty();
        }
        TsQuery resolved = query.withDatabase(database).withRange(range.get());
        return withRetry(() -> executor.query(resolved));
    }

    @Override
    public void delete(DeleteRequest request) {
        ensureOpen();
        String database = resolveDatabase(request.database());
        validator.identifier(request.table());
        validator.filters(request.filters());
        require(Capability.DELETE);
        if (!request.filters().isEmpty()) {
            require(Capability.DELETE_BY_TAG);
        }
        alignRange(database, request.range()).ifPresent(range -> withRetry(() -> {
            executor.delete(new DeleteRequest(database, request.table(), range, request.filters()));
            return null;
        }));
    }

    /**
     * 把边界换算为数据库精度。库中时间都是整数个单位，因此两端向上取整后与原 [start, end) 等价；
     * 返回空表示范围内不可能有数据。
     */
    private Optional<TimeRange> alignRange(String database, TimeRange range) {
        TimePrecision precision = withRetry(() -> executor.timePrecision(database));
        Instant start = precision.ceil(precision.clamp(range.start()));
        Instant end = precision.ceil(precision.clamp(range.end()));
        return start.isBefore(end) ? Optional.of(new TimeRange(start, end)) : Optional.empty();
    }

    @Override
    public QueryResult nativeQuery(String database, String statement) {
        ensureOpen();
        Objects.requireNonNull(statement, "statement");
        String target = database != null ? database : config.getDatabase();
        if (target != null) {
            validator.database(target);
        }
        // 原生语句不一定幂等，不能自动重试
        return call(() -> executor.nativeQuery(target, statement));
    }

    @Override
    public SchemaOperations schema() {
        return schema;
    }

    @Override
    public Set<Capability> capabilities() {
        return capabilities;
    }

    @Override
    public <T> T unwrap(Class<T> type) {
        ensureOpen();
        return executor.unwrap(type);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            executor.close();
        }
    }

    private String resolveDatabase(String database) {
        String target = database != null ? database : config.getDatabase();
        if (target == null) {
            throw new IllegalArgumentException("No database given and no default database configured");
        }
        return validator.database(target);
    }

    private void require(Capability capability) {
        if (!capabilities.contains(capability)) {
            throw new UnsupportedCapabilityException(config.getDriver(), capability);
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("TsdbClient is closed");
        }
    }

    private <T> T withRetry(Supplier<T> action) {
        for (int attempt = 1; ; attempt++) {
            try {
                return call(action);
            } catch (TsdbException e) {
                if (!e.isRetryable() || !options.retryPolicy().awaitNext(attempt)) {
                    throw e;
                }
            }
        }
    }

    private static <T> T call(Supplier<T> action) {
        try {
            return action.get();
        } catch (RuntimeException e) {
            throw translate(e);
        }
    }

    /** 驱动漏转换的异常按不可重试处理。 */
    private static TsdbException translate(RuntimeException e) {
        return e instanceof TsdbException known ? known : new TsdbException("Unexpected driver error: " + e, e);
    }

    private record Pending(int index, Point point) {
        WriteFailure failure(String message, boolean retryable) {
            return new WriteFailure(index, point, message, retryable);
        }
    }

    private final class GuardedSchema implements SchemaOperations {
        @Override
        public void createDatabase(String database) {
            ensureOpen();
            validator.database(database);
            run(() -> executor.schema().createDatabase(database));
        }

        @Override
        public void createTable(String database, TableSchema table) {
            ensureOpen();
            validator.database(database);
            validator.schema(table);
            require(Capability.TABLE_DDL);
            run(() -> executor.schema().createTable(database, table));
        }

        @Override
        public void dropTable(String database, String table) {
            ensureOpen();
            validator.database(database);
            validator.identifier(table);
            require(Capability.TABLE_DDL);
            run(() -> executor.schema().dropTable(database, table));
        }

        @Override
        public List<String> listTables(String database) {
            ensureOpen();
            validator.database(database);
            return call(() -> executor.schema().listTables(database));
        }

        @Override
        public Optional<TableSchema> describeTable(String database, String table) {
            ensureOpen();
            validator.database(database);
            validator.identifier(table);
            return call(() -> executor.schema().describeTable(database, table));
        }

        private void run(Runnable action) {
            call(() -> {
                action.run();
                return null;
            });
        }
    }
}
