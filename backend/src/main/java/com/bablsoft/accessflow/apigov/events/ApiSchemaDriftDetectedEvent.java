package com.bablsoft.accessflow.apigov.events;

import java.util.UUID;

/**
 * A scheduled or manual refresh stored a new schema revision with at least one drift finding (#893).
 * {@code autoAccepted} is {@code true} when the schema's auto-accept opt-in already made the revision
 * the governed catalog (#1329) — the findings are then {@code ACCEPTED}, not open.
 */
public record ApiSchemaDriftDetectedEvent(UUID schemaId, UUID connectorId, UUID organizationId,
                                          UUID revisionId, int findingCount, boolean autoAccepted) {
}
