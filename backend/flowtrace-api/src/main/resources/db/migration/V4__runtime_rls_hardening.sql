-- Runtime Row-Level Security (RLS) hardening for non-owner role `flowtrace_app`.
-- NOTE FOR MANAGED POSTGRESQL (RDS, Cloud SQL, Azure Flexible Server):
-- `FORCE ROW LEVEL SECURITY` also filters non-superuser table owners unless they hold `BYPASSRLS`.
-- In self-hosted PostgreSQL (`postgres:16-alpine`), the migration owner is a superuser and bypasses RLS.
-- On managed PostgreSQL, execute migrations / own the SECURITY DEFINER functions below with a dedicated
-- role granted `BYPASSRLS` (separate from the runtime `flowtrace_app` role, which MUST have `NOBYPASSRLS`).

-- 1. Enable FORCE ROW LEVEL SECURITY and strict fail-closed policies on all 15 tenant-scoped tables.
DO $$
DECLARE
    tbl TEXT;
    tenant_tables TEXT[] := ARRAY[
        'projects',
        'api_keys',
        'usage_records',
        'audit_logs',
        'golden_baselines',
        'release_markers',
        'alert_rules',
        'alert_deliveries',
        'saved_views',
        'span_comments',
        'issue_tracker_configs',
        'exported_tickets',
        'sso_configs',
        'dlq_replays',
        'project_kafka_mappings'
    ];
BEGIN
    FOREACH tbl IN ARRAY tenant_tables LOOP
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tbl);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', tbl);
        EXECUTE format('DROP POLICY IF EXISTS %I ON public.%I', 'tenant_isolation_' || tbl, tbl);
        EXECUTE format(
            'CREATE POLICY %I ON public.%I '
            || 'USING (NULLIF(current_setting(''app.current_org_id'', true), '''') IS NOT NULL '
            || 'AND organization_id = NULLIF(current_setting(''app.current_org_id'', true), '''')::uuid) '
            || 'WITH CHECK (NULLIF(current_setting(''app.current_org_id'', true), '''') IS NOT NULL '
            || 'AND organization_id = NULLIF(current_setting(''app.current_org_id'', true), '''')::uuid)',
            'tenant_isolation_' || tbl,
            tbl
        );
    END LOOP;
END $$;

-- 2. Narrow SECURITY DEFINER lookup functions required before app.current_org_id is known
--    or for cross-tenant background Kafka lag collection. Never return secrets or credentials.

CREATE OR REPLACE FUNCTION public.lookup_api_key_by_hash(p_key_hash VARCHAR)
RETURNS TABLE (organization_id UUID, project_id UUID)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    SELECT k.organization_id, k.project_id
    FROM public.api_keys k
    WHERE k.key_hash = p_key_hash
      AND k.revoked_at IS NULL
    LIMIT 1;
$$;

CREATE OR REPLACE FUNCTION public.lookup_enabled_sso_by_domain(p_email_domain VARCHAR)
RETURNS TABLE (organization_id UUID, provider_type VARCHAR, email_domain VARCHAR)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    SELECT s.organization_id, s.provider_type, s.email_domain
    FROM public.sso_configs s
    WHERE LOWER(s.email_domain) = LOWER(p_email_domain)
      AND s.enabled = TRUE
    LIMIT 1;
$$;

CREATE OR REPLACE FUNCTION public.list_project_kafka_mappings_for_collector()
RETURNS TABLE (organization_id UUID, project_id UUID, consumer_group VARCHAR, topic_pattern VARCHAR)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    SELECT m.organization_id, m.project_id, m.consumer_group, m.topic_pattern
    FROM public.project_kafka_mappings m;
$$;

CREATE OR REPLACE FUNCTION public.list_projects_for_lag_fallback()
RETURNS TABLE (organization_id UUID, id UUID)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    SELECT p.organization_id, p.id
    FROM public.projects p
    ORDER BY p.created_at ASC
    LIMIT 2;
$$;

REVOKE ALL ON FUNCTION public.lookup_api_key_by_hash(VARCHAR) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.lookup_enabled_sso_by_domain(VARCHAR) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.list_project_kafka_mappings_for_collector() FROM PUBLIC;
REVOKE ALL ON FUNCTION public.list_projects_for_lag_fallback() FROM PUBLIC;

-- 3. Least-privilege grants for runtime non-owner role `flowtrace_app` (when provisioned).
--    No DDL privileges and no access to `flyway_schema_history`.
--    `audit_logs` allows SELECT and INSERT only (defense-in-depth alongside immutability trigger).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'flowtrace_app') THEN
        GRANT USAGE ON SCHEMA public TO flowtrace_app;

        GRANT SELECT, INSERT, UPDATE, DELETE ON
            public.organizations,
            public.users,
            public.organization_members,
            public.projects,
            public.api_keys,
            public.usage_records,
            public.golden_baselines,
            public.release_markers,
            public.alert_rules,
            public.alert_deliveries,
            public.saved_views,
            public.span_comments,
            public.issue_tracker_configs,
            public.exported_tickets,
            public.sso_configs,
            public.dlq_replays,
            public.project_kafka_mappings
        TO flowtrace_app;

        REVOKE UPDATE, DELETE, TRUNCATE ON public.audit_logs FROM flowtrace_app;
        GRANT SELECT, INSERT ON public.audit_logs TO flowtrace_app;

        REVOKE ALL ON public.flyway_schema_history FROM flowtrace_app;

        GRANT EXECUTE ON FUNCTION public.lookup_api_key_by_hash(VARCHAR) TO flowtrace_app;
        GRANT EXECUTE ON FUNCTION public.lookup_enabled_sso_by_domain(VARCHAR) TO flowtrace_app;
        GRANT EXECUTE ON FUNCTION public.list_project_kafka_mappings_for_collector() TO flowtrace_app;
        GRANT EXECUTE ON FUNCTION public.list_projects_for_lag_fallback() TO flowtrace_app;
    END IF;
END $$;
