package com.trionesdev.tsdb.iotdb;

import com.trionesdev.tsdb.api.TsdbConfig;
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
}
