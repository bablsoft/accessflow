package com.bablsoft.accessflow.apigov.events;

import java.time.Instant;
import java.util.UUID;

/**
 * Published once per stale episode when a connector's AccessFlow-stored secrets pass the configured
 * max age (#1019). Consumed by notifications, which fans out to org admins. Carries no secret material
 * — only when the secrets were last rotated.
 */
public record ApiConnectorSecretStaleEvent(UUID connectorId, UUID organizationId,
                                           Instant credentialsRotatedAt) {
}
