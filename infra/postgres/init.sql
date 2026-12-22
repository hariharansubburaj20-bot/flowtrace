-- PostgreSQL initialization for FlowTrace
CREATE EXTENSION IF NOT EXISTS "pgcrypto";

-- Idempotent least-privilege non-owner runtime role for API, Ingestion, and Processor.
-- NOTE: docker-entrypoint-initdb.d scripts run only on fresh PostgreSQL data volumes.
-- On existing volumes, execute this block manually before switching runtime credentials.
-- In staging/production, set/rotate the password via secret manager (ALTER ROLE flowtrace_app WITH PASSWORD '...').
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'flowtrace_app') THEN
        CREATE ROLE flowtrace_app
            LOGIN
            NOSUPERUSER
            NOCREATEDB
            NOCREATEROLE
            NOREPLICATION
            NOBYPASSRLS
            PASSWORD 'flowtrace_app_dev_password';
    END IF;
END
$$;

GRANT USAGE ON SCHEMA public TO flowtrace_app;
REVOKE CREATE ON SCHEMA public FROM flowtrace_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO flowtrace_app;
