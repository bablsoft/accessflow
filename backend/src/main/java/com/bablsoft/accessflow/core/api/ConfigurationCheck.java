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
     * No reviewer is accepted there.
     */
    DATASOURCE_FOREIGN_REVIEW_PLAN(ConfigurationArea.DATASOURCES, ConfigurationSeverity.CRITICAL),
    /** A plan in use that requires human approval and names no approver. */
    REVIEW_PLAN_NO_APPROVER_RULES(ConfigurationArea.REVIEW_PLANS, ConfigurationSeverity.CRITICAL),
    /** A stage with fewer eligible approvers than the plan requires approvals. */
    REVIEW_STAGE_APPROVER_SHORTFALL(ConfigurationArea.REVIEW_PLANS, ConfigurationSeverity.CRITICAL),
    /**
     * An active datasource whose driver or engine plugin is neither cached nor downloadable: offline
     * mode, a cache directory that cannot be written, or a connector the catalog no longer has.
     */
    DATASOURCE_ENGINE_UNAVAILABLE(ConfigurationArea.CONNECTORS, ConfigurationSeverity.CRITICAL),
    /** SAML is switched on without an IdP signing certificate, so nobody can sign in with it. */
    SAML_ACTIVE_WITHOUT_CERTIFICATE(ConfigurationArea.SAML, ConfigurationSeverity.CRITICAL),
    /** The IdP signing certificate of an active SAML configuration has expired or cannot be read. */
    SAML_IDP_CERTIFICATE_EXPIRED(ConfigurationArea.SAML, ConfigurationSeverity.CRITICAL),
    /** The certificate AccessFlow signs SAML requests with has expired or cannot be read. */
    SAML_SP_CERTIFICATE_EXPIRED(ConfigurationArea.SAML, ConfigurationSeverity.CRITICAL),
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
    /** An active datasource on which at least half of the last day's queries failed. */
    DATASOURCE_HIGH_ERROR_RATE(ConfigurationArea.DATASOURCES, ConfigurationSeverity.WARNING),
    /** A read replica that the node answering the request has taken out of rotation. */
    DATASOURCE_REPLICA_DOWN(ConfigurationArea.DATASOURCES, ConfigurationSeverity.WARNING),
    /** No active notification channel and no system SMTP, so nothing is delivered to email or chat. */
    NOTIFICATION_NO_ACTIVE_CHANNEL(ConfigurationArea.NOTIFICATION_CHANNELS, ConfigurationSeverity.WARNING),
    /** An active channel that gave up on at least one delivery in the last day. */
    NOTIFICATION_DELIVERY_FAILING(ConfigurationArea.NOTIFICATION_CHANNELS, ConfigurationSeverity.WARNING),
    /** An enabled audit sink whose last few deliveries all failed. */
    AUDIT_SINK_FAILING(ConfigurationArea.AUDIT_SINKS, ConfigurationSeverity.WARNING),
    /** The IdP signing certificate of an active SAML configuration expires soon. */
    SAML_IDP_CERTIFICATE_EXPIRING(ConfigurationArea.SAML, ConfigurationSeverity.WARNING),
    /** The certificate AccessFlow signs SAML requests with expires soon. */
    SAML_SP_CERTIFICATE_EXPIRING(ConfigurationArea.SAML, ConfigurationSeverity.WARNING),
    /** SCIM is switched on without an active token, so the IdP cannot authenticate. */
    SCIM_ENABLED_WITHOUT_TOKEN(ConfigurationArea.SCIM, ConfigurationSeverity.WARNING),
    /** An AI configuration that cannot run an analysis, usually for want of an API key. */
    AI_CONFIG_UNUSABLE(ConfigurationArea.AI_CONFIGS, ConfigurationSeverity.WARNING),
    /** At least half of the last day's AI analyses failed. */
    AI_ANALYSIS_FAILING(ConfigurationArea.AI_CONFIGS, ConfigurationSeverity.WARNING),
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
