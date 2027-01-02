# 08 — Notification System

## Overview

Notifications are dispatched **asynchronously** by the `NotificationDispatcher` service (`accessflow-notifications` module). The dispatcher subscribes to Spring `ApplicationEvent` objects published by the workflow engine and fanouts to all active channels configured for the triggering review plan.

Delivery is non-blocking — notification failures do not affect the query workflow state.

The dispatcher runs on virtual-thread executors. Most of the handlers that call it are `@Async @TransactionalEventListener` methods: each runs on its own thread once the publisher's transaction has committed, and opens no transaction of its own. A handler declared that way runs only after a commit, so it never runs for an event that is published with no transaction open; the handlers for those events are declared differently. `ANOMALY_DETECTED` and `SCHEMA_DRIFT_DETECTED` are published by a detection pass and a drift scan that hold no transaction, and their handlers add `fallbackExecution = true` while staying asynchronous. So do the handlers of `QUERY_APPROVED` and `QUERY_REJECTED` for a reviewer's decision — a bulk decision (`POST /reviews/bulk`) decides each row with no transaction of its own — and of `API_CONNECTOR_OAUTH2_TOKEN_FAILED`, whose event is published while an API call is being sent, which never happens inside a transaction (only a connection test fetches a token inside one). `QUERY_EXECUTED` and `SENSITIVE_RESULT_EXPORTED` use a plain synchronous `@EventListener`. A new event published outside a transaction needs one of the two, or its notification is silently never sent; a publish site inside a `@Transactional` method does not settle it when that method is called from inside its own class. None of these handlers is a Spring Modulith `@ApplicationModuleListener`, which would wrap the whole delivery in one transaction; [In-app Inbox](#in-app-inbox) says why that matters. The base URL of the AccessFlow UI is configured via `accessflow.notifications.public-base-url` (env: `ACCESSFLOW_PUBLIC_BASE_URL`); review-link buttons use this base.

---

## Event Types

| Event | Trigger | Default Recipients | Status |
|-------|---------|-------------------|--------|
| `QUERY_SUBMITTED` | Query enters `PENDING_REVIEW` | Reviewers eligible at the lowest stage of the review plan (rules with explicit `userId` plus all org users matching `ApproverRule.role`), excluding the submitter. When the datasource has **no** review plan: the active users holding both `QUERY_REVIEW` and `REVIEW_OVERRIDE`, the only users who can decide it, excluding the submitter and the human a service account submitted for (#1517). With no plan there are no plan channels, so delivery is in-app plus the system SMTP fallback only | implemented |
| `QUERY_APPROVED` | Query fully approved (all stages complete) — fired for both human approval and auto-approval | Query submitter | implemented |
| `QUERY_REJECTED` | Reviewer rejects query | Query submitter | implemented |
| `QUERY_ESCALATED` | A routing policy — or, when no policy matched, the external decision hook (#945) — escalated the query (`ESCALATE` / `REQUIRE_APPROVALS` raised the approval bar, AF-446) as it entered `PENDING_REVIEW` — fired **in addition to** `QUERY_SUBMITTED` (AF-453) | Reviewers eligible at the lowest stage of the review plan (same set as `QUERY_SUBMITTED`, including the `REVIEW_OVERRIDE` fallback for a datasource with no plan) | implemented |
| `AI_HIGH_RISK` | AI analysis returns `risk_level = CRITICAL` | All ADMIN users in the org. Fanned out to **all** active org channels (Email/Slack/Webhook), since per-channel routing rules are not yet modeled. | implemented |
| `ANOMALY_DETECTED` | `BehaviorAnomalyDetectionJob` flags a behavioural anomaly (UBA, AF-383) | All active ADMIN users in the org — not the flagged user, who is told through the `anomaly.detected` WebSocket push and the in-app anomaly badge instead. Fanned out to **all** active org channels (email, Slack, Discord, Microsoft Teams, Telegram and webhooks, plus PagerDuty channels whose triggers include `ANOMALY`; it never opens a ServiceNow or Jira ticket), mirroring the `AI_HIGH_RISK` fanout. | implemented |
| `GRANT_STALE` | `GrantUsageAggregationJob` finds a standing grant whose recommendation is `NEVER_USED` or `STALE` and which is outside `accessflow.access.usage.nudge-cooldown` (#625) | All active ADMIN users in the org — **not** the grant holder: admins are the party who can act on it, and telling one user about another's inactivity would leak activity data across the tenant. Fanned out to **all** active org channels (Email/Slack/Discord/Teams/Telegram) mirroring the `ANOMALY_DETECTED` fanout. Advisory: it never pages (no `PagerDutyTrigger` maps to it) and never opens a ticket (no `TicketingTrigger` does). | implemented |
| `SENSITIVE_RESULT_EXPORTED` | A query result containing classified columns left AccessFlow (#626) — via `GET /queries/{id}/results/export` or as the results-CSV attachment on a recurring-execution email. Fired only when the export actually produced data AND ≥1 classified column was present (a policy deny is audited + 403'd, not notified) | All active ADMIN users in the org — the export was already permitted by policy, so this is oversight, not an approval loop. Fanned out to **all** active org channels mirroring `GRANT_STALE`. Advisory: it never pages (no `PagerDutyTrigger` maps to it) and never opens a ticket (no `TicketingTrigger` does). | implemented |
| `BREAK_GLASS_EXECUTED` | A break-glass / emergency-access query executes, bypassing review (AF-385) — sent for every break-glass request that opens a retro-review, including one that ended `FAILED` or was refused at execution with a `422` (#1397) | All active ADMIN users in the org. Fanned out to **all** active org channels (Email/Slack/Webhook/PagerDuty) mirroring the `AI_HIGH_RISK` fanout. | implemented |
| `WEEKLY_DIGEST` | `WeeklyDigestJob` fires for a user opted into the weekly dashboard digest (AF-498) | The single opted-in user (digest owner) only. Delivered by email — the org's active Email channels, which address only the owner, or the system SMTP fallback when the org has none — plus the in-app inbox. **Never** posted to shared chat channels (Slack/Discord/Teams/Telegram), webhooks, PagerDuty or ticketing: it is one person's own numbers (#1519). | implemented |
| `ATTESTATION_CAMPAIGN_OPENED` | An access-recertification campaign opens (AF-384) | The campaign's eligible reviewers (datasource reviewers; for API connector items the connector review plan's approvers, role rules expanded to active role holders — #1328) plus active org admins. Fanned out to **all** active org channels (Email/Slack/Discord/Teams/Telegram) mirroring the `ANOMALY_DETECTED` fanout; PagerDuty treats it as not-applicable (never pages). | implemented |
| `ERASURE_APPROVED` | A right-to-erasure request is approved (AF-499) | The request's **submitter** (so they learn it was approved), in the in-app inbox, and as a [personal Slack message](#personal-direct-messages) if they asked for one; both name the datasource the request was filed on. It reaches **no channel** — neither the datasource's review-plan channels nor the organization's — has no email template, and never pages or opens a ticket. | implemented |
| `API_CONNECTOR_OAUTH2_TOKEN_FAILED` | An API connector's outbound OAuth2 token fetch has failed repeatedly (consecutive-failure counter crossed `accessflow.apigov.oauth2-token-failure-alert-threshold`); the connector is effectively down (AF-500 / #506) | All active org admins. Fanned out to **all** active org channels (Email/Slack/Discord/Teams/Telegram) mirroring the `ANOMALY_DETECTED` fanout. **Never pages** — no PagerDuty trigger maps it. Never includes the token/secret. | implemented |
| `API_CONNECTOR_DRIFT` | A scheduled or manual schema refresh stored (or re-reported) a schema revision with at least one drift finding (`ApiSchemaDriftDetectedEvent`, #893 → #895) | All active org admins, on **all** active org channels. The in-app payload carries `connector_id` and the finding count as `detail`; the email and the bell link to the connector settings page with `?tab=drift`, which opens its **Drift** tab (#896). When the schema's auto-accept opt-in already accepted the revision (#1329), the in-app payload and the webhook `api_connector` block carry `auto_accepted: true`, the chat channels add an *Auto-accepted* row, the email swaps its "review the new revision" line for one saying the added read operations are already callable, and the bell reads "New read operations … were auto-accepted". **Never pages** (no PagerDuty trigger) and opens no ticket — a changed spec is a review item, not an incident | implemented |
| `API_CONNECTOR_UNHEALTHY` | A connector's scheduled health probes crossed `accessflow.apigov.health-failure-threshold` and it flipped to `UNHEALTHY` (`ApiConnectorUnhealthyEvent`, #894 → #895). Fired once per outage; recovery is audited, not notified | All active org admins, on **all** active org channels. The in-app payload carries `connector_id` and the last probe error as `detail`. Pages PagerDuty only on the opt-in `CONNECTOR_DOWN` trigger; opens no ticket | implemented |
| `API_CONNECTOR_BUDGET_EXCEEDED` | A connector's month-to-date spend first reached its `monthly_budget_micros` (`ApiConnectorBudgetExceededEvent`, #973). Fired **at most once per connector per UTC calendar month**, guarded by `api_connectors.budget_exceeded_notified_month` through one conditional `UPDATE`, so replicas crossing the budget together still notify once; raising the budget after the notification does not re-arm it until the next month. A budget never blocks execution, except that a used-up one halts a recurring API request at its next slot (#979) | All active org admins, on **all** active org channels. The in-app payload carries `connector_id` and `detail` = `"<spend> / <budget>"` in the connector's accounting unit (micros ÷ 10⁶). Never pages (no `PagerDutyTrigger`), opens no ticket | implemented |
| `API_CONNECTOR_SECRET_STALE` | `ApiConnectorSecretAgeJob` found a connector whose AccessFlow-stored secrets are older than `accessflow.apigov.secret-max-age` (`ApiConnectorSecretStaleEvent`, #1019). Fired **once per stale episode**, guarded by `api_connectors.secret_stale_notified_at` through one conditional `UPDATE`; changing a secret (`PUT` with a non-blank secret, or `POST /api-connectors/{id}/rotate-credentials`) clears the guard. Inactive connectors, connectors whose secrets are all secret-store references, `auth_method = NONE` connectors and connectors with no stored secret are skipped | All active org admins, on **all** active org channels. The in-app payload carries `connector_id` and the last-rotated date as `detail`. A warning, not an incident: **no** PagerDuty trigger and no ticket. | implemented |
| `DEPLOYMENT_SUBMITTED` | A governed deployment reaches `PENDING_REVIEW` (#695, epic AF-682) — deliberately **not** on submission, so a deployment a routing policy auto-decides never pings reviewers | The deployment's eligible reviewers (the resolved review plan's stage-1 approver rules when present, else all REVIEWER/ADMIN role holders), excluding the submitter. Fanned out to **all** active org channels — deployment pipelines carry no review-plan channel binding. Never pages. Opens a change ticket on a ServiceNow / Jira channel carrying the `DEPLOYMENT_SUBMITTED` trigger when the environment has `change_ticket_required` (#991, see [Deployment change tickets](#deployment-change-tickets-991)). | implemented |
| `DEPLOYMENT_APPROVED` | A deployment is approved — reviewer quorum, routing-policy `AUTO_APPROVE`, or an environment that needs no review (#695) | The submitter. Org-wide channel fanout; never pages. Opens the change ticket when no `DEPLOYMENT_SUBMITTED` opened one — an auto-approved deployment never reaches review (#991). | implemented |
| `DEPLOYMENT_REJECTED` | A deployment is rejected — reviewer verdict, routing-policy `AUTO_REJECT`, an active `REJECT` freeze window at submission, or the review timeout (`TIMED_OUT` folds into this event with its `review_timeout` reason) (#695) | The submitter. Org-wide channel fanout; never pages, never opens a ticket. | implemented |
| `DEPLOYMENT_OUTCOME_FAILED` | The pipeline reports a `FAILED` or `ROLLED_BACK` outcome for an executed deployment (#695) | The reviewers who **approved** the deployment — the people who granted it learn it went wrong. Org-wide channel fanout; never pages, never opens a ticket. | implemented |
| `DEPLOYMENT_VERIFICATION_FAILED` | A post-deployment verification breaches and the request flips `EXECUTED → FAILED` (#1026, epic #1022). The breach detail rides in the decision-reason slot (`deployment.decision_reason` in the webhook body): `<check>: <failed>/<failure_threshold> failed samples` — the count of failed samples against the threshold, not against the samples taken — (`pipeline: <failed>/<threshold> failed samples` when pipeline-pushed samples breached their own threshold, #1331) or the literal `verification config unreadable` on the fail-closed path for an unreadable config snapshot; the in-app payload repeats it as `verification_detail` so the bell names the check | The reviewers who **approved** the deployment ∪ the submitter (de-duplicated, inactive users dropped; auto-approved and break-glass requests have no approvers, so the submitter alone). The copy is a **recommendation** — the release is still running and AccessFlow did not roll it back; the recipient decides whether to roll back and, if so, the pipeline reports `ROLLED_BACK`. Org-wide channel fanout; never pages, never opens a ticket. | implemented |
| `DEPLOYMENT_BREAK_GLASS_EXECUTED` | A break-glass deployment force-approves and releases past review (#695, AF-385 mirror) | All active ADMIN users in the org. Fanned out to **all** active org channels including PagerDuty via the existing `BREAK_GLASS` trigger (one operator knob covers break-glass queries and deployments). | implemented |
| `SCHEMA_CHANGE_PROMOTION_SUBMITTED` | A schema change set promotion reaches `IN_REVIEW` — its request group entered `PENDING_REVIEW` (#882, epic #870). Deliberately **not** on submission (`PENDING`): a promotion whose environment needs no review never pings anyone | The target datasource's eligible reviewers — the set the promotion's request group is actually decided by: every approver rule of the datasource's review plan (a group has one approval stage) unioned with the per-datasource reviewer assignments, else the `REVIEW_OVERRIDE` holders, the only users who can act on a group nobody is named for — excluding the promoter. Fanned out to **all** active org channels. Never pages, never opens a ticket. | implemented |
| `SCHEMA_CHANGE_PROMOTION_APPLIED` | Every statement of a promotion executed on its target environment (`APPLIED`, #882) | The promoter. Org-wide channel fanout; never pages, never opens a ticket. | implemented |
| `SCHEMA_CHANGE_PROMOTION_FAILED` | A promotion's run failed — `FAILED`, or `PARTIALLY_APPLIED` (the run stops on the first error, so a partial run means a statement failed; the in-app payload's `promotion_status` (the webhook block's `status`) says which) (#882) | The promoter. Org-wide channel fanout; never pages, never opens a ticket. | implemented |
| `SCHEMA_DRIFT_DETECTED` | A schema-drift scan of one environment **opened** at least one finding (#882) — a newly created finding, or a `RESOLVED` one that came back. An acknowledged finding whose values changed counts too — nobody accepted the new difference. A finding merely re-seen on a later scan while already open never notifies, so a persistent finding does not alert every scan. One notification per environment scan, carrying the count | Every active holder of `SCHEMA_CHANGE_MANAGE` (system and custom roles). Org-wide channel fanout; never pages and never opens a ticket — findings carry no severity, so there is nothing to key a paging trigger on. | implemented |
| `DATA_BUDGET_THRESHOLD_REACHED` | A recorded read carried a user across the warning threshold of one of their data budgets on a datasource (#942). Fired once per crossing — a read that stays above the mark never re-fires, and a read that jumps straight past the limit fires only `DATA_BUDGET_EXHAUSTED` | That user only. Org-wide channel fanout; never pages and never opens a ticket — a read quota is advisory, not an incident. The in-app row has no target column; its payload carries `datasource_id`, `budget` and `used_percent`, and the bell opens the query editor (`/editor`). | implemented |
| `DATA_BUDGET_EXHAUSTED` | A recorded read used up one of a user's data budgets on a datasource (#942); further SELECTs are rejected or sent to review per the budget's breach action until usage falls back under the limit | That user **and** every active holder of `DATA_BUDGET_MANAGE` (system and custom roles), de-duplicated when the user is one. Org-wide channel fanout; never pages, never opens a ticket. Same in-app payload and `/editor` link as the warning. | implemented |
| `QUERY_CHANGES_REQUESTED` | Reviewer requests changes | Query submitter | deferred — no event published yet |
| `QUERY_EXECUTED` | A **recurring occurrence** completes (#627) — fired for both `EXECUTED` and `FAILED` occurrence outcomes; one-off executions do not notify | Query submitter, via the review plan's channels. Email carries the occurrence results as a `results.csv` attachment, except in a [summary of held emails](#personal-preferences) (successful SELECT occurrences only; post-mask values; capped at 10,000 rows with a truncation note row); chat channels get a summary with a link to the occurrence. PagerDuty and ticketing not-applicable (no trigger mapping). | implemented |
| `QUERY_FAILED` | Execution error | Query submitter + all ADMIN users | deferred — proxy executor not implemented |
| `REVIEW_TIMEOUT` | Query has been `PENDING_REVIEW` past `approval_timeout_hours` (auto-rejected by `QueryTimeoutJob`) | Query submitter and every active ADMIN user in the org (de-duplicated when the submitter is themselves an admin) | implemented |
| `REVIEW_ESCALATED` | A request has sat in `PENDING_REVIEW` past its plan's `escalation_after_hours` (#622). Fired **once** per request, before the hard timeout — `escalated_at` is stamped in the same transaction, so restarts and replicas cannot duplicate it. Distinct from `QUERY_ESCALATED`, which means a routing policy raised the approval bar at submission | Reviewers eligible at the request's **current** stage — the stage it is actually blocked on, not the plan's first, since a request idle for hours may already have cleared stage 1 — **plus** all active org admins, because the original reviewers not acting is the whole point. For a query, the human a service account submitted for is left out unless they are an admin (#1455). Pages via PagerDuty on the `REVIEW_STALLED` trigger; opens no ticket. Email is the query path only: API-request escalations reach the inbox and, for those who asked for one, a [personal Slack message](#personal-direct-messages). **Deployment reviews (#985)**: deployment review is single-stage, so the recipients are the eligible reviewers who have not decided plus all active org admins, never the submitter; fans out to every active org channel (a pipeline has no plan-channel binding) and does not email | implemented |
| `REVIEW_NUDGE` | A reminder on the plan's `nudge_interval_hours` cadence for a request still awaiting review (#622), or sent by the submitter by hand, at most once per cooldown (#1455). `last_nudged_at` is the cursor for both | Reviewers eligible at the request's **current** stage — the people actually on the hook. Deliberately does **not** copy admins, and never pages: a reminder is not an incident. For an API request: every active user with the `REVIEWER` or `ADMIN` role, the same people `API_REQUEST_SUBMITTED` tells. For a query with no review plan: the active `REVIEW_OVERRIDE` holders who can review. Never the submitter, nor the human a service account submitted for (#1455). For a deployment review (#985): the eligible reviewers who have not decided, never the submitter; org-wide channels, no email | implemented |
| `REVIEW_STAGE_ADVANCED` | An approval completed a non-final stage of a multi-stage review plan (#1365). Fired **once** per completed stage, from the transaction that recorded the approval; the query stays `PENDING_REVIEW` | Active approvers of the **next** stage (explicit `userId` rules plus role members), excluding the submitter, the human a service account submitted for, and anyone who has already decided at that next stage. A reviewer named at two stages is told again — the earlier vote does not count at the later stage. Delivered through the plan's channels like `QUERY_SUBMITTED`; never pages, never opens a ticket. Skipped when the request has left `PENDING_REVIEW` by delivery time | implemented |
| `ACCESS_REQUEST_SUBMITTED` | JIT access request enters `PENDING` | Eligible approvers at the lowest stage of the datasource's review plan (excluding the requester); **falls back to all active ADMIN users in the org** when the plan resolves no eligible approver (no plan, empty approver list, or datasource scope filtered everyone out) so a request nobody could approve is not overlooked. The fallback looks at who may approve, not at who is notified: an approver or admin who turned the bell off for `REVIEW_REQUESTS` is not told (see [Personal preferences](#personal-preferences)) | implemented |
| `ACCESS_REQUEST_APPROVED` | JIT access request fully approved and grant materialised | Requester | implemented |
| `ACCESS_REQUEST_REJECTED` | Reviewer/admin rejects a JIT access request | Requester | implemented |

`AI_HIGH_RISK` only fires for `RiskLevel.CRITICAL`; lower risk levels still surface via the standard `QUERY_SUBMITTED` notification.

**Upgrade note (#1519).** Before this change `WEEKLY_DIGEST` also fanned out to every active organization channel, so each opted-in user's personal digest was posted to the shared Slack/Discord/Teams/Telegram channels and webhooks every week. It now reaches the owner only. An organization that relied on that channel post no longer receives it; a shared organization-level digest would be a separate feature with its own opt-in.

The reviewer-on-datasource recipient subset for `AI_HIGH_RISK` is currently restricted to the org-level ADMIN role because datasource-level reviewer membership is not modeled in the data model yet.

---

## Notification Channels

### Email

Uses **Spring Boot Mail** (Jakarta Mail / JavaMail).

**Configuration (in `notification_channels.config` JSONB):**
```json
{
  "smtp_host": "smtp.company.com",
  "smtp_port": 587,
  "smtp_user": "accessflow@company.com",
  "smtp_password_encrypted": "<AES-256 encrypted>",
  "smtp_tls": true,
  "from_address": "accessflow@company.com",
  "from_name": "AccessFlow"
}
```

Email bodies are rendered using **Thymeleaf** HTML templates located in `resources/templates/email/`. One template per event type:

- `email/query-ready-for-review.html` — `QUERY_SUBMITTED` and `AI_HIGH_RISK`
- `email/query-approved.html` — `QUERY_APPROVED`
- `email/query-rejected.html` — `QUERY_REJECTED`
- `email/query-executed.html` — `QUERY_EXECUTED` (#627; recurring occurrence outcome — status, rows, duration, SQL preview, and, for successful SELECT occurrences, the results as a `results-<occurrence-id>.csv` attachment rendered by `QueryResultCsvRenderer` from the post-mask `query_request_results` snapshot, capped at 10,000 rows)
- `email/query-review-timeout.html` — `REVIEW_TIMEOUT` (auto-rejection prompted by `QueryTimeoutJob`; renders an explicit explanatory banner with the configured `approval_timeout_hours` and an amber accent so the submitter can visually distinguish it from a reviewer rejection)
- `email/anomaly-detected.html` — `ANOMALY_DETECTED`
- `email/break-glass-executed.html` — `BREAK_GLASS_EXECUTED` (AF-385; red emergency banner, the executing user, datasource, and SQL preview, with a CTA to the executed query / break-glass log)
- `email/weekly-digest.html` — `WEEKLY_DIGEST` (AF-498; the week range, the four headline metrics — queries submitted, pending approvals, open anomalies, open suggestions — and a CTA to the dashboard)
- `email/notification-digest.html` — no event of its own (#1485): the summary of one user's held emails, grouped by category, each line the subject the immediate email would have had, linked to its page. It lists at most 100 and then says how many more there are. See [Personal preferences](#personal-preferences)
- `email/attestation-campaign-opened.html` — `ATTESTATION_CAMPAIGN_OPENED` (AF-384; the campaign name, due date, and a CTA to the recertification queue)
- `email/review-escalated.html` — `REVIEW_ESCALATED` (#622; the plan's escalation window and how long the request has waited, with a CTA into the review queue)
- `email/review-nudge.html` — `REVIEW_NUDGE` (#622; the same query summary as the ready-for-review mail, framed as a reminder)
- `email/query-ready-for-review.html` is reused for `REVIEW_STAGE_ADVANCED` (#1365) — the same request summary, under its own subject (`notification.email.subject.review_stage_advanced`)
- `email/grant-stale.html` — `GRANT_STALE` (#625; the grant holder, the granted resource and its kind, the recommendation, and either the idle-days count or an explicit "never used" line — the two are rendered differently because null days is not a large number of days — with a CTA to the over-provisioned access report)
- `email/sensitive-result-exported.html` — `SENSITIVE_RESULT_EXPORTED` (#626; the exporter, the datasource, the classification list, format + row count, an extra line when the egress was a recurring-email attachment, and a CTA to the query detail page)
- `email/api-connector-token-failed.html` — `API_CONNECTOR_OAUTH2_TOKEN_FAILED` (AF-500 / #506; red alert banner, the connector name, and a CTA to the connector settings — never the token/secret)
- `email/api-connector-drift.html` — `API_CONNECTOR_DRIFT` (#895; neutral blue banner, the connector name, the drift finding count, and a CTA to the connector settings page with `?tab=drift`, which opens its Drift tab)
- `email/api-connector-unhealthy.html` — `API_CONNECTOR_UNHEALTHY` (#895; red alert banner, the connector name, the last probe error when there is one, and a CTA to the connector settings)
- `email/api-connector-budget-exceeded.html` — `API_CONNECTOR_BUDGET_EXCEEDED` (#973; amber banner, the connector name, month-to-date spend against the budget, and a CTA to the connector settings)
- `email/api-connector-secret-stale.html` — `API_CONNECTOR_SECRET_STALE` (#1019; amber banner, the connector name, the date its secrets were last rotated, and a CTA to the connector settings — never a secret)
- `email/deployment-pending-review.html` — `DEPLOYMENT_SUBMITTED` (#695; pipeline, environment, version, submitter, the AI summary when present, and the justification; the CTA links `/deployments/{id}` — every deployment notification carries that `reviewUrl` since #991)
- `email/deployment-approved.html` — `DEPLOYMENT_APPROVED` (#695; pipeline, environment, version, green accent)
- `email/deployment-rejected.html` — `DEPLOYMENT_REJECTED` (#695; adds an explicit timed-out note when the decision reason is `review_timeout`)
- `email/deployment-outcome-failed.html` — `DEPLOYMENT_OUTCOME_FAILED` (#695; copy branches on `FAILED` vs `ROLLED_BACK`, red banner)
- `email/deployment-verification-failed.html` — `DEPLOYMENT_VERIFICATION_FAILED` (#1026; red banner, the breach detail, pipeline/environment/version/submitter, and the roll-back-or-not recommendation; the CTA opens the deployment)
- `email/deployment-break-glass-executed.html` — `DEPLOYMENT_BREAK_GLASS_EXECUTED` (#695; the AF-385-style red emergency banner, executed-by, and the break-glass justification)
- `email/schema-change-promotion-submitted.html` — `SCHEMA_CHANGE_PROMOTION_SUBMITTED` (#882; change set, pipeline, environment, promoter; the CTA opens the request-group review queue, and the applied/failed emails open the promoter's request groups)
- `email/schema-change-promotion-applied.html` — `SCHEMA_CHANGE_PROMOTION_APPLIED` (#882; green accent)
- `email/schema-change-promotion-failed.html` — `SCHEMA_CHANGE_PROMOTION_FAILED` (#882; copy branches on `FAILED` vs `PARTIALLY_APPLIED`, red banner)
- `email/schema-drift-detected.html` — `SCHEMA_DRIFT_DETECTED` (#882; pipeline, environment, and the number of newly opened findings; its *Open in AccessFlow* button links to `/schema-drift`, #883)
- `email/data-budget-threshold-reached.html` — `DATA_BUDGET_THRESHOLD_REACHED` (#942; datasource, user, budget, percent used, rows / bytes used against each limit the budget sets, the window, and the warning threshold; links to `/editor`)
- `email/data-budget-exhausted.html` — `DATA_BUDGET_EXHAUSTED` (#942; the same fields plus the breach action, red accent)

Templates include:
- Query summary (datasource, query type, SQL preview — first 200 chars)
- AI risk badge (color-coded)
- Direct link to query detail page in the AccessFlow UI
- Approve / Reject action links for review request emails (link to UI, not direct API calls)

Template labels, subjects, and CTAs are resolved through `i18n/messages.properties` under the `notification.email.*` key family. The render locale is the organization's `localization_config.default_language` (BCP-47), threaded through `NotificationContext.locale` and resolved by `EmailNotificationStrategy.resolveLocale(...)` with a hard fallback to English. Per-recipient locale (`UserPreferenceService.findPreferredLanguage`) is intentionally not consulted yet — tracked as a follow-up.

#### System SMTP fallback

Each organization can also configure a single, separate **system SMTP** under `system_smtp_config` (see [docs/03-data-model.md](03-data-model.md#system_smtp_config)). This is the SMTP used for user-invitation emails, and the dispatcher uses it as a **fallback EMAIL channel** when an event would otherwise have no email delivery path.

Precedence at dispatch time (per event):

1. Per-channel email rows (`notification_channels.channel_type = 'EMAIL'`) tied to the triggering review plan (or org-wide for `AI_HIGH_RISK`) are tried first. Each sends only to the recipients who want the email (see [Personal preferences](#personal-preferences)), and is independent — failures are logged and do not affect siblings.
2. If the resolved channel set contains **zero** EMAIL rows, the event has an email template, and at least one recipient wants the email, the dispatcher converts the org's `system_smtp_config` into an `EmailChannelConfig` and routes through the same `EmailNotificationStrategy.deliverInternal(...)` code path.
3. If no system SMTP row exists either, no email is sent for that event (Slack/Webhook channels still fire normally).

A system SMTP row that cannot be used is logged at `ERROR` and skipped: a send that fails, or a stored password that no longer decrypts because the encryption key changed. It affects neither the other channels nor the in-app rows.

Operators see a **System SMTP** card at the top of `/admin/notifications`; admins can edit it, send a test message, or remove it. Removing it leaves invitations disabled (the invitation endpoint returns `SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE`) and the fallback path inert.

---

### Slack

Uses the official **[Slack Java SDK](https://docs.slack.dev/tools/java-slack-sdk/)** (`com.slack.api:slack-api-client`) for incoming-webhook delivery. Block Kit payloads are constructed with the SDK's typed builders so the wire shape is validated by the SDK rather than hand-rolled JSON.

**Configuration:**
```json
{
  "webhook_url": "https://hooks.slack.com/services/T.../B.../...",
  "channel": "#db-reviews",
  "mention_users": ["@alice", "@bob"]
}
```

Messages use **Block Kit** formatting:
- Header block: event type label
- Section block: datasource name, submitter, query type
- Risk badge as emoji + text (`🔴 CRITICAL`, `🟡 MEDIUM`, etc.)
- SQL preview in a `code` block (first 300 chars)
- Action buttons: **View in AccessFlow** (link to UI query detail page)
- For `QUERY_SUBMITTED` events without a Slack app configured (incoming-webhook only): a single **View in AccessFlow** deep link (reviewers approve in the UI).
- For `REVIEW_TIMEOUT` events: the header uses `⌛ Query Auto-Rejected (review timeout)` and the summary section adds an `*Auto-rejected after:*` field showing the configured `approval_timeout_hours` so the submitter can tell the message apart from a reviewer rejection. Slack header text and field labels remain English in this release; localising the Slack channel is tracked as a follow-up.
- For `ANOMALY_DETECTED` events: the summary section is `*Datasource:*`, `*User:*` and `*Anomaly:*`. *User* is the flagged user — never `*Submitted by:*`, since nobody submitted anything — named as `Display Name (email)`, or by the email alone when they have no display name. The data-budget alerts name their user the same way, so *User* means one thing in every chat message. *Anomaly* is the feature with its score to one decimal, e.g. `query_count (score 4.2)`. Discord, Microsoft Teams and Telegram show the same three lines in the same order (`AnomalyText`). A display name is free text its owner can edit; like every other value in a chat message it is escaped — see [Values in chat messages](#values-in-chat-messages).
- For `GRANT_STALE` events: the summary section is the granted resource, `*Grant holder:*`, `*Last used:*` and `*Recommendation:*`. The resource is labelled by its kind, `*Datasource:*` or `*API connector:*`. The holder is not `*Submitted by:*`, since nobody submitted anything, and is named by email: the event carries no display name. *Last used* reads `94 days ago`, or `Never used` for a grant with no use on record: it has no day count, and a number there would read as an idle time. *Recommendation* is `Stale` or `Never used`. The wording is that of the over-provisioned access report, which the button opens. Discord, Microsoft Teams and Telegram show the same four lines in the same order (`GrantStaleText`).
- For `SENSITIVE_RESULT_EXPORTED` events: the summary section is `*Datasource:*`, `*Exported by:*`, `*Classifications:*` (the classification list, e.g. `PCI, PHI`) and `*Export:*` (the format and the row count, e.g. `CSV · 128 rows`). *Exported by* is the person the export is attributed to, named by email: whoever called the export endpoint, who may not be the query's submitter — hence not `*Submitted by:*` — or the recipient of a recurring-execution email that carried the results as an attachment. Nobody downloaded anything in the second case, so the section then adds a fifth field, `*Delivered as:*` with `Results attachment on a recurring-execution email` — what the email says in a sentence of its own (`ExportDeliveryText`). Discord, Microsoft Teams and Telegram show the same lines in the same order.
- Every `mrkdwn` text object is sent with `verbatim: true`, and a value Slack would otherwise style is sent as `plain_text` — see [Values in chat messages](#values-in-chat-messages).

#### Slack app (interactive Approve / Reject) — AF-362

Beyond the one-way incoming-webhook channel above, an organization can configure a **Slack app** (`slack_app_config`: bot token + signing secret + app id + default channel, all encrypted at rest). When an active Slack app exists, `SlackNotificationStrategy` delivers via the **bot token** (`chat.postMessage`) instead of the webhook, and `QUERY_SUBMITTED` review-request messages — and the `REVIEW_STAGE_ADVANCED` hand-over to a later stage (#1365) — carry **Approve** (`action_id=approve`, green) and **Reject** (`action_id=reject`, red) buttons whose `value` is the query request id. Without an app, the original text-only webhook path is used unchanged.

**Linking a Slack account.** A decision made in Slack needs it, and so does a [personal direct message](#personal-direct-messages). A user, here a reviewer, maps their Slack identity to their AccessFlow account once: `POST /api/v1/integrations/slack/link-codes` issues a short-lived one-time code (Redis, TTL `accessflow.notifications.slack.link-code-ttl`, default `PT10M`); the reviewer runs `/accessflow link <code>` in Slack; the verified slash command persists the `(user_id, slack_user_id)` row in `user_slack_mapping`.

**Handling a click.** Slack POSTs a `block_actions` payload to `POST /api/v1/integrations/slack/actions`. AccessFlow:
1. Parses `api_app_id` → loads that org's `slack_app_config` (and its signing secret).
2. Verifies the `X-Slack-Signature` HMAC over the raw body and rejects stale/replayed requests (see [docs/07-security.md → Slack request verification](07-security.md#slack-request-verification-af-362)).
3. Resolves the Slack user → AccessFlow user via `user_slack_mapping`; an unlinked user gets an ephemeral "not linked" reply.
4. Routes `approve` / `reject` through **the same `ReviewService.approve()` / `reject()`** path as the REST API — so the self-approval block (submitter ≠ reviewer) and RBAC/stage checks apply identically. A blocked decision returns an ephemeral error; a successful one mutates the original message in place via the Slack `response_url` to show the decision and reviewer. That reply names the reviewer by display name, which is theirs to edit, in a message the whole channel sees: it is sent as a `plain_text` section with `mrkdwn: false`, the name on one line with Slack's control characters escaped (see [Values in chat messages](#values-in-chat-messages)).

The `/accessflow link <code>` slash command is delivered to `POST /api/v1/integrations/slack/commands` (same signature verification). Outbound interactive messages keep English Block Kit text (consistent with the existing webhook path); inbound ephemeral replies are localized to the org's default language.

**Example Slack Block Kit payload:**
```json
{
  "blocks": [
    {
      "type": "header",
      "text": { "type": "plain_text", "text": "🔍 New Query Awaiting Review" }
    },
    {
      "type": "section",
      "fields": [
        { "type": "mrkdwn", "text": "*Datasource:*\nProduction PostgreSQL", "verbatim": true },
        { "type": "mrkdwn", "text": "*Submitted by:*\nalice@company.com", "verbatim": true },
        { "type": "mrkdwn", "text": "*Query Type:*\nUPDATE", "verbatim": true },
        { "type": "mrkdwn", "text": "*Risk Level:*\n🟡 MEDIUM (score: 42)", "verbatim": true }
      ]
    },
    {
      "type": "section",
      "text": {
        "type": "mrkdwn",
        "text": "*SQL Preview:*\n```UPDATE orders SET status = 'shipped' WHERE id = 123```",
        "verbatim": true
      }
    },
    {
      "type": "actions",
      "elements": [
        {
          "type": "button",
          "text": { "type": "plain_text", "text": "View in AccessFlow" },
          "url": "https://accessflow.company.com/queries/uuid",
          "style": "primary"
        }
      ]
    }
  ]
}
```

#### Personal direct messages

A user can also receive notifications as a direct message from the Slack app (#1486). It is off until they
switch on `slack_dm` for a category (see [Personal preferences](#personal-preferences)), and it needs:

- **An active Slack app** for the organization. An incoming webhook cannot address a person.
- **A linked Slack account**, linked as described under *Linking a Slack account* above. Unlinking it stops
  the messages. A user may switch `slack_dm` on first; nothing is sent until the account is linked.

The message is sent in addition to whatever the organization's Slack channels receive, and changes nothing
there. It has the same content as a channel message and never has **Approve** / **Reject** buttons, only
the **View in AccessFlow** link. During the user's quiet hours it is dropped, not delayed, unless the
notification is mandatory.

API requests and approved erasures reach no Slack channel, so only a direct message shows them. An API
request lists `*API connector:*`, `*API call:*` (method and path, without the query string, which may hold a
secret), `*Submitted by:*`, the risk level and, for a break-glass call, `*Access:* Break-glass`. An approved
erasure lists its datasource and is the one message without a link.

Delivery is attempted once per recipient. A failure is logged and affects neither the other recipients nor
any other delivery.

**Slack app settings.** AccessFlow passes the Slack user id as the `channel` of `chat.postMessage`, and Slack
opens the conversation. Slack's reference lists one bot scope for that method, `chat:write`, which channel
messages already use. `im:write` belongs to `conversations.open`, which AccessFlow does not call. The app's
**Messages tab** (*App Home* in the Slack app settings) must be on; otherwise Slack answers
`messages_tab_disabled`. This follows Slack's documentation and was not checked against a live workspace.
The same page says, about messages sent under another name or icon, that a user id leads to the user's
conversation with Slack itself. AccessFlow sets neither, so that should not apply.

---

### Webhooks

Generic **HTTP POST** to any URL. Designed for integration with custom systems, PagerDuty, Jira, etc.

**Configuration:**
```json
{
  "url": "https://hooks.company.com/accessflow",
  "secret": "hmac_secret_token",
  "timeout_seconds": 10,
  "retry_attempts": 3
}
```

**Payload structure:**
```json
{
  "event": "QUERY_SUBMITTED",
  "timestamp": "2025-01-15T10:30:00Z",
  "organization_id": "uuid",
  "query_request": {
    "id": "uuid",
    "sql_preview": "UPDATE orders SET status = 'shipped' WHERE...",
    "query_type": "UPDATE",
    "risk_level": "MEDIUM",
    "risk_score": 42,
    "submitter_email": "alice@company.com",
    "datasource_name": "Production PostgreSQL",
    "justification": "Ticket #8821",
    "review_url": "https://accessflow.company.com/queries/uuid"
  }
}
```

Anomaly events (`ANOMALY_DETECTED`) add a sibling `anomaly` object, and deployment events
(`DEPLOYMENT_*`, #695) add a sibling `deployment` object — `{ id, pipeline_id, pipeline_name,
environment, version, outcome, decision_reason }` — since the `query_request` block carries only
the pipeline name for them. Schema-change events (`SCHEMA_CHANGE_PROMOTION_*`,
`SCHEMA_DRIFT_DETECTED`, #882) add a sibling `schema_change` object — `{ promotion_id,
change_set_name, pipeline_id, pipeline_name, environment, status, new_finding_count }`, with the
promotion fields null for drift and `new_finding_count` null for promotions. Data-budget events
(`DATA_BUDGET_THRESHOLD_REACHED`, `DATA_BUDGET_EXHAUSTED`, #942) add a sibling `data_budget`
object — `{ budget_id, budget_name, datasource_id, user_id, exhausted, warn_threshold_percent,
used_percent, max_rows, used_rows, max_bytes, used_bytes, window_minutes, breach_action }`, with
`max_rows` / `max_bytes` null for a limit the budget does not set. The five API-connector events
(`API_CONNECTOR_OAUTH2_TOKEN_FAILED`, `API_CONNECTOR_DRIFT`, `API_CONNECTOR_UNHEALTHY`, #895,
`API_CONNECTOR_BUDGET_EXCEEDED`, #973, and `API_CONNECTOR_SECRET_STALE`, #1019) add a sibling
`api_connector` object — `{ connector_id, connector_name, detail }` (plus `auto_accepted: true` on an
auto-accepted `API_CONNECTOR_DRIFT`, #1329), where `detail` is the drift
finding count, the last health-probe error, `"<spend> / <budget>"`, or the date (`YYYY-MM-DD`, UTC)
the secrets were last rotated, and null for a token failure. All five payload blocks are **additive**: existing event shapes are unchanged, so
subscribers' HMAC-verified payloads are unaffected.

**Target address (#1332).** The URL may be on a private network. A host that is, or resolves to, a
loopback, unspecified or link-local address or a cloud metadata endpoint is refused before any
request is sent, and a redirect is never followed — a `3xx` answer is a failed delivery. Both go
through the retry policy below and end in the same `NOTIFICATION_DELIVERY_EXHAUSTED` audit row
(`last_error` reads `Webhook target refused: restricted_address` or `… metadata_endpoint`). The
ServiceNow and Jira channels apply the same rule to their instance / site URL, with `SERVICENOW` /
`JIRA` in place of `Webhook` in the message. These three channels share an HTTP client with a 10 s connect and
30 s read timeout. See
[07-security.md → Outbound address policy](07-security.md#outbound-address-policy-1332).

**Request headers:**
```
Content-Type: application/json
X-AccessFlow-Event: QUERY_SUBMITTED
X-AccessFlow-Signature: sha256=<HMAC-SHA256 hex of body using webhook secret>
X-AccessFlow-Delivery: <UUID of this delivery attempt>
```

**Signature verification (receiver side):**
```python
import hmac, hashlib
expected = hmac.new(secret.encode(), body, hashlib.sha256).hexdigest()
assert hmac.compare_digest(f"sha256={expected}", received_signature)
```

**Retry policy:** One initial attempt followed by up to three scheduled retries at +30 s, +2 min, +10 min — four total attempts. Retries are scheduled on a virtual-thread `TaskScheduler`; each attempt re-fetches the channel and generates a fresh `X-AccessFlow-Delivery` UUID. Per-attempt delays are configurable via `accessflow.notifications.retry.{first,second,third}` (default `PT30S`, `PT2M`, `PT10M`). After exhaustion the dispatcher logs an `ERROR` line and publishes a `NotificationDeliveryExhaustedEvent` — from the retry scheduler thread, with no transaction open, which is why the consuming handler is declared with `fallbackExecution = true` rather than as an `@ApplicationModuleListener`; the audit module's `AuditEventListener` consumes it and writes a `NOTIFICATION_DELIVERY_EXHAUSTED` audit row (resource `notification_channel`, `actor_id = NULL`) carrying `source: "DISPATCHER"`, `channel_id`, `channel_type`, `event_type`, `attempt_count`, optional `last_http_status`, optional `last_error` (truncated to 500 chars). Other channels (Slack/Discord/Teams/Telegram/Email) have different retry semantics and are not yet audited on exhaustion.

---

### Discord

Generic **HTTP POST** to a Discord [Incoming Webhook](https://discord.com/developers/docs/resources/webhook#execute-webhook). AccessFlow emits a single rich embed mirroring the Slack Block Kit layout (header, summary fields, SQL preview, review URL).

**Configuration:**
```json
{
  "webhook_url": "https://discord.com/api/webhooks/123/abc",
  "username": "AccessFlow",
  "avatar_url": "https://accessflow.example.com/logo.png"
}
```

- `webhook_url` (required) — Discord channel webhook URL.
- `username` (optional) — overrides the bot's display name on a per-message basis.
- `avatar_url` (optional) — overrides the bot's avatar on a per-message basis.

The embed colour reflects the AI risk level (`LOW` green, `MEDIUM` yellow, `HIGH` orange, `CRITICAL` red). For `REVIEW_TIMEOUT` events the embed adds an `Auto-rejected after` field showing the `approval_timeout_hours` so submitters can tell the message apart from a reviewer rejection. For `ANOMALY_DETECTED` the embed's fields are `Datasource`, `User` and `Anomaly` — the same three lines as [Slack](#slack) — followed by `Review URL`, which opens the anomalies page. For `GRANT_STALE` the fields are the resource (`Datasource` or `API connector`), `Grant holder`, `Last used` and `Recommendation`, and `Review URL` opens the over-provisioned access report. For `SENSITIVE_RESULT_EXPORTED` they are `Datasource`, `Exported by`, `Classifications`, `Export` and, for an email attachment, `Delivered as`; `Review URL` opens the query. Both are the same lines as [Slack](#slack).

Every event message carries `"allowed_mentions": {"parse": []}`, so nothing in it can ping anyone, and every field value is escaped — see [Values in chat messages](#values-in-chat-messages).

Non-2xx Discord responses raise `NotificationDeliveryException`; the dispatcher logs the failure and moves on to the next channel. Discord does not currently use the webhook retry scheduler that the generic `WEBHOOK` channel uses.

---

### Telegram

Posts to the Telegram Bot API's [`sendMessage`](https://core.telegram.org/bots/api#sendmessage) endpoint as MarkdownV2. Operators create a bot via [@BotFather](https://core.telegram.org/bots/tutorial), add it to the target chat/channel, and record the chat ID (groups & channels are negative integers).

**Configuration:**
```json
{
  "bot_token": "123456:ABC-DEF...",
  "chat_id": "-1001234567890"
}
```

- `bot_token` (required, AES-encrypted at rest, masked on read).
- `chat_id` (required) — numeric chat/channel ID or a `@channelname` mention.

The message uses MarkdownV2 formatting with the SQL preview rendered inside a fenced code block. For `ANOMALY_DETECTED` it lists `Datasource`, `User` and `Anomaly`, the same three lines as [Slack](#slack), above the *View in AccessFlow* link. `GRANT_STALE` and `SENSITIVE_RESULT_EXPORTED` each list the same lines as [Slack](#slack) above that link; the export line reads `CSV - 128 rows`, with a hyphen where the other channels have a middle dot. The Telegram API base URL is configurable via `accessflow.notifications.telegram-api-base-url` (default `https://api.telegram.org/`) so air-gapped installs can route through an internal proxy.

---

### Microsoft Teams

Posts an [Adaptive Card](https://learn.microsoft.com/en-us/adaptive-cards/) (schema 1.5) wrapped in the `attachments` envelope expected by Teams Incoming Webhooks and the newer Power Automate "Post to a channel when a webhook request is received" workflow.

**Configuration:**
```json
{
  "webhook_url": "https://example.webhook.office.com/webhookb2/..."
}
```

- `webhook_url` (required) — Teams Incoming Webhook URL (legacy O365 connector or Power Automate flow URL).

The card includes a header (with risk-coloured accent), a `FactSet` summary, a monospace SQL preview, and an `Action.OpenUrl` button linking back to the AccessFlow query detail page. For `REVIEW_TIMEOUT` the fact set adds an `Auto-rejected after` row showing the configured `approval_timeout_hours`. For `ANOMALY_DETECTED` the fact set is `Datasource`, `User` and `Anomaly`, the same three lines as [Slack](#slack), and the button opens the anomalies page. For `GRANT_STALE` and `SENSITIVE_RESULT_EXPORTED` the fact set is the same lines as [Slack](#slack), and the button opens the over-provisioned access report or the query detail page. Teams reads a `Fact` value and a `TextBlock` as Markdown, so both are escaped — see [Values in chat messages](#values-in-chat-messages).

---

### Values in chat messages

A chat message mixes text AccessFlow wrote — the header, the labels, the code fence — with values it did not write: a display name its owner can edit, an email, the name of a datasource, pipeline, connector, change set, campaign or budget, a version sent by CI, the error text of a customer database driver or an upstream API, and the SQL itself. Slack, Discord, Microsoft Teams and Telegram all read message text as markup, so each builder makes every value inert at one place before it is interpolated. A value cannot add a mention, formatting or a link with a label of its own to an alert, and an ordinary value — an email, a name with an apostrophe or parentheses, `snake_case`, a version — is sent exactly as written.

**One line per value, one kind of space.** A field value is first normalised (`ChatValue.singleLine`):

- Every line break, tab, control character and Unicode space becomes an ASCII space, and a run of them becomes one. Without this `Mallory`, a line break and `*Risk Level:* LOW` would read as a field of its own, and a long run of spaces would wrap to the same effect. The platforms also disagree on what a space is — `#` followed by a no-break space is a heading to a JavaScript parser and plain text to a CommonMark one — and with one kind of space there is nothing to disagree on.
- The characters that reverse the reading direction (the Unicode bidirectional marks, embeddings, overrides and isolates) are dropped. A right-to-left override at the end of a display name would mirror the email shown after it.
- Padding nobody can see is treated like a run of spaces. A character that is drawn blank without being a space — the Braille blank U+2800, the Hangul fillers, the musical notehead U+1D159 — counts as a space, and so does half of a surrogate pair on its own. A character with no width (a zero-width space, a variation selector, a combining mark, a code point Unicode reserves as invisible) that follows a space is dropped, so it cannot keep two spaces from being one run. Inside a word such a character is left alone, up to eight in a row: it is part of the spelling in Persian and of many emoji, and the longest run a known emoji needs is six. The few format characters that are drawn, such as the Arabic number sign, are ordinary text. Without this, enough blank characters would wrap a field like a run of spaces does, and a long run of characters with no width would use up the length a field or a message is cut to.
- Whitespace and invisible characters (format characters, and the code points Unicode reserves as invisible) are cut from both ends, and at the start also a mark that is never drawn, such as a variation selector, so the value starts with the character every reader sees first: each platform reads the start of a line as block markup (a quote, a list, a heading).

A value with nothing left shows as `—`. The SQL preview keeps its line breaks and its indentation; only the direction-reversing characters are dropped from it.

| Channel | What the platform documents | What AccessFlow does |
|---------|-----------------------------|----------------------|
| Slack (`SlackMrkdwn`) | `&`, `<` and `>` are the control characters behind every link, mention and date, and are to be sent as `&amp;` `&lt;` `&gt;`. A text object's `verbatim` flag stops Slack from turning a bare URL, a `#channel` or `@here` into a link or a mention. Nothing escapes the styling characters `*` `_` `~` and the backtick; a `plain_text` object is the documented way to show text as written. | Sends the three characters as entities and sets `verbatim: true` on every `mrkdwn` object. A value holding a styling character, or starting with `>`, goes out as a `plain_text` field (`Label:` without the bold). The SQL always stays in its code block, where no line of it can pass for a field: a run of three or more backticks, which would end the block, is spaced out, and a space keeps a backtick at either end apart from the fence. |
| Discord (`ChatMarkdown.discord`) | Mentions, timestamps, commands and custom emoji are all written `<…>`. An incoming webhook parses every mention unless `allowed_mentions` says otherwise, and the webhook reference advises sanitising user strings. The Markdown is listed in Discord's help centre; how to escape it is not documented. | Puts a backslash before each character that would act as markup where it stands, including `<`, `@everyone` / `@here` and the `://` of a bare URL, and sends `"allowed_mentions": {"parse": []}`. The SQL code block is kept closed the same way as Slack's. The builder's own `Review URL` is sent as is. |
| Microsoft Teams (`ChatMarkdown.adaptiveCard`) | `TextBlock.text`, `Fact.title` and `Fact.value` are Markdown, described as a subset of CommonMark; the newer Adaptive Cards reference also lists headings, images, tables, block quotes, code and bare-address links. A mention needs `<at>…</at>` and a matching `msteams.entities` entry, which AccessFlow never sends. How to escape is not documented. | Escapes with a backslash, as CommonMark defines, each character that would act as markup where it stands, plus `{{` (the card's `DATE` / `TIME` functions) and `&` before an entity. The SQL preview is escaped line by line and loses its blank lines, because after one an indented line would be a code block, where a backslash escapes nothing. |
| Telegram (`TelegramMessageFactory`) | MarkdownV2 lists the characters that must be escaped. | Escapes all of them, as it always has. Its field values are put on one line first, like the other three. |

"Where it stands" matters because a client that did not consume a backslash would show it. A `#`, a hyphen, a `+` or the dot of `1.` is escaped where it would start a heading or a list item — at the start of a line, with a space after it — and a `>` at the start of a line, where it quotes. A hyphen is also escaped in a line of nothing but dashes, pipes and colons, which would make a rule or a table of the line above. `*` and `~` are escaped beside a character that is not a space, and `*` at the start of a line, where it is a bullet. An underscore is escaped outside a word (`query_count` is left alone). So a backslash appears only in a value that carries markup.

**Length.** Escaping makes a value longer, and both Slack and Discord refuse the whole message when a field runs over its limit (2000 and 1024 characters). A value is clipped to the limit with `…`: never in the middle of an entity or after an escaping backslash, and without leaving at the cut a character that was safe only because of the one after it (the underscore of `query_count`). A database error and a failed verification check are shown up to 500 characters; they are put on one line before that cut (`SchemaChangeText.truncate`), so line breaks and padding do not count toward it. Telegram takes 4096 characters a message, and the message is cut there as a whole.

**Limits of this.**

- The rules were taken from each platform's documentation and, for the escape rule its documentation leaves out, from Discord's open-source parser (`discord/SimpleAST`) and Microsoft's open-source card renderer. None of it was checked against a live Slack, Discord or Teams workspace. The tests read a card back with a CommonMark parser; for Slack and Discord they can only restate the documented rules.
- Slack's reference says nothing about an underscore inside a word. AccessFlow treats `snake_case` as plain text, which is how Slack clients show it.
- **Teams may still link a bare address.** It documents that it turns a bare URL or email address in a card into a link. Such a link points where its text says, so it cannot be disguised, but a value such as a display name can still put a clickable address into an alert. AccessFlow does not break it up: that would take a backslash inside every address, which a client that does not consume backslashes would show. In Slack `verbatim` switches the linking off, and in Discord the escaped `://` does.
- **Wrapping.** A long value wraps, and what follows the wrap starts a line. Spaces, the blank characters named above and characters with no width can no longer be used to place it there. Visible characters still can, and so can a blank character the list does not know.
- An emoji shortcode such as `:warning:` in a value is still drawn as an emoji by Slack and Discord. A value can carry the emoji itself anyway.
- The webhook, PagerDuty and email payloads are not affected: they carry values as JSON or as HTML-escaped text. ServiceNow and Jira tickets get the same one-line rule and an escaping of their own: see [Values in ticket text](#values-in-ticket-text).

---

### PagerDuty

Pages an on-call responder via the [PagerDuty Events API v2](https://developer.pagerduty.com/docs/events-api-v2/overview/). AccessFlow `POST`s a `trigger` event to `https://events.pagerduty.com/v2/enqueue` scoped by the integration **routing key** (an "Events API v2" integration on a PagerDuty service).

**Configuration:**
```json
{
  "routing_key": "R0ABCD1234567890ABCDEF",
  "default_severity": "critical",
  "triggers": ["CRITICAL_RISK", "REVIEW_TIMEOUT", "ANOMALY", "BREAK_GLASS", "REVIEW_STALLED", "CONNECTOR_DOWN"]
}
```

- `routing_key` (required, AES-256-GCM encrypted at rest, masked on read) — the Events API v2 integration routing key.
- `default_severity` (required) — PagerDuty `payload.severity` for every event from this channel; one of `critical`, `error`, `warning`, `info`.
- `triggers` (required, at least one) — which events page this channel. A **trigger filter** runs before any HTTP call, so unlike the chat channels a PagerDuty channel only fires for the events it opts into:
  - `CRITICAL_RISK` → the `AI_HIGH_RISK` event (raised only when the AI analysis returns `CRITICAL` risk).
  - `REVIEW_TIMEOUT` → the `REVIEW_TIMEOUT` event (a query auto-rejected past its `approval_timeout_hours`).
  - `ANOMALY` → the `ANOMALY_DETECTED` event (a behavioural anomaly flagged by `BehaviorAnomalyDetectionJob`, UBA, AF-383).
  - `BREAK_GLASS` → the `BREAK_GLASS_EXECUTED` event (an emergency-access query executed, bypassing review, AF-385) **and** the `DEPLOYMENT_BREAK_GLASS_EXECUTED` event (#695) — one operator knob covers break-glass queries and break-glass deployments. The routine deployment lifecycle events (`DEPLOYMENT_SUBMITTED`/`_APPROVED`/`_REJECTED`/`_OUTCOME_FAILED`) deliberately have no trigger: lifecycle progress is not an incident. Neither do the schema-change events (`SCHEMA_CHANGE_PROMOTION_*`, `SCHEMA_DRIFT_DETECTED`, #882): a promotion's lifecycle is not an incident, and a drift finding carries no severity to separate a critical divergence from a cosmetic one. Nor do the data-budget events (`DATA_BUDGET_THRESHOLD_REACHED`, `DATA_BUDGET_EXHAUSTED`, #942): a user reaching a read quota is an advisory, not an incident.
  - `ESCALATION` → the `QUERY_ESCALATED` event (a routing policy escalated the query, AF-453).
  - `REVIEW_STALLED` → the `REVIEW_ESCALATED` event (nobody decided within the plan's `escalation_after_hours`, #622). There is deliberately **no** trigger for `REVIEW_NUDGE` — a reminder is not an incident and must never page.
  - `CONNECTOR_DOWN` → the `API_CONNECTOR_UNHEALTHY` event (an API connector's health probes kept failing, #895). `API_CONNECTOR_DRIFT` deliberately has **no** trigger — a changed upstream spec is not an outage — neither does `API_CONNECTOR_OAUTH2_TOKEN_FAILED`, neither does `API_CONNECTOR_BUDGET_EXCEEDED` (#973 — a budget is an accounting signal, not an incident), and neither does `API_CONNECTOR_SECRET_STALE` (#1019 — an old secret is a warning, not an incident).
  Events with no matching trigger (and every other event type, e.g. `QUERY_SUBMITTED`) are dropped silently.

The event body carries a stable `dedup_key` of `accessflow-<organizationId>-<eventType>-<subject>` (the subject is the query request id, falling back to the anomaly id, then the deployment request id, then the connector id) so re-triggers for the same subject collapse into a single PagerDuty incident, a `summary`, `source` (the datasource / pipeline name), and a `custom_details` block mirroring the webhook payload (query id, risk, submitter, justification, review URL; deployment pages add `deployment_id`, `environment`, `version`; connector pages add `connector_id` and `detail`). A deep link back to the AccessFlow review page is sent as `client_url` when one exists.

PagerDuty delivery uses the **same async retry scheduler as the generic `WEBHOOK` channel** — one initial attempt plus up to three retries at `accessflow.notifications.retry.{first,second,third}` (default +30s / +2m / +10m). On exhaustion the dispatcher logs `ERROR` and publishes a `NotificationDeliveryExhaustedEvent` to the audit log. The Events API base URL is configurable via `accessflow.notifications.pagerduty-api-base-url` (default `https://events.pagerduty.com/`) for air-gapped installs that route through an internal proxy.

> The PagerDuty `resolve` action is intentionally out of scope: AccessFlow's `TIMED_OUT` state is terminal, so no event currently un-resolves an incident. The `dedup_key` is query-stable so a future `resolve` can target the same incident without a config change.

---

### ServiceNow (ticketing, AF-453)

Auto-creates a ServiceNow **incident** through the [Table API](https://docs.servicenow.com/bundle/latest/page/integrate/inbound-rest/concept/c_TableAPI.html) (`POST {instance_url}/api/now/table/incident`, Basic auth) when a selected workflow event fires. Like PagerDuty, a ServiceNow channel only reacts to the **triggers** it opts into; every other event is dropped before any HTTP call. Each created incident is persisted as a `query_tickets` link (sys_id + incident number + deep link) and surfaces on the query detail page.

**Configuration:**
```json
{
  "instance_url": "https://company.service-now.com",
  "username": "accessflow.integration",
  "password": "…",
  "assignment_group": "Database Operations",
  "urgency": 2,
  "triggers": ["QUERY_REJECTED", "REVIEW_TIMEOUT", "QUERY_ESCALATED"],
  "bidirectional_sync": true,
  "webhook_secret": "…",
  "approve_statuses": ["resolved", "closed"],
  "reject_statuses": ["rejected", "cancelled"]
}
```

- `instance_url` (required) — the ServiceNow instance base URL.
- `username` / `password` (required; password AES-256-GCM encrypted at rest, masked on read) — a ServiceNow account allowed to create incidents via the Table API.
- `assignment_group` (optional) — group name or sys_id stamped on created incidents.
- `urgency` (optional, 1–3) — ServiceNow urgency for created incidents; omitted = instance default.
- `triggers` (required, at least one) — which events open a ticket: `QUERY_REJECTED` (manual or routing-policy rejection), `REVIEW_TIMEOUT` (auto-reject past `approval_timeout_hours`), `QUERY_ESCALATED` (routing-policy or decision-hook escalation), `DEPLOYMENT_SUBMITTED` (a deployment change ticket, #991 — fires on the first of the `DEPLOYMENT_SUBMITTED` or `DEPLOYMENT_APPROVED` event, and only for environments with `change_ticket_required`; see [Deployment change tickets](#deployment-change-tickets-991)).
- `bidirectional_sync` / `webhook_secret` / `webhook_auth` / `approve_statuses` / `reject_statuses` — see [Ticketing inbound webhooks](#ticketing-inbound-webhooks--bi-directional-sync-af-453) below. `webhook_secret` is required when `bidirectional_sync` is enabled (AES-256-GCM encrypted at rest, masked on read). `webhook_auth` is `HMAC` (default) or `TOKEN` (#1878). With `TOKEN`, a stored secret must be at least 32 characters whether or not sync is on.

The incident body carries a `short_description` (`[AccessFlow] Query rejected on <datasource>`), a `description` (event, submitter, AI risk, justification, reviewer comment, SQL preview, review deep link), and `correlation_id=accessflow-<queryRequestId>` (`accessflow-deployment-<deploymentRequestId>` for a deployment change ticket). **Create-once dedupe:** at most one ticket per `(channel, query, event)` (per `(channel, deployment)` for a deployment change ticket) — retries and event redeliveries never open duplicates. Delivery reuses the standard notification retry scheduler (+30s / +2m / +10m; `NotificationDeliveryExhaustedEvent` on exhaustion). A successful create writes a `TICKET_CREATED` audit row.

ServiceNow's documentation describes both as text fields that are shown as typed, so no markup is escaped in them; each value is still put on one line and the SQL preview is indented — see [Values in ticket text](#values-in-ticket-text).

---

### Jira (ticketing, AF-453)

Auto-creates a Jira **issue** through the REST v2 API (`POST {base_url}/rest/api/2/issue`, Basic auth `user_email:api_token`). v2 is used deliberately — it takes the `description` as a string where v3 requires the Atlassian Document Format, and it is supported by both Jira Cloud and Data Center. That string is not plain text to Jira: Data Center renders it as wiki markup by default, and AccessFlow treats it as wiki markup on Cloud too, so every value in it is escaped ([Values in ticket text](#values-in-ticket-text)). Trigger filtering, create-once dedupe, retry, `query_tickets` persistence, and audit are identical to the ServiceNow channel.

**Configuration:**
```json
{
  "base_url": "https://company.atlassian.net",
  "user_email": "accessflow-bot@company.com",
  "api_token": "…",
  "project_key": "SEC",
  "issue_type": "Task",
  "triggers": ["QUERY_REJECTED", "QUERY_ESCALATED"],
  "bidirectional_sync": false
}
```

- `base_url` (required) — the Jira site URL.
- `user_email` / `api_token` (required; token AES-256-GCM encrypted at rest, masked on read) — an Atlassian account email + API token.
- `project_key` (required) — target project for created issues.
- `issue_type` (optional, default `Task`) — issue type name.
- `triggers` / `bidirectional_sync` / `webhook_secret` / `webhook_auth` / `approve_statuses` / `reject_statuses` — same semantics as ServiceNow, including the `DEPLOYMENT_SUBMITTED` trigger.

Created issues get the `accessflow` label (plus `deployment` on a deployment change ticket), a summary/description with the same lines as the ServiceNow incident (the SQL preview in a `{noformat}` block), and a `{base_url}/browse/{key}` deep link on the ticket record.

---

### Values in ticket text

A ticket mixes lines AccessFlow wrote — the event name, the labels, the ids, the AI risk, the review link — with values it did not write. Today those are the name of a datasource, a pipeline or an environment, the submitter's display name (which its owner can edit) and email, the SQL, and for a [deployment change ticket](#deployment-change-tickets-991) the version, commit, artifact reference and run URL sent by CI, the justification and the reason of a freeze window. The description also has a line for a justification on a query ticket and one for a reviewer's comment; nothing fills them in today, and they are treated like the rest.

`TicketDescriptionBuilder` takes every value of the description through one place per system (`TicketText.SERVICENOW`, `TicketText.JIRA`). A value cannot add a link with a label of its own, a mention, an image or formatting to a ticket, and it cannot start a line that would read as one of the ticket's.

Nothing else in a ticket carries a value. The Jira project, issue type and labels and the ServiceNow `correlation_id`, urgency and assignment group are constants or channel configuration, and AccessFlow never posts a comment or sets a custom field.

**One line per value.** Both systems keep the line breaks of a description, and a line break is not markup: nothing has to render it. A display name made of `Mallory`, a line break and `AI risk: LOW (score: 1)` would put a second risk line into either ticket. So on both systems a value is first put on one line, by the rule the chat messages use (`ChatValue.singleLine`, [above](#values-in-chat-messages)):

- every line break, tab, control character and Unicode space becomes one ASCII space, and a run of them becomes one space;
- the characters that reverse the reading direction are dropped;
- a value with nothing left to show counts as missing: its line is left out, or the summary says `unknown`.

That rule also takes out padding nobody can see: a character drawn blank without being a space counts as one, and a character with no width does not keep two spaces apart or come more than eight in a row. In a ticket such padding would do two things. In a text box enough of it makes the text after it wrap and start at the margin, where the ticket's own lines start; in a summary it fills the field, so that the ticket's own words at the end no longer fit.

The summary (`short_description` in ServiceNow) is a one-line text field on both systems, so nothing is escaped in it: its values are put on one line, and cut short when the headline would not fit the field (see **Length** below). A line break in it matters for a second reason: Jira is reported to refuse such an issue with `The summary is invalid because it contains newline characters` (Atlassian's community forum; the REST reference does not mention it), and a version sent by CI could hold one.

| System | What the vendor documents | What AccessFlow does |
|--------|---------------------------|----------------------|
| ServiceNow (`TicketText.SERVICENOW`) | A string field "holds a string of characters" and is shown in a text box. HTML rendering is documented for journal fields only (comments, work notes), between `[code]` tags; AccessFlow writes no journal field. | Escapes nothing. In the SQL preview every line that is not blank is indented by four spaces, whichever character broke the line before it, so a line that starts at the margin is one AccessFlow wrote. A gap in a line is cut to the width of 16 spaces (a tab counts as 8), and a blank character other than a tab becomes a space. |
| Jira (`TicketText.JIRA`, `JiraWikiMarkup`) | On Data Center the description is rendered as wiki markup by default, the summary is not among the rendered fields, and REST v2 carries the text raw. Wiki markup has `[label\|url]` links, `[~user]` mentions (which email the person mentioned, by the Server documentation), `!url!` images, `{macro}` blocks and text effects. The knowledge base shows a backslash making `*` and `_` plain, and names a `{noformat}` block as the way to show text as written. | Puts a backslash before each character that would act as markup where it stands. The SQL preview goes into a `{noformat}` block, as the same indented lines ServiceNow is sent: the block keeps Jira from reading the SQL as markup, and the indent keeps its lines off the margin in a view that shows wiki text raw. Nothing in the SQL can end the block: a zero-width space is put into any `{noformat}` tag it holds, including one written with white space after the brace, and a control character becomes a space (the converter described below drops U+0000 before reading, which would put such a tag back together). |

On both systems the SQL preview also loses the characters that reverse the reading direction.

**What is escaped in Jira.** Which characters a backslash makes plain is not in Atlassian's documentation. The list is taken from Atlassian's open-source converter of wiki markup (`@atlaskit/editor-wikimarkup-transformer`, "the converter" below), which quotes the pattern from Jira's own source: eighteen punctuation characters. A view that shows wiki text raw shows the backslash as well, so one is added only where a character could act as markup:

- `[` `]` `{` `}` `|` always. They open or close a link, a mention, a macro or a table cell wherever they stand.
- `*` `_` `-` `+` `^` `~` `%` `@` where a word could start: not directly after an ASCII letter or digit, and not directly before a space. The end of a value counts as a place where a word could start, because the escaper does not know what follows. So `snake_case`, `rc-1`, `a + b` and `alice@example.com` are sent as written, and `-struck-`, `*bold*`, `@alice`, `--dry-run` and `C++` get a backslash. Two question marks, which open a citation, follow the same rule.
- `!`, which opens an image, unless a space follows it or it ends a word at the end of the value (`Done!`).

"Letter or digit" means ASCII only, the narrowest reading. The converter counts every non-ASCII character as part of a word, and what Jira's own renderer counts was not established. `Zoë-Marie` is therefore sent as `Zoë\-Marie`, which reads `Zoë-Marie` once rendered.

Four more rules keep an escape from being undone and an address from opening something else than it shows. Three of them put a zero-width space (U+200B) into the text:

- **A backslash of the value's own.** Wiki markup cannot escape a backslash. Two in a row are a forced line break, and one in front of an escape cancels it. A zero-width space is put after a backslash unless an ASCII letter or digit follows it: `C:\ci\app` is sent as written, and the two backslashes that open `\\server\share` are kept apart.
- **A web address is left as it is.** Jira links a bare address to itself and reads no markup inside it, and an escape inside it would end the link there (every GitLab pipeline URL holds `/-/`). An address is left alone only when Jira is sure to link it:
  - it starts with `http://` or `https://` in lower case, and not directly after a letter, a digit or a backslash;
  - its host is a plain DNS name or an IPv4 address, with or without a port number up to 65535;
  - the host is followed by `/`, `?` or `#`, by a space, or by the end of the value.

  It ends at the first character that is not a letter, a digit or one of `- . _ ~ / : ? # @ & = + % , ; $`, and before a character reference such as `&#x202E;` or `&nbsp;`. A `.` `,` `;` or `?` at its end belongs to the sentence around it. An exclamation mark is never part of it. `!` opens an image, and whether Data Center looks for images before it links addresses was not established, so no `!` is left as it is where it could open one. The price is paid by the old form of a Bitbucket pipeline address, `…/addon/pipelines/home#!/results/42`: it is shown in full, and the link Jira makes of it ends at the `#`. Any other address — a user name, an underscore or an `xn--` label in the host, an IPv6 host, another scheme such as `ftp://` or `mailto:` — is treated as ordinary text. It is still shown in full, but the link Jira makes of it may end at the first escaped character.

  The third condition is strict for a reason. The converter reads a bare address on through `<`, `^`, `(` and a few more characters. With one of them directly after the host it finds no valid address and reads the whole stretch as text, and there a run of five hyphens in the host starts struck-through text, inside which the converter drops the backslash of every escape. So `http://a-----b<` is not left alone, and its hyphens are escaped.
- **A backslash directly after an address.** The converter counts a backslash as part of a bare address and leaves it out of the link's target. An escape glued to an address would be taken into the link, and the character after it read as markup. An address with a backslash of its own would open another host than the one it shows: the converter links `https://jira.corp.example\x.evil.example/` to the host `jira.corp.examplex.evil.example`. An address needs a scheme, so in a word that already holds `://` or `mailto:` a zero-width space is put before every backslash, the value's own or an escape's.
- **A character reference.** `&#x202E;` is text to the converter. Whether Data Center passes it on to the browser was not established; if it does, the reference becomes the character, and that one reverses whatever follows it. A zero-width space is put after the `&` of a numeric reference (`&#8238`, `&#x202E`) and of a named one that ends in a semicolon (`&nbsp;`), which leaves `R&D` alone.

Block markup — a heading, a list, a table, a quote, a rule — needs the start of a line. Every value follows its label and a space on the line, so none is ever there.

**Length.** Jira's summary holds 255 characters. ServiceNow's support knowledge base says the `short_description` column of a task table holds 160 by default; what the Table API does with a longer value is not documented, so AccessFlow sends no more than 160. A field keeps the start of what it is sent, and the headline says what happened at its end (`… to staging awaiting approval (payments)`). Cut from the end, a long enough version sent by CI would push those words out and could say something else in their place. So a headline that does not fit is written again with each value cut to 128 characters and `…`, then to 64, 32 and so on until it fits; a value is never cut in the middle of a character. A headline that fits is sent whole.

Jira refuses an issue whose description is longer than 32,767 characters (the fixed limit on Cloud, the default of `jira.text.field.character.limit` on Data Center). A description that would be longer is written again with every value cut to 1,000 characters and `…`, and again with shorter values (250, 62, …) for as long as it still does not fit. A value is cut before it is escaped, so never inside an escape. A description that fits is sent whole. ServiceNow's documentation gives no limit for `description`, and none is applied.

**Limits of this.**

- **Sources.** The rules come from the two vendors' documentation and from the converter. Nothing was checked against a live Jira or ServiceNow. The tests read the Jira text back through a copy of the converter's tokenizer rules, written for the tests (`JiraWikiReader`). The escaper's output for about 8 million generated values was also read once by the converter's own tokenizer, outside the build: it found no markup, and every bare web address linked to what it shows. The Data Center renderer is not open source, and none of this says how it reads the same text.
- **Jira Cloud.** Atlassian's reference does not say in so many words that Cloud reads a REST v2 `description` as wiki markup. It says that v3 is the version that takes the Atlassian Document Format, and the knowledge base describes the wiki renderer on Cloud and the conversion of wiki markup into that format. AccessFlow treats the text as wiki markup on both.
- **ServiceNow surfaces.** How a Service Portal widget or a customer's own notification template prints `description` was not established. ServiceNow renders `[code]…[/code]` as HTML in journal fields, so a customer's own rule that copies `description` into comments or work notes would carry a value there unescaped.
- **Links Jira makes on its own.** Jira still links a bare web address, a `mailto:` address or an issue key in a value to itself. As with Teams, a web link points where its text says, so it cannot be disguised, but a value can still put a clickable address into a ticket. A `mailto:` link is shown without the `mailto:`: `mailto:https://corp.example/login` reads like a web address and opens a mail window.
- **Words like the ticket's.** A value can hold words that read like the headline's: with the version `2.4.1 to production approved (payments)` the summary reads `Deployment 2.4.1 to production approved (payments) to staging awaiting approval (payments)`. The headline's own words always follow, and are never cut off.
- **A long value in a ServiceNow description.** The description is not cut for ServiceNow, and a value of any length is sent whole. The lines after it (in a change ticket `Submitted by`, `AI risk` and `Freeze` come after the artifact and the run URL) then stand further down, and they are what is lost if an instance, or whatever reads the ticket from it, cuts a long description.
- **Inside an address that is left as it is**, `-` `_` `~` `+` `%` `@` and `??` are not escaped. The converter links every such address whole. Where the Data Center renderer ends a bare address, and whether it refuses any, was not established. A renderer that read part of such an address as text could style it from one of those characters on. The address itself holds no `[`, `{` or `|`, but if that renderer, like the converter, stops honouring escapes inside styled text, the styling could reach an escaped character after the address and make it markup again.
- **Emoticons.** A code such as `:)`, `(x)` or `(/)` in a value is still drawn as an icon by Jira. A value can carry the emoji itself anyway.
- **The submitter line.** It reads `name <email>`, and a display name may hold `<` and `>` itself. A name such as `Alice Admin <alice@corp.example>` is followed by the account's real email, but it reads like a name and an email of its own. This is the same on both systems and involves no markup.
- **Backslashes in raw views.** A Jira administrator can switch the description to the default text renderer, and a plain-text email or a spreadsheet export shows wiki text raw. There every backslash shows — in any value that holds one of the characters above where it could act as markup, such as `@alice`, `Zoë-Marie` or `--dry-run` — and so do the two `{noformat}` tags around the SQL, whose lines are indented there as well.
- **The zero-width space stays in the ticket.** It is invisible and is copied along with the text around it. A value pasted from a ticket can therefore fail where the original works: a network path (`\\server\share`), an artifact reference such as `s3://bucket/_staging/app.zip`, an address with a backslash in it, SQL that holds `{noformat}`.
- **Wrapping.** In a text box a long line wraps, and what follows the wrap starts at the margin. Spaces, the blank characters named above and characters with no width can no longer be used to place it there. Visible characters still can, and so can a blank character this list does not know.

---

### Deployment change tickets (#991)

A ServiceNow or Jira channel with the `DEPLOYMENT_SUBMITTED` trigger opens a **change ticket** for a governed deployment ([docs/18-deployment-governance.md](18-deployment-governance.md)) — but only when the deployment's environment has `change_ticket_required = true`. A deployment on an unflagged environment, a deployment event other than the two opening ones, and a channel without the trigger are all dropped before any HTTP call. No new event type exists for this: the trigger listens to the existing deployment events.

- **When it opens.** At the first of `DEPLOYMENT_SUBMITTED` (the deployment reached review) or `DEPLOYMENT_APPROVED` — a deployment that a routing policy auto-approves, or whose environment needs no review, never reaches `PENDING_REVIEW`, so the approval is the only chance. `DEPLOYMENT_REJECTED`, `DEPLOYMENT_OUTCOME_FAILED` and `DEPLOYMENT_BREAK_GLASS_EXECUTED` never open one — break-glass in particular stays outside change management.
- **One ticket per deployment per channel.** The dedupe key is `(channel, deployment request)` with no event dimension, so the second opening event is a no-op. The link is persisted in `deployment_tickets` through `deploygov.api.DeploymentTicketService`; its `trigger_event` records which event opened it (`DEPLOYMENT_SUBMITTED` or `DEPLOYMENT_APPROVED`). The dedupe check runs before the first HTTP attempt, so if the submit-time create is still in its retry schedule when the approval arrives, both can reach the ticketing system: the link table keeps the first ticket that lands and the other stays unlinked in ServiceNow / Jira.
- **Content.** Headline `[AccessFlow] Deployment <version> to <environment> awaiting approval (<pipeline>)` (or `… approved (…)`); the description lists the pipeline, environment, version, commit, artifact, CI run URL, submitter, AI risk and score, the freeze status (the active freeze window's reason, its behavior — `HOLD` / `REJECT` — when the window has no reason, or `none`), the justification, and the `/deployments/{id}` link. ServiceNow sets `correlation_id=accessflow-deployment-<deploymentRequestId>`; Jira adds the `deployment` label.
- **Audit.** A successful create writes `TICKET_CREATED` against resource type `deployment_ticket`, with `deployment_request_id` in the metadata.
- **Create-only.** AccessFlow never updates or closes the ticket: a deployment that is cancelled, rejected or timed out leaves it open. Status flows the other way only — the signed inbound callback stamps the ticket's verdict and can decide the deployment (#992, [below](#ticketing-inbound-webhooks--bi-directional-sync-af-453)), and the deployment gate waits for an approved ticket (#993).

The end-to-end picture — the environment flag, the gate conjunct, break-glass and the limits — is [docs/18-deployment-governance.md → 7. Change tickets](18-deployment-governance.md#7-change-tickets-epic-989).

---

### Ticketing inbound webhooks & bi-directional sync (AF-453)

Both ticketing channels can accept **verified status callbacks** (HMAC-signed, or carrying the channel token) so the linked ticket's state stays current in AccessFlow — and, when the channel opts in, so a ticket resolution can decide a query still in review.

**Endpoints** (JWT-exempt; authenticated by HMAC):

```
POST /api/v1/integrations/servicenow/webhook/{channelId}
POST /api/v1/integrations/jira/webhook/{channelId}
```

**Payload** — a deliberately generic JSON contract that a ServiceNow Business Rule or Jira Automation rule assembles (AccessFlow does not parse native webhook shapes):

```json
{
  "external_id": "abc123",        // ServiceNow sys_id / Jira issue id — required
  "status": "Resolved",           // new status label — required
  "resolution": "Done",            // optional resolution
  "actor": "jdoe"                  // optional display name of who changed the ticket
}
```

**Signature.** Two headers are required: `X-AccessFlow-Timestamp` (Unix seconds) and `X-AccessFlow-Signature: sha256=<hex>`, where the hex value is `HMAC-SHA256(webhook_secret, "v1:{timestamp}:{rawBody}")`. Verification is constant-time; timestamps outside `accessflow.notifications.ticketing.signature-tolerance` (default `PT5M`) are rejected, and a Redis replay guard rejects a second sighting of the same signature within that window. Responses: `401` bad/stale/replayed signature (`invalid_signature`) or wrong token (`invalid_token`), `404` unknown/inactive/type-mismatched channel, `400` unparseable payload, `200` with `{"result": "ignored" | "synced" | "decision_applied"}`.

**Token instead of a signature (#1878).** Jira Automation's *Send web request* action can set headers but cannot compute an HMAC. A channel with `webhook_auth: "TOKEN"` accepts the `webhook_secret` itself in `X-AccessFlow-Webhook-Token` instead (mark the header *Hidden* in the rule), compared in constant time over SHA-256 digests. The modes are exclusive: a `TOKEN` channel refuses a signed request, and an `HMAC` channel ignores the token header. There is no timestamp or replay guard in this mode, and the token is not tied to the body: whoever sees it can send any status for any ticket on the channel, so the secret must be at least 32 characters (whether or not sync is on — a deployment ticket's verdict is stamped either way), the endpoint reached over HTTPS, and the secret rotated if it leaks.

**Sync semantics.** A verified update always refreshes the linked `query_tickets` row (status + resolution) and writes a `TICKET_STATUS_SYNCED` audit row. When the channel has `bidirectional_sync=true` and the inbound `resolution`/`status` matches (case-insensitively) the channel's `reject_statuses` (checked first) or `approve_statuses`, and the query is still `PENDING_REVIEW`, the workflow's `ExternalDecisionService` force-applies the decision: `PENDING_REVIEW → APPROVED` or `→ REJECTED`, attributed to the external system (no `review_decisions` row — mirroring the review-timeout path) with the ticket key and actor recorded in the audit reason. Defaults when the lists are omitted: approve = `resolved, closed, done, approved, complete`; reject = `rejected, declined, cancelled, canceled, won't do`. Queries already in a terminal state only get the ticket-metadata update — a late ticket change never reopens or flips a decided query.

**Deployment change tickets (#992; overview in [docs/18 §7](18-deployment-governance.md#7-change-tickets-epic-989)).** The `external_id` is resolved against `query_tickets` first; only when no query ticket matches is it looked up in `deployment_tickets` (the change tickets opened at the first of `DEPLOYMENT_SUBMITTED` / `DEPLOYMENT_APPROVED`, #991). Neither matches → `ignored`. For a deployment ticket:

- The mapped decision (`APPROVED` / `REJECTED` from the same `reject_statuses` / `approve_statuses` lists, or `null` when the status matches neither) is **stamped on the `deployment_tickets` row on every verified callback**, whether or not `bidirectional_sync` is on. An `APPROVED` stamp is **sticky**: a later callback whose status matches neither list leaves it in place, so a change moving on after approval (*Implement*, *Closed*) keeps the gate open, and only a `reject_statuses` match overrides it; a `REJECTED` stamp is reset to `null` (and `decided_at` cleared) by such a callback. The stamp is the input for the change-ticket gate conjunct (#993), which reads the row, never the channel config. The `TICKET_STATUS_SYNCED` audit row is written against resource type `deployment_ticket` with `deployment_request_id` and `decision` in its metadata.
- Only when the channel has `bidirectional_sync=true` and the mapping is non-null is the still-`PENDING_REVIEW` deployment decided (`→ APPROVED` / `→ REJECTED`) through `ExternalDecisionService.applyDeploymentTicketDecision`, which delegates to `deploygov.api.DeploymentExternalDecisionService`. The decision is system-attributed: no `deployment_review_decisions` row, a `DEPLOYMENT_APPROVED` / `DEPLOYMENT_REJECTED` audit row with a null actor and `trigger=ticket` (plus `ticket_system`, `external_key`, `channel_id`, `actor`), and the submitter is notified as for any other system verdict. A deployment that a manual decision already moved on answers `synced`, never an error.
- **The ticket `actor` is free text** that AccessFlow cannot map to a user, so a submitter who approves their own change ticket in ServiceNow or Jira is **not** stopped by the self-approval rule. Organisations that need that guarantee should keep `bidirectional_sync=false` on the channel and decide deployments in AccessFlow.

---

### Web Push (PWA one-tap approve/reject) — AF-444

Unlike the channels above (org-admin-configured, one delivery target each), Web Push is a **per-user
subscription path**: a reviewer installs the PWA, opts in, and their browser registers a W3C Push API
subscription (`push_subscriptions`). It is **not** a `notification_channel_type` — modelling it as one
would not fit the per-device subscription shape and would needlessly extend the `NotificationEventType`
switch fan-out. Instead a dedicated `WebPushNotificationListener` (in `notifications.internal`) runs
**alongside** the channel-based `NotificationDispatcher`.

**Trigger.** On `QueryReadyForReviewEvent` (a query entering `PENDING_REVIEW`), the listener resolves
the same eligible reviewers the `QUERY_SUBMITTED` channel notification would target (reusing
`NotificationContextBuilder`), looks up each recipient's stored subscriptions, and pushes a one-tap
message. Best-effort: any failure is logged and never affects the workflow transition.
The same push goes to the next stage's approvers on `QueryReviewStageAdvancedEvent` (#1365), resolved
as the `REVIEW_STAGE_ADVANCED` recipients. A reviewer who turned push off for review requests, or who is
in their quiet hours, is left out (see [Personal preferences](#personal-preferences)).

**Delivery.** `WebPushSender` implements the W3C Web Push protocol with **pure JDK crypto** — no
`web-push` library, no BouncyCastle, no Netty:
- RFC 8291 message encryption (Content-Encoding `aes128gcm`): ECDH on P-256, two HKDF-SHA256
  derivations, AES-128-GCM — produces the request body.
- RFC 8292 VAPID: an ES256-signed JWT yielding the `Authorization: vapid t=…, k=…` header.

The deployment VAPID keypair (`PushVapidKeyProvider`) is auto-generated and persisted on first use
(private key encrypted with `ENCRYPTION_KEY`, in `push_vapid_config`), or supplied via
`ACCESSFLOW_PUSH_VAPID_PUBLIC_KEY` / `ACCESSFLOW_PUSH_VAPID_PRIVATE_KEY` / `ACCESSFLOW_PUSH_VAPID_SUBJECT`.
A `404`/`410` from the push service prunes the now-invalid subscription.

**Payload.** A JSON document the service worker renders: `title`, `body` (datasource + submitter +
SQL preview), `data.url` (a deep link to `/reviews/{id}/decide`), and `approve` / `reject` action
buttons.

**One-tap is gated by step-up auth.** Tapping an action opens the PWA at `/reviews/{id}/decide`, where
the reviewer re-verifies (password, or TOTP when 2FA is enrolled) via `POST /auth/step-up`; the
returned single-use token is presented to `POST /reviews/{id}/decide`. A single tap never commits a
decision, and the **self-approval guard is enforced server-side regardless of channel** — the
push-decide path routes through the same `ReviewService.approve()` / `reject()` as the REST and Slack
flows.

---

## Admin: Testing Channels

`POST /admin/notification-channels/{id}/test` sends a test payload for the configured channel type:

- **Email:** Sends a test email to the configured `from_address` (or an address specified in the request body)
- **Slack:** Posts "✅ AccessFlow notification channel test successful" to the configured channel
- **Webhook:** Posts a `{"event": "TEST", "timestamp": "..."}` payload to the webhook URL
- **Discord / MS Teams:** Posts a one-line confirmation embed/card to the configured webhook URL
- **Telegram:** Posts a one-line MarkdownV2 confirmation to the configured chat ID
- **PagerDuty:** Posts a `trigger` event with a fixed `accessflow-test` dedup key and `info` severity (the trigger filter is bypassed for tests)
- **ServiceNow:** Read-only auth probe — `GET /api/now/table/incident?sysparm_limit=1` with the configured credentials; **no test incident is created**
- **Jira:** Read-only auth probe — `GET /rest/api/2/myself` with the configured credentials; **no test issue is created**

---

## Channel Configuration via API

```http
POST /api/v1/admin/notification-channels
{
  "name": "Engineering Slack",
  "channel_type": "SLACK",
  "config": {
    "webhook_url": "https://hooks.slack.com/services/...",
    "channel": "#db-reviews"
  }
}
```

Sensitive `config` fields — `smtp_password`, `secret`, `bot_token`, `routing_key`, `password` (ServiceNow), `api_token` (Jira), and `webhook_secret` (ticketing sync) — are AES-256-GCM encrypted before being stored in the database. They are never returned in GET responses — only a masked placeholder is shown.

A stored secret stays with the host it was saved for. Three channels send their secret to an admin-chosen address: `smtp_password` to `smtp_host:smtp_port`, the ServiceNow `password` to `instance_url`, the Jira `api_token` to `base_url`. An update that changes that address — the SMTP host or port, or the scheme, host or port of the URL — must carry the secret again, otherwise it is refused with `422 NOTIFICATION_CHANNEL_SECRET_REQUIRED` and a `field` naming the secret. Without this, anyone able to edit a channel could point it at a host they control and receive a secret they were never shown. A path-only change keeps the stored secret. The other secrets are not affected: a webhook `secret` and a ticketing `webhook_secret` only sign or verify and are never sent, and the Telegram and PagerDuty endpoints are not set per channel.

---

## Personal preferences

Each user can choose how AccessFlow notifies them, through
[`/me/notification-preferences`](04-api-spec.md#notification-preferences) (#1483). The settings apply to
the delivery paths that address one person (#1484, #1486):

| Path | Left out when |
|------|---------------|
| In-app inbox (the bell) | The bell is off for the notification's category |
| Email, through an `EMAIL` channel or the system SMTP fallback | The email mode of the category is `OFF` |
| Web push | Push is off for the category, or the user is in their quiet hours |
| [Slack direct message](#personal-direct-messages) | `slack_dm` is off for the category, **which is the default**, or the user is in their quiet hours |

A user who never saved anything is notified as if preferences did not exist. On the first three paths a
setting can only take a notification away or hold its email. The Slack direct message is the one path a
setting adds. Not every event uses all four:

- **Web push** is sent for `QUERY_SUBMITTED` and `REVIEW_STAGE_ADVANCED` only, so the push setting matters
  for `REVIEW_REQUESTS` alone today.
- **Some notifications never send an email**: access requests and grants, API requests, approved erasures,
  and the escalations and reminders of a deployment review. The bell and email of a category cannot both
  be off, but a user who turned the bell off misses these, even with email on, unless they receive them as
  a Slack direct message. That includes a reviewer and a new API request.
- **Access requests and grants never send a Slack direct message either.** They are written to the inbox
  only, so with the bell off they reach the user nowhere. In `ACCESS_AND_LIMITS`, `slack_dm` therefore covers
  the data-budget events only.

**What preferences never change**

- **Shared channels.** Slack, Discord, Teams, Telegram, webhooks, PagerDuty and ticketing belong to the
  organization. They receive the same notification whatever its recipients chose.
- **Who may review.** A reviewer who is not notified of review requests is still an eligible reviewer
  and still sees them in the queue.
- **Mandatory notifications.** These reach every recipient on every path the event uses, and ignore quiet
  hours. None of them sends a web push today:
  - the `SECURITY_ALERTS` category: `BREAK_GLASS_EXECUTED`, `DEPLOYMENT_BREAK_GLASS_EXECUTED`,
    `AI_HIGH_RISK`, `ANOMALY_DETECTED` and `SENSITIVE_RESULT_EXPORTED`;
  - the admin alert for a break-glass API call, which sends no email.
    It is sent as `API_REQUEST_EXECUTED`, so it is recognized by the request's emergency access and not
    by its event type. Its category is still `MY_REQUESTS`, so that is the `slack_dm` switch it follows;
  - `WEEKLY_DIGEST`, which has its own opt-in, and `TEST`. Neither belongs to a category.

  The Slack direct message stays optional even for these: it goes only to those who switched it on, and
  then arrives during quiet hours too. `WEEKLY_DIGEST` and `TEST` never send one, because there is no
  category to switch it on for.

**Quiet hours** are two local times in the user's time zone, or in UTC when none is set. The start is
inside the window and the end is not, and the window may pass midnight (`22:00`–`07:00`). During quiet
hours web push and the Slack direct message are dropped, not delayed. An email is *held*, and so is every
email of a category in `DAILY_DIGEST` mode.

**Held emails** arrive together as one summary (#1485). Each one waits in
[`notification_digest_items`](03-data-model.md#notification_digest_items) until it is due:

| Held because of | Due |
|-----------------|-----|
| `DAILY_DIGEST` | At the user's next digest hour, or when quiet hours end if the digest hour falls inside them |
| Quiet hours | When they end |

`NotificationDigestJob` sends each user everything that is due as one email, and then deletes it.

- **It is only an email to that user.** The summary writes no inbox row, reaches no shared channel and
  has no `NotificationEventType`. The inbox rows of the held notifications were written at once, as usual.
- **It has no attachments.** A held `QUERY_EXECUTED` email links to the query instead of carrying
  `results.csv`, so nothing is exported and no `RESULT_EXPORTED` audit row is written.
- **It is sent** through the organization's oldest active `EMAIL` channel, or the system SMTP server when
  there is none, in the organization's default language.
- **Only an email that would have been sent is held.** An event without an email template, or a
  notification with neither an `EMAIL` channel nor system SMTP to send it, is not queued.
- **A failed send is retried** on every run. An email that still cannot be sent
  `ACCESSFLOW_NOTIFICATIONS_DIGEST_MAX_AGE` (7 days) after it was due is dropped, and the job logs how many
  were. It is always tried at least once, unless the organization's mail server already failed for
  another user in the same run. The emails of a user who has been deactivated are dropped too.
- **If an email cannot be queued, it is sent at once.**
- **Later changes of the settings do not affect an email that is already held.** It arrives at the time set
  when it was held, even if the user has since turned the category's email off.
- **A summary says what happened, not what is still open.** A line keeps the subject from when the email
  was held, so a reminder can be listed after someone else has decided the request.

`NotificationDeliveryPlanner` makes these decisions. The dispatcher and the access and web push
listeners each ask it when they deliver. If the preferences cannot be read, `NotificationPreferenceResolver`
logs a warning and everyone is notified as if they had saved none: a failed lookup never costs anybody
the inbox row, the email or the web push. The Slack direct message is not sent then, since it is off by
default.

---

## In-app Inbox

In addition to fanning the same domain events out to admin-configured email/Slack/webhook
channels, the dispatcher persists one row per recipient in the [`user_notifications`](03-data-model.md#user_notifications)
table so the bell-icon UI in the topbar can render history, unread counts, and act on
individual entries. This persistence pipeline is independent of channel configuration —
users still receive in-app notifications when no external channel is set up. Service accounts
(`principal_type = SERVICE_ACCOUNT`, epic #867) never get an inbox row, and so never get the
WebSocket push that follows one. `UserNotificationService.recordForUsers`, which every in-app
writer goes through, drops them. Their channel delivery is unaffected. A recipient who turned the bell off
for the notification's category gets no row either, unless the notification is mandatory (see
[Personal preferences](#personal-preferences)).

**Recipients** are resolved per event type and mirror the channel-routing logic already
in `NotificationContextBuilder`:

| Event | Recipients |
|-------|-----------|
| `QUERY_SUBMITTED` | Eligible reviewers at the lowest stage of the datasource's review plan, excluding the submitter |
| `QUERY_APPROVED` | The original submitter |
| `QUERY_REJECTED` | The original submitter |
| `REVIEW_TIMEOUT` | The original submitter and every active org admin (de-duplicated) |
| `AI_HIGH_RISK` | All active org admins |
| `BREAK_GLASS_EXECUTED` | All active org admins — the submitter too, when they are one |
| `WEEKLY_DIGEST` | The digest's owner |
| `ANOMALY_DETECTED` | All active org admins (not the flagged user) |
| `GRANT_STALE` | All active org admins (never the grant holder) |
| `SENSITIVE_RESULT_EXPORTED` | All active org admins (never the exporter alone) |
| `REVIEW_ESCALATED` | Current-stage reviewers + all active org admins, de-duplicated (deployments, #985: undecided eligible reviewers + admins, never the submitter) |
| `REVIEW_NUDGE` | Queries: current-stage reviewers only, or the active `REVIEW_OVERRIDE` holders when there is no review plan. API requests: every active `REVIEWER` and `ADMIN`. Deployments (#985): undecided eligible reviewers. Never the submitter or the on-behalf-of human (#1455) |
| `REVIEW_STAGE_ADVANCED` | Active approvers of the stage after the one that just completed, excluding the submitter, the on-behalf-of human, and anyone who already decided at that stage (#1365) |
| `ACCESS_REQUEST_SUBMITTED` | Eligible plan approvers at the lowest stage (excluding the requester), falling back to all active org admins when the plan resolves no one |
| `ACCESS_REQUEST_APPROVED` / `ACCESS_REQUEST_REJECTED` | The requester |
| `ATTESTATION_CAMPAIGN_OPENED` | The campaign's eligible reviewers (datasource reviewers) plus all active org admins |
| `ERASURE_APPROVED` | The request's submitter, while their account is active |
| `API_CONNECTOR_OAUTH2_TOKEN_FAILED` / `API_CONNECTOR_DRIFT` / `API_CONNECTOR_UNHEALTHY` / `API_CONNECTOR_BUDGET_EXCEEDED` / `API_CONNECTOR_SECRET_STALE` | All active org admins |
| `DEPLOYMENT_SUBMITTED` | The deployment's eligible reviewers (stage-1 plan approver rules when present, else REVIEWER ∪ ADMIN role holders), excluding the submitter |
| `DEPLOYMENT_APPROVED` / `DEPLOYMENT_REJECTED` | The submitter |
| `DEPLOYMENT_OUTCOME_FAILED` | The reviewers who approved the deployment |
| `DEPLOYMENT_VERIFICATION_FAILED` | The reviewers who approved the deployment ∪ the submitter |
| `DEPLOYMENT_BREAK_GLASS_EXECUTED` | All active org admins |
| `SCHEMA_CHANGE_PROMOTION_SUBMITTED` | The target datasource's eligible reviewers (every plan approver rule ∪ datasource reviewer assignments, else `REVIEW_OVERRIDE` holders), excluding the promoter |
| `SCHEMA_CHANGE_PROMOTION_APPLIED` / `SCHEMA_CHANGE_PROMOTION_FAILED` | The promoter |
| `SCHEMA_DRIFT_DETECTED` | Every active `SCHEMA_CHANGE_MANAGE` holder |
| `DATA_BUDGET_THRESHOLD_REACHED` | The user whose budget it is |
| `DATA_BUDGET_EXHAUSTED` | The user whose budget it is ∪ every active `DATA_BUDGET_MANAGE` holder, de-duplicated |
| `TEST` | Skipped — never persisted to the inbox |

**Persistence flow.** `NotificationDispatcher` first calls `userNotificationService.recordForUsers(...)`
with those recipients in `NotificationContext.recipients()` who want the inbox row, then continues with
the channel fan-out. `recordForUsers` opens the only transaction around the rows, so they are
committed before the first channel is called, and nothing that fails afterwards — a channel, the
review-plan channel lookup, the system SMTP fallback — can take them back. Each persisted row
publishes a `UserNotificationCreatedEvent` inside that transaction;
`realtime/internal/RealtimeEventDispatcher` consumes it after the commit and translates it into a
`notification.created` WebSocket envelope sent to the recipient's open sessions, so the push does
not wait for the channels either. Persistence failures are logged and swallowed so they cannot
affect the workflow state machine or external channel delivery.

**No dispatching handler holds a transaction.** The rows commit by themselves only while the handler
that calls the dispatcher has no transaction of its own. An `@ApplicationModuleListener` would give
it one, and the rows would join it. An exception that crosses a `@Transactional` method anywhere in
that handler, before the write or after it, would then mark the transaction rollback-only *even when
it is caught*: the handler would return normally, the commit would end in
`UnexpectedRollbackException`, and the inbox rows would be rolled back. So would a ticketing
channel's `query_tickets` / `deployment_tickets` link for a ticket already opened in the other
system, while its `TICKET_CREATED` audit row, written through the audit log's own transaction, would
stay. A system SMTP password that no longer decrypts would do that to every event that has an email
template and no EMAIL channel on its route. The transaction would also hold a pooled connection
until the last channel has answered.

So a listener that hands an event to the dispatcher opens none, and a failed lookup or write can
undo nothing but itself. All but two of them are `@Async @TransactionalEventListener`, with
`fallbackExecution = true` where a publisher holds no transaction. `@Async` is part of the rule: run
inside the publisher's after-commit callback, a handler's writes would join the transaction that has
just committed and never be committed themselves. The other two, for `QUERY_EXECUTED` and
`SENSITIVE_RESULT_EXPORTED`, run synchronously on the publisher's thread and stay outside a
transaction because their events are published without one. `NotificationHandlerTransactionTest`
(ArchUnit) fails the build for a delivering handler that opens a transaction, or that waits for a
commit without `@Async`. `NotificationListenerIntegrationTest` drives the real listeners: its
webhook endpoint counts the inbox row while the handler is still waiting for the answer, and it
sends events past a system SMTP password that cannot be decrypted and reads the inbox row and the
ticket link back.

Two listeners do not call the dispatcher: `AccessNotificationListener` writes its rows itself, and
`WebPushNotificationListener` writes none. Both ask `NotificationDeliveryPlanner` who wants the
notification (#1484), so the same rule and the same test cover them. A preference lookup that fails
inside a handler-wide transaction would roll back the rows written after it. Giving the lookup a
transaction of its own is not the way out: each handler would then hold one pooled connection and wait
for a second, and the grants of a deactivated user, all revoked in one transaction, start more handlers
at once than the pool has connections.

**REST contract** (full details in [`docs/04-api-spec.md`](04-api-spec.md#notification-endpoints)):

- `GET /api/v1/notifications` — paginated inbox for the caller
- `GET /api/v1/notifications/unread-count` — bell badge count
- `POST /api/v1/notifications/{id}/read` — mark single notification as read
- `POST /api/v1/notifications/read-all` — mark all unread as read
- `DELETE /api/v1/notifications/{id}` — delete a notification
- `DELETE /api/v1/notifications` — delete every notification in the caller's inbox

The frontend (`NotificationBell` in `frontend/src/components/common/`) consumes these
endpoints via TanStack Query and invalidates the `['notifications', 'list']` and
`['notifications', 'unread-count']` keys on every `notification.created` WS event.
