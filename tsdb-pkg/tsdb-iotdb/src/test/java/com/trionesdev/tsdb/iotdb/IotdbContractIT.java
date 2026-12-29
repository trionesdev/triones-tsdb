package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.model.TimePrecision;
import com.trionesdev.tsdb.core.TsdbContract;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 在真实 IoTDB 上检验接口约定。设置 IOTDB_TEST_URL、IOTDB_TEST_USERNAME、IOTDB_TEST_PASSWORD 后，用
 * {@code mvn test -pl tsdb-pkg/tsdb-iotdb -am -Dtest=Iotdb*IT -Dsurefire.failIfNoSpecifiedTests=false} 运行。
 */
@EnabledIfEnvironmentVariable(named = "IOTDB_TEST_URL", matches = ".+")
class IotdbContractIT extends TsdbContract {
    @Override
    protected TsdbConfig.Builder config() {
        return TsdbConfig.builder().driver("iotdb").url(System.getenv("IOTDB_TEST_URL"))
                .username(System.getenv("IOTDB_TEST_USERNAME")).password(System.getenv("IOTDB_TEST_PASSWORD"));
    }

    /** 精度由服务端配置决定，因此测的是所连服务端的精度。 */
    @Override
    protected TimePrecision precision(TsdbClient client) {
        String value = client.nativeQuery("SHOW VARIABLES").rows().stream()
                .filter(row -> "TimestampPrecision".equalsIgnoreCase(String.valueOf(row.values().get(0))))
                .map(row -> String.valueOf(row.values().get(1))).findFirst().orElseThrow();
        return switch (value) {
            case "ms" -> TimePrecision.MILLISECONDS;
            case "us" -> TimePrecision.MICROSECONDS;
            case "ns" -> TimePrecision.NANOSECONDS;
            default -> throw new AssertionError(value);
        };
    }
}
