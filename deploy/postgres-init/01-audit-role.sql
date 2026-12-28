-- Provisions the dedicated `accessflow_audit` Postgres role used by AccessFlow's audit
-- module to INSERT into audit_log. Consumed by the postgres image's
-- /docker-entrypoint-initdb.d/ mechanism — runs once, on the first init of the data
-- volume, as POSTGRES_USER (which the image creates as a superuser).
--
-- The matching V38__audit_log_role_separation.sql Flyway migration transfers ownership
-- of audit_log to this role and revokes UPDATE/DELETE/TRUNCATE from the general DB_USER,
-- so the role MUST exist before the backend boots and runs migrations.
--
-- Idempotent: re-run it by hand as a superuser to repair a database provisioned by an
-- older copy of this script (issue #1420).
--
-- In the bundled compose stacks the application role IS POSTGRES_USER, a superuser, which
-- no grant can restrict — there the role separation documents intent only. It bites when
-- DB_USER is an ordinary role, as in the Helm chart or an external Postgres.
--
-- The role name + password here match the defaults baked into the backend's
-- application.yml (accessflow.audit.datasource.{username,password}) and the
-- docker-compose backend env vars AUDIT_DB_USER / AUDIT_DB_PASSWORD. Override all three
-- in lock-step for production deployments. See docs/09-deployment.md → "audit_log role
-- separation".

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'accessflow_audit') THEN
        CREATE ROLE accessflow_audit LOGIN PASSWORD 'accessflow_audit';
    END IF;
END $$;

GRANT CONNECT ON DATABASE accessflow TO accessflow_audit;
GRANT USAGE ON SCHEMA public TO accessflow_audit;

-- The owner of a schema may DROP any table in it, whoever owns the table. The application
-- role normally owns `public` (through pg_database_owner), which would let it drop
-- audit_log wholesale. Hand the schema to the administrator running this script and leave
-- the application role the CREATE it needs for Flyway. (A no-op in the bundled compose
-- stacks, where the application role is that administrator.)
ALTER SCHEMA public OWNER TO CURRENT_USER;
GRANT USAGE, CREATE ON SCHEMA public TO accessflow;

-- A role that may create a schema can put a relation named audit_log where a bare name finds it
-- before this one. The application role needs no schema of its own (Flyway creates in `public`),
-- so it gets neither the database's ownership, which carries that right, nor the right itself.
-- (A no-op in the bundled compose stacks, where the application role is a superuser.)
DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I OWNER TO CURRENT_USER', current_database());
    EXECUTE format('REVOKE CREATE ON DATABASE %I FROM accessflow', current_database());
END $$;

-- A non-superuser application role can only run V38's `ALTER TABLE … OWNER TO` while it
-- is a member of the audit role, and while that role holds CREATE on the schema. A member
-- also holds every privilege of the owner (and can SET ROLE to it), so neither may
-- outlive the transfer: grant them only until V38 has handed audit_log over, and take
-- them away afterwards.
DO $$
DECLARE
    v38_applied BOOLEAN := FALSE;
    transferred BOOLEAN;
BEGIN
    IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM public.flyway_schema_history
                                WHERE version = ''38'' AND success)' INTO v38_applied;
    END IF;
    SELECT EXISTS (SELECT 1
                   FROM pg_class c
                   JOIN pg_namespace n ON n.oid = c.relnamespace
                   WHERE n.nspname = 'public'
                     AND c.relname = 'audit_log'
                     AND pg_get_userbyid(c.relowner) = 'accessflow_audit')
    INTO transferred;

    IF v38_applied OR transferred THEN
        REVOKE accessflow_audit FROM accessflow;
        REVOKE CREATE ON SCHEMA public FROM accessflow_audit;
    ELSE
        GRANT accessflow_audit TO accessflow;
        GRANT CREATE ON SCHEMA public TO accessflow_audit;
    END IF;
END $$;

-- A member cannot revoke its own membership, so V217__release_audit_role_membership.sql
-- (which runs as the application role, right after V38 on a fresh install) calls this
-- function instead. It runs with the privileges of the role that granted the membership
-- and can do nothing but revoke it (and the audit role's CREATE on the schema). It lives in its own schema because Flyway refuses to
-- initialise a `public` schema that already contains objects.
CREATE SCHEMA IF NOT EXISTS accessflow_provisioning;
GRANT USAGE ON SCHEMA accessflow_provisioning TO accessflow;

CREATE OR REPLACE FUNCTION accessflow_provisioning.release_audit_membership() RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog
AS $$
BEGIN
    REVOKE accessflow_audit FROM accessflow;
    REVOKE CREATE ON SCHEMA public FROM accessflow_audit;
END $$;

REVOKE ALL ON FUNCTION accessflow_provisioning.release_audit_membership() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION accessflow_provisioning.release_audit_membership() TO accessflow;
