package com.bablsoft.accessflow.bootstrap.internal.spec;

/**
 * The bootstrapped organization. {@code governsApis} / {@code governsDeployments} are the
 * governance-domain hints (AF-898) that decide which discovery surfaces the frontend offers
 * (#926); {@code offersAccessRequests} / {@code offersErasureRequests} decide whether it offers the
 * self-service "Request access" / "Request erasure" surfaces. All four are visibility only. A
 * {@code null} leaves whatever the row already holds, so an operator who does not set them keeps
 * the provisioning defaults (both domains off, both self-service surfaces on).
 */
public record OrganizationSpec(
        String name,
        String slug,
        Boolean governsApis,
        Boolean governsDeployments,
        Boolean offersAccessRequests,
        Boolean offersErasureRequests
) {
}
