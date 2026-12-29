package com.trionesdev.tsdb.spring.boot;

import com.trionesdev.tsdb.api.TsdbClient;
import com.trionesdev.tsdb.mapping.TsdbTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.context.annotation.Bean;

/** 为唯一的（或标记为 primary 的）{@link TsdbClient} 创建 {@link TsdbTemplate}，该客户端也可以由用户自己定义。 */
@AutoConfiguration(after = TsdbAutoConfiguration.class)
@ConditionalOnSingleCandidate(TsdbClient.class)
public class TsdbTemplateAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TsdbTemplate tsdbTemplate(TsdbClient client) {
        return new TsdbTemplate(client);
    }
}
