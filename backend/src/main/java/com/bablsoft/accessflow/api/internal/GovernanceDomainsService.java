package com.bablsoft.accessflow.api.internal;

import java.util.UUID;

/** Read and update the organization's governance-domain hints (#926) and self-service surfaces. */
public interface GovernanceDomainsService {

    GovernanceDomainsView get(UUID organizationId);

    /**
     * The two governance-domain flags are always replaced. The two self-service surface flags are
     * optional: a {@code null} leaves the stored value unchanged, so an older client that only
     * knows the governance domains cannot reset them.
     */
    GovernanceDomainsView update(UUID organizationId, boolean governsApis, boolean governsDeployments,
                                 Boolean offersAccessRequests, Boolean offersErasureRequests);
}
