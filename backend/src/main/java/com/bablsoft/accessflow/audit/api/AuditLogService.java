package com.bablsoft.accessflow.audit.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Single entry point for recording and querying audit events. Implementations write append-only
 * rows to {@code audit_log}; reads are always scoped to the caller's organization.
 */
public interface AuditLogService {

    /**
     * Persists a new audit row. Returns the generated row id. Implementations must never throw out
     * of the workflow that triggered the audit — callers may still wrap calls in try/catch as a
     * defensive measure for system-driven listeners that must not propagate failures.
     */
    UUID record(AuditEntry entry);

    /**
     * Reads audit rows scoped to {@code organizationId}, optionally filtered by {@code filter}.
     * Cross-tenant reads are forbidden — the implementation must always AND the org clause.
     */
    PageResponse<AuditLogView> query(UUID organizationId, AuditLogQuery filter,
                                     PageRequest pageRequest);

    /**
     * Walks the HMAC-SHA256 hash chain for {@code organizationId} in ASC {@code created_at} order
     * over the optional {@code [from, to)} window and returns the verification outcome. Rows
     * written before V26 keep NULL hashes and are skipped as "pre-chain". The first row with a
     * non-null {@code current_hash} anchors the chain and must have {@code previous_hash IS NULL}.
     */
    AuditLogVerificationResult verify(UUID organizationId, Instant from, Instant to);

    /**
     * Walks the full hash chain of every organization present in {@code audit_log} (no time
     * window) and returns one {@link AuditChainVerificationSummary} per organization, ordered by
     * organization id. Intended for post-restore integrity sweeps (AF-458) — see the startup
     * verifier gated by {@code accessflow.audit.verify-chain-on-startup}.
     *
     * @throws AuditChainUnverifiableException when row-level security is switched on for
     *         {@code audit_log}, so that even the list of organizations cannot be relied on
     */
    List<AuditChainVerificationSummary> verifyAllOrganizations();
}
