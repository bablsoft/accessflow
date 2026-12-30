package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Read model for an organization exposed to the cross-org platform management endpoints (AF-456).
 * Quota fields are nullable; a {@code null} (or {@code 0}) limit means "unlimited". The two
 * {@code offers*} flags are the self-service surfaces the org offers (JIT access requests, erasure
 * requests) — visibility only, never enforcement.
 */
public record OrganizationView(
        UUID id,
        String name,
        String slug,
        boolean disabled,
        Integer maxDatasources,
        Integer maxUsers,
        Integer maxQueriesPerDay,
        boolean governsApis,
        boolean governsDeployments,
        boolean offersAccessRequests,
        boolean offersErasureRequests,
        Instant createdAt,
        Instant updatedAt
) {}
