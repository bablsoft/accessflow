package com.bablsoft.accessflow.notifications.api;

public enum NotificationEventType {
    QUERY_SUBMITTED,
    QUERY_APPROVED,
    QUERY_REJECTED,
    QUERY_ESCALATED,
    /** Recurring occurrence completed (#627) — result delivery to the submitter. */
    QUERY_EXECUTED,
    REVIEW_TIMEOUT,
    /**
     * #622: a request has sat in {@code PENDING_REVIEW} past its plan's
     * {@code escalation_after_hours}. Fired once per request, before the hard approval timeout.
     * Advisory — escalation never widens who may approve.
     */
    REVIEW_ESCALATED,
    /**
     * #622: a reminder to reviewers who have not yet decided, on the plan's
     * {@code nudge_interval_hours} cadence or sent by the submitter (#1455).
     */
    REVIEW_NUDGE,
    /**
     * #1365: an approval completed a non-final stage of a multi-stage plan — tells the next stage's
     * approvers it is their turn. Never pages, never opens a ticket.
     */
    REVIEW_STAGE_ADVANCED,
    AI_HIGH_RISK,
    ACCESS_REQUEST_SUBMITTED,
    ACCESS_REQUEST_APPROVED,
    ACCESS_REQUEST_REJECTED,
    ACCESS_GRANT_EXPIRED,
    ACCESS_GRANT_REVOKED,
    ANOMALY_DETECTED,
    /**
     * A standing grant crossed the staleness threshold (#625). Advisory nudge to org admins — never
     * pages, never opens a ticket, and never revokes anything.
     */
    GRANT_STALE,
    SENSITIVE_RESULT_EXPORTED,
    BREAK_GLASS_EXECUTED,
    WEEKLY_DIGEST,
    ATTESTATION_CAMPAIGN_OPENED,
    API_REQUEST_SUBMITTED,
    API_REQUEST_APPROVED,
    API_REQUEST_EXECUTED,
    API_REQUEST_FAILED,
    API_CONNECTOR_OAUTH2_TOKEN_FAILED,
    /** A schema refresh stored a revision with drift findings (#893/#895) — org admins, never pages. */
    API_CONNECTOR_DRIFT,
    /** A connector's health probes crossed the failure threshold (#894/#895) — org admins; pages via CONNECTOR_DOWN. */
    API_CONNECTOR_UNHEALTHY,
    /** Month-to-date spend first reached a connector's monthly budget (#973) — org admins, once a month, never pages. */
    API_CONNECTOR_BUDGET_EXCEEDED,
    /** A connector's stored secrets passed the configured max age (#1019) — org admins, once per episode, never pages. */
    API_CONNECTOR_SECRET_STALE,

    ERASURE_APPROVED,

    /** A deployment reached {@code PENDING_REVIEW} (#695) — fans out to its eligible reviewers. */
    DEPLOYMENT_SUBMITTED,
    /** A deployment was approved (reviewer quorum or routing policy) — notifies the submitter. */
    DEPLOYMENT_APPROVED,
    /**
     * A deployment was rejected — by a reviewer, a routing policy, a freeze window, or the review
     * timeout. Notifies the submitter.
     */
    DEPLOYMENT_REJECTED,
    /**
     * The pipeline reported a {@code FAILED} or {@code ROLLED_BACK} outcome (#695) — notifies the
     * reviewers who approved the deployment, so the people who granted it learn it went wrong.
     */
    DEPLOYMENT_OUTCOME_FAILED,
    /**
     * A break-glass deployment force-approved and released past review (#695) — instant fanout to
     * every active org admin including PagerDuty, mirroring {@code BREAK_GLASS_EXECUTED}.
     */
    DEPLOYMENT_BREAK_GLASS_EXECUTED,
    /**
     * A post-deployment verification breached (#1026) — notifies the approvers and the submitter.
     * A recommendation only: the release is still running and AccessFlow did not roll it back.
     * Never pages, never tickets.
     */
    DEPLOYMENT_VERIFICATION_FAILED,

    /**
     * A schema change set promotion entered review (#882) — its request group reached
     * {@code PENDING_REVIEW}. Fans out to the target datasource's eligible reviewers, never the
     * promoter. Not fired on submission, so a promotion that needs no review pings nobody.
     */
    SCHEMA_CHANGE_PROMOTION_SUBMITTED,
    /** Every statement of a promotion ran on its target environment (#882) — notifies the promoter. */
    SCHEMA_CHANGE_PROMOTION_APPLIED,
    /**
     * A promotion's run failed — {@code FAILED} or {@code PARTIALLY_APPLIED} (#882). Notifies the
     * promoter; the context's {@code schemaChangeStatus} says which.
     */
    SCHEMA_CHANGE_PROMOTION_FAILED,
    /**
     * A drift scan opened at least one finding on an environment (#882) — never a finding merely
     * re-seen. Notifies every {@code SCHEMA_CHANGE_MANAGE} holder; never pages.
     */
    SCHEMA_DRIFT_DETECTED,

    /**
     * A user's reads on a datasource crossed their data budget's warning threshold (#942).
     * Advisory — notifies that user only; never pages, never opens a ticket.
     */
    DATA_BUDGET_THRESHOLD_REACHED,
    /**
     * A user used up a data budget on a datasource (#942); further SELECTs are rejected or sent
     * to review per the budget's breach action. Notifies the user and every
     * {@code DATA_BUDGET_MANAGE} holder; never pages, never opens a ticket.
     */
    DATA_BUDGET_EXHAUSTED,

    TEST
}
