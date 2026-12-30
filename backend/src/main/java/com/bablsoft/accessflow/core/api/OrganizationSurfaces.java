package com.bablsoft.accessflow.core.api;

/**
 * What an organization governs and which self-service surfaces it offers, read in one go — the
 * governance-domain hints (AF-898, #926) and the self-service surface flags. Visibility hints only,
 * never an entitlement.
 */
public record OrganizationSurfaces(boolean governsApis,
                                   boolean governsDeployments,
                                   boolean offersAccessRequests,
                                   boolean offersErasureRequests) {

    /** A missing organization governs and offers nothing. */
    public static final OrganizationSurfaces NONE = new OrganizationSurfaces(false, false, false, false);
}
