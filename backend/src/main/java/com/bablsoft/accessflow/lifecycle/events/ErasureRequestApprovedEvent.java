package com.bablsoft.accessflow.lifecycle.events;

import java.util.UUID;

/**
 * Published when a deletion request is approved. {@code requestedBy} is the submitter (notified);
 * {@code datasourceId} is the datasource the request was filed on, which that notice names.
 */
public record ErasureRequestApprovedEvent(UUID requestId, UUID organizationId, UUID reviewerId,
                                          UUID requestedBy, UUID datasourceId) {
}
