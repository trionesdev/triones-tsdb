package com.trionesdev.tsdb.influxdb3;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.model.DataType;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.api.schema.TableSchema;
import com.trionesdev.tsdb.core.TsdbContract;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 在真实 InfluxDB 3 上检验接口约定。设置 INFLUXDB3_TEST_URL、INFLUXDB3_TEST_TOKEN 后，用
 * {@code mvn test -pl tsdb-pkg/tsdb-influxdb3 -am -Dtest=Influxdb*IT -Dsurefire.failIfNoSpecifiedTests=false} 运行。
 */
@EnabledIfEnvironmentVariable(named = InfluxTestDatabase.URL, matches = ".+")
class InfluxdbContractIT extends TsdbContract {
    @Override
    protected TsdbConfig.Builder config() {
        return InfluxTestDatabase.config(System.getenv(InfluxTestDatabase.URL));
    }

    @Override
    protected TimePrecision precision(TsdbClient client) {
        return TimePrecision.NANOSECONDS;
    }

    @Override
    protected void dropDatabase(TsdbClient client, String database) {
        InfluxTestDatabase.drop(database);
    }

    /** 整数只有 64 位，浮点数只有双精度。 */
    @Override
    protected Object stored(Object value) {
        if (value instanceof Integer number) {
            return number.longValue();
        }
        return value instanceof Float number ? (Object) number.doubleValue() : value;
    }

    @Override
    protected TableSchema stored(TableSchema schema) {
        Map<String, DataType> fields = new LinkedHashMap<>(schema.fields());
        fields.replaceAll((name, type) -> switch (type) {
            case INT32 -> DataType.INT64;
            case FLOAT -> DataType.DOUBLE;
            default -> type;
        });
        return new TableSchema(schema.table(), schema.tags().stream().sorted().toList(), fields);
    }

    @Override
    protected boolean supportsLineBreaksInTags() {
        return false;
    }

    @Override
    protected boolean keepsLastWrite() {
        return false;
    }
}
