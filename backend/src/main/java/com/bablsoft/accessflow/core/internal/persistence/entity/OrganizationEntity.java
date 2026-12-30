package com.bablsoft.accessflow.core.internal.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "organizations")
@Getter
@Setter
@NoArgsConstructor
public class OrganizationEntity {

    @Id
    private UUID id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(nullable = false, unique = true, length = 100)
    private String slug;

    // Per-org quotas (AF-456). NULL or 0 means unlimited; enforced at the service layer.
    @Column(name = "max_datasources")
    private Integer maxDatasources;

    @Column(name = "max_users")
    private Integer maxUsers;

    @Column(name = "max_queries_per_day")
    private Integer maxQueriesPerDay;

    @Column(name = "disabled", nullable = false)
    private boolean disabled = false;

    // Governance domains the org intends to use (AF-898). Database governance is always on and has
    // no flag; these two are an onboarding hint that only decides which first-run checklist steps
    // appear — never an entitlement over apigov / deploygov.
    @Column(name = "governs_apis", nullable = false)
    private boolean governsApis = false;

    @Column(name = "governs_deployments", nullable = false)
    private boolean governsDeployments = false;

    // Self-service surfaces the org offers (V235): the JIT "Request access" and "Request erasure"
    // flows. Visibility only, like the two flags above — they never gate the access or lifecycle
    // modules. On by default so an existing org keeps offering both.
    @Column(name = "offers_access_requests", nullable = false)
    private boolean offersAccessRequests = true;

    @Column(name = "offers_erasure_requests", nullable = false)
    private boolean offersErasureRequests = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
