package com.bablsoft.accessflow.audit.internal;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Finds {@code audit_log} without the {@code search_path}. A bare name resolves through the
 * path, where a schema named after the connecting role stands before the migrated one, so the
 * name alone does not say which relation a statement reaches. The table is found by what only
 * the audit role can give it: an ordinary, permanent table that the writer's own role owns.
 * Asked on the writer's connection, with every operator named by its schema, so that the answer
 * does not depend on that connection's {@code search_path} either.
 */
@Component
class AuditTable {

    private static final String FIND = "select n.nspname, c.oid::pg_catalog.int8 "
            + "from pg_catalog.pg_class c "
            + "join pg_catalog.pg_namespace n on n.oid operator(pg_catalog.=) c.relnamespace "
            + "join pg_catalog.pg_roles r on r.oid operator(pg_catalog.=) c.relowner "
            + "where c.relname operator(pg_catalog.=) 'audit_log'::pg_catalog.name "
            + "and c.relkind operator(pg_catalog.=) 'r'::pg_catalog.\"char\" "
            + "and c.relpersistence operator(pg_catalog.=) 'p'::pg_catalog.\"char\" "
            + "and r.rolname operator(pg_catalog.=) session_user";

    private final JdbcTemplate auditJdbcTemplate;
    private volatile String qualifiedName;

    AuditTable(@Qualifier("auditJdbcTemplate") JdbcTemplate auditJdbcTemplate) {
        this.auditJdbcTemplate = auditJdbcTemplate;
    }

    /**
     * Without the table every audit write fails, and most callers only log that. So the backend
     * does not start when the audit pool's role owns no {@code audit_log}, or more than one.
     */
    @EventListener(ApplicationReadyEvent.class)
    void requireAtStartup() {
        qualifiedName();
    }

    /** The table's name with its schema, quoted, for the writer's statements. */
    String qualifiedName() {
        var name = qualifiedName;
        if (name == null) {
            name = '"' + find().schema().replace("\"", "\"\"") + "\".audit_log";
            qualifiedName = name;
        }
        return name;
    }

    /** Whether {@code oid} is the table: what a reader's bare {@code audit_log} resolved to. */
    boolean is(Long oid) {
        return oid != null && oid == find().oid();
    }

    private Found find() {
        List<Found> found = auditJdbcTemplate.query(FIND,
                (rs, rowNum) -> new Found(rs.getString(1), rs.getLong(2)));
        if (found.size() != 1) {
            throw new IllegalStateException("Expected one audit_log table owned by the audit role "
                    + "(AUDIT_DB_USER), found " + found.size()
                    + " - see docs/09-deployment.md, \"audit_log role separation\"");
        }
        return found.getFirst();
    }

    private record Found(String schema, long oid) {
    }
}
