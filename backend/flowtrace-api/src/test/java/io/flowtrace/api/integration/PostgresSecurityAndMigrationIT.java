package io.flowtrace.api.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class PostgresSecurityAndMigrationIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("flowtrace")
            .withUsername("flowtrace_owner")
            .withPassword("flowtrace_owner_pw");

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID USER_A = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID PROJECT_A = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID PROJECT_B = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID ALERT_RULE_A = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID AUDIT_LOG_A = UUID.fromString("77777777-7777-7777-7777-777777777777");

    private static final List<String> RLS_TABLES = List.of(
            "projects",
            "api_keys",
            "usage_records",
            "audit_logs",
            "golden_baselines",
            "release_markers",
            "alert_rules",
            "alert_deliveries",
            "saved_views",
            "span_comments",
            "issue_tracker_configs",
            "exported_tickets",
            "sso_configs",
            "dlq_replays",
            "project_kafka_mappings"
    );

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        // Provision non-superuser application role BEFORE Flyway V4 so conditional grants in V4 apply
        // (mirrors infra/postgres/init.sql + Compose startup ordering).
        try (Connection conn = ownerConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE ROLE flowtrace_app LOGIN PASSWORD 'flowtrace_app_pw' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS");
        }

        MigrateResult result = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        assertThat(result.migrationsExecuted).isEqualTo(4);

        try (Connection conn = ownerConnection(); Statement st = conn.createStatement()) {
            // Seed Org A, Org B, User A, Projects, and one row in every V1 + V2 RLS table for Org A
            st.execute("""
                    INSERT INTO organizations (id, name, slug) VALUES
                      ('%s', 'Org Alpha', 'org-alpha'),
                      ('%s', 'Org Beta', 'org-beta')
                    """.formatted(ORG_A, ORG_B));

            st.execute("""
                    INSERT INTO users (id, email, password_hash, full_name) VALUES
                      ('%s', 'alice@alpha.io', '$2a$12$dummyhashvalueforintegrationtestonly1234567890123456', 'Alice Alpha')
                    """.formatted(USER_A));

            st.execute("""
                    INSERT INTO projects (id, organization_id, name) VALUES
                      ('%s', '%s', 'Alpha Core'),
                      ('%s', '%s', 'Beta Core')
                    """.formatted(PROJECT_A, ORG_A, PROJECT_B, ORG_B));

            st.execute("""
                    INSERT INTO api_keys (id, organization_id, project_id, name, key_prefix, key_hash) VALUES
                      ('88888888-8888-8888-8888-888888888801', '%s', '%s', 'alpha-key', 'ft_live_abc', 'hash-alpha-001')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO usage_records (id, organization_id, project_id, period_month, event_count) VALUES
                      ('88888888-8888-8888-8888-888888888802', '%s', '%s', '2026-12', 4200)
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO audit_logs (id, organization_id, actor_user_id, action, resource_type, resource_id) VALUES
                      ('%s', '%s', '%s', 'PROJECT_CREATED', 'PROJECT', '%s')
                    """.formatted(AUDIT_LOG_A, ORG_A, USER_A, PROJECT_A));

            st.execute("""
                    INSERT INTO golden_baselines (id, organization_id, project_id, name, service_name, operation_name, baseline_trace_id) VALUES
                      ('88888888-8888-8888-8888-888888888803', '%s', '%s', 'checkout-gold', 'checkout', 'POST /pay', 'trace-gold-1')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO release_markers (id, organization_id, project_id, service_name, version) VALUES
                      ('88888888-8888-8888-8888-888888888804', '%s', '%s', 'checkout', 'v1.0.0')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO alert_rules (id, organization_id, project_id, name, metric_type, threshold_value, webhook_url) VALUES
                      ('%s', '%s', '%s', 'High Errors', 'ERROR_RATE_PCT', 5.0, 'http://127.0.0.1:9999/hook')
                    """.formatted(ALERT_RULE_A, ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO alert_deliveries (id, organization_id, project_id, rule_id, status, payload_json) VALUES
                      ('88888888-8888-8888-8888-888888888805', '%s', '%s', '%s', 'DELIVERED', '{"ok":true}')
                    """.formatted(ORG_A, PROJECT_A, ALERT_RULE_A));

            st.execute("""
                    INSERT INTO saved_views (id, organization_id, project_id, name, page_key, filter_state_json) VALUES
                      ('88888888-8888-8888-8888-888888888806', '%s', '%s', 'Slow Traces', 'transactions', '{"status":"ERROR"}')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO span_comments (id, organization_id, project_id, trace_id, author_user_id, author_email, body) VALUES
                      ('88888888-8888-8888-8888-888888888807', '%s', '%s', 'trace-1', '%s', 'alice@alpha.io', 'Pool saturated')
                    """.formatted(ORG_A, PROJECT_A, USER_A));

            st.execute("""
                    INSERT INTO issue_tracker_configs (id, organization_id, project_id, provider, base_url, project_or_repo_key, auth_token_enc) VALUES
                      ('88888888-8888-8888-8888-888888888808', '%s', '%s', 'JIRA', 'http://127.0.0.1:9999', 'PAY', 'enc:v1:abc')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO exported_tickets (id, organization_id, project_id, provider, external_ticket_id, external_url, title) VALUES
                      ('88888888-8888-8888-8888-888888888809', '%s', '%s', 'JIRA', 'PAY-1', 'http://127.0.0.1:9999/browse/PAY-1', 'Timeout')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO sso_configs (id, organization_id, provider_type, email_domain, issuer_url, sso_login_url, enabled) VALUES
                      ('88888888-8888-8888-8888-888888888810', '%s', 'OIDC', 'alpha.io', 'http://127.0.0.1:9999', 'http://127.0.0.1:9999/auth', TRUE)
                    """.formatted(ORG_A));

            st.execute("""
                    INSERT INTO dlq_replays (id, organization_id, project_id, dlq_id) VALUES
                      ('88888888-8888-8888-8888-888888888811', '%s', '%s', 'dlq-seed-1')
                    """.formatted(ORG_A, PROJECT_A));

            st.execute("""
                    INSERT INTO project_kafka_mappings (id, organization_id, project_id, consumer_group, topic_pattern) VALUES
                      ('88888888-8888-8888-8888-888888888812', '%s', '%s', 'alpha-cg', 'alpha.*')
                    """.formatted(ORG_A, PROJECT_A));
        }
    }

    @AfterAll
    static void tearDown() {
        // Testcontainers manages container lifecycle
    }

    @Test
    void shouldApplyAllFlywayMigrationsCleanlyOnPostgres16() throws SQLException {
        try (Connection conn = ownerConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT version, success FROM flyway_schema_history ORDER BY installed_rank")) {

            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("version")).isEqualTo("1");
            assertThat(rs.getBoolean("success")).isTrue();

            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("version")).isEqualTo("2");
            assertThat(rs.getBoolean("success")).isTrue();

            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("version")).isEqualTo("3");
            assertThat(rs.getBoolean("success")).isTrue();

            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("version")).isEqualTo("4");
            assertThat(rs.getBoolean("success")).isTrue();

            assertThat(rs.next()).isFalse();
        }
    }

    @Test
    void shouldEnableForceRowLevelSecurityAndFailClosedWhenOrgContextUnsetOrEmpty() throws SQLException {
        try (Connection owner = ownerConnection();
             PreparedStatement ps = owner.prepareStatement(
                     "SELECT relrowsecurity, relforcerowsecurity FROM pg_class c "
                             + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                             + "WHERE n.nspname = 'public' AND c.relname = ?")) {
            for (String table : RLS_TABLES) {
                ps.setString(1, table);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).as("Table %s exists", table).isTrue();
                    assertThat(rs.getBoolean("relrowsecurity")).as("RLS enabled on %s", table).isTrue();
                    assertThat(rs.getBoolean("relforcerowsecurity")).as("FORCE RLS enabled on %s", table).isTrue();
                }
            }
        }

        try (Connection appConn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "flowtrace_app", "flowtrace_app_pw")) {
            // Unset (NULL) fails closed
            for (String table : RLS_TABLES) {
                assertThat(countOrgRows(appConn, table, ORG_A))
                        .as("Unset app.current_org_id must return 0 rows on %s", table)
                        .isZero();
            }
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO projects (id, organization_id, name) VALUES (?, ?, 'NoCtx')",
                    UUID.randomUUID(), ORG_A);

            // Empty string ('') fails closed
            try (PreparedStatement setEmpty = appConn.prepareStatement("SELECT set_config('app.current_org_id', '', false)")) {
                setEmpty.execute();
            }
            for (String table : RLS_TABLES) {
                assertThat(countOrgRows(appConn, table, ORG_A))
                        .as("Empty app.current_org_id must return 0 rows on %s", table)
                        .isZero();
            }

            // Transaction-local set_config(..., true) does NOT leak across transactions on same pooled connection
            appConn.setAutoCommit(false);
            try (PreparedStatement ps = appConn.prepareStatement("SELECT set_config('app.current_org_id', ?, true)")) {
                ps.setString(1, ORG_A.toString());
                ps.execute();
            }
            assertThat(countOrgRows(appConn, "projects", ORG_A)).isEqualTo(1);
            appConn.commit();
            assertThat(countOrgRows(appConn, "projects", ORG_A))
                    .as("Transaction-local app.current_org_id must reset after commit")
                    .isZero();
            appConn.setAutoCommit(true);

            // Malformed UUID fails closed with error
            try (PreparedStatement setBad = appConn.prepareStatement("SELECT set_config('app.current_org_id', 'not-a-uuid', false)")) {
                setBad.execute();
            }
            assertThatThrownBy(() -> countOrgRows(appConn, "projects", ORG_A))
                    .isInstanceOf(SQLException.class);
        }
    }

    @Test
    void shouldEnforceLeastPrivilegeAndExposeOnlyNarrowSecurityDefinerLookups() throws SQLException {
        try (Connection appConn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "flowtrace_app", "flowtrace_app_pw")) {
            // flowtrace_app cannot read flyway_schema_history
            assertThatThrownBy(() -> {
                try (Statement st = appConn.createStatement()) {
                    st.executeQuery("SELECT COUNT(*) FROM flyway_schema_history");
                }
            }).isInstanceOf(SQLException.class)
                    .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("42501"));

            // flowtrace_app cannot UPDATE or DELETE audit_logs (revoked privilege, SQLState 42501)
            assertThatThrownBy(() -> {
                try (PreparedStatement ps = appConn.prepareStatement("UPDATE audit_logs SET action = 'X' WHERE id = ?")) {
                    ps.setObject(1, AUDIT_LOG_A);
                    ps.executeUpdate();
                }
            }).isInstanceOf(SQLException.class)
                    .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("42501"));

            // SECURITY DEFINER lookups work even when app.current_org_id is unset/empty
            try (PreparedStatement ps = appConn.prepareStatement(
                    "SELECT organization_id, project_id FROM public.lookup_api_key_by_hash(?)")) {
                ps.setString(1, "hash-alpha-001");
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getObject("organization_id", UUID.class)).isEqualTo(ORG_A);
                    assertThat(rs.getObject("project_id", UUID.class)).isEqualTo(PROJECT_A);
                    assertThat(rs.next()).isFalse();
                }
                ps.setString(1, "hash-unknown");
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isFalse();
                }
            }

            try (PreparedStatement ps = appConn.prepareStatement(
                    "SELECT organization_id, provider_type, email_domain FROM public.lookup_enabled_sso_by_domain(?)")) {
                ps.setString(1, "ALPHA.IO");
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getObject("organization_id", UUID.class)).isEqualTo(ORG_A);
                    assertThat(rs.getString("provider_type")).isEqualTo("OIDC");
                    assertThat(rs.getString("email_domain")).isEqualTo("alpha.io");
                }
            }

            try (Statement st = appConn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT organization_id, project_id, consumer_group, topic_pattern FROM public.list_project_kafka_mappings_for_collector()")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getObject("organization_id", UUID.class)).isEqualTo(ORG_A);
                assertThat(rs.getString("consumer_group")).isEqualTo("alpha-cg");
            }

            try (Statement st = appConn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT organization_id, id FROM public.list_projects_for_lag_fallback()")) {
                int count = 0;
                while (rs.next()) {
                    count++;
                }
                assertThat(count).isEqualTo(2);
            }
        }
    }

    @Test
    void shouldRejectUpdateAndDeleteOnAuditLogsAtDatabaseLayer() throws SQLException {
        try (Connection conn = ownerConnection()) {
            assertThatThrownBy(() -> {
                try (PreparedStatement ps = conn.prepareStatement("UPDATE audit_logs SET action = 'TAMPERED' WHERE id = ?")) {
                    ps.setObject(1, AUDIT_LOG_A);
                    ps.executeUpdate();
                }
            }).isInstanceOf(SQLException.class)
                    .hasMessageContaining("audit_logs is strictly append-only and immutable");

            assertThatThrownBy(() -> {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM audit_logs WHERE id = ?")) {
                    ps.setObject(1, AUDIT_LOG_A);
                    ps.executeUpdate();
                }
            }).isInstanceOf(SQLException.class)
                    .hasMessageContaining("audit_logs is strictly append-only and immutable");
        }
    }

    @Test
    void shouldEnforceRowLevelSecurityAcrossAllV1AndV2TenantTables() throws SQLException {
        try (Connection appConn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "flowtrace_app", "flowtrace_app_pw")) {
            // 1. When app.current_org_id is set to Org A, Org A rows are visible
            setOrgContext(appConn, ORG_A);
            for (String table : RLS_TABLES) {
                assertThat(countOrgRows(appConn, table, ORG_A))
                        .as("Org A should read its own rows in %s", table)
                        .isGreaterThanOrEqualTo(1);
            }

            // 2. When app.current_org_id is set to Org B, Org A rows are completely invisible and cross-org writes are blocked
            setOrgContext(appConn, ORG_B);
            for (String table : RLS_TABLES) {
                assertThat(countOrgRows(appConn, table, ORG_A))
                        .as("Org B must NOT read Org A rows in %s", table)
                        .isZero();
            }

            // Cross-org UPDATE/DELETE affects 0 rows under RLS
            try (PreparedStatement ps = appConn.prepareStatement("UPDATE projects SET name = 'Hijacked' WHERE id = ?")) {
                ps.setObject(1, PROJECT_A);
                assertThat(ps.executeUpdate()).isZero();
            }
            try (PreparedStatement ps = appConn.prepareStatement("DELETE FROM golden_baselines WHERE organization_id = ?")) {
                ps.setObject(1, ORG_A);
                assertThat(ps.executeUpdate()).isZero();
            }

            // Cross-org INSERT for V1 and V2 tables must fail RLS policy check (SQLState 42501)
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO projects (id, organization_id, name) VALUES (?, ?, 'CrossOrgProj')",
                    UUID.randomUUID(), ORG_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO api_keys (id, organization_id, project_id, name, key_prefix, key_hash) VALUES (?, ?, ?, 'k', 'ft_live_x', 'hash-x')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO usage_records (id, organization_id, project_id, period_month, event_count) VALUES (?, ?, ?, '2026-11', 1)",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO audit_logs (id, organization_id, action, resource_type) VALUES (?, ?, 'PROBE', 'TEST')",
                    UUID.randomUUID(), ORG_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO golden_baselines (id, organization_id, project_id, name, service_name, operation_name, baseline_trace_id) VALUES (?, ?, ?, 'b2', 'svc', 'op', 't2')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO release_markers (id, organization_id, project_id, service_name, version) VALUES (?, ?, ?, 'svc', 'v2')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO alert_rules (id, organization_id, project_id, name, metric_type, threshold_value, webhook_url) VALUES (?, ?, ?, 'a2', 'KAFKA_LAG', 10, 'http://127.0.0.1')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO alert_deliveries (id, organization_id, project_id, rule_id, status, payload_json) VALUES (?, ?, ?, ?, 'FAILED', '{}')",
                    UUID.randomUUID(), ORG_A, PROJECT_A, ALERT_RULE_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO saved_views (id, organization_id, project_id, name, page_key, filter_state_json) VALUES (?, ?, ?, 'v2', 'errors', '{}')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO span_comments (id, organization_id, project_id, trace_id, author_user_id, author_email, body) VALUES (?, ?, ?, 't2', ?, 'a@b.c', 'hi')",
                    UUID.randomUUID(), ORG_A, PROJECT_A, USER_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO issue_tracker_configs (id, organization_id, project_id, provider, base_url, project_or_repo_key, auth_token_enc) VALUES (?, ?, ?, 'GITHUB', 'http://127.0.0.1', 'a/b', 'enc')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO exported_tickets (id, organization_id, project_id, provider, external_ticket_id, external_url, title) VALUES (?, ?, ?, 'GITHUB', '#2', 'http://127.0.0.1/2', 't')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO sso_configs (id, organization_id, provider_type, email_domain, issuer_url, sso_login_url) VALUES (?, ?, 'SAML', 'x.io', 'http://127.0.0.1', 'http://127.0.0.1/sso')",
                    UUID.randomUUID(), ORG_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO dlq_replays (id, organization_id, project_id, dlq_id) VALUES (?, ?, ?, 'dlq-x')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
            assertRlsInsertBlocked(appConn,
                    "INSERT INTO project_kafka_mappings (id, organization_id, project_id, consumer_group, topic_pattern) VALUES (?, ?, ?, 'cg-x', 'topic-x')",
                    UUID.randomUUID(), ORG_A, PROJECT_A);
        }
    }

    private static Connection ownerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void setOrgContext(Connection conn, UUID orgId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT set_config('app.current_org_id', ?, false)")) {
            ps.setString(1, orgId.toString());
            ps.execute();
        }
    }

    private static int countOrgRows(Connection conn, String table, UUID orgId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE organization_id = ?")) {
            ps.setObject(1, orgId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static void assertRlsInsertBlocked(Connection conn, String sql, Object... params) {
        assertThatThrownBy(() -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                ps.executeUpdate();
            }
        }).isInstanceOf(SQLException.class)
                .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("42501"));
    }
}
