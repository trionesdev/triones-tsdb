package com.trionesdev.tsdb.core;

import com.trionesdev.tsdb.api.Capability;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.api.query.DeleteRequest;
import com.trionesdev.tsdb.api.query.QueryResult;
import com.trionesdev.tsdb.api.query.TsQuery;
import com.trionesdev.tsdb.api.schema.SchemaOperations;
import com.trionesdev.tsdb.spi.TsdbDriver;
import com.trionesdev.tsdb.spi.TsdbDriverProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** 记录调用的假驱动，写入行为可由测试替换。 */
public class FakeDriver implements TsdbDriver {
    final List<List<Point>> writes = Collections.synchronizedList(new ArrayList<>());
    final List<TsQuery> queries = new ArrayList<>();
    final List<DeleteRequest> deletes = new ArrayList<>();
    Function<List<Point>, WriteResult> onWrite = points -> WriteResult.success(points.size());
    RuntimeException nativeError;
    TimePrecision precision = TimePrecision.MILLISECONDS;
    int nativeCalls;
    int closeCalls;

    @Override
    public Set<Capability> capabilities() {
        return Set.of(Capability.DELETE);
    }

    @Override
    public TimePrecision timePrecision(String database) {
        return precision;
    }

    @Override
    public WriteResult write(String database, List<Point> points) {
        writes.add(points);
        return onWrite.apply(points);
    }

    @Override
    public QueryResult query(TsQuery query) {
        queries.add(query);
        return QueryResult.empty();
    }

    @Override
    public void delete(DeleteRequest request) {
        deletes.add(request);
    }

    @Override
    public QueryResult nativeQuery(String database, String statement) {
        nativeCalls++;
        if (nativeError != null) {
            throw nativeError;
        }
        return QueryResult.empty();
    }

    @Override
    public SchemaOperations schema() {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T unwrap(Class<T> type) {
        return type.cast(this);
    }

    @Override
    public void close() {
        closeCalls++;
    }

    public static class Provider implements TsdbDriverProvider {
        @Override
        public String name() {
            return "fake";
        }

        @Override
        public TsdbDriver create(TsdbConfig config) {
            return new FakeDriver();
        }
    }
}
