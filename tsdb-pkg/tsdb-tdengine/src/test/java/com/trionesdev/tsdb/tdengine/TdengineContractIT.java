package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.core.TsdbContract;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 在真实 TDengine 上检验接口约定。设置 TDENGINE_TEST_URL、TDENGINE_TEST_USERNAME、TDENGINE_TEST_PASSWORD 后，用
 * {@code mvn test -pl tsdb-pkg/tsdb-tdengine -am -Dtest=Tdengine*IT -Dsurefire.failIfNoSpecifiedTests=false} 运行。
 */
@EnabledIfEnvironmentVariable(named = "TDENGINE_TEST_URL", matches = ".+")
class TdengineContractIT extends TsdbContract {
    @Override
    protected TsdbConfig.Builder config() {
        return TsdbConfig.builder().driver("tdengine").url(System.getenv("TDENGINE_TEST_URL"))
                .username(System.getenv("TDENGINE_TEST_USERNAME"))
                .password(System.getenv("TDENGINE_TEST_PASSWORD"));
    }
}
