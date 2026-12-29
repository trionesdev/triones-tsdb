package com.trionesdev.tsdb.influxdb3;

import com.trionesdev.tsdb.api.TsdbConfig;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 集成测试的连接信息，取自环境变量。 */
final class InfluxTestDatabase {
    static final String URL = "INFLUXDB3_TEST_URL";

    private InfluxTestDatabase() {
    }

    static TsdbConfig.Builder config(String url) {
        return TsdbConfig.builder().driver("influxdb3").url(url).token(System.getenv("INFLUXDB3_TEST_TOKEN"));
    }

    /** 接口不提供删库，因此直接调用 HTTP API。立即清除数据，否则只是标记删除。 */
    static void drop(String database) {
        InfluxHttp.Response response = new InfluxHttp(config(System.getenv(URL)).build())
                .delete("/api/v3/configure/database", Map.of("db", database, "hard_delete_at", "now"));
        assertTrue(response.isSuccess() || response.status() == 404,
                "Cannot drop test database " + database + ": HTTP " + response.status());
    }
}
