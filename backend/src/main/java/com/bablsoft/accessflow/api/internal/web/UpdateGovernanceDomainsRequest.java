package com.bablsoft.accessflow.api.internal.web;

import jakarta.validation.constraints.NotNull;

/**
 * Request body for the governance-domain toggles (#926). Both governance-domain flags are always
 * sent; the two self-service surface flags are optional, and an omitted one is left unchanged.
 */
record UpdateGovernanceDomainsRequest(
        @NotNull(message = "{validation.governance_domains.governs_apis_required}")
        Boolean governsApis,
        @NotNull(message = "{validation.governance_domains.governs_deployments_required}")
        Boolean governsDeployments,
        Boolean offersAccessRequests,
        Boolean offersErasureRequests) {
}
