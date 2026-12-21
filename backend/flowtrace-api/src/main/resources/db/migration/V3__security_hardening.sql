-- Enforce strict append-only immutability on audit_logs
CREATE OR REPLACE FUNCTION prevent_audit_log_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'audit_logs is strictly append-only and immutable (%)', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_prevent_audit_log_mutation
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW
    EXECUTE FUNCTION prevent_audit_log_mutation();

-- PostgreSQL Row-Level Security (RLS) on Stage 2 & Stage 3 tenant-scoped tables
ALTER TABLE golden_baselines ENABLE ROW LEVEL SECURITY;
ALTER TABLE release_markers ENABLE ROW LEVEL SECURITY;
ALTER TABLE alert_rules ENABLE ROW LEVEL SECURITY;
ALTER TABLE alert_deliveries ENABLE ROW LEVEL SECURITY;
ALTER TABLE saved_views ENABLE ROW LEVEL SECURITY;
ALTER TABLE span_comments ENABLE ROW LEVEL SECURITY;
ALTER TABLE issue_tracker_configs ENABLE ROW LEVEL SECURITY;
ALTER TABLE exported_tickets ENABLE ROW LEVEL SECURITY;
ALTER TABLE sso_configs ENABLE ROW LEVEL SECURITY;
ALTER TABLE dlq_replays ENABLE ROW LEVEL SECURITY;
ALTER TABLE project_kafka_mappings ENABLE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation_golden_baselines ON golden_baselines
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_release_markers ON release_markers
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_alert_rules ON alert_rules
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_alert_deliveries ON alert_deliveries
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_saved_views ON saved_views
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_span_comments ON span_comments
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_issue_tracker_configs ON issue_tracker_configs
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_exported_tickets ON exported_tickets
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_sso_configs ON sso_configs
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_dlq_replays ON dlq_replays
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );

CREATE POLICY tenant_isolation_project_kafka_mappings ON project_kafka_mappings
    USING (
        current_setting('app.current_org_id', true) IS NULL
        OR current_setting('app.current_org_id', true) = ''
        OR organization_id = current_setting('app.current_org_id', true)::uuid
    );
