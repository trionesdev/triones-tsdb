package com.trionesdev.tsdb.spring.boot;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.core.ClientOptions;
import com.trionesdev.tsdb.core.TsdbClients;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.PropertyMapper;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.util.StringUtils;

/**
 * 按 {@code triones.tsdb.*} 配置创建 {@link TsdbClient}。未设置 {@code triones.tsdb.driver}，或用户已定义 {@link TsdbClient} 时不生效。
 * 如有 {@link ClientOptions} Bean 则使用它，否则使用默认选项。
 */
@AutoConfiguration
@ConditionalOnProperty("triones.tsdb.driver")
@EnableConfigurationProperties(TsdbProperties.class)
public class TsdbAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public TsdbClient tsdbClient(TsdbProperties properties, ObjectProvider<ClientOptions> options) {
        return TsdbClients.create(config(properties), options.getIfAvailable(() -> ClientOptions.DEFAULT));
    }

    private static TsdbConfig config(TsdbProperties properties) {
        if (!StringUtils.hasText(properties.getUrl())) {
            throw new InvalidConfigurationPropertyValueException("triones.tsdb.url", properties.getUrl(), "It must be set");
        }
        TsdbConfig.Builder builder = TsdbConfig.builder();
        // 未配置的项使用 TsdbConfig 自身的默认值
        PropertyMapper map = PropertyMapper.get().alwaysApplyingWhenNonNull();
        map.from(properties::getDriver).to(builder::driver);
        map.from(properties::getUrl).to(builder::url);
        map.from(properties::getUsername).to(builder::username);
        map.from(properties::getPassword).to(builder::password);
        map.from(properties::getToken).to(builder::token);
        map.from(properties::getDatabase).to(builder::database);
        map.from(properties::getConnectTimeout).to(builder::connectTimeout);
        map.from(properties::getRequestTimeout).to(builder::requestTimeout);
        map.from(properties::getMaxPoolSize).to(builder::maxPoolSize);
        properties.getProperties().forEach(builder::property);
        return builder.build();
    }
}
