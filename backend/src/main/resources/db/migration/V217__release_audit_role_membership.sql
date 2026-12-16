-- #1420: make the audit_log role separation (V38) effective at the database layer.
--
-- Provisioning makes ${app_role} a member of ${audit_role} so a non-superuser can run V38's
-- `ALTER TABLE audit_log OWNER TO`. A member holds every privilege of the owner and can
-- SET ROLE to it, so while the membership exists V38's REVOKE does not bite: ${app_role} can
-- still INSERT, UPDATE, DELETE and TRUNCATE audit_log. Ownership has been transferred by now,
-- so the membership is dropped here.
--
-- A member cannot revoke its own membership. The provisioning scripts therefore ship
-- accessflow_provisioning.release_audit_membership(), a SECURITY DEFINER function owned by the role
-- that granted it. The direct REVOKE covers an application role that is a superuser or holds
-- ADMIN OPTION. When neither works (a database provisioned before #1420 and not yet repaired)
-- the migration warns instead of failing — see docs/09-deployment.md → "audit_log role
-- separation" → "Upgrading an existing deployment".

DO $$
DECLARE
    membership CONSTANT TEXT := $q$
        SELECT EXISTS (SELECT 1
                       FROM pg_auth_members m
                       JOIN pg_roles a ON a.oid = m.roleid
                       JOIN pg_roles u ON u.oid = m.member
                       WHERE a.rolname = '${audit_role}'
                         AND u.rolname = '${app_role}')$q$;
    is_member BOOLEAN;
BEGIN
    EXECUTE membership INTO is_member;
    IF NOT is_member THEN
        RETURN;
    END IF;

    BEGIN
        IF to_regprocedure('accessflow_provisioning.release_audit_membership()') IS NOT NULL THEN
            PERFORM accessflow_provisioning.release_audit_membership();
        END IF;
    EXCEPTION WHEN insufficient_privilege THEN
        NULL;
    END;

    EXECUTE membership INTO is_member;
    IF is_member THEN
        BEGIN
            EXECUTE format('REVOKE %I FROM %I', '${audit_role}', '${app_role}');
        EXCEPTION WHEN insufficient_privilege THEN
            NULL;
        END;
    END IF;

    EXECUTE membership INTO is_member;
    IF is_member THEN
        RAISE WARNING 'Role "%" is still a member of "%" and can therefore modify audit_log. Run as a database administrator: REVOKE "%" FROM "%"; — see docs/09-deployment.md → "audit_log role separation".',
            '${app_role}', '${audit_role}', '${audit_role}', '${app_role}';
    END IF;
END $$;
