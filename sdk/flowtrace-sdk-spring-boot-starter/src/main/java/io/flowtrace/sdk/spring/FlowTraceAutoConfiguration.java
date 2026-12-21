package io.flowtrace.sdk.spring;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.FlowTraceConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

import javax.sql.DataSource;

@AutoConfiguration
@EnableConfigurationProperties(FlowTraceProperties.class)
@ConditionalOnProperty(prefix = "flowtrace", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FlowTraceAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public FlowTraceClient flowTraceClient(FlowTraceProperties props) {
        FlowTraceConfig config = FlowTraceConfig.builder()
                .ingestionUrl(props.getIngestionUrl())
                .apiKey(props.getApiKey())
                .serviceName(props.getServiceName())
                .serviceVersion(props.getServiceVersion())
                .gitCommitSha(props.getGitCommitSha())
                .sampleRate(props.getSampleRate())
                .alwaysSampleErrors(props.isAlwaysSampleErrors())
                .queueCapacity(props.getQueueCapacity())
                .batchSize(props.getBatchSize())
                .flushInterval(props.getFlushInterval())
                .customMaskedKeys(props.getCustomMaskedKeys())
                .jdbcCaptureEnabled(props.getJdbc().isEnabled())
                .includeMaskedJdbcParams(props.getJdbc().isIncludeMaskedParams())
                .build();
        return new FlowTraceClient(config);
    }

    @Bean
    public FilterRegistrationBean<FlowTraceServletFilter> flowTraceServletFilter(FlowTraceClient client) {
        FilterRegistrationBean<FlowTraceServletFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new FlowTraceServletFilter(client));
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return bean;
    }

    @Bean
    @ConditionalOnMissingBean
    public FlowTraceRestClientInterceptor flowTraceRestClientInterceptor(FlowTraceClient client) {
        return new FlowTraceRestClientInterceptor(client);
    }

    @Bean
    @ConditionalOnClass(DataSource.class)
    @ConditionalOnProperty(prefix = "flowtrace.jdbc", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static FlowTraceDataSourceBeanPostProcessor flowTraceDataSourceBeanPostProcessor(
            ObjectProvider<FlowTraceClient> clientProvider) {
        return new FlowTraceDataSourceBeanPostProcessor(clientProvider);
    }
}
