package io.flowtrace.api.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

@Configuration
@Profile("!test")
public class ClickHouseConfig {

    @Bean(name = "clickHouseJdbcTemplate")
    public JdbcTemplate clickHouseJdbcTemplate(
            @Value("${flowtrace.clickhouse.url:jdbc:ch://localhost:8123/flowtrace}") String url,
            @Value("${flowtrace.clickhouse.username:flowtrace}") String username,
            @Value("${flowtrace.clickhouse.password:flowtrace_ch_dev}") String password) {
        // Build DataSource locally instead of registering a DataSource bean so Spring Boot's
        // DataSourceAutoConfiguration still provisions the primary PostgreSQL DataSource for Flyway/JPA.
        DataSource dataSource = DataSourceBuilder.create()
                .driverClassName("com.clickhouse.jdbc.ClickHouseDriver")
                .url(url)
                .username(username)
                .password(password)
                .build();
        return new JdbcTemplate(dataSource);
    }
}
