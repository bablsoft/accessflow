package com.bablsoft.accessflow.audit.api;

/**
 * The audit chain cannot be verified at all, as opposed to verified and found broken. Thrown by the
 * all-organizations sweep when row-level security is switched on for {@code audit_log}: the sweep
 * learns which organizations exist from that table, under the same policies.
 */
public class AuditChainUnverifiableException extends RuntimeException {

    public AuditChainUnverifiableException(String message) {
        super(message);
    }
}
