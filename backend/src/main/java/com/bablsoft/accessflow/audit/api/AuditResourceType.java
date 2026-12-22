package com.bablsoft.accessflow.audit.api;

/**
 * Resource categories referenced by audit rows. {@link #dbValue()} is the snake_case form persisted
 * in {@code audit_log.resource_type} so the column matches the convention used elsewhere in the
 * schema.
 */
public enum AuditResourceType {
    QUERY_REQUEST("query_request"),
    DATASOURCE("datasource"),
    USER("user"),
    API_KEY("api_key"),
    PERMISSION("permission"),
    REVIEW_PLAN("review_plan"),
    REVIEW_DELEGATION("review_delegation"),
    NOTIFICATION_CHANNEL("notification_channel"),
    AI_CONFIG("ai_config"),
    KNOWLEDGE_DOCUMENT("knowledge_document"),
    CUSTOM_JDBC_DRIVER("custom_jdbc_driver"),
    SYSTEM_SMTP("system_smtp"),
    USER_INVITATION("user_invitation"),
    ORGANIZATION("organization"),
    OAUTH2_CONFIG("oauth2_config"),
    SAML_CONFIG("saml_config"),
    LANGFUSE_CONFIG("langfuse_config"),
    HELP_AGENT_CONFIG("help_agent_config"),
    AUDIT_LOG("audit_log"),
    USER_GROUP("user_group"),
    ROLE("role"),
    DATASOURCE_REVIEWER("datasource_reviewer"),
    QUERY_TEMPLATE("query_template"),
    SLACK_APP_CONFIG("slack_app_config"),
    ACCESS_GRANT_REQUEST("access_grant_request"),
    MASKING_POLICY("masking_policy"),
    ROUTING_POLICY("routing_policy"),
    DECISION_HOOK("decision_hook"),
    SQL_REVIEW_RULESET("sql_review_ruleset"),
    SQL_REVIEW_RULE("sql_review_rule"),
    SERVICE_ACCOUNT("service_account"),
    ROW_SECURITY_POLICY("row_security_policy"),
    ROW_LIMIT_POLICY("row_limit_policy"),
    DATA_BUDGET("data_budget"),
    CONNECTOR("connector"),
    QUERY_COMMENT("query_comment"),
    DATA_CLASSIFICATION_TAG("data_classification_tag"),
    COMPLIANCE_REPORT("compliance_report"),
    BEHAVIOR_ANOMALY("behavior_anomaly"),
    BREAK_GLASS_EVENT("break_glass_event"),
    DASHBOARD_SUMMARY("dashboard_summary"),
    ATTESTATION_CAMPAIGN("attestation_campaign"),
    ATTESTATION_ITEM("attestation_item"),
    GRANT_USAGE_SUMMARY("grant_usage_summary"),
    API_CONNECTOR("api_connector"),
    API_ROUTING_POLICY("api_routing_policy"),
    API_REQUEST("api_request"),
    API_CALL_TEMPLATE("api_call_template"),
    RETENTION_POLICY("retention_policy"),
    DELETION_REQUEST("deletion_request"),
    REQUEST_GROUP("request_group"),
    QUERY_TICKET("query_ticket"),
    DEPLOYMENT_TICKET("deployment_ticket"),
    DISCOVERY_FINDING("discovery_finding"),
    SCIM_CONFIG("scim_config"),
    SCIM_TOKEN("scim_token"),
    EXPORT_POLICY("export_policy"),
    AUDIT_SINK("audit_sink"),
    DEPLOYMENT_PIPELINE("deployment_pipeline"),
    DEPLOYMENT_REQUEST("deployment_request"),
    DEPLOYMENT_ROLLBACK_REVIEW("deployment_rollback_review"),
    /** #882: a schema change set — authored once, promoted along a pipeline (epic #870). */
    SCHEMA_CHANGE_SET("schema_change_set"),
    /** #880: one promotion of a schema change set to a deployment environment (epic #870). */
    SCHEMA_CHANGE_PROMOTION("schema_change_promotion"),
    /** #881: one drift scan of one deployment environment (epic #870). */
    SCHEMA_DRIFT_SCAN("schema_drift_scan"),
    /** #881: one drifted object path, acknowledged by an admin. */
    SCHEMA_DRIFT_FINDING("schema_drift_finding"),
    /** #881: a pipeline's drift scan configuration. */
    SCHEMA_DRIFT_CONFIG("schema_drift_config"),
    /** #1423: an organization's network-zone settings. */
    NETWORK_ZONE_SETTINGS("network_zone_settings");

    private final String dbValue;

    AuditResourceType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static AuditResourceType fromDbValue(String value) {
        for (var type : values()) {
            if (type.dbValue.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown audit resource type: " + value);
    }
}
