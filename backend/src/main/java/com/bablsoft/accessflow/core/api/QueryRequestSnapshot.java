package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Cross-module DTO carrying the fields of a query request that other modules need to read.
 * Lets modules outside {@code core} (e.g. {@code ai}) access query state without touching
 * {@code core/internal} JPA entities.
 */
public record QueryRequestSnapshot(
        UUID id,
        UUID datasourceId,
        UUID organizationId,
        UUID submittedByUserId,
        String sqlText,
        QueryType queryType,
        boolean transactional,
        QueryStatus status,
        Instant scheduledFor,
        String submittedIp,
        String submittedUserAgent,
        boolean ciCdOrigin,
        String recurrenceRule,
        Instant recurrenceUntil,
        Instant recurrenceNextRunAt,
        UUID recurringParentId,
        /** The human an API-key submitter acted for (#874), null for a human submission. */
        UUID onBehalfOfUserId,
        /**
         * Set on an {@code APPROVED} query once it has been sent to the target and until its
         * outcome is recorded (#1398): such a query must never be run again.
         */
        Instant executionStartedAt) {

    /** Backward-compatible constructor without the #1398 execution-started stamp. */
    public QueryRequestSnapshot(UUID id, UUID datasourceId, UUID organizationId,
                                UUID submittedByUserId, String sqlText, QueryType queryType,
                                boolean transactional, QueryStatus status, Instant scheduledFor,
                                String submittedIp, String submittedUserAgent, boolean ciCdOrigin,
                                String recurrenceRule, Instant recurrenceUntil,
                                Instant recurrenceNextRunAt, UUID recurringParentId,
                                UUID onBehalfOfUserId) {
        this(id, datasourceId, organizationId, submittedByUserId, sqlText, queryType, transactional,
                status, scheduledFor, submittedIp, submittedUserAgent, ciCdOrigin,
                recurrenceRule, recurrenceUntil, recurrenceNextRunAt, recurringParentId,
                onBehalfOfUserId, null);
    }

    /** Backward-compatible constructor without the #874 on-behalf-of principal. */
    public QueryRequestSnapshot(UUID id, UUID datasourceId, UUID organizationId,
                                UUID submittedByUserId, String sqlText, QueryType queryType,
                                boolean transactional, QueryStatus status, Instant scheduledFor,
                                String submittedIp, String submittedUserAgent, boolean ciCdOrigin,
                                String recurrenceRule, Instant recurrenceUntil,
                                Instant recurrenceNextRunAt, UUID recurringParentId) {
        this(id, datasourceId, organizationId, submittedByUserId, sqlText, queryType, transactional,
                status, scheduledFor, submittedIp, submittedUserAgent, ciCdOrigin,
                recurrenceRule, recurrenceUntil, recurrenceNextRunAt, recurringParentId, null, null);
    }

    /** Backward-compatible constructor without the #627 recurrence fields (defaults to absent). */
    public QueryRequestSnapshot(UUID id, UUID datasourceId, UUID organizationId,
                                UUID submittedByUserId, String sqlText, QueryType queryType,
                                boolean transactional, QueryStatus status, Instant scheduledFor,
                                String submittedIp, String submittedUserAgent, boolean ciCdOrigin) {
        this(id, datasourceId, organizationId, submittedByUserId, sqlText, queryType, transactional,
                status, scheduledFor, submittedIp, submittedUserAgent, ciCdOrigin,
                null, null, null, null, null, null);
    }
}
