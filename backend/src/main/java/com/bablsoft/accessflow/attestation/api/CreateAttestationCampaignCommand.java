package com.bablsoft.accessflow.attestation.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Command to create a campaign. Carries the resolved organization + creator (from the JWT, never the
 * request body) plus the campaign definition. Business-rule invariants are validated in the compact
 * constructor; field-shape constraints (lengths, non-null) are mirrored on the web request DTO.
 */
public record CreateAttestationCampaignCommand(
        UUID organizationId,
        UUID createdBy,
        String name,
        String description,
        AttestationCampaignScope scope,
        UUID datasourceId,
        AttestationPendingDefault pendingDefault,
        Instant scheduledOpenAt,
        Instant dueAt,
        UUID connectorId) {

    /** Shape without a connector target (#1328). */
    public CreateAttestationCampaignCommand(UUID organizationId, UUID createdBy, String name,
                                            String description, AttestationCampaignScope scope,
                                            UUID datasourceId, AttestationPendingDefault pendingDefault,
                                            Instant scheduledOpenAt, Instant dueAt) {
        this(organizationId, createdBy, name, description, scope, datasourceId, pendingDefault,
                scheduledOpenAt, dueAt, null);
    }

    public CreateAttestationCampaignCommand {
        if (organizationId == null) {
            throw new IllegalArgumentException("organizationId is required");
        }
        if (createdBy == null) {
            throw new IllegalArgumentException("createdBy is required");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        if (scope == null) {
            throw new IllegalArgumentException("scope is required");
        }
        if (pendingDefault == null) {
            pendingDefault = AttestationPendingDefault.KEEP;
        }
        if (scheduledOpenAt == null || dueAt == null) {
            throw new IllegalArgumentException("scheduledOpenAt and dueAt are required");
        }
        if (!dueAt.isAfter(scheduledOpenAt)) {
            throw new IllegalArgumentException("dueAt must be after scheduledOpenAt");
        }
        validateTarget(scope, datasourceId, connectorId);
    }

    private static void validateTarget(AttestationCampaignScope scope, UUID datasourceId,
                                       UUID connectorId) {
        switch (scope) {
            case DATASOURCE -> {
                if (datasourceId == null) {
                    throw new IllegalAttestationScopeException(
                            "datasourceId is required for a DATASOURCE-scoped campaign");
                }
                if (connectorId != null) {
                    throw new IllegalAttestationScopeException(
                            "connectorId must be null for a DATASOURCE-scoped campaign");
                }
            }
            case CONNECTOR -> {
                if (connectorId == null) {
                    throw new IllegalAttestationScopeException(
                            "connectorId is required for a CONNECTOR-scoped campaign");
                }
                if (datasourceId != null) {
                    throw new IllegalAttestationScopeException(
                            "datasourceId must be null for a CONNECTOR-scoped campaign");
                }
            }
            case ORGANIZATION, ORGANIZATION_CONNECTORS -> {
                if (datasourceId != null || connectorId != null) {
                    throw new IllegalAttestationScopeException(
                            "datasourceId and connectorId must be null for an " + scope
                                    + "-scoped campaign");
                }
            }
        }
    }
}
