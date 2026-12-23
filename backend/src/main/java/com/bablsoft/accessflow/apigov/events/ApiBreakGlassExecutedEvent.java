package com.bablsoft.accessflow.apigov.events;

import java.util.UUID;

/**
 * Published synchronously in the transaction that force-approves a break-glass API call (AF-500),
 * just before the call goes out. The workflow module listens in it to open the mandatory retro-review
 * ({@code break_glass_events}) — event-based so apigov does not depend on workflow (which would
 * close an access → apigov → workflow → access module cycle, AF-567).
 */
public record ApiBreakGlassExecutedEvent(
        UUID organizationId,
        UUID apiRequestId,
        UUID connectorId,
        UUID submitterUserId,
        String justification,
        UUID onBehalfOfUserId) {
}
