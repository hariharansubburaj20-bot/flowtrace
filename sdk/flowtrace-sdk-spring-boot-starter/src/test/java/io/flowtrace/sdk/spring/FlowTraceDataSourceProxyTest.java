package io.flowtrace.sdk.spring;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.FlowTraceConfig;
import io.flowtrace.sdk.core.SdkEvent;
import io.flowtrace.sdk.core.SensitiveDataMasker;
import io.flowtrace.sdk.core.TraceContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FlowTraceDataSourceProxyTest {

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void shouldCaptureSelectInsertUpdateDeleteWithMaskedLiteralsAndOmittedBindParamsByDefault() throws Exception {
        CapturingFlowTraceClient client = new CapturingFlowTraceClient(
                FlowTraceConfig.builder()
                        .ingestionUrl("http://localhost:8081/v1/ingest/events/batch")
                        .apiKey("ft_live_test")
                        .serviceName("payments-service")
                        .serviceVersion("1.4.2")
                        .gitCommitSha("abc1234deadbeef")
                        .build()
        );

        DataSource proxied = createProxiedH2DataSource(client);
        TraceContext.SpanContext root = TraceContext.startRoot("TXN-JDBC-1", "CORR-JDBC-1");

        try (Connection conn = proxied.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE users (id INT PRIMARY KEY, username VARCHAR(64), password VARCHAR(64))");
        }

        try (Connection conn = proxied.getConnection()) {
            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO users (id, username, password) VALUES (?, ?, ?)")) {
                insert.setInt(1, 1);
                insert.setString(2, "alice");
                insert.setString(3, "super-secret-pwd");
                insert.executeUpdate();
            }

            try (PreparedStatement select = conn.prepareStatement(
                    "SELECT username FROM users WHERE id = ? AND password = ?")) {
                select.setInt(1, 1);
                select.setString(2, "super-secret-pwd");
                try (ResultSet rs = select.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("alice", rs.getString(1));
                }
            }

            try (PreparedStatement update = conn.prepareStatement(
                    "UPDATE users SET password = 'hardcoded_new_password' WHERE id = 1")) {
                update.executeUpdate();
            }

            try (Statement stmt = conn.createStatement()) {
                stmt.executeUpdate("DELETE FROM users WHERE id = 1 AND username = 'alice'");
            }
        }

        assertEquals(root, TraceContext.current());
        assertEquals(5, client.events.size());

        SdkEvent insertEvent = client.events.get(1);
        assertEquals("DB", insertEvent.eventType());
        assertEquals("CLIENT", insertEvent.spanKind());
        assertEquals("OK", insertEvent.status());
        assertEquals("INSERT users", insertEvent.operationName());
        assertEquals(root.traceId(), insertEvent.traceId());
        assertEquals(root.spanId(), insertEvent.parentSpanId());
        assertEquals("h2", insertEvent.attributes().get("db.system"));
        assertEquals("INSERT", insertEvent.attributes().get("db.operation"));
        assertEquals("users", insertEvent.attributes().get("db.sql.table"));
        assertEquals("INSERT INTO users (id, username, password) VALUES (?, ?, ?)",
                insertEvent.attributes().get("db.statement"));
        assertEquals("1.4.2", insertEvent.attributes().get("service.version"));
        assertEquals("abc1234deadbeef", insertEvent.attributes().get("git.commit.sha"));
        // Raw bind params must NOT be attached by default
        assertFalse(insertEvent.attributes().keySet().stream().anyMatch(k -> k.startsWith("db.statement.param.")));

        SdkEvent updateEvent = client.events.get(3);
        assertEquals("UPDATE users SET password = ? WHERE id = ?", updateEvent.attributes().get("db.statement"));
        assertFalse(updateEvent.attributes().get("db.statement").contains("hardcoded_new_password"));

        SdkEvent deleteEvent = client.events.get(4);
        assertEquals("DELETE FROM users WHERE id = ? AND username = ?", deleteEvent.attributes().get("db.statement"));
        assertFalse(deleteEvent.attributes().get("db.statement").contains("alice"));
    }

    @Test
    void shouldMaskSensitiveBindParamsWhenIncludeMaskedParamsIsEnabled() throws Exception {
        CapturingFlowTraceClient client = new CapturingFlowTraceClient(
                FlowTraceConfig.builder()
                        .ingestionUrl("http://localhost:8081/v1/ingest/events/batch")
                        .apiKey("ft_live_test")
                        .serviceName("auth-service")
                        .includeMaskedJdbcParams(true)
                        .build()
        );

        DataSource proxied = createProxiedH2DataSource(client);

        try (Connection conn = proxied.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE accounts (id INT PRIMARY KEY, username VARCHAR(64), password VARCHAR(64))");
        }

        try (Connection conn = proxied.getConnection();
             PreparedStatement insert = conn.prepareStatement(
                     "INSERT INTO accounts (id, username, password) VALUES (?, ?, ?)")) {
            insert.setInt(1, 7);
            insert.setString(2, "bob");
            insert.setString(3, "top-secret-password");
            insert.executeUpdate();
        }

        SdkEvent insertEvent = client.events.get(1);
        assertEquals("7", insertEvent.attributes().get("db.statement.param.1"));
        assertEquals("bob", insertEvent.attributes().get("db.statement.param.2"));
        assertEquals(SensitiveDataMasker.MASK, insertEvent.attributes().get("db.statement.param.3"));
        assertFalse(insertEvent.attributes().values().stream().anyMatch(v -> v.contains("top-secret-password")));
    }

    @Test
    void shouldCaptureErrorSpanOnInvalidSql() throws Exception {
        CapturingFlowTraceClient client = new CapturingFlowTraceClient(
                FlowTraceConfig.builder()
                        .ingestionUrl("http://localhost:8081/v1/ingest/events/batch")
                        .apiKey("ft_live_test")
                        .serviceName("billing-check-service")
                        .build()
        );

        DataSource proxied = createProxiedH2DataSource(client);
        TraceContext.SpanContext root = TraceContext.startRoot("TXN-ERR-1", null);

        try (Connection conn = proxied.getConnection();
             Statement stmt = conn.createStatement()) {
            assertThrows(SQLException.class, () ->
                    stmt.executeQuery("SELECT * FROM non_existent_table WHERE secret_code = 'xyz'"));
        }

        assertEquals(root, TraceContext.current());
        assertEquals(1, client.events.size());
        SdkEvent errorEvent = client.events.getFirst();
        assertEquals("DB", errorEvent.eventType());
        assertEquals("CLIENT", errorEvent.spanKind());
        assertEquals("ERROR", errorEvent.status());
        assertNotNull(errorEvent.error());
        assertTrue(errorEvent.error().exceptionClass().contains("SQL"));
        assertEquals("SELECT * FROM non_existent_table WHERE secret_code = ?",
                errorEvent.attributes().get("db.statement"));
    }

    private static DataSource createProxiedH2DataSource(FlowTraceClient client) {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:flowtrace_test_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");
        FlowTraceDataSourceBeanPostProcessor bpp = new FlowTraceDataSourceBeanPostProcessor(client);
        return (DataSource) bpp.postProcessAfterInitialization(h2, "dataSource");
    }

    private static final class CapturingFlowTraceClient extends FlowTraceClient {
        private final List<SdkEvent> events = new ArrayList<>();

        private CapturingFlowTraceClient(FlowTraceConfig config) {
            super(config);
        }

        @Override
        public void recordEvent(
                TraceContext.SpanContext ctx,
                String operationName,
                String spanKind,
                String eventType,
                String status,
                long startTimeMicros,
                long endTimeMicros,
                SdkEvent.KafkaMetadata kafkaMetadata,
                Throwable error,
                Map<String, String> attributes) {
            super.recordEvent(ctx, operationName, spanKind, eventType, status,
                    startTimeMicros, endTimeMicros, kafkaMetadata, error, attributes);

            Map<String, String> enriched = new java.util.HashMap<>();
            if (attributes != null) {
                enriched.putAll(attributes);
            }
            if (getConfig().serviceVersion() != null) {
                enriched.putIfAbsent("service.version", getConfig().serviceVersion());
            }
            if (getConfig().gitCommitSha() != null) {
                enriched.putIfAbsent("git.commit.sha", getConfig().gitCommitSha());
            }
            Map<String, String> masked = getMasker().maskAttributes(enriched);
            SdkEvent.ErrorDetails errDetails = error != null
                    ? new SdkEvent.ErrorDetails(error.getClass().getName(), error.getMessage(), "", null)
                    : null;

            events.add(new SdkEvent(
                    "1.0",
                    UUID.randomUUID().toString(),
                    ctx.traceId(),
                    ctx.spanId(),
                    ctx.parentSpanId(),
                    ctx.transactionId(),
                    ctx.correlationId(),
                    getConfig().serviceName(),
                    operationName,
                    spanKind,
                    eventType,
                    error != null || "ERROR".equalsIgnoreCase(status) ? "ERROR" : status,
                    startTimeMicros,
                    endTimeMicros,
                    Math.max(0L, endTimeMicros - startTimeMicros),
                    kafkaMetadata,
                    errDetails,
                    masked
            ));
        }
    }
}
