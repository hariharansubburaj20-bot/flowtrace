CREATE TABLE golden_baselines (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(120) NOT NULL,
    service_name VARCHAR(120) NOT NULL,
    operation_name VARCHAR(255) NOT NULL,
    baseline_trace_id VARCHAR(64) NOT NULL,
    max_duration_micros BIGINT,
    p95_threshold_ms DOUBLE PRECISION,
    assertions_json TEXT,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_golden_baseline_name UNIQUE (project_id, name)
);

CREATE INDEX idx_golden_baselines_project ON golden_baselines(project_id);

CREATE TABLE release_markers (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    service_name VARCHAR(120) NOT NULL,
    version VARCHAR(80) NOT NULL,
    commit_sha VARCHAR(64),
    branch VARCHAR(120),
    repository_url VARCHAR(512),
    source_root VARCHAR(255),
    deployed_by VARCHAR(150),
    deployed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_release_markers_project_time ON release_markers(project_id, deployed_at DESC);

CREATE TABLE alert_rules (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(120) NOT NULL,
    metric_type VARCHAR(40) NOT NULL,
    threshold_value DOUBLE PRECISION NOT NULL,
    window_minutes INT NOT NULL DEFAULT 5,
    webhook_url VARCHAR(1024) NOT NULL,
    webhook_secret_enc TEXT,
    webhook_format VARCHAR(32) NOT NULL DEFAULT 'GENERIC',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_triggered_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_alert_rules_project ON alert_rules(project_id);

CREATE TABLE alert_deliveries (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    rule_id UUID NOT NULL REFERENCES alert_rules(id) ON DELETE CASCADE,
    status VARCHAR(24) NOT NULL,
    http_status INT,
    payload_json TEXT NOT NULL,
    error_message TEXT,
    delivered_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_alert_deliveries_project_time ON alert_deliveries(project_id, delivered_at DESC);

CREATE TABLE saved_views (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(120) NOT NULL,
    page_key VARCHAR(40) NOT NULL,
    filter_state_json TEXT NOT NULL,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_saved_views_project ON saved_views(project_id);

CREATE TABLE span_comments (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    trace_id VARCHAR(64) NOT NULL,
    span_id VARCHAR(32),
    author_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    author_email VARCHAR(255) NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_span_comments_project_trace ON span_comments(project_id, trace_id, created_at ASC);

CREATE TABLE issue_tracker_configs (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    provider VARCHAR(24) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    project_or_repo_key VARCHAR(120) NOT NULL,
    auth_token_enc TEXT NOT NULL,
    username_or_email VARCHAR(255),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_issue_tracker_project_provider UNIQUE (project_id, provider)
);

CREATE TABLE exported_tickets (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    provider VARCHAR(24) NOT NULL,
    external_ticket_id VARCHAR(120) NOT NULL,
    external_url VARCHAR(1024) NOT NULL,
    trace_id VARCHAR(64),
    error_fingerprint VARCHAR(64),
    title VARCHAR(255) NOT NULL,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_exported_tickets_project ON exported_tickets(project_id, created_at DESC);

CREATE TABLE sso_configs (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL UNIQUE REFERENCES organizations(id) ON DELETE CASCADE,
    provider_type VARCHAR(16) NOT NULL,
    email_domain VARCHAR(120) NOT NULL,
    issuer_url VARCHAR(512) NOT NULL,
    sso_login_url VARCHAR(512) NOT NULL,
    token_or_acs_url VARCHAR(512),
    jwks_or_cert_pem TEXT,
    client_id VARCHAR(255),
    client_secret_enc TEXT,
    default_role VARCHAR(32) NOT NULL DEFAULT 'ENGINEER',
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_sso_configs_domain ON sso_configs(email_domain);

CREATE TABLE dlq_replays (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    dlq_id VARCHAR(128) NOT NULL,
    replayed_by UUID,
    replayed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_dlq_replay_project_dlq UNIQUE (project_id, dlq_id)
);

CREATE TABLE project_kafka_mappings (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    consumer_group VARCHAR(180) NOT NULL,
    topic_pattern VARCHAR(180) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_kafka_mapping_group_topic UNIQUE (consumer_group, topic_pattern)
);
