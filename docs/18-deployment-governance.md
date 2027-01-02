# 18 — Deployment Approval Governance (epic AF-682)

AccessFlow governs **database** access at query time and **outbound API calls** through
[API Access Governance](17-api-governance.md). **Deployment Approval Governance** adds a third
governed surface: **CI/CD deployments**. A pipeline asks AccessFlow for permission to release,
the request flows through the same submit → AI risk → review → approve machinery as a query, and
the job blocks on a **deployment gate** until every required approval is granted.

It lives in the `deploygov` Spring Modulith module (`com.bablsoft.accessflow.deploygov`) and, like
`apigov` before it, deliberately **reuses existing primitives** — the `query_status` state enum,
`review_plans` and `ReviewPlanLookupService`, the routing-policy shape, `api_keys` + the API-key
authentication filter, the break-glass retro-review in `break_glass_events`, the notification
fan-out, and the tamper-evident audit log — rather than reinventing them. The only genuinely new
concepts are the **pipeline / environment** hierarchy, **freeze windows**, and the **gate**.

> **Delivery status.** Complete and shipped in v2.4: pipeline / environment / freeze-window /
> trigger-grant administration (#688), the CI trigger API with AI release-risk analysis, routing
> and the enforced state machine (#691), the reviewer decision endpoints with break-glass,
> scheduled deploys and the review-timeout job (#692), the fail-closed gate with execution
> confirmation, outcome reporting and rollback follow-up reviews (#693), the GitHub / GitLab /
> Azure / generic-curl CI wrappers (#694), the notification and audit fan-out (#695), and the web
> UI (#696). The multi-environment version-tracking foundation — environment tags and the
> per-environment deployed-version projection (#741) — landed after v2.4, followed by the
> read-only version inventory & drift API (#742, section 10 below) and the version-matrix UI
> (#743): the org-wide matrix at `/deployment-versions`, the per-pipeline matrix and
> environment-history drawer, drift badges on the deployment list and detail pages, and the tags
> field on the environment editor. v2.8 adds change tickets (epic #989, #990–#994, section 7
> below): a flagged environment opens a ServiceNow / Jira change ticket per deployment, syncs its
> verdict back, and the gate waits for it. It also adds DORA metrics and approval SLAs (epic #983,
> #984–#987, section 10a below): deployment frequency, lead time, change failure rate, time to
> restore, approval latency and timeout rate computed at read time, escalation and nudges for idle
> deployment reviews, a signed `DEPLOYMENT_METRICS` compliance export, and the
> `/deployment-metrics` page. v2.9 adds post-deployment verification (epic #1022, #1023–#1028,
> section 8a below): after a `SUCCEEDED` report an environment can watch HTTP health checks and
> Prometheus queries for a while and mark the release `FAILED` when one breaches, and every CI
> wrapper can optionally wait for that verdict. #1331 lets the pipeline push verification samples
> of its own — canary steps, smoke tests — into the same window.

---

## Module layout

```
com.bablsoft.accessflow.deploygov/
├── api/         # PipelineProvider, FreezeBehavior, DeploymentOutcome, DeploymentRoutingAction,
│                # DeploymentRollbackReviewStatus, LeadTimeSource, eighteen service interfaces
│                # (incl. DeploymentTicketService + DeploymentExternalDecisionService, #990/#992,
│                # DeploymentMetricsService, #984), DeploymentMetricsFilter + metrics views,
│                # view + command records (DeploymentTicketView, RecordDeploymentTicketCommand,
│                # DeploymentTicketProvenance, DeploymentLinkedQueryView — #1030),
│                # the exception hierarchy incl. the four DeploymentLinkedQuer* exceptions
│                # (#1031/#1032) (JDK + project types only)
├── events/      # DeploymentSubmitted/AnalysisCompleted/AnalysisSkipped/AnalysisFailed/
│                # StatusChanged/Decided/BreakGlassExecuted/OutcomeReported/ReleasableEvent,
│                # ReviewEscalated/ReviewNudged (#985)
└── internal/
    ├── Default*Service (one per api/ interface), DeploymentRequestStateService,
    │   DeploymentReviewStateMachine, EffectiveDeploymentPermissionResolver,
    │   FreezeWindowEvaluator, DeploymentAnalysisListener, DeploygovAuditWriter,
    │   DeploymentVersionTrackerService (module-private, #741),
    │   DeploymentRequestInserter (REQUIRES_NEW insert; since #1031 also the request's links),
    │   DeploymentExecutionRecorder (row-locked confirm writes around the linked-query run, #1032)
    ├── persistence/{entity,repo}/   # DeploymentPipelineEntity, DeploymentEnvironmentEntity,
    │                                # DeploymentFreezeWindowEntity, DeploymentRequestEntity,
    │                                # DeploymentReviewDecisionEntity, DeploymentRollbackReviewEntity,
    │                                # DeploymentRoutingPolicyEntity,
    │                                # DeploymentEnvironmentVersionEntity (#741),
    │                                # DeploymentTicketEntity (#990),
    │                                # DeploymentRequestQueryEntity (#1030),
    │                                # the two grant entities + repos
    │                                # DeploymentMetricsRepositoryImpl (native SQL, #984)
    ├── config/      # DeploygovProperties (accessflow.deploygov.*), DeploygovConfiguration (#985)
    ├── routing/     # DeploymentRoutingPolicyEngine
    ├── scheduled/   # DeploymentTimeoutJob, ScheduledDeploymentReleaseJob,
    │                # DeploymentReviewEscalationJob (#985), DeploymentVerificationJob (#1025)
    ├── verification/ # post-deployment verification (epic #1022): config codec + validator,
    │                # VerificationTargetPolicy, the HTTP-health / PromQL check evaluators,
    │                # DefaultDeploymentVerificationService (#1023–#1025),
    │                # DefaultDeploymentVerificationSampleService (pipeline-pushed samples, #1331)
    └── web/         # ten controllers (incl. DeploymentMetricsController, #984), request/response records,
                     # DeploygovExceptionHandler, SpringPageableAdapter
```

Cross-module references (`organization_id`, `review_plan_id`, `ai_config_id`, `submitted_by`,
`user_id`, `created_by`) are **bare UUID columns**, not JPA relationships — matching `apigov` — so a
deploygov row survives the deletion of the aggregate it names. The one exception is
`deployment_pipeline_group_permissions`, which keeps the real foreign keys of the V111 group-grant
template it was cloned from. The `deploygov.api` package imports only JDK + project types, enforced
by `ApiPackageDependencyTest`.

`deployment_request_queries` (#1030, epic #1029) links a deployment request to the governed query
requests it ships, by bare `query_request_id`. The trigger writes it (#1031, §2); the table stores
no query status — readers resolve it live, so the gate can never act on a stale copy.

Schema and column detail live in
[03-data-model.md → Deployment governance](03-data-model.md); the endpoint reference is
[04-api-spec.md → Deployment Governance](04-api-spec.md); the service-by-service walkthrough is
[05-backend.md → Deployment Governance](05-backend.md).

---

## 1. Pipelines, environments & trigger grants

A **deployment pipeline** is the governed unit: a name unique within the organization, a
`provider` (`GITHUB_ACTIONS`, `GITLAB_CI`, `AZURE_PIPELINES`, `JENKINS`, `CIRCLECI`,
`BITBUCKET_PIPELINES`, `GENERIC`), an optional repository URL and project ref, an optional
`review_plan_id`, and its own AI switch (`ai_analysis_enabled` + optional `ai_config_id`). Both ids
must belong to the pipeline's organization; setting or changing `ai_config_id` to any other is
refused with `422 ILLEGAL_AI_CONFIG_BINDING`.
Deleting a pipeline cascades to its **configuration** — environments, freeze windows and grants.
Its governed deployment history does not go with it: `deployment_requests.pipeline_id` is a bare
UUID with no foreign key, so past requests, decisions and rollback reviews survive as evidence.

**Environments** are the ordered promotion targets under a pipeline — `dev`, `staging`,
`production` — each with a `sort_order`, a `require_review` flag, optional `required_approvals`
and `review_plan_id` **overrides** that win over the pipeline's, an `allow_break_glass`
opt-in that defaults to `false`, and a `change_ticket_required` flag (default `false`, #990) that
makes releases wait for an approved ServiceNow / Jira change ticket — see
[section 7](#7-change-tickets-epic-989). Approval count resolves in a fixed precedence:
`environment.required_approvals` → the resolved plan's `minApprovalsRequired()` → 1. Plan
resolution follows the same shape: the environment override wins over the pipeline's.

Since #877 (the first slice of the schema-change-set epic #870) the ladder is **real**:
`sort_order` is unique within a pipeline, an environment created without one is appended after
the current last rung, and an explicit duplicate is refused with `409
DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT`. Before that every environment sat at `0` unless an
admin typed a number, so a "lower-ordered environments must be applied" gate would have evaluated
the empty set and failed open; the V177 migration renumbered each pipeline's existing environments
once, to `0, 1, 2, …` in their previous `(sort_order, name)` order. An environment may also name
the **datasource** its schema changes land on (`datasource_id`, validated inside the pipeline's
organization — a cross-org id reads as `404`); left empty it is a deploy-only environment and
nothing about deployments changes. Neither the gate, approval, routing nor version tracking reads
the binding — it exists for the promotion ladder a schema change set will walk, and for the
trigger's check that a [linked query](#8b-linked-database-changes-epic-1029) targets the
environment's datasource (#1031); a
`deploygov.api` lookup (`DeploymentEnvironmentLookupService`, plus `DeploymentFreezeLookupService`
for freeze windows) exposes both to other modules without touching `deploygov.internal`.

Environments also carry free-form **tags** (#741) — at most 10, each ≤ 32 chars, no fixed
semantics — for grouping across pipelines by customer, region, or tier; the "same application,
different versions, different customers" case is modelled as one environment row per customer
(`prod-acme` tagged `acme`). Each environment that has ever been deployed to also carries a
`deployment_environment_versions` row (created on its first execution): a current/previous
projection of what is deployed there, maintained by the module-private version tracker inside
the EXECUTED and outcome transactions.
Execution shifts current → previous; a `FAILED`/`ROLLED_BACK` outcome for the current deploy
reverts to previous (single-level undo — a second consecutive rollback leaves the current
version honestly unknown); an outcome for a non-current request changes nothing. The projection
is a **read model only** — it never feeds gate, approval, or routing decisions, and history
stays derived from `deployment_requests`. The read API over it — the version matrices, history,
and the drift indicator — is section 10 below (#742), surfaced in the web UI by #743.

**Who may trigger** is a per-pipeline grant, not a functional permission. Both a per-user table
and a per-group table carry `can_trigger`, `can_break_glass` and an optional `expires_at`, and
`EffectiveDeploymentPermissionResolver` collapses them into one answer: the **most-permissive
union** of the direct grant and every unexpired group grant — the two flags OR-ed, and `expires_at`
null when any contributing grant never expires, otherwise the latest contributing expiry. Every
enforcement site routes through that single resolver, so the trigger endpoint, the gate and the
outcome endpoint can never disagree about what a caller may do.

**Administration** is gated by `DEPLOYMENT_PIPELINE_MANAGE` (held by `ADMIN`); reviewing is gated
by `DEPLOYMENT_REVIEW` (held by `ADMIN` and `REVIEWER`). Both live in the new
`DEPLOYMENT_GOVERNANCE` permission group and are seeded by V151. Every read is org-scoped: an id
belonging to another organization reads as `404`, never `403`, so no endpoint is an existence
oracle.

**Post-deployment verification config (epic #1022).** An environment can carry an optional
`verification` config: a window, a sample interval, a failure threshold, an optional pipeline
failure threshold (#1331 — for the samples a pipeline pushes itself) and up to ten checks. A
check is either `HTTP_HEALTH` (a URL and the status code it should answer) or `PROMQL_THRESHOLD`
(a Prometheus query compared against a threshold). `null` means verification is off. #1023 adds
only the storage: the config column, the `deployment_requests.verification_*` columns that
hold a snapshot of the config and the verdict, and the `deployment_verifications` samples table.
#1024 adds the evaluators and the save-time checks; #1025 adds the runtime, #1026 the audit and
notification fan-out, #1027 the web UI and #1028 the CI wait step. How a window runs and what a
breach does is [section 8a](#8a-post-deployment-verification-epic-1022); this section covers the
config.

- **Save-time rules.** A config is rejected with `422 DEPLOYMENT_VERIFICATION_INVALID` when its
  window is outside 1 minute–24 hours, its interval outside 30 seconds–window, its failure
  threshold one the window cannot reach, its pipeline failure threshold outside 1–20, two checks
  share a name, or a URL is refused or does not resolve. Column detail is in
[03-data-model.md](03-data-model.md#deployment_environments) (`deployment_environments`,
`deployment_requests`, `deployment_verifications`).
- **In the web UI (#1027).** The environment modal on the pipeline settings page has a
  *Post-deployment verification* section: a switch that reveals the window, interval and failure
  threshold, the optional *Pipeline failures to breach* (#1331) and a list of checks, each with a type `Select` that swaps between the HTTP and the
  PromQL fields. The form mirrors every rule above that needs no network, including no
  `user:password@` in a URL and no query string or fragment on a Prometheus URL; the host policy
  is only known server-side, so the form names the failed rule from the 422's `reason` and
  `checkName` (its `detail` is one generic sentence). Turning the switch off sends
  `verification: null` on create and `clear_verification: true` on an edit. The deployment detail
  page adds a *Verification* stage to the timeline after the outcome stage (hidden while
  `PENDING`), a *Verification* row beside drift, and a card with the request's
  `verification_snapshot`, its timestamps and the samples table — polled every 10 seconds while
  `RUNNING` and fetched once more when the window closes. The samples table has a *Source* column
  (#1331): *Scheduled check* for a sample the job took, *Pipeline* for one the pipeline pushed,
  whose step key is shown under the check name. A request that was never sampled
  (`SKIPPED` with no snapshot) gets no card; its row shows the translated reason. A breach with
  the outcome still `SUCCEEDED` renders as "verification failed — the
  release is still running" and says AccessFlow did not roll back; once the pipeline reports
  `ROLLED_BACK` the callout says the rollback was reported instead. The release stage keeps
  reading as released. The deployments list adds the verification status as a second tag in the
  outcome cell, except `SKIPPED`, which would otherwise tag every unverified deploy.

---

## 2. Triggering a deployment from CI

`POST /api/v1/deployment-requests` is the machine entry point. It authenticates with an existing
AccessFlow **API key** — `X-API-Key: <rawKey>` or `Authorization: ApiKey <rawKey>` — resolved by
`security/internal/filter/ApiKeyAuthenticationFilter` into the same principal a JWT produces, so
there is **no new auth code and no deployment-specific token**. The key's owning user is the
submitter, which is what makes the self-approval ban meaningful for a machine-triggered request.

**Authorization is the grant, deliberately not a permission.** The endpoint carries no
class-level `@PreAuthorize`; the service requires an effective `can_trigger` on the named
pipeline. A caller with `QUERY_ADMIN` short-circuits the trigger check, but **never** the
break-glass check.

**Idempotency is a database guarantee, not a best effort.** A CI job that retries a step, or a
re-run of the same workflow, must not open a second review. Send `external_run_id` (the CI run
id) and the partial unique index
`uq_deployment_requests_trigger_idem (pipeline_id, environment_id, version, external_run_id)`
makes the tuple unique: the first call returns **`202 Accepted`** with the new request, a repeat
returns **`200 OK`** with the existing one. Requests submitted without an `external_run_id` are
never deduplicated — the index is partial. The CI wrappers always send one.

**Payload.** `pipeline_id`, `environment` (by name) and `version` (the semantic artifact version)
are required; `commit_sha`, `artifact_ref`, `run_url`, `external_run_id`, a free-form `metadata`
object, `justification`, `scheduled_for` and `break_glass` are optional. The wrappers also send
`X-AccessFlow-CI: true` for consistency with the query-side CI Actions, but **deployment routing
does not read it** — its conditions are the typed set in §3, and every deployment request is
machine-triggered anyway, so a CI-origin leaf would match everything.

**Linked query requests (#1031, epic #1029).** An optional, ordered `query_request_ids` (at most
50, distinct, no `null` element) names the governed query requests the deployment ships — typically the migration
queries a CI job submitted through `/queries` beforehand. The links are written once, at trigger
time, and are **immutable**. After the trigger grant (so a caller without one cannot probe query
ids), every id is checked in list order and the first failure is reported:

- the query exists, is in the caller's organization and is **visible to the caller** — they
  submitted it, or they hold `QUERY_VIEW_ALL` (the query-read rule); otherwise
  `404 DEPLOYMENT_LINKED_QUERY_NOT_FOUND`, the same body for an unknown and a hidden id;
- it is a write or DDL (`INSERT`, `UPDATE`, `DELETE`, `DDL` — never `SELECT` or `OTHER`);
- it is not `CANCELLED`, `REJECTED`, `TIMED_OUT` or `FAILED`;
- the target environment **binds a datasource** (`datasource_id`, #877) and the query targets
  **that** datasource — a production deploy can never ship a query aimed at staging.

The last three answer `422 DEPLOYMENT_LINKED_QUERY_INVALID` with a `reason`. A replay of the same
CI run compares its ids with the stored links **as sets** (order ignored): the same set is the usual
`200` replay, a different one is `409 DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH`. A replay never
re-validates — the queries may have progressed since. A break-glass deploy may carry links, but
nothing force-approves the linked queries; each keeps its own review. The submission audit row
records `linked_query_count` and `linked_query_ids`. The trigger, detail, `confirm-execution` and
`outcome` responses carry `linked_queries`, read live from each query (a deleted query keeps its
entry with no status); the list always returns `[]`. The gate read carries the same array beside
`linked_queries_ready` (#1032), and the gate waits for the links — see
[§5](#5-the-deployment-gate). The end-to-end lifecycle is
[§8b](#8b-linked-database-changes-epic-1029).

**Visibility of the resulting request** is a predicate, not a role: the submitter, an effective
`can_trigger` holder, `DEPLOYMENT_REVIEW`, or `QUERY_ADMIN`. Everything else reads `404`. A
non-privileged caller listing `/deployment-requests` is hard-scoped to their own submissions —
passing `submitted_by` is honoured only for callers who may already see everything.

---

## 3. AI release-risk analysis & routing

**Analysis.** When the pipeline has `ai_analysis_enabled`, submission publishes
`DeploymentSubmittedEvent` and `ai.api.DeploymentAnalyzer` — the sibling of `ApiCallAnalyzer` —
scores the release metadata (environment, version, commit sha, artifact ref, and a bounded
16 000-character slice of the `metadata` object) into a standard `ai_analyses` row with a risk
level and score. **The listener lives in `deploygov`, not in `ai`.** `deploygov` may depend on
`ai.api`; the reverse would make the module graph cyclic, so an `@ApplicationModuleListener` for
`deploygov.events` inside `ai` is not an option.

**Without an analysis.** A pipeline with AI off, or on but with no `ai_config_id` bound, skips the
analysis and is decided without a risk level. A failed analysis — a bound configuration that was
deleted counts as one, and so does one that belongs to another organization, which is never used
([details](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization)) — goes to human
review. When the process stops before the analysis has an
outcome, `StrandedDeploymentAnalysisJob` applies the same two rules once the request has waited
`ACCESSFLOW_DEPLOYGOV_STRANDED_ANALYSIS_AFTER` (default one hour). It never calls a model
([details](05-backend.md#running-without-ai-580)).

**Linked queries in the analysis (#1033).** When the request carries linked query requests, the
analyzer also sees them, in a prompt section labelled *Linked database changes* placed between the
release metadata and the risk guidance. For each link, in `sequence_order`, the listener reads the
query live and renders one block (`<seq>` is the 0-based `sequence_order`; the summary line appears
only when the query has a successful analysis):

```
#<seq> [<query_type>] status=<status> datasource=<name> prior_ai_risk=<LEVEL>/<score>
<the query's own AI summary>
<the SQL>
```

Each statement is capped at **8 000** characters and the whole section at **24 000** — a budget
separate from the 16 000-character metadata slice, so a long changelog cannot crowd the SQL out. The
per-statement cap stops one migration from taking the whole budget, but it does not guarantee every
link a place: roughly three maximum-size statements fill the section, rendering stops there, and the
last block may be cut mid-SQL. Both caps truncate with the same `… (truncated)` marker, which does
not say how many links were left out. A
query with no analysis renders `prior_ai_risk=(none)`, a failed one `(analysis failed)`, a
datasource whose name cannot be resolved `datasource=(unknown)`, and a deleted query
`#<seq> (query no longer exists)`. A request with no links renders `(none)`.

`prior_ai_risk` is **context, not authority**: the prompt labels it as an earlier analysis of the
individual statement, and the deployment's own verdict is still the model's. The guidance treats a
linked query already rated `HIGH` / `CRITICAL`, a `DDL` link against a production-like
environment, and a deployment that ships no linked query although its metadata mentions migrations
as elevated risk. A lookup failure while rendering never fails the analysis — the section becomes
`(linked changes could not be loaded)` and the deployment is scored on everything else. `ai` never
learns what a link is: the section is assembled in `deploygov` through `core.api` and passed as text
(lifecycle: [§8b](#8b-linked-database-changes-epic-1029)).

**AI failure fails safe.** A provider outage, a malformed response, or a disabled analyzer never
blocks a deployment and never decides one: `DeploymentAnalysisFailedEvent` forces human review, and
a failed analysis **never reaches the routing engine** — so an outage can neither auto-approve nor
auto-reject a release.

**Routing.** `DeploymentRoutingPolicyEngine` walks the organization's enabled policies in
ascending `priority` and the first match wins. `priority` is unique per organization
(`uq_deployment_routing_policies_org_priority`); the API returns `409` ahead of it and the index is
the concurrency backstop (the raced `DataIntegrityViolationException` naming the index is translated
to the same `409`). Conditions are a typed JSON record — `environments`, `providers`,
`minRiskLevel`, `versionGlobs`, `daysOfWeek` + `startTime`/`endTime`/`timezone` — evaluated as a
conjunction in the order environment → provider → risk → version glob → time window. An empty
condition object matches everything, which is why the admin API refuses a key it does not know
(`400`, `validation.deployment_routing_policy.unknown_field`): the request keys are snake_case
(`version_globs`, `min_risk_level`), and a misspelled or camelCase key would otherwise bind nothing
and leave exactly that match-everything object. The same holds one level up: an unknown key next to
`conditions` is `400` too, because a dropped `pipelineId` would leave the policy scoped to every
pipeline of the organization. A policy scoped to a `pipeline_id` that does not match is
skipped, and a policy whose conditions cannot be read or evaluated is **skipped with a warning,
never matched**.

Four actions: `AUTO_APPROVE` (`PENDING_AI → APPROVED`), `AUTO_REJECT` (`PENDING_AI → REJECTED`,
with no `deployment_review_decisions` row), `REQUIRE_APPROVALS` (**replaces** the resolved approval
count) and `ESCALATE` (**adds** to it). An unrecognised action falls through to ordinary human
review. Routing wins outright over the environment's own `require_review` policy.

---

## 4. Human review, break-glass & scheduled deploys

**Review** is single-stage. `POST /api/v1/deployment-reviews/{id}/approve` and `/reject` are gated
by `DEPLOYMENT_REVIEW` and run their guards in a fixed order: **self-approval → state → permission
→ `REVIEW_OVERRIDE` → plan-approver eligibility**. Self-approval is checked first and always: the
submitter — including the API key's owning user, and including an admin — gets
`409 DEPLOYMENT_REQUEST_SELF_APPROVAL`. It is enforced in the service, not only by the annotation
and not only in the UI. Review delegation (#622) deliberately does **not** extend to deployments.

Eligibility is **opt-in by configuration**: when the resolved review plan names approvers, only
those users may decide (`403 DEPLOYMENT_REVIEWER_NOT_ELIGIBLE`); when the environment has no plan,
or the plan has no approver rules, the request stays open to any `DEPLOYMENT_REVIEW` holder.
Approve is idempotent per `(request, reviewer, stage)` and counts toward the request's folded
`required_approvals`; **reject is immediately terminal** — one rejection ends the request with no
quorum.

The same predicate is **published on the detail read** as `can_review`
(`GET /api/v1/deployment-requests/{id}`, #770), so the UI can offer a decision only where the
decision endpoints would accept one — including the already-voted case: a reviewer whose approval
has not yet met quorum leaves the request `PENDING_REVIEW`, and offering them a reject button there
would silently replay their own approval. This is not a convenience: the approver rules live on the
resolved review plan, which the request payload does not carry, so a client gating on the
`DEPLOYMENT_REVIEW` permission alone would render an actionable-looking button for a reviewer the
plan excludes and turn every click into a `403`. The flag never widens anything — it answers the
guard's own question without throwing, and the decision endpoints re-run the guard regardless.

The detail read also says **who** (#1361). Every decision names its reviewer with the role
they held when deciding (stored on the decision row since #1368; their current role for an older
decision), and while the request is `PENDING_REVIEW` the response carries `review_progress`: approvals
granted against `required_approvals`, plus the resolved plan's stage-1 approver rules still
awaited — a named user, or a role that is never expanded into its members.
`DeploymentReviewProgressService` builds it, resolving the plan exactly as the review service does
(the environment's override, else the pipeline's); it is the deploygov counterpart of `workflow`'s
`ReviewProgressService` and `apigov`'s `ApiReviewProgressService`, rebuilt here because `deploygov`
must not depend on either. A request that resolves no plan at either level still reports the
counts with nobody named (any `DEPLOYMENT_REVIEW` holder may decide) — as does a plan whose rules
all sit at stage 2 or later, where only `REVIEW_OVERRIDE` holders can decide. A rule carrying both
a user and a role lists both, since the review service honours either. The block is advisory — the
review service alone decides who may act, and a named user is not checked for `DEPLOYMENT_REVIEW`
(plans are shared with queries and API requests). `review_progress` is on the detail read only,
never on the gate; the nested `reviewer` rides on every `decisions[]` entry, the gate's included.

**Break-glass** mirrors AF-385 and is gated twice, with **no admin bypass**: the submitter needs an
effective `can_break_glass` grant on the pipeline **and** the target environment must have
`allow_break_glass = true`. Either failure is `403 DEPLOYMENT_BREAK_GLASS_NOT_ALLOWED`, and the
permission is checked *before* the idempotency lookup so a repeated trigger cannot be used to probe
for existing requests. A break-glass deploy is persisted with
`submission_reason = EMERGENCY_ACCESS`, force-approved `PENDING_AI → APPROVED` with no AI analysis,
no routing and no reviewer fan-out, and — because it is by definition immediate — may not carry a
`scheduled_for`. The compensating controls are real: an instant fan-out to every org admin
(including PagerDuty), a `DEPLOYMENT_BREAK_GLASS_EXECUTED` audit row recording any bypassed freeze
window, and a **mandatory retro-review** in `break_glass_events` that an admin — never the
submitter — must acknowledge. The event that opens it is published **synchronously**, so the
retro-review exists in the same transaction as the approval.

**Scheduled deploys** mirror AF-345: a `scheduled_for` in the future leaves the request `APPROVED`
but not releasable until that instant passes. **`DeploymentTimeoutJob`**
(`accessflow.deploygov.timeout-check`, default `PT5M`) auto-rejects `PENDING_REVIEW` requests whose
resolved review plan's `approval_timeout_hours` has elapsed, moving them to `TIMED_OUT`. A request
whose resolved plan is absent never times out.

**Escalation and nudges (#985)** are the warning shots before that timeout, the deployment twin of
the query and API-request behaviour from #622. **`DeploymentReviewEscalationJob`**
(`accessflow.deploygov.escalation-poll-interval`, default `PT5M`) reads the same resolved plan's
`escalation_after_hours` and `nudge_interval_hours` (both nullable, null = off). Once a request has
sat in `PENDING_REVIEW` past `escalation_after_hours` — measured from `created_at`, the timeout's own
clock, so the escalation always comes first — it is stamped `escalated_at` once and a
`REVIEW_ESCALATED` notification goes to the eligible reviewers who have not decided **plus every
active org admin**. Every `nudge_interval_hours` after submission (or the last nudge) a
`REVIEW_NUDGE` reminds those undecided reviewers alone. The submitter is never a recipient. Both
paths are **notify-only**: neither widens who may decide, touches the self-approval rule, or
decides anything. Both stamps re-check the status under a row lock, so a decision racing the scan
never produces a stray notification; the escalation also re-checks its own stamp, so it fires once
even across replicas, while a duplicate nudge is kept out by the job's ShedLock.

**The submitter can also nudge by hand (#1455)** with `POST /deployment-requests/{id}/nudge`, whether or
not the plan has a cadence. It sends the same `REVIEW_NUDGE` to the same undecided reviewers, stamps
the same `last_nudged_at`, and is refused with 429 until `ACCESSFLOW_CORE_MANUAL_NUDGE_COOLDOWN`
(default `PT4H`) has passed since the submission or the last reminder of either kind.

**The state machine is enforced**, not merely documented. `DeploymentRequestStateService` is the
single transition chokepoint and rejects anything not on this list:

```
PENDING_AI     → PENDING_REVIEW | APPROVED | REJECTED | CANCELLED
PENDING_REVIEW → APPROVED | REJECTED | TIMED_OUT | CANCELLED
APPROVED       → EXECUTED | FAILED | TIMED_OUT | CANCELLED
EXECUTED       → FAILED          (the one post-terminal flip — a reported failure, or a
                                  breached post-deployment verification, #1025)
REJECTED / TIMED_OUT / FAILED / CANCELLED are terminal
```

Re-applying the current status is a silent no-op, so a redelivered event never produces a spurious
`409`.

---

## 5. The deployment gate

`GET /api/v1/deployment-gate` is the contract the pipeline blocks on, and it is **fail-closed by
construction**. Ask it either by `request_id`, or by the full tuple `pipeline` + `version` +
`environment` — mixing the two, or supplying neither completely, is
`400 DEPLOYMENT_GATE_QUERY_INVALID`.

Releasability is one pure function whose default return is *not* releasable:

```java
if (status != QueryStatus.APPROVED || frozen || (ticketRequired && !ticketSatisfied)
        || !linkedQueriesReady) {
    return false;
}
return scheduledFor == null || !scheduledFor.isAfter(now);
```

Five conjuncts, all required: the status is **exactly `APPROVED`**, **no freeze window is
active**, **`scheduled_for` is null or already passed**, **every linked query request is `APPROVED`
or `EXECUTED`** (#1032), and — on an environment with `change_ticket_required = true` — **an
approved change ticket is linked** (#993). Everything else answers
`releasable: false` — a `PENDING_REVIEW` request, a rejected one, an unknown pipeline / version /
environment tuple, a caller who may not see the request, and **any internal error**: the freeze
evaluation is wrapped so that a thrown exception is logged and degrades to *not releasable*, never
to an accidental yes. Note the error path reports `frozen: false` with no `freeze_reason` — it
makes no claim about a window it could not evaluate — so `releasable`, not `frozen`, is the field
a pipeline branches on.

**The change-ticket conjunct.** It is computed from the request's `deployment_tickets` rows only,
never from a channel's configuration: satisfied when **at least one** linked ticket has
`decision = APPROVED` and **none** has `decision = REJECTED`. No linked ticket, tickets that are
still unresolved, or a failed lookup all answer *not releasable*. The honest consequence: a flagged
environment whose deployments no ServiceNow / Jira channel opens a ticket for — no ticketing
channel, or none carrying the `DEPLOYMENT_SUBMITTED` trigger — **never releases**, and a request
approved before its ticket flips simply waits (the release job announces it once the ticket is
approved). Break-glass requests skip this conjunct exactly as they skip the freeze check, and the
bypass is recorded on the `DEPLOYMENT_EXECUTED` audit row as `change_ticket_bypassed = break_glass`;
a normal confirmation on a flagged environment records `change_ticket_key` instead. The response
adds `change_ticket_required` and `change_ticket` (`system`, `external_key`, `url`, `status`,
`resolution`, `decision` — a rejected ticket first, else an approved one, else the newest; omitted when
none is linked), and the CI wrappers add `change_ticket=<key>` plus the ticket's decision once it has one (the
GitHub action also prints the ticket status) or `change_ticket=none linked yet` to their waiting line. AccessFlow only learns a
ticket's verdict from the ticketing system's verified callback (#992), so without that callback a
linked ticket never reads as approved, and a `REJECTED` ticket blocks the request while it stays
rejected (the response then shows the rejected ticket). Unlike an approval, a rejection is not
sticky: a later callback matching neither list clears it, and one matching the approve list turns
it `APPROVED` — though with `bidirectional_sync` on, the rejection has usually already rejected the
deployment itself, which is terminal. An approval is **sticky**: a later callback whose status
matches neither the channel's approve nor reject list (a change moving on to *Scheduled* /
*Implement* / *Closed*) keeps the ticket `APPROVED`, so a release that opened stays open; only a
status in the reject list overrides it, and that closes the gate again. The environment
row is read before the break-glass shortcut, so a request whose environment was deleted is not
releasable — break-glass included. A [decision trace](#11-decision-trace-af-967) for a flagged environment always reports *not releasable*:
a hypothetical request has no ticket yet. How tickets open, sync and decide — and what they
cannot do — is [section 7](#7-change-tickets-epic-989).

**The linked-query conjunct (#1032).** Approving a deployment approves the deployment, never the
queries it links: each keeps its own review. `linked_queries_ready` is true when every linked query
is `APPROVED` or `EXECUTED` — vacuously true with no links — and false as soon as one is in review,
rejected, failed or deleted. The statuses are read live from the queries inside the same
fail-closed wrapper, so a failed lookup answers *not releasable*. **Break-glass does not skip it**:
an emergency deployment still waits for its linked queries, and a query needs its own break-glass to
bypass review. The gate response carries `linked_queries_ready` and `linked_queries`, so a waiting
job can log which query it waits for. The overview is [§8b](#8b-linked-database-changes-epic-1029).

**Seeing the links in the UI (#1035).** The deployment page lists the links in a *Linked changes*
card — sequence, query type, datasource, live status and a link to each query, under an "N of M
ready" count. Below the count it names the links that are not ready yet, and separately the ones
that never can be (rejected, cancelled, timed out, failed or deleted): a deployment that ships one
of those cannot release. A deployment without links gets no card. Each query's page carries a *Ships in deployment* callout naming the deployment
requests that link it, read through `GET /deployment-requests?query_request_id=` and so limited by
the list's own visibility: a viewer sees only the deployments they could open. Both are display
only; neither feeds the gate.

**`frozen` means any active window, `HOLD` or `REJECT`.** A `REJECT` window normally auto-rejects
at submission, but a request approved *before* the window opened must not sail through mid-freeze.
Break-glass requests skip the freeze check entirely — they already bypassed it, audibly, at
submission.

**Visibility failures are `404`, never `403`.** An under-permissioned poll must be
indistinguishable from an unknown tuple, and the CI wrappers treat both identically: not
releasable. The response carries `status`, `releasable`, `approvals: { required, granted }`, the
decisions, `frozen` + `freeze_reason`, `scheduled_for`, `ai_risk_level` and the change-ticket
fields — enough for a job to log *why* it is still waiting.

Two resolution details matter when a name is ambiguous. Pipeline names are unique per organization
**case-sensitively**, so `deploy-api` and `Deploy-API` may coexist; the gate looks up
case-insensitively and then prefers the exact-case match, falling back to the alphabetically first,
rather than throwing and turning the gate into a permanent `500` for both. For a
`(pipeline, environment, version)` tuple with several requests, the **newest** one answers.

**Confirming execution.** Once the gate opens, the pipeline calls
`POST /api/v1/deployment-requests/{id}/confirm-execution`, which **re-evaluates releasability at
that instant** — a freeze window that opened during the poll loop still stops the release with
`409 DEPLOYMENT_NOT_RELEASABLE` — then moves `APPROVED → EXECUTED` and audits `DEPLOYMENT_EXECUTED`
with `trigger = pipeline`. A redelivered confirmation on an already-`EXECUTED` request is
idempotent, not a conflict.

**Running the linked queries at confirmation (#1032).** Who executes an `APPROVED` linked query is
the pipeline's choice. It can run them itself with `POST /queries/{id}/execute` — only the query's
submitter or an admin may, so the pipeline's key must be the submitter; the run-query action submits
*new* SQL and cannot run an existing link — and confirm with no body. Without the flag,
`confirm-execution` executes nothing and confirms regardless. Or it confirms
with `{ "execute_linked_queries": true }`, and AccessFlow runs every still-`APPROVED` link in
`sequence_order` before the transition, skipping those already `EXECUTED`. (Either way, the
links are usually created by the run-query CI action with `execute: "false"`, which submits a
query and stops at `APPROVED` — see [§9](#9-ci-wrappers--service-account-setup), #1034.)

- **Through the query's own execution path.** `deploygov` cannot depend on `workflow` (the arrow
  already points the other way), so it calls `core.api.LinkedQueryExecutionService`, which
  `workflow` implements over the same code a scheduled run uses: as the query's submitter, with
  every proxy guard, results, the query's `QUERY_EXECUTED` audit row (`trigger = linked_query`) and
  its notifications. An `APPROVED` link that does not run — a recurring series, a `scheduled_for`
  still in the future, or another execution of it in progress — is never run early and never
  fails the deployment: the call answers a retryable `409 DEPLOYMENT_NOT_RELEASABLE` and nothing
  changes. Releasability is also re-checked before every link and before the final transition, so
  a freeze window opening mid-run stops the remaining links the same way.
- **Outside any transaction on the deployment row.** Each query commits its own outcome; a
  customer-database round-trip never holds the deployment row lock. Confirmations that run links
  are serialized per request across replicas by a cluster lock
  (`accessflow.deploygov.confirm-lock-ttl`, default `PT30M`); a second one meanwhile answers
  `409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS`; once the first finished, a retry is the idempotent
  `200` — or `409 DEPLOYMENT_REQUEST_INVALID_STATE` when a link failed it. The TTL covers the whole
  sequence and only expires the lock; it never stops a run. A confirmation without the flag takes
  no lock: if one lands mid-run and moves the request to `EXECUTED`, a later failing link is not
  reported as a deployment failure (`409 DEPLOYMENT_REQUEST_INVALID_STATE`).
- **No rollback; the first failure stops.** A link that ends in any state but `EXECUTED` moves the
  deployment `APPROVED → FAILED`, writes a system `DEPLOYMENT_LINKED_QUERY_FAILED` row (null actor,
  `trigger = linked_query`, `query_request_id`, `sequence_order`, `query_status`), leaves every
  later link exactly as it was, and answers `409 DEPLOYMENT_LINKED_QUERY_FAILED`. Statements that
  already ran stay applied.
- On success the `DEPLOYMENT_EXECUTED` row also records `linked_queries_executed`.

**`ScheduledDeploymentReleaseJob`** (`accessflow.deploygov.release-check`, default `PT1M`) is
**notify-only**: it announces a request that has become releasable exactly once, latched by
`release_notified_at`. It never opens a gate — the gate remains the single source of truth, and a
pipeline that never polls simply never releases.

---

## 6. Freeze windows

A freeze window suspends releases for an organization, a pipeline, or a single environment (both
scope columns null means org-wide). It takes exactly one of two shapes, enforced by the
`chk_deployment_freeze_window_shape` database constraint and re-validated in the service:

- **One-off** — `starts_at` + `ends_at`, active for `starts_at <= t < ends_at`.
- **Recurring** — `days_of_week` (ISO 1 = Monday … 7 = Sunday) + `start_time` + `end_time` +
  an IANA `timezone`, evaluated as **local wall-clock** in that zone. An `end_time` before
  `start_time` **spans midnight**, and day membership belongs to the day the window *starts* — so
  the early-morning tail matches when the *previous* local day is listed.

Supplying both shapes, or neither completely, is `400 DEPLOYMENT_FREEZE_WINDOW_INVALID`; updates
are a **full replacement**, because a partial patch across a two-shape constraint is a trap.

**Precedence is deterministic.** Among simultaneously active windows the most specific scope wins
(environment > pipeline > org-wide); within a tier `REJECT` beats `HOLD`, then the oldest window,
then a total-order tiebreak on the id.

**An unevaluable window fails closed to `HOLD`** — never to `REJECT`. A bad zone id, a day number
outside 1–7, or a shape that somehow slipped past the check counts as an active hold, logged at
`WARN`, and recovers the moment an admin fixes the row. A broken definition can therefore stall
deployments but can never auto-destroy requests.

**The two behaviours act at different moments.** `REJECT` auto-rejects at **submission** (audited
with `trigger = freeze` and the window id). `HOLD` deliberately does **not** block submission — the
request is analyzed, reviewed and approved as usual, and the window only withholds releasability at
the **gate**, so the release proceeds the instant the window closes with no re-approval.

---

## 7. Change tickets (epic #989)

Regulated change processes — ITIL change management, SOX change control, most release policies —
want a release recorded in ServiceNow or Jira, approved *there*, and only then allowed out. An
environment can demand exactly that. Change tickets reuse the existing ServiceNow and Jira
notification channels ([08-notifications.md → Deployment change tickets](08-notifications.md#deployment-change-tickets-991));
there is no new channel type, notification event type or module.

**The environment flag (#990).** `deployment_environments.change_ticket_required` (`BOOLEAN NOT
NULL DEFAULT FALSE`) marks an environment whose releases must carry an approved change ticket. It
is set through the same environment create / update endpoints as `require_review` and
`allow_break_glass`, and it takes effect **immediately**: from that moment the gate refuses every
release to the environment until an approved ticket is linked — so configure the ticketing channel
(and its inbound callback) *before* turning the flag on, or releases there stop.

**When a ticket opens (#991).** Both conditions are required: the target environment has
`change_ticket_required = true`, **and** a ServiceNow or Jira channel enables the
`DEPLOYMENT_SUBMITTED` trigger. The ticket opens at the **first** of `DEPLOYMENT_SUBMITTED` (the
`PENDING_REVIEW` transition) or `DEPLOYMENT_APPROVED` — the second because a routing or
environment-policy auto-approval never passes through review, and a flagged environment whose
deployments auto-approve would otherwise wait for a ticket that never opens. Break-glass deploys
open **no** ticket: they publish no submission event, and `DEPLOYMENT_BREAK_GLASS_EXECUTED` is not a
ticketing trigger. Creation is asynchronous, on the channel's usual `+30 s / +2 min / +10 min`
retries, and is audited as `TICKET_CREATED` on the `deployment_ticket` resource.

**One ticket per deployment per channel.** The link lives in `deployment_tickets`, owned by this
module ([03-data-model.md](03-data-model.md) → `deployment_tickets`), never in core's
`query_tickets`. Its unique key is `(channel_id, deployment_request_id)` with no event dimension,
so whichever of the two opening events arrives second is a no-op. Two channels carrying the trigger
open two tickets.

**The persisted decision versus the deployment decision (#992).** A ServiceNow Business Rule or
Jira Automation rule posts verified status callbacks (HMAC-signed, or with the channel token — #1878) to the channel's inbound webhook. The
`external_id` is resolved against query tickets first, then deployment tickets. For a deployment
ticket, every verified callback **stamps** `deployment_tickets.decision` — `REJECTED` when the
status matches the channel's `reject_statuses` (checked first), `APPROVED` when it matches
`approve_statuses` — whether or not the channel has `bidirectional_sync`. An `APPROVED` stamp is
**sticky**: a later status matching neither list (the change moving on to *Scheduled*,
*Implement*, *Closed*) keeps it; only a reject status overrides it. A `REJECTED` stamp is not
sticky — a later status matching neither list clears it back to undecided. Separately, only when
`bidirectional_sync = true` does the mapped verdict also **decide** a deployment still in
`PENDING_REVIEW`, through `workflow.api.ExternalDecisionService.applyDeploymentTicketDecision`
→ `deploygov.api.DeploymentExternalDecisionService`. That decision is system-attributed like
routing and timeout: no `deployment_review_decisions` row, a null-actor `DEPLOYMENT_APPROVED` /
`DEPLOYMENT_REJECTED` audit row with `trigger = ticket` plus `ticket_system`, `external_key`,
`channel_id` and `actor`, and a `DeploymentDecidedEvent` reason of `ticket:<SYSTEM>:<external_key>`,
so the submitter is notified as for any other verdict. A reviewer who decided first wins; the late
callback still stamps the ticket but decides nothing. Leaving sync **off** is how an organisation
requires *both* an AccessFlow approval and a ticket approval: the ticket's state still syncs and
still satisfies the gate, but only an AccessFlow reviewer decides.

**The gate (#993).** On a flagged environment the gate's change-ticket conjunct holds only when at least
one linked ticket is `APPROVED` and none is `REJECTED`, read from `deployment_tickets` rows only —
see [section 5](#5-the-deployment-gate) for the full function. No ticket row yet, unresolved
tickets, or a failed lookup all answer *not releasable*, so a flagged environment that no channel
opens tickets for **never releases**, and a request approved before its ticket is approved simply
waits — `ScheduledDeploymentReleaseJob` announces it once, on its next tick after the ticket flips.
Break-glass skips the conjunct as it skips the freeze check, and `confirm-execution` records the
bypass on its `DEPLOYMENT_EXECUTED` row as `change_ticket_bypassed = break_glass`; a normal
confirmation on a flagged environment records `change_ticket_key` instead.

**In the web UI (#994).** The *Change ticket* switch sits on the pipeline settings
**Environments** tab, after *Break-glass*. Its help text warns that a ServiceNow or Jira channel must
enable the *Deployment submitted* trigger (a checkbox on both channel forms), or the gate never
opens. The deployment detail page shows a **Change ticket** card: the key, linked to the ticketing
system, plus the system, the status (with its resolution) and an *approved* / *rejected* tag. On a
flagged environment with no ticket yet, the card reads "no change ticket linked yet". When an
approved, unfrozen, not-releasable request on a flagged environment has no approved ticket, the gate
banner reads "waiting for the change ticket" (or "the change ticket was rejected"); that message wins
over the scheduled-time one. `/deployments` adds a **Ticket** column. The card and the column read the
`change_ticket` summary on the deployment request body (see `docs/04-api-spec.md` → "Deployment
requests"), not the gate, so the ticket shows while the request is still in review; the banner reads
the gate.

**Limits.**

- **AccessFlow never writes back to the ticket.** Outbound is create-only: a deployment that is
  cancelled, rejected or timed out leaves its ServiceNow incident or Jira issue open, and an
  executed deployment does not close it. Close tickets in the ticketing system.
- **The self-approval ban does not reach the ticket.** The callback's `actor` is a free-text display
  name assembled by the Business Rule or Automation rule; AccessFlow cannot map it to a user, so a
  submitter who approves their own change ticket is not stopped. The actor is recorded in the audit
  row and the decision reason. Where that matters, keep `bidirectional_sync = false` on the channel
  so a ticket can satisfy the gate but never decide the deployment.
- **AccessFlow only learns a verdict from the verified callback.** Without the inbound rule configured,
  a linked ticket never reads as approved and the flagged environment never releases.

---

## 8. Outcome reporting & rollback follow-up reviews

After the deploy runs, the pipeline reports what happened:
`POST /api/v1/deployment-requests/{id}/outcome` with `SUCCEEDED`, `FAILED` or `ROLLED_BACK`.

**Reportable states** are `EXECUTED`, or `FAILED` with an outcome already recorded — the post-flip
state, so a redelivered `FAILED` report resolves idempotently instead of conflicting on status.
Anything else is `409 DEPLOYMENT_REQUEST_INVALID_STATE`.

**Repeat reports are idempotent when identical and a conflict when not.** A second report of the
same outcome returns the existing record; a *different* outcome is
`409 DEPLOYMENT_OUTCOME_CONFLICT`. Two concurrent first reports both pass the null guard, but the
loser fails on the optimistic lock and its retry lands on the idempotent-or-conflict branch.

**`FAILED` flips `EXECUTED → FAILED`** — the single post-terminal transition the state machine
allows (a breached post-deployment verification takes the same edge while the outcome stays
`SUCCEEDED`, #1025). `SUCCEEDED` and `ROLLED_BACK` record the outcome without changing status.
The first outcome is final, with one exception: `ROLLED_BACK` replaces a `SUCCEEDED` whose
verification failed.

**`ROLLED_BACK` on a `require_review` environment opens a follow-up review** in
`deployment_rollback_reviews`, in the same transaction — so a governed rollback can never exist
without its review. The environment's flag defaults to `true` when the row cannot be read, which is
the fail-closed direction. The **submitter can never acknowledge** their own rollback review
(`409 DEPLOYMENT_ROLLBACK_REVIEW_SELF_ACKNOWLEDGE`), and that check runs *before* the
already-reviewed latch so the submitter always gets a clear error rather than a silent no-op. An
acknowledgement by anyone else is a latch, not a contested decision: repeating it is idempotent.

The rollback review is a deploygov-owned table rather than a reuse of `break_glass_events`, because
that table's unique `deployment_request_id` is already claimed by break-glass deploys — and a
break-glass deployment that later rolls back must still get its own follow-up.

## 8a. Post-deployment verification (epic #1022)

The gate decides whether a release may *start*; verification asks whether it *worked*. An
environment with a `verification` config ([section 1](#1-pipelines-environments--trigger-grants))
watches the new version for a while after the pipeline says it shipped, and turns a release that
reported `SUCCEEDED` into `FAILED` when a check breaches. It is off unless configured, never blocks
the gate (`releasable` ignores it), and never rolls anything back.

**The window opens on a `SUCCEEDED` outcome report** — not on `confirm-execution`, which is stamped
before the deploy steps run, so sampling then would test the old version. **A pipeline that never
reports the outcome is never verified**: its `verification_status` stays `PENDING` forever. A
first report of `FAILED` or `ROLLED_BACK`, or an environment with no config, records `SKIPPED`
(with `verification_detail` = `outcome:<OUTCOME>` or `no verification configured`) — `SKIPPED`
means "nothing to verify", not an error.

**Two check kinds, one window.** `HTTP_HEALTH` fetches a URL and expects a status code (and,
optionally, a substring in the first 64 KiB of the body); `PROMQL_THRESHOLD` runs an instant query
and compares the first series against a threshold. The config is snapshotted onto the request when
the window opens, then `DeploymentVerificationJob` (`accessflow.deploygov.verification-check`,
default `PT30S`, `@SchedulerLock`) samples every check once per `sample_interval` until `window`
has elapsed. A check fails the verification when `failure_threshold` of its samples have failed
(counted across the window, not consecutively); a window that ends without any check reaching its
threshold is `PASSED`. Editing the environment later never changes a running window, and
break-glass deployments are verified like any other.

- **What passes.** An `HTTP_HEALTH` check passes when the URL answers `expected_status` and, when
  `body_contains` is set, the response body (its first 64 KiB) contains that text. A
  `PROMQL_THRESHOLD` check passes when the first series of the instant query satisfies the
  comparator against the threshold.
- **Fail closed.** A check that cannot be evaluated counts as a **failed** sample, never a skipped
  one: a timeout, a refused connection, a status other than the expected one (redirects are never
  followed, so a 3xx fails unless it is the expected status), a Prometheus error, an unparseable
  or `NaN` value, and no data when `no_data_is_failure`.
- **Outbound target policy.** Every URL is checked before it is fetched. Private addresses are
  allowed; loopback, link-local and cloud metadata endpoints never are; an operator can pin the
  reachable hosts with `ACCESSFLOW_DEPLOYGOV_VERIFICATION_ALLOWED_HOSTS` (see
  [07-security.md](07-security.md#deployment-governance-security-epic-af-682)).
- **Authenticated targets (#1333).** A check can carry one credential for a target that needs it —
  a Prometheus behind a bearer token, a health endpoint behind an API key: a `BEARER` token (sent
  as `Authorization: Bearer …`) or a `HEADER` (one named header with a secret value). The secret
  is encrypted with AES-256-GCM before it is stored and is never shown again — the environment form
  shows *Configured* with a *Replace* action, and the API returns only `secret_configured`. An edit
  that leaves it alone keeps it; it is matched to the stored check **by name** and kept only while
  the check targets the same scheme, host and port, so renaming a check or pointing it at another
  host asks for the secret again. A credential is only sent over `https`, never across a redirect (none
  are followed), and never appears in a sample's `detail` or a log line. The request snapshot holds
  the ciphertext, so rotating the secret affects the next window, not a running one. A `401` /
  `403` is a failed sample like any other unexpected status, and a secret that can no longer be
  decrypted (a rotated `ENCRYPTION_KEY`) fails each sample as `credential unreadable`.
- **What a breach does.** When one check reaches its failure threshold, the verification is
  `FAILED` and the request flips `EXECUTED → FAILED`. The reported outcome stays `SUCCEEDED` — it
  is what the pipeline claimed, and the samples are the evidence it was wrong. AccessFlow does
  **not** roll anything back and does not revert the version matrix: the new version is still
  running, so it is still shown as current until the pipeline reports `ROLLED_BACK`, which is
  accepted after a failed verification as the one exception to "the first outcome is final".
  A clean window ends `PASSED`. The gate and the request carry `verification_status`, and
  `GET /deployment-requests/{id}/verification-samples` lists every sample. A breach is audited as
  `DEPLOYMENT_VERIFICATION_FAILED` and notifies the approvers plus the submitter (see
  [Audit & notifications](#audit--notifications)).

**The `ROLLED_BACK` carve-out.** A failed verification is the one case where a second outcome
report is accepted: `ROLLED_BACK` replaces the `SUCCEEDED`, reverts the version matrix like any
rollback, and opens the rollback follow-up review on a `require_review` environment
([section 8](#8-outcome-reporting--rollback-follow-up-reviews)). Any other second report still
conflicts.

**Pipeline-pushed samples (#1331).** The scheduled checks see the service from outside; the
pipeline knows things they cannot — that canary step 2 of 4 just went unhealthy, that the smoke
suite failed. While the window is `RUNNING` it can say so with
`POST /deployment-requests/{id}/verification-samples` (`step_key`, `passed`, optional `check_name`,
`observed_value`, `detail`), under the same actor rule as `confirm-execution` and `outcome` — so
the pipeline's service-account key works unchanged. It is a separate endpoint on purpose: the
outcome slot is single-use and its first `SUCCEEDED` is what opens the window (epic #1022,
decision 5).

- **Only while the window is open.** Before the `SUCCEEDED` report (`PENDING`), on an unverified
  environment (`SKIPPED`) and after the verdict, the push is `409
  DEPLOYMENT_VERIFICATION_NOT_RUNNING`.
- **Idempotent on the step key.** A retried CI step with the same `step_key` and result is a `200`
  that writes nothing — answered even after the window has closed, so the retry of the sample that
  breached still succeeds. The same key with the opposite result is `409
  DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT`.
- **Counted, but apart.** Every failed pushed sample of the request counts toward one `pipeline`
  pseudo-check, whatever its `check_name`, against the config's `pipeline_failure_threshold`
  (default: `failure_threshold`). Pushed samples never count against a scheduled check — not even
  one sharing its name — so a noisy pipeline cannot fail a check it does not own, and scheduled
  samples never count against the pseudo-check.
- **A failure can end the window early; a pass cannot.** The sample that reaches the threshold
  fails the verification on the spot — the same `EXECUTED → FAILED` flip, notification and
  `ROLLED_BACK` carve-out as a scheduled breach, with `verification_detail`
  `pipeline: <n>/<threshold> failed samples`. The audit row is `DEPLOYMENT_VERIFICATION_FAILED`
  with `trigger = pipeline_sample`, attributed to the pushing caller rather than the system.
  A passing sample, even an "all steps done" one, never ends the window: `PASSED` still waits out
  the window the environment configured.
- **Bounded.** A request holds at most 500 pushed samples; the next new step key is `409
  DEPLOYMENT_VERIFICATION_SAMPLE_LIMIT`. Failures are already bounded by the threshold — the cap
  is for a pipeline that mints a fresh step key per poll, and it keeps the unpaginated samples
  read small. Use one step key per canary step or test run, not per attempt.
- **Still no rollback, and no hold.** A pushed sample never rolls anything back, pauses the gate
  or reopens a review.

The service locks the request row first, so pushes for one request are serialized against each
other and against the sampling job; the unique index on `(deployment_request_id, step_key)` is
only a backstop. The breach writes the `FAILED` flip to the database before its audit row, so a
push waiting on the lock finds the window already closed rather than breaching it a second time.
A push does not move the job's sampling cadence (`last_verified_at`).

**The CI side.** Every outcome wrapper can optionally wait for the verdict — see
[section 9](#9-ci-wrappers--service-account-setup). The wait polls the gate (not the request), which
carries `verification_status` and `verification_detail`.

---

## 8b. Linked database changes (epic #1029)

A release often depends on a schema change: the new code expects a column the migration adds.
Linked database changes let a deployment request name the governed **query requests** it ships, so
the release waits until each of them is approved and AccessFlow can run them, in order, at the
moment the pipeline proceeds. The migrations go through the same review as any other query; the
deployment adds ordering and a gate, never a shortcut. This section is the overview — each step
links to the section that owns its contract.

**Scope.** Only query requests can be linked. Schema change sets ([docs/20](20-schema-change-governance.md),
epic #870) are not; linking them later would add a second nullable column to the link table rather
than change this one.

**The lifecycle, end to end.**

1. **Submit the migrations.** CI submits each statement through the query API as usual — the
   `run-query` action with `execute: "false"` waits for `APPROVED` and stops there
   ([§9](#9-ci-wrappers--service-account-setup), #1034). Each query is reviewed under its
   datasource's own review plan.
2. **Trigger the deployment with the ids.** `query_request_ids` on `POST /deployment-requests`,
   ordered, at most 50, distinct ([§2](#2-triggering-a-deployment-from-ci), #1031). The links are
   stored once in `deployment_request_queries` with their `sequence_order` (the list position) and
   never change. Validation, in list order after the trigger grant:

   | Check | Failure |
   |---|---|
   | exists, same organization, visible to the caller (submitter, or `QUERY_VIEW_ALL`) | `404 DEPLOYMENT_LINKED_QUERY_NOT_FOUND` — unknown and hidden are indistinguishable |
   | `INSERT`, `UPDATE`, `DELETE` or `DDL` | `422 DEPLOYMENT_LINKED_QUERY_INVALID`, `reason: "query_type"` |
   | not `CANCELLED`, `REJECTED`, `TIMED_OUT` or `FAILED` | `422 …`, `reason: "status"` |
   | the environment binds a datasource ([§1](#1-pipelines-environments--trigger-grants), #877) | `422 …`, `reason: "environment_unbound"` |
   | the query targets that datasource | `422 …`, `reason: "datasource_mismatch"` |

   A replay of the same CI run with a different set of ids is
   `409 DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH`; the same set (in any order) is the usual `200`
   replay, never re-validated. `DEPLOYMENT_SUBMITTED` records `linked_query_count` and
   `linked_query_ids`.
3. **AI analysis sees the SQL.** The deployment analyzer receives each link's SQL, status and the
   query's own earlier verdict as a *Linked database changes* prompt section
   ([§3](#3-ai-release-risk-analysis--routing), #1033).
4. **Reviews stay separate.** Approving the deployment never approves a linked query, and
   break-glass on the deployment never force-approves one: each query keeps its own review.
5. **The gate waits.** A fifth conjunct, `linked_queries_ready`, is true only when every link is
   `APPROVED` or `EXECUTED`, read live from the queries; break-glass does not skip it. The gate
   response lists `linked_queries` so a waiting job can log what it waits for
   ([§5](#5-the-deployment-gate), #1032).
6. **Running them.** Approval never executes a linked query. The pipeline either runs them itself
   and confirms with no body, or confirms with `{ "execute_linked_queries": true }` and AccessFlow
   runs every still-`APPROVED` link in `sequence_order` before `APPROVED → EXECUTED`
   ([§5 → Running the linked queries at confirmation](#5-the-deployment-gate)):
   - the first link that does not end `EXECUTED` moves the deployment to `FAILED`, writes a
     null-actor `DEPLOYMENT_LINKED_QUERY_FAILED` row (`trigger = linked_query`,
     `query_request_id`, `sequence_order`, `query_status`) and answers
     `409 DEPLOYMENT_LINKED_QUERY_FAILED`; later links are left untouched and **nothing is rolled
     back** — statements that already ran stay applied;
   - a link that is still `APPROVED` but cannot run yet (scheduled for later, a recurring series, or
     claimed by another execution) is a retryable `409 DEPLOYMENT_NOT_RELEASABLE` that changes
     nothing;
   - a second confirmation while one is running answers `409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS`;
   - on success `DEPLOYMENT_EXECUTED` records `linked_queries_executed`, and each query carries its
     own `QUERY_EXECUTED` row with `trigger = linked_query`.

**Why a `core.api` interface.** `workflow` already depends on `deploygov` (ticket-driven deployment
decisions and the deployment break-glass retro-review), so `deploygov` cannot call `workflow` to
execute a query without a module cycle. The contract is `core.api.LinkedQueryExecutionService`;
`workflow` implements it in `DefaultLinkedQueryExecutionService` over the same execution path a
scheduled run uses, with the query's submitter as the actor. `deploygov` writes its own state in
short row-locked transactions (`DeploymentExecutionRecorder`) and holds no transaction while a
customer database runs a statement.

**In the web app** (#1035). The deployment page shows a *Linked changes* card — each link's order,
type, datasource and live status, an "N of M ready" count, and the links that are not ready or never
can be. Each query's page shows a *Ships in deployment* callout listing the deployment requests that
link it, read through `GET /deployment-requests?query_request_id=`. Both are display only.

---

## 9. CI wrappers & service-account setup

Every provider integration follows the same four beats — **submit idempotently by run id → poll the
gate → confirm execution → report the outcome** — and every one of them **fails the job** on a
`404`, a terminal status, or the configured wait timeout, while **retrying** transient 5xx /
network errors and `429` rate limits (#873 caps every API key per identity; the wrappers honour
the `Retry-After` header at all four beats, capped at the remaining deadline, and the outcome
reporters bound their retries by a separate `retry-timeout`, default 2 min). A pipeline is identified by UUID, since a
trigger-only key cannot resolve names. That UUID is copyable straight from the admin UI (#771) —
truncated on each row of the pipeline list, in full in the pipeline settings header's subtitle —
rather than having to be read out of the address bar. Both controls copy the whole UUID.

> **Operator runbook.** The end-to-end setup — service account, API key, pipeline, environments,
> the `can_trigger` grant, approver scoping and the first gated release — is written up as a
> step-by-step guide at
> [accessflow.io/docs/guides/deployment-approval/](https://accessflow.io/docs/guides/deployment-approval/)
> (AF-773). This chapter is the architecture behind it.

| Provider | Wrapper |
|---|---|
| GitHub Actions | `.github/actions/deployment-gate` + `.github/actions/deployment-outcome` composite actions |
| GitLab CI | `.accessflow_deployment_gate` / `.accessflow_deployment_outcome` hidden jobs in `ci-templates/gitlab/accessflow-deployment.gitlab-ci.yml` |
| Azure Pipelines | the step template `ci-templates/azure/accessflow-deployment.yml`, taking a `deploySteps` list |
| Anything else | the plain-curl walkthrough in `ci-templates/examples/generic-curl-deployment.md` |

Copy-paste snippets and input reference live in
[16-iac.md → Deployment gate](16-iac.md); the admin UI additionally renders a ready-made CI setup
panel for each pipeline. The wrappers are exercised offline by a fake-curl harness under
`.github/actions/tests/` (which also scripts response headers, so the 429-then-200 sequences and
the `Retry-After` handling are covered without a backend); the GitLab and Azure inline bodies are
extracted from their YAML (`extract-template-scripts.py`) and run — and shellchecked — through the
same double by `ci-templates-test.sh`.

**Linked query requests (#1034).** Every gate wrapper can ship governed query requests with the
deployment ([§2](#2-triggering-a-deployment-from-ci) has the rules a link must pass,
[§8b](#8b-linked-database-changes-epic-1029) the whole lifecycle):

| Wrapper | Ids (comma-separated UUIDs, execution order) | Run them at confirmation |
|---|---|---|
| GitHub action | `query-request-ids` (output `linked-queries-ready`) | `execute-linked-queries: "true"` |
| GitLab gate job | `AF_QUERY_REQUEST_IDS` | `AF_EXECUTE_LINKED_QUERIES: "true"` |
| Azure template | `queryRequestIds` | `executeLinkedQueries: true` |
| curl walkthrough | `query_request_ids` | `{"execute_linked_queries": true}` |

Whitespace and empty entries are dropped, and the field is omitted when no ids are left. While the
gate holds on `linked_queries_ready: false`, the wrappers log the ids still pending. The flag is off
by default, so an unchanged pipeline confirms bodiless exactly as before. With it, a
`409 DEPLOYMENT_LINKED_QUERY_FAILED` fails the job with the problem detail (the deployment is
already `FAILED`), and `409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS` is retried like
`DEPLOYMENT_NOT_RELEASABLE`. With the flag the wrappers also fail closed when the request is
`EXECUTED` but a linked query is not: a confirmation without the flag (another actor, an older
pipeline) moves the request to `EXECUTED` and runs nothing, and releasing then would deploy against
an unmigrated schema.

To produce the ids, the `run-query` action takes `execute: "false"` (GitLab: `AF_EXECUTE`, plus an
`AF_QUERY_ID` dotenv, renamed per job with `AF_QUERY_ID_NAME` to link several): it waits for `APPROVED` and exits 0 without calling `/execute`.
`ci-templates/examples/github-migrations-workflow.yml` is the full recipe. A matrix submits every
`.sql` file under `db/migrations/`, and the ids are collected back in path order through per-file
artifacts, because matrix outputs overwrite each other and order becomes `sequence_order`. The gate
then runs them at confirmation. Keep a directory under the 50-link cap. The simplest setup uses one
key to submit the queries and trigger the deployment, since a link must be visible to the
triggering key: submitted by it, or the key holds `QUERY_VIEW_ALL`. A "re-run all jobs" submits
fresh queries under the same run id, which the trigger refuses with
`409 DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH`.

**Pushing verification samples (#1331).** Every provider also has an optional sample step for
[pipeline-pushed samples](#8a-post-deployment-verification-epic-1022): the
`.github/actions/deployment-verification-sample` composite action, the
`.accessflow_deployment_verification_sample` GitLab hidden job, the Azure step template
`ci-templates/azure/accessflow-deployment-verification-sample.yml`, and section 6 of the curl
walkthrough. It runs **after** the `SUCCEEDED` report, takes a step key and a pass/fail, treats
`201` and the idempotent `200` as success, retries `429`s honouring `Retry-After`, and fails
closed on anything else — with one benign case: a request whose environment has no verification
(`SKIPPED`) is skipped with a warning, so one pipeline definition can serve verified and
unverified environments. A push that breaches does not fail the step; it reports the `FAILED`
verification status as an output so the pipeline can roll back and report `ROLLED_BACK`.

**Waiting for verification (#1028).** The outcome wrappers take an opt-in fifth beat: after a
`SUCCEEDED` report, keep polling `GET /deployment-gate?request_id=` until `verification_status` is
terminal — `wait-for-verification` / `verification-timeout` on the GitHub action (output
`verification-status`), `AF_WAIT_FOR_VERIFICATION` / `AF_VERIFICATION_TIMEOUT` on the GitLab
outcome job, `waitForVerification` / `verificationTimeout` on the Azure template, section 5 of the
curl walkthrough. It is **off by default**, so an existing pipeline makes exactly the calls it made
before. It fails closed like the gate: `PASSED` and `SKIPPED` succeed; `FAILED` (its
`verification_detail` is printed), a `404`, any non-retryable error or the timeout fail the job;
5xx, network errors and `429`s retry until the deadline. A `FAILED` or `ROLLED_BACK` report never
waits. The timeout has to outlast the environment's `window` plus one `sample_interval` and the
job's cadence (`PT30S`) — a `30m` timeout against a one-hour window fails every healthy deploy
while still `RUNNING`. A timeout still at `PENDING` means the window never opened — the `SUCCEEDED` report was not
recorded. What the pipeline does about a failure (roll back, then report `ROLLED_BACK`) is its own
`finally` block; the wrapper only fails the job.

**Service-account setup.** Create a dedicated **service account** (*Identity & access → Identity →
Service accounts*, role `READONLY` — the trigger endpoint checks the pipeline grant, not the role)
and issue its key from the account's *API keys* tab (`POST /api/v1/admin/service-accounts/{id}/api-keys`),
or declare both through `bootstrap.serviceAccounts[]` (set `role` explicitly — it defaults to
`ADMIN`). A service account cannot sign in, so its first key can only come from an admin or bootstrap. Grant the
account `can_trigger` on the pipeline — and `can_break_glass` only if emergency deploys should be
possible from CI — and store the raw key as a CI secret. Because the key's owning user is the
submitter, that account can never approve its own deployments; when the pipeline sends
`X-AccessFlow-On-Behalf-Of` for the engineer who triggered it (and that engineer has consented), the
engineer cannot approve it either. Every wrapper retries a `429 SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED`
honouring `Retry-After`, so a per-account cap on the *Limits* tab slows a runaway pipeline rather
than failing a healthy one. Rotate the key with the account's **Rotate** action and a grace window
longer than your longest queued run. Full reference: [22-service-accounts.md](22-service-accounts.md).

---

## 10. Version inventory & drift (#742)

Once deployments flow through the gate, the tracking projection (section 1) can answer the
operational question the epic promised: **which version runs where right now** — including the
per-customer view, where "customer" is one use of the free-form environment tags
(`prod-acme` tagged `acme`). Three read-only endpoints serve it
([04-api-spec.md](04-api-spec.md) → "Version inventory & drift" for the full contract):

- **`GET /deployment-pipelines/{id}/environment-versions`** — the matrix for one pipeline: every
  environment in promotion order, each row carrying the current and previous version, the
  deploying request, the last reported outcome, and a **drift block**.
- **`GET /deployment-environment-versions`** — the org-wide matrix, filterable by pipeline, tag
  (`?tag=acme` — exactly the per-customer view), environment name, and `drifted=true`.
- **`GET /deployment-pipelines/{id}/environments/{envId}/history`** — the environment's
  deployment timeline, derived straight from the request table; the full request detail (AI
  analysis, decisions) lives on the request endpoint, whose visibility is narrower — submitter,
  reviewer, or admin, so a trigger-only caller sees the timeline but not the drill-down.

**Drift** is deliberately modest: computed at read time only (no scheduled job, no
notifications), with no semver parsing — version strings are free-form, so "drifted" is plain
string inequality against the pipeline's newest successfully deployed version. The drift block
quantifies the lag two ways: `days_behind` (whole days since the newer deploy) and
`deployments_behind` (distinct newer versions successfully deployed on the pipeline), timed by
`deployment_requests.executed_at` — stamped on the `APPROVED → EXECUTED` transition. An
environment whose current version is unknown after consecutive rollbacks reports `drifted: true`
with the null surfaced honestly.

**Visibility** mirrors the gate: pipeline admins, deployment reviewers, and admins see
everything; a `can_trigger` grant holder sees their pipelines' matrices and history (they watch
these environments from CI, after all). Anything else — including a pipeline in another org —
reads as a 404, never a 403. The org-wide matrix is the one functional-permission-only surface:
trigger-only callers get 403 there.

**In the UI** (#743, [06-frontend.md](06-frontend.md) → "Deployment governance pages"):

- **`/deployment-versions`** — the org-wide matrix, filterable by pipeline, tag, environment name
  and a drift tri-state (any / behind only / up to date only). Each row carries the environment's
  tag chips, its current and previous version, a drift badge quantified as "N versions / D days
  behind", and — after a failure or rollback — what it reverted to, or an honest "unknown — see
  history" once consecutive rollbacks exhausted the previous slot. Nav entry `Version Matrix`
  (Workflow → **Deployments**),
  gated on the same three functional permissions as the endpoint.
- **The pipeline settings *Versions* tab**, and the same matrix as a standalone
  `/deployment-versions/:pipelineId` route. The route is deliberately unguarded on the client: the
  404-never-403 rule is the gate, and it is what gives a `can_trigger`-only user a reachable
  surface, since the settings page and the pipeline-list endpoint are both admin-only. They get
  there from `/deployments`.
- **A per-environment history drawer** — the deployment timeline, newest first. It respects the
  drill-down asymmetry above: a pipeline admin who did not submit a request reads its timeline row
  but gets muted text rather than a link that would 404.
- **Drift badges on `/deployments` and `/deployments/:id`**, shown only where the request in front
  of you is the one currently live on its environment; a superseded request says so instead.

**Deciding from the detail page (#770).** `/deployments/:id` carries **Approve** and **Reject**
alongside the submitter's Cancel, driven purely by the response's `can_review` flag and using the
same comment modal as the queue. This is the surface a queue row click lands on, so a reviewer who
opens a deployment to read its metadata decides there rather than navigating back. Where the flag
is false there is no control at all — no disabled button, no server-side surprise; the submitter,
who can never decide their own deployment, is told so in place of the buttons.

**Approvers on the timeline (#1361).** The timeline's review step lists approver rows —
"Name (Role) — Status": the recorded decisions, and, while the request is in review, everyone the
review plan still awaits (a named approver, or "Any Reviewer" for a role rule). The step's summary
reads "1 of 2 approvals". Once the request leaves review only the recorded decisions remain, and a
request rejected by its only decision shows no rows at all — that reviewer is already the step's
own line. A status change refreshes the submitter's open page, but an approval that leaves the
request in review pushes nothing to anyone, and reviewers get no push at all — reload to see a
decision made elsewhere.


---

## 10a. DORA metrics & approval SLAs (epic #983)

Deployments already record every instant the four DORA metrics need — when a release was asked
for, when it entered review, when the gate opened and what the pipeline reported afterwards — so
the metrics are **computed at read time** over `deployment_requests` and
`deployment_review_decisions`: no metrics table, no snapshot job, no materialised view, the same
stance the version inventory (section 10) takes. Three read-only endpoints serve them
([04-api-spec.md](04-api-spec.md) → "Deployment metrics" for parameters and the full response):

- **`GET /deployment-pipelines/{id}/metrics`** (#984) — the metrics for one pipeline, optionally
  narrowed to one environment by name.
- **`GET /deployment-metrics`** (#984) — the same metrics across every pipeline in the
  organization, filterable by pipeline and environment.
- **`GET /deployment-metrics/environments`** (#987) — the same blocks once per (pipeline,
  environment), each computed by the same narrowed read, so a breakdown row never disagrees with
  the org-wide endpoint filtered to that pair.

Every read takes a `[from, to)` window (default the trailing 30 days, at most 366 days — anything
else is `400 DEPLOYMENT_METRICS_PERIOD_INVALID`), and day buckets are **UTC days** whatever the
server's zone. **Visibility is the version inventory's** — see section 10: the per-pipeline
endpoint answers 404, never 403, and also opens to effective `can_trigger` holders; the two
org-wide endpoints are functional-permission-only.

**Metric definitions** (the epic's definitions, reproduced from
[04-api-spec.md](04-api-spec.md) → "Deployment metrics"):

| Metric | Definition |
|---|---|
| Deployment frequency | count of rows with `executed_at` in the window (an `EXECUTED → FAILED` flip keeps its `executed_at`, so it still counts as a deployment); `per_day` = `total` ÷ window length in days |
| Lead time (p50/p95) | `metadata->>'commit_timestamp'` (ISO-8601, documented key), falling back to `created_at`, → `executed_at`. Send an offset-qualified ISO-8601 instant (`Z`, `±hh`, `±hhmm` or `±hh:mm`): the value is read by `af_try_parse_iso_instant` (V203), so a value without an offset, or one it cannot parse, falls back to `created_at` rather than being guessed in some zone. A commit timestamp later than `executed_at` counts as a `0`-second sample. `source` is `COMMIT_TIMESTAMP` (every sample used the commit timestamp), `SUBMITTED_AT` (none did) or `MIXED` |
| Change failure rate | rows with `outcome IN (FAILED, ROLLED_BACK)` ÷ rows with `executed_at` in the window; an unreported outcome counts as not-failed, and the `unreported` count is returned so the UI can caveat. The metrics read `outcome` only: a breached verification (#1025) that was never followed by a `ROLLED_BACK` report still counts as a success, and a later `ROLLED_BACK` report moves the row's `outcome_reported_at` to the rollback report |
| Time to restore (p50/p95) | for each `FAILED`/`ROLLED_BACK` outcome reported in the window: `outcome_reported_at` → the `executed_at` of the next request (executed after the failed one) on the same pipeline + environment whose outcome is `SUCCEEDED`; unrestored incidents are excluded from the percentiles and returned as `open_incidents`. A success that executed before the failure was reported counts as a `0`-second restore |
| Approval latency (p50/p95) | `review_started_at` → the request's last `deployment_review_decisions.decided_at`, windowed on that last decision; only requests a human finished deciding (status `APPROVED`, `REJECTED`, `EXECUTED` or `FAILED` with a decision row — a request still in review, timed out or cancelled after a partial approval is left out) — routing auto-approvals and break-glass never waited on anyone; requests decided through a change ticket (#992, system-attributed, no decision row) and rows that pre-date `review_started_at` are excluded too |
| Timeout rate | `TIMED_OUT` ÷ requests that entered review (`review_started_at IS NOT NULL`, or for rows pre-dating the column: a decision row exists or status is `TIMED_OUT`), windowed on `created_at` |
| Break-glass count | rows with `submission_reason = 'EMERGENCY_ACCESS'` in the window, by `created_at` |

**Sending `commit_timestamp`.** Lead time is only as honest as its start. The CI wrappers pass the
submission `metadata` through verbatim and author no keys of their own, so a pipeline that wants
commit-to-production lead time writes the commit instant into the JSON file it already hands the
wrapper — the `metadata-file` input of `.github/actions/deployment-gate`, `AF_METADATA_FILE` for
the GitLab `.accessflow_deployment_gate` job, the `metadataFile` parameter of the Azure template:

```bash
jq -n --arg ts "$(git show -s --format=%cI HEAD)" '{commit_timestamp: $ts}' > deploy-metadata.json
```

`%cI` is strict ISO-8601 with an offset, which is what the reader requires. Without the key, lead
time falls back to submission time, and the response's `lead_time.source` says which start was
used (`SUBMITTED_AT`, `COMMIT_TIMESTAMP` or `MIXED`) — most installs start on the fallback.

**The columns behind it.** Approval latency needs the instant a request entered review, so the
state service stamps `deployment_requests.review_started_at` on entry to `PENDING_REVIEW` (V203,
#984) — off the same chokepoint and `Clock` that stamps `executed_at`. Older rows are not
backfilled and are left out of approval latency. The approval-SLA half — `escalated_at` and
`last_nudged_at` (V204, #985), stamped by `DeploymentReviewEscalationJob` (and, for a nudge, by the submitter) — is described in
section 4 ("Escalation and nudges"); escalation is notify-only and never moves a metric.

**UI (#987).** The `/deployment-metrics` page (sidebar: *Deployment Metrics*, for
`DEPLOYMENT_PIPELINE_MANAGE`, `DEPLOYMENT_REVIEW` and `QUERY_ADMIN`) renders the org-wide numbers as
tiles, a daily area chart and a change-failure ring above the per-environment breakdown table, with
pipeline, environment and period filters. The pipeline settings page carries the same panel as a
*Metrics* tab, and `/deployment-metrics/:pipelineId` is the per-pipeline route a `can_trigger`
holder reaches from `/deployments` (the *Metrics* button); a caller the pipeline is not visible to sees
the 404 as a not-found state.

**Compliance export (#986).** For audit evidence the same numbers export as a **signed compliance
report**: `ComplianceReportType.DEPLOYMENT_METRICS` lists one row per (pipeline, environment) over
a period, computed by `DeploymentMetricsService.organizationMetrics` (never re-derived), and
renders through the existing signed PDF/CSV export at
`GET /api/v1/admin/compliance/reports/export?type=DEPLOYMENT_METRICS` (SHA-256 hash, RSA
signature, `COMPLIANCE_REPORT_EXPORTED` audit row). It is not datasource-scoped — a
`datasourceId` is ignored — and it is a `COMPLIANCE_REPORT_VIEW` read, so the auditor sees every
pipeline without holding any deployment permission; the auditor page shows it as its third tab,
*Deployment metrics (DORA)*. The PDF is a plain table, no charts. See
[`docs/04-api-spec.md`](04-api-spec.md) → "GET /admin/compliance/reports/deployment-metrics".

---

## 11. Decision trace (AF-967)

The sharpest of the three explainers, because a deployment is blocked by the **gate** rather than by
the decision, and the freeze-window / plan-approver / break-glass interaction is not visible on any
single screen. `POST /api/v1/admin/deployment-simulations` (`DEPLOYMENT_PIPELINE_MANAGE`, returns
**200** — nothing is created) traces one hypothetical release from the CI trigger to the gate.

**The split.** `DeploymentReviewStateMachine` used to decide and apply in one method. Since AF-967
the deciding half lives in `deploygov.internal.DeploymentDecisionEvaluator` — pure, returning a
`DeploymentDecision` carrying the resulting status, the matched policy, the effective approval count
and a `core.api.DecisionTrace`. The state machine only *applies* it: the transition, the approval
count, the system audit row, the event.

`DefaultDeploymentSimulationService` delegates routing and the environment policy to that evaluator
and reconstructs the rest from the same collaborators production uses —
`EffectiveDeploymentPermissionResolver` for the trigger grant, `FreezeWindowEvaluator` for the
freeze, and `DefaultDeploymentGateService.releasable` for the gate:

| Stage | What it reports |
|---|---|
| `PIPELINE_GATES` | the pipeline is in the org and active, and the environment belongs to it |
| `TRIGGER_PERMISSION` | the effective `can_trigger` grant (direct ∪ unexpired group grants) |
| `FREEZE_WINDOW` | the window active at the evaluated instant, its behavior and its scope |
| `ROUTING_POLICIES` | **every** enabled policy in priority order with its `matched` flag |
| `ENVIRONMENT_POLICY` | `require_review`, the environment's approval override, the resolved plan |
| `ELIGIBLE_REVIEWERS` | the plan's approver rules, else the `DEPLOYMENT_REVIEW` holders, minus the submitter. **No delegation** — #622 does not extend to deployments |
| `SCHEDULED_RELEASE` | whether a deferred release moment has passed |
| `LINKED_QUERIES` | always `SKIP`: a hypothetical request ships no linked query requests (#1032) |
| `GATE_RELEASABILITY` | the gate's own verdict — see below |
| `BREAK_GLASS` | the `can_break_glass` grant **and** the environment's opt-in, with no admin bypass |

**`at` is the input the other two explainers do not have.** The two questions a deployment admin most
needs to ask are time-shaped — *is Friday evening inside a freeze window*, and *would this policy's
maintenance hour match* — and both the freeze evaluator and the routing engine already take an
explicit instant. So the endpoint accepts an optional `at` (defaulting to now) and hands it to the
real ones rather than modelling them. `evaluated_at` echoes what was used.

**`FREEZE_WINDOW` and `GATE_RELEASABILITY` answer different questions**, and a deployment can fail
either. A `REJECT` window auto-rejects at the trigger and denies the first; a `HOLD` window lets the
trigger through and withholds releasability at the second. An unevaluable window definition counts as
an active `HOLD` — fail-closed — and is reported as such rather than as "no freeze".

**The gate stage calls the real function.** `releasable(status, frozen, scheduled_for, at,
change_ticket_required, ticket_approved, linked_queries_ready)` is the same package-private static that
[`GET /deployment-gate`](#5-the-deployment-gate) blocks on, not a reimplementation, so the response's
top-level `releasable` is what the CI job would actually see. It is `false` for anything short of an
approved, unfrozen, due release — the common case in a trace, and not an error. A hypothetical request
has no linked change ticket, so on a `change_ticket_required` environment it is always `false`; the
step's `change_ticket_required` detail says why. It has no linked query requests either, so that
conjunct holds and the `LINKED_QUERIES` step is reported as skipped.

**Read-only, structurally.** No `deployment_requests` row, no event, no notification, no AI call, and
no audit row of its own beyond the `ACCESS_SIMULATION_RUN` one the endpoint writes against the
**pipeline** (`resource_type=deployment_pipeline`), carrying the simulated user, the environment, the
AI outcome, the evaluated instant, the releasability verdict and the step count.
`DefaultDeploymentSimulationServiceTest` asserts the guarantee against the service's declared field
types, so a future change that wires in a repository, a state service or the audit writer fails the
build rather than quietly breaking it.

Full request/response contract: [docs/04-api-spec.md](04-api-spec.md#decision-traces-for-api-calls-and-deployments-af-967).
The API-call sibling is [§7 of docs/17](17-api-governance.md#7-decision-trace-af-967); the query one
is the [AF-859 access explainer](05-backend.md#access-explainer-af-859).

---

## Audit & notifications

Every transition lands in the INSERT-only `audit_log`: `DEPLOYMENT_SUBMITTED`,
`DEPLOYMENT_APPROVED`, `DEPLOYMENT_REJECTED`, `DEPLOYMENT_TIMED_OUT`, `DEPLOYMENT_CANCELLED`,
`DEPLOYMENT_REVIEW_ESCALATED`, `DEPLOYMENT_REVIEW_NUDGED`,
`DEPLOYMENT_EXECUTED`, `DEPLOYMENT_LINKED_QUERY_FAILED` (#1032), `DEPLOYMENT_OUTCOME_REPORTED`,
`DEPLOYMENT_VERIFICATION_FAILED` (#1026),
`DEPLOYMENT_BREAK_GLASS_EXECUTED`, `DEPLOYMENT_BREAK_GLASS_REVIEWED` and
`DEPLOYMENT_ROLLBACK_REVIEWED`, over the resource types
`deployment_request` and `deployment_rollback_review`. Change tickets add `TICKET_CREATED` and
`TICKET_STATUS_SYNCED` rows over the `deployment_ticket` resource type (#991, #992), and on a
`change_ticket_required` environment `DEPLOYMENT_EXECUTED` also carries `change_ticket_required`
plus `change_ticket_key` — or `change_ticket_bypassed = break_glass` (#993). A deployment that
ships [linked query requests](#8b-linked-database-changes-epic-1029) records `linked_query_count` and
`linked_query_ids` on `DEPLOYMENT_SUBMITTED` (#1031) and `linked_queries_executed` on
`DEPLOYMENT_EXECUTED` (#1032). Reviewer decisions are audited **per
verdict, before quorum**, so the record shows who decided what and when, not merely the outcome.
System-attributed rows carry a **null actor** plus a `trigger` key naming the mechanism —
`routing` (with `policy_id`), `environment_policy`, `freeze` (with `freeze_window_id`), `timeout`,
`escalation` / `nudge` (#985; a nudge sent by hand names the submitter as actor, with `trigger=manual` — #1455), `linked_query` (a linked query that did not execute at
confirmation, with `query_request_id`, `sequence_order` and `query_status` — #1032), `verification` (a breached post-deployment verification, with
`pipeline_id`, `version`, `check` — absent when the config snapshot was unreadable — and `detail`;
#1026; a breach caused by a pipeline-pushed sample is the one `DEPLOYMENT_VERIFICATION_FAILED` row
that is **not** system-attributed — `trigger = pipeline_sample`, actor = the pushing caller, #1331),
`ticket` (a synced change-ticket resolution, with `ticket_system`, `external_key`, `channel_id`,
`actor` — #992), or `pipeline`. A failed audit write is logged and swallowed rather than breaking the governed
operation.

Six notification event types fan out across every configured channel (see
[08-notifications.md](08-notifications.md)): **`DEPLOYMENT_SUBMITTED`** to the eligible reviewers —
fired on the `PENDING_REVIEW` *transition*, not on submission, so an auto-decided deployment never
pings anyone; **`DEPLOYMENT_APPROVED`** and **`DEPLOYMENT_REJECTED`** to the submitter (a timeout
folds into the rejection with reason `review_timeout`); **`DEPLOYMENT_OUTCOME_FAILED`** to the
approvers who granted the release when the pipeline reports `FAILED` or `ROLLED_BACK`;
**`DEPLOYMENT_BREAK_GLASS_EXECUTED`** to every org admin, routed to PagerDuty through the existing
`BREAK_GLASS` trigger; and **`DEPLOYMENT_VERIFICATION_FAILED`** (#1026) to those approvers plus the
submitter when a post-deployment verification breaches. That one is a recommendation: it says the
release is still running and was not rolled back, and it never pages or opens a ticket.
Notifications carry the pipeline, environment, version and outcome, and the bell links straight to the request — `user_notifications.deployment_request_id` (V155) is the third
mutually-exclusive target column alongside queries and API requests. The frontend additionally
receives a `deployment.status_changed` WebSocket event on every transition.

Idle reviews (#985) reuse the shared **`REVIEW_ESCALATED`** and **`REVIEW_NUDGE`** types rather than
adding deployment-specific ones: the nudge reaches the undecided eligible reviewers, the escalation
those plus every active org admin. Like the five above they fan out org-wide, so
`PagerDutyTrigger.REVIEW_STALLED` now pages for a stalled deployment review exactly as it already
does for queries and API requests (a nudge never pages). They deliver in-app and over chat but not
by email — the two email templates are query-shaped.

---

## Dashboard surface (#926)

Deployment governance shows up on the personalized dashboard (`/dashboard`) as two stat tiles and
three widgets, all fed the same way the query and API ones are — nothing here re-implements a
deploygov read:

| Surface | Source | Permission |
|---|---|---|
| **Open deployments** tile → `/deployments` | `open_deployments_count` on `GET /dashboard/summary` | `QUERY_SUBMIT_SELECT` |
| **Pending deployment approvals** tile → `/reviews?tab=deployments` | `pending_deployment_approvals_count` | `DEPLOYMENT_REVIEW` |
| **My recent deployments** widget | `recent_deployments` (`DeploymentRequestService#list`) | `QUERY_SUBMIT_SELECT` |
| **Pending deployment approvals** widget | `recent_pending_deployment_approvals` (`DeploymentReviewService#listPending`) | `DEPLOYMENT_REVIEW` |
| **Environment versions** widget → `/deployment-versions` | the drifted rows of the [§ 10 version inventory](#10-version-inventory--drift-742) | `DEPLOYMENT_PIPELINE_MANAGE` / `DEPLOYMENT_REVIEW` / `QUERY_ADMIN` |

Everything a user sees here is **their own**: the recent feed and the open count filter on
`submittedByUserId = me`, so a `DEPLOYMENT_REVIEW` holder who could list the whole organization
still sees only their own submissions on the dashboard. The reviewer queue is of course theirs by
definition. The **Environment versions** widget shows only environments the inventory reports as
drifted (an up-to-date fleet is its empty state) and links to the full matrix.

The two counts also join the signed weekly summary export (PDF and CSV). The weekly **email
digest** is unchanged.

Whether these surfaces are *offered* depends on the organization's `governs_deployments` flag
(#926): with the domain switched off, the deployment sidebar sub-sections, the Deployments and
Rollbacks review-hub tabs and these three widgets are not rendered. That is **visibility only** —
no route is unregistered, no permission changes, no endpoint's authorization moves, and a deep
link into `/deployments` or `/reviews?tab=deployments` still works for anyone holding the
permission. An org admin flips the domain at `/admin/governance-domains`
(`PUT /api/v1/admin/governance-domains`, gated on `SETUP_PROGRESS_VIEW`).
