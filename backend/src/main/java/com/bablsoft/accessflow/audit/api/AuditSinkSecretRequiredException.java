package com.bablsoft.accessflow.audit.api;

/**
 * An update moved a sink to another host (scheme, host or port) without re-supplying the secret
 * that is sent there. The stored secret is never reused for a new target: someone who can edit
 * the sink but never saw the secret must not be able to redirect it. Names the secret field to
 * send again — never a value (HTTP 422).
 */
public class AuditSinkSecretRequiredException extends AuditSinkConfigException {

    private final String field;

    public AuditSinkSecretRequiredException(String field) {
        super("Config key '" + field + "' must be sent again when the sink's host changes");
        this.field = field;
    }

    public String field() {
        return field;
    }
}
