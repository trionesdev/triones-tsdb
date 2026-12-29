package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.model.TimePrecision;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 在纳秒精度的数据库上重复全部接口约定。 */
@EnabledIfEnvironmentVariable(named = "TDENGINE_TEST_URL", matches = ".+")
class TdengineNanosecondContractIT extends TdengineContractIT {
    @Override
    protected TimePrecision precision(TsdbClient client) {
        return TimePrecision.NANOSECONDS;
    }
}
