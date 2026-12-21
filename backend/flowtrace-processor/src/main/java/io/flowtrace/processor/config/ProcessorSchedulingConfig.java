package io.flowtrace.processor.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.Map;

@Configuration
public class ProcessorSchedulingConfig {

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "flowtrace.processor.scheduling.enabled", havingValue = "true", matchIfMissing = true)
    static class SchedulingConfiguration {
    }

    @Bean(name = "clickHouseDataSourceProperties")
    @Primary
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties clickHouseDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean(name = "clickHouseDataSource")
    @Primary
    public DataSource clickHouseDataSource(
            @Qualifier("clickHouseDataSourceProperties") DataSourceProperties properties) {
        DataSource ds = properties.initializeDataSourceBuilder().build();
        configureHikariSafely(ds, "flowtrace-ch-pool");
        return ds;
    }

    @Bean(name = "clickHouseJdbcTemplate")
    @Primary
    public JdbcTemplate clickHouseJdbcTemplate(@Qualifier("clickHouseDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean(name = "postgresDataSourceProperties")
    @ConfigurationProperties("flowtrace.postgres")
    public DataSourceProperties postgresDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean(name = "postgresDataSource")
    public DataSource postgresDataSource(
            @Qualifier("postgresDataSourceProperties") DataSourceProperties properties) {
        DataSource ds = properties.initializeDataSourceBuilder().build();
        configureHikariSafely(ds, "flowtrace-pg-pool");
        return ds;
    }

    @Bean(name = "postgresJdbcTemplate")
    public JdbcTemplate postgresJdbcTemplate(@Qualifier("postgresDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean(name = "postgresTransactionTemplate")
    public TransactionTemplate postgresTransactionTemplate(@Qualifier("postgresDataSource") DataSource dataSource) {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Bean
    @ConditionalOnMissingBean(ObjectMapper.class)
    public ObjectMapper objectMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Bean
    public KafkaAdminClientFactory kafkaAdminClientFactory(
            @Value("${spring.kafka.bootstrap-servers:localhost:9092}") String bootstrapServers,
            @Value("${flowtrace.processor.lag-collector.kafka-timeout-ms:5000}") int kafkaTimeoutMs) {
        int boundedTimeoutMs = Math.max(500, kafkaTimeoutMs);
        return () -> AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, boundedTimeoutMs,
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, boundedTimeoutMs
        ));
    }

    private static void configureHikariSafely(DataSource ds, String poolName) {
        if (ds instanceof HikariDataSource hikari) {
            hikari.setPoolName(poolName);
            hikari.setInitializationFailTimeout(-1);
            hikari.setConnectionTimeout(5000);
        }
    }

    @FunctionalInterface
    public interface KafkaAdminClientFactory {
        AdminClient create();
    }
}
