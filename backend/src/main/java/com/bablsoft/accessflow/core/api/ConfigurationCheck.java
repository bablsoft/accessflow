package com.bablsoft.accessflow.core.api;

/**
 * Every check of the configuration checkup (#1462, epic #1461). One closed catalog for all modules,
 * as {@link Permission} is: the module that owns a fact evaluates it through a
 * {@link ConfigurationHealthContributor}, and exactly one contributor declares each value.
 *
 * <p>The names are the wire codes, and clients key their texts on them. Within one severity the
 * declaration order is the order checks are reported in.
 */
public enum ConfigurationCheck {

    /** {@code ENCRYPTION_KEY} is the demo key published in the root {@code docker-compose.yml}. */
    ENCRYPTION_KEY_DEMO(ConfigurationArea.SYSTEM, ConfigurationSeverity.CRITICAL),
    /** {@code JWT_PRIVATE_KEY} is the demo key published in the root {@code docker-compose.yml}. */
    JWT_KEY_DEMO(ConfigurationArea.SYSTEM, ConfigurationSeverity.CRITICAL),
    /**
     * An active datasource bound to a review plan of another organization, left by an earlier release.
     * No reviewer is accepted there, so a query that needs approval can only time out.
     */
    DATASOURCE_FOREIGN_REVIEW_PLAN(ConfigurationArea.DATASOURCES, ConfigurationSeverity.CRITICAL),
    /** A plan in use that requires human approval and names no approver. */
    REVIEW_PLAN_NO_APPROVER_RULES(ConfigurationArea.REVIEW_PLANS, ConfigurationSeverity.CRITICAL),
    /** A stage with fewer eligible approvers than approvals required: no request can pass it. */
    REVIEW_STAGE_APPROVER_SHORTFALL(ConfigurationArea.REVIEW_PLANS, ConfigurationSeverity.CRITICAL),
    /**
     * An active datasource with no review plan. A warning, not critical: a holder of
     * {@link Permission#REVIEW_OVERRIDE} can still decide its queries, and they time out (#1517).
     */
    DATASOURCE_NO_REVIEW_PLAN(ConfigurationArea.DATASOURCES, ConfigurationSeverity.WARNING),
    /**
     * A stage with exactly as many eligible approvers as approvals required: a request submitted by
     * one of them can never collect enough, because nobody approves their own request.
     */
    REVIEW_STAGE_SELF_APPROVAL_GAP(ConfigurationArea.REVIEW_PLANS, ConfigurationSeverity.WARNING),
    /** A stage with enough eligible approvers, all of them service accounts. */
    REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY(ConfigurationArea.REVIEW_PLANS, ConfigurationSeverity.WARNING),
    /** A newer stable release is known. */
    UPDATE_AVAILABLE(ConfigurationArea.SYSTEM, ConfigurationSeverity.INFO);

    private final ConfigurationArea area;
    private final ConfigurationSeverity severity;

    ConfigurationCheck(ConfigurationArea area, ConfigurationSeverity severity) {
        this.area = area;
        this.severity = severity;
    }

    public ConfigurationArea area() {
        return area;
    }

    public ConfigurationSeverity severity() {
        return severity;
    }
}
