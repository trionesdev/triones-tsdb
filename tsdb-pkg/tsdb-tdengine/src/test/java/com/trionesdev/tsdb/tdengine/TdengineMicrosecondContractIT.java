package com.trionesdev.tsdb.tdengine;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.model.TimePrecision;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 在微秒精度的数据库上重复全部接口约定。 */
@EnabledIfEnvironmentVariable(named = "TDENGINE_TEST_URL", matches = ".+")
class TdengineMicrosecondContractIT extends TdengineContractIT {
    @Override
    protected TimePrecision precision(TsdbClient client) {
        return TimePrecision.MICROSECONDS;
    }
}
