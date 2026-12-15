package com.bablsoft.accessflow.attestation.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Read model of an attestation campaign exposed to other modules and (via a web response mapper)
 * the API. {@code itemCounts} are populated for single-campaign reads and may be zero on list rows
 * where aggregation is skipped. {@code datasourceId} is set only for a {@code DATASOURCE} campaign and
 * {@code connectorId} only for a {@code CONNECTOR} campaign (#1328).
 */
public record AttestationCampaignView(
        UUID id,
        UUID organizationId,
        String name,
        String description,
        AttestationCampaignScope scope,
        UUID datasourceId,
        String datasourceName,
        AttestationCampaignStatus status,
        AttestationPendingDefault pendingDefault,
        Instant scheduledOpenAt,
        Instant dueAt,
        Instant openedAt,
        Instant closedAt,
        int totalItems,
        int pendingItems,
        int certifiedItems,
        int revokedItems,
        UUID createdBy,
        Instant createdAt,
        UUID connectorId,
        String connectorName) {

    /** Shape without the connector target (#1328) — datasource and organization campaigns. */
    public AttestationCampaignView(UUID id, UUID organizationId, String name, String description,
                                   AttestationCampaignScope scope, UUID datasourceId,
                                   String datasourceName, AttestationCampaignStatus status,
                                   AttestationPendingDefault pendingDefault, Instant scheduledOpenAt,
                                   Instant dueAt, Instant openedAt, Instant closedAt, int totalItems,
                                   int pendingItems, int certifiedItems, int revokedItems,
                                   UUID createdBy, Instant createdAt) {
        this(id, organizationId, name, description, scope, datasourceId, datasourceName, status,
                pendingDefault, scheduledOpenAt, dueAt, openedAt, closedAt, totalItems, pendingItems,
                certifiedItems, revokedItems, createdBy, createdAt, null, null);
    }
}
