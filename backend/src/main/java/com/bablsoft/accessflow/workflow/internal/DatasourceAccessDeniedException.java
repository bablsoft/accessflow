package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.workflow.api.StatementCapability;
import org.springframework.security.access.AccessDeniedException;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * A statement the submitter's datasource permission does not cover (#1447). The message is the
 * localized detail, resolved at the throw site. Stays an {@link AccessDeniedException} so callers
 * that catch that type, such as the recurring-series recheck, keep refusing on it.
 */
public final class DatasourceAccessDeniedException extends AccessDeniedException {

    private final DatasourceAccessDenialReason reason;
    private final UUID datasourceId;
    private final StatementCapability capability;
    private final List<String> objects;
    private final boolean requestable;

    public DatasourceAccessDeniedException(String message, DatasourceAccessDenialReason reason,
                                           UUID datasourceId, StatementCapability capability,
                                           Collection<String> objects, boolean requestable) {
        super(message);
        this.reason = reason;
        this.datasourceId = datasourceId;
        this.capability = capability;
        this.objects = List.copyOf(objects);
        this.requestable = requestable;
    }

    public DatasourceAccessDenialReason reason() {
        return reason;
    }

    public UUID datasourceId() {
        return datasourceId;
    }

    /** What the statement needs, whichever check refused it. */
    public StatementCapability capability() {
        return capability;
    }

    /** The refused table, column or shape names; empty when the refusal is not about one. */
    public List<String> objects() {
        return objects;
    }

    /** Whether an approved JIT access request could cure the refusal. */
    public boolean requestable() {
        return requestable;
    }
}
