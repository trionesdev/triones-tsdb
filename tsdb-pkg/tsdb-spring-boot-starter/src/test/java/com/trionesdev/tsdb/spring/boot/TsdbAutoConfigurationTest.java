package com.trionesdev.tsdb.spring.boot;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.model.Point;
import com.trionesdev.tsdb.api.model.WriteResult;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.FakeExecutor;
import com.trionesdev.tsdb.core.TsdbClients;
import com.trionesdev.tsdb.mapping.TsdbTemplate;
import com.trionesdev.tsdb.spi.TsdbExecutor;
import com.trionesdev.tsdb.spi.TsdbDriver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TsdbAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TsdbAutoConfiguration.class, TsdbTemplateAutoConfiguration.class));
    private final ApplicationContextRunner configured = runner.withPropertyValues(
            "triones.tsdb.driver=" + RecordingDriver.class.getName(), "triones.tsdb.url=localhost:1");

    @Test
    void bindsAllPropertiesAndClosesClient() {
        RecordingExecutor[] executor = new RecordingExecutor[1];
        configured.withPropertyValues("triones.tsdb.username=u", "triones.tsdb.password=p", "triones.tsdb.token=t", "triones.tsdb.database=factory",
                "triones.tsdb.connect-timeout=2s", "triones.tsdb.request-timeout=5s", "triones.tsdb.max-pool-size=16",
                "triones.tsdb.properties.cluster.discovery=true", "triones.tsdb.properties.string.length=64").run(context -> {
            executor[0] = context.getBean(TsdbClient.class).unwrap(RecordingExecutor.class);
            TsdbConfig config = executor[0].config;
            assertThat(config.getUrl()).isEqualTo("localhost:1");
            assertThat(config.getUsername()).isEqualTo("u");
            assertThat(config.getPassword()).isEqualTo("p");
            assertThat(config.getToken()).isEqualTo("t");
            assertThat(config.getDatabase()).isEqualTo("factory");
            assertThat(config.getConnectTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(config.getRequestTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(config.getMaxPoolSize()).isEqualTo(16);
            assertThat(config.getProperties())
                    .isEqualTo(Map.of("cluster.discovery", "true", "string.length", "64"));
            assertThat(executor[0].closed).isFalse();
        });
        assertThat(executor[0].closed).isTrue();
    }

    @Test
    void readsPropertiesFromUrl() {
        configured.withPropertyValues("triones.tsdb.url=localhost:1?a=1&b=url", "triones.tsdb.properties.b=yaml").run(context -> {
            TsdbConfig config = context.getBean(TsdbClient.class).unwrap(RecordingExecutor.class).config;
            assertThat(config.getUrl()).isEqualTo("localhost:1");
            assertThat(config.getProperties()).isEqualTo(Map.of("a", "1", "b", "yaml"));
        });
    }

    @Test
    void keepsCoreDefaults() {
        configured.run(context -> {
            TsdbConfig config = context.getBean(TsdbClient.class).unwrap(RecordingExecutor.class).config;
            assertThat(config.getMaxPoolSize()).isEqualTo(8);
            assertThat(config.getConnectTimeout()).isEqualTo(Duration.ofSeconds(10));
        });
    }

    @Test
    void doesNothingWithoutDriver() {
        runner.run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(TsdbClient.class).doesNotHaveBean(TsdbTemplate.class));
    }

    private static TsdbClient fakeClient() {
        return TsdbClients.create(new FakeExecutor(),
                TsdbConfig.builder().driver("fake").url("x").build(), ClientOptions.DEFAULT);
    }

    @Test
    void createsTemplateForTheOnlyClient() {
        configured.run(context -> assertThat(context.getBean(TsdbTemplate.class).client())
                .isSameAs(context.getBean(TsdbClient.class)));
        runner.withBean("own", TsdbClient.class, TsdbAutoConfigurationTest::fakeClient)
                .run(context -> assertThat(context).hasSingleBean(TsdbTemplate.class));
        runner.withBean("one", TsdbClient.class, TsdbAutoConfigurationTest::fakeClient)
                .withBean("two", TsdbClient.class, TsdbAutoConfigurationTest::fakeClient)
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(TsdbTemplate.class));
    }

    @Test
    void backsOffWhenUserDefinesClient() {
        TsdbClient own = fakeClient();
        configured.withBean("own", TsdbClient.class, () -> own)
                .run(context -> assertThat(context).getBean(TsdbClient.class).isSameAs(own));
    }

    @Test
    void usesClientOptionsBean() {
        configured.withPropertyValues("triones.tsdb.database=factory")
                .withBean(ClientOptions.class, () -> ClientOptions.DEFAULT.withMaxBatchSize(1)).run(context -> {
            TsdbClient client = context.getBean(TsdbClient.class);
            client.write(List.of(point(0), point(1), point(2)));
            assertThat(client.unwrap(RecordingExecutor.class).writeCount).isEqualTo(3);
        });
    }

    @Test
    void reportsConfigurationErrors() {
        runner.withPropertyValues("triones.tsdb.driver=nope", "triones.tsdb.url=x").run(context ->
                assertThat(context).getFailure().rootCause().hasMessageContaining("No tsdb driver").hasMessageContaining("nope"));
        runner.withPropertyValues("triones.tsdb.driver=fake").run(context ->
                assertThat(context).getFailure().rootCause().hasMessageContaining("triones.tsdb.url"));
    }

    private static Point point(int second) {
        return Point.builder("sensor").tag("device", "a").field("v", 1)
                .timestamp(Instant.ofEpochSecond(second)).build();
    }

    public static class RecordingDriver implements TsdbDriver {
        @Override
        public String name() {
            return "recording";
        }

        @Override
        public TsdbExecutor create(TsdbConfig config) {
            return new RecordingExecutor(config);
        }
    }

    static class RecordingExecutor extends FakeExecutor {
        private final TsdbConfig config;
        private int writeCount;
        private boolean closed;

        RecordingExecutor(TsdbConfig config) {
            this.config = config;
        }

        @Override
        public WriteResult write(String database, List<Point> points) {
            writeCount++;
            return super.write(database, points);
        }

        @Override
        public <T> T unwrap(Class<T> type) {
            return type.cast(this);
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
