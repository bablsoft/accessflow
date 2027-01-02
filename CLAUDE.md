# CLAUDE.md — AccessFlow Agent Rules

This file is the authoritative guide for AI agents implementing AccessFlow. Read it entirely before writing any code. When in doubt, prefer the rules here over general best-practice intuition.

**Before writing code in an area, open [`.claude/patterns/README.md`](.claude/patterns/README.md)
and read the matching pattern.** This file holds the rules that are always true; the patterns hold
the per-area detail — canonical examples with `file:line`, acceptance checklists, and the
anti-patterns whose failure mode is silent. `docs/` remains the design reference for *what* to
build; the patterns describe *how*.

---

## Project at a Glance

AccessFlow is an open-source **database access governance platform**. It is a full query proxy between users and customer databases, enforcing configurable review and approval workflows before any query executes. Core capabilities: AI-powered query analysis, multi-stage human approval chains, role-based access control, a tamper-evident audit log, and real-time notifications.

**Supported engines.** The relational engines (PostgreSQL, MySQL, MariaDB, Oracle, SQL Server) run over pooled JDBC in-process; any other JDBC engine can be added by uploading its driver JAR (`db_type=CUSTOM`). Everything else is an **engine plugin** — a standalone shaded JAR implementing the `core.api.QueryEngine` SPI, resolved on demand through the connector catalog, SHA-256 verified, and discovered via `ServiceLoader`:

| Category | Engines |
|---|---|
| `RELATIONAL` | PostgreSQL, MySQL, MariaDB, Oracle, SQL Server, `CUSTOM` (in-process JDBC) |
| `WAREHOUSE` | Snowflake, BigQuery, Databricks |
| `DOCUMENT` | MongoDB, Couchbase |
| `KEY_VALUE` | Redis, DynamoDB |
| `WIDE_COLUMN` | Cassandra, ScyllaDB *(same JAR)* |
| `SEARCH` | Elasticsearch, OpenSearch *(same JAR)* |
| `GRAPH` | Neo4j |

Each plugin has its own version line, pinned by URL + SHA-256 in `connectors/<id>/connector.json`; CI fails on pin drift. Per-engine specifics — dialect classifier, row-security shape and where it fails closed, connection model, shading — live in **`docs/05-backend.md`** (one section per engine). The host↔plugin contract and the add-an-engine checklist are **`docs/15-engine-sdk.md`**.

> Touching an engine? Read `.claude/patterns/engine-plugin.md` first, and
> `.claude/patterns/engine-fanout.md` before adding any `core.api` enum value.

AccessFlow ships as a single open-source product under Apache 2.0. Authentication uses JWT (RS256) with optional SAML 2.0 SSO and OAuth 2.0 / OIDC sign-in (built-in templates for Google, GitHub, GitHub Enterprise Server, Microsoft, GitLab, and self-managed GitLab; a generic `OIDC` provider type covers other IdPs — Keycloak, Auth0, Okta, Authentik, Zitadel — with admin-editable endpoint URLs persisted on the `oauth2_config` row). User and group lifecycle can be IdP-driven over SCIM 2.0 (`scim` module, `/scim/v2` with per-org bearer tokens — #621).

**Full design docs:** `docs/` — read them before implementing any feature. The authoritative references are:
- `docs/02-architecture.md` — system architecture and request flow
- `docs/03-data-model.md` — all entities, columns, enums, and indexes
- `docs/04-api-spec.md` — complete REST API and WebSocket spec
- `docs/05-backend.md` — proxy engine, workflow state machine, AI analyzer
- `docs/06-frontend.md` — directory structure, routing, state management
- `docs/07-security.md` — auth, authorization matrix, encryption rules
- `docs/11-development.md` — coding standards, testing strategy, Git workflow
- `README.md` (repo root) — public-facing project overview and quick start; keep in sync when changes affect setup, tech stack, features, project structure, or top-level documentation
- `website/` (repo root) — public marketing site (static HTML/CSS/JS, no build); keep in sync when changes affect the user-facing pitch, supported databases, AI providers, auth methods, features, roadmap, quick-start commands, or top-level URLs

---

## Repository Layout

```
accessflow/
├── backend/          # Spring Boot application (single Maven module)
├── engines/          # Engine plugins — engines/mongodb/, engines/couchbase/, engines/redis/, engines/cassandra/, engines/elasticsearch/, engines/dynamodb/, engines/neo4j/, engines/snowflake/, engines/bigquery/, engines/databricks/ (standalone Maven projects, shaded JARs)
├── terraform-provider/ # Terraform/OpenTofu provider (Go module, terraform-plugin-framework) — AF-452, source of truth; released to a dedicated terraform-provider-accessflow mirror repo
├── frontend/         # React / Vite / TypeScript SPA
├── connectors/       # Connector catalog — one manifest + logo per engine
├── help-corpus/      # Generated in-app help documentation bundle (corpus.jsonl + manifest + quick reference)
├── deploy/           # Postgres init scripts (audit role, pgvector)
├── e2e/              # Playwright end-to-end suite + docker-compose.e2e.yml (+ .setup.yml and .sso.yml variants)
├── ci-templates/     # Reusable GitLab CI + Azure Pipelines templates + usage examples (AF-452, AF-694)
├── charts/           # Helm charts — currently charts/accessflow/
├── docs/             # Design documentation
├── website/          # Public marketing site (static HTML/CSS/JS, no build step)
├── docker-compose.yml
└── .github/
    ├── actions/      # Reusable composite GitHub Actions (provision-datasource, run-query — AF-452)
    └── workflows/
```

The **Terraform/OpenTofu provider** (AF-452) lives in [`terraform-provider/`](terraform-provider/) — a standalone Go module (`github.com/bablsoft/terraform-provider-accessflow`) built on **terraform-plugin-framework** (latest stable; Go latest stable), with its own `go.mod` / CI / release. It is the source of truth, but the OpenTofu and HashiCorp registries require a repo named `NAMESPACE/terraform-provider-NAME`, so the [`release-terraform-provider.yml`](.github/workflows/release-terraform-provider.yml) workflow git-subtree-splits it into a dedicated **`bablsoft/terraform-provider-accessflow`** mirror repo (release-output only — never hand-edited) on a `terraform-provider-vX.Y.Z` tag. Reusable CI Actions live in [`.github/actions/`](.github/actions/) and [`ci-templates/`](ci-templates/). Full guide: [`docs/16-iac.md`](docs/16-iac.md).

The root [`docker-compose.yml`](docker-compose.yml) is intentionally a **zero-config demo stack** that ships insecure demo `JWT_PRIVATE_KEY` and `ENCRYPTION_KEY` defaults inline so `docker compose up` works on a fresh clone with no `.env` and no key generation. Do not "fix" the embedded keys — they are committed deliberately. The production-style compose (with real `.env` / generated keys / optional Ollama profile) lives in [`docs/09-deployment.md`](docs/09-deployment.md). The dev-loop infrastructure-only compose (Postgres + Redis + Mailcrab) is [`backend/docker-compose-dev.yml`](backend/docker-compose-dev.yml).

---

## Backend

### Runtime & Framework Versions

| Item | Version |
|------|---------|
| Java | **25** (not 21 — the pom.xml uses `<java.version>25</java.version>`) |
| Spring Boot | **4.1.0** (not 3.x — the actual parent POM) |
| Spring Modulith | 2.1.0 |
| PostgreSQL driver | latest compatible with Boot 4 |

---

### Architecture

#### Spring Modulith Structure

The project is a **single Maven module** with **Spring Modulith** enforcing logical module boundaries via package conventions. Do **not** split into Maven sub-modules. (The `engines/*` plugin projects are deliberately **outside** the application: standalone Maven projects that compile against the backend's plain JAR — the backend's `spring-boot-maven-plugin` uses `<classifier>exec</classifier>` so `mvn install` publishes the plain classes; the runnable fat jar is `*-exec.jar`.)

**Root package:** `com.bablsoft.accessflow`

Each business module lives under its own top-level sub-package. Modules communicate through **Spring application events** and **exposed `api` packages** — never by reaching into another module's `internal` sub-packages.

```
com.bablsoft.accessflow/
├── AccessFlowApplication.java
├── core/           # Domain entities, JPA repositories, enums, service interfaces
│   ├── api/        # Public — enums and interfaces accessible to other modules
│   └── internal/
│       └── persistence/
│           ├── entity/    # JPA entity classes (suffix: *Entity)
│           └── repo/      # Spring Data JPA repository interfaces
├── proxy/          # SQL proxy engine, JDBC connection management
│   ├── api/
│   └── internal/
├── workflow/       # Review state machine, approval chains
│   ├── api/
│   └── internal/
├── ai/             # AI analyzer strategy + adapters (OpenAI, Anthropic, Ollama, Hugging Face); in-app documentation help assistant (epic #899) in the `internal/help/` sub-package — the one documented departure from the flat-`internal/` layout (`apigov` precedent): corpus bundle loading from the classpath `help-corpus/**` (`HelpCorpusBundle`, fail-soft at boot, 400 `HELP_CORPUS_MISSING` on enable), per-org indexing into the shared `vector_store` under a `corpus=help` + `help_config_id` discriminator with NO `ai_config_id` key (so the AF-336 retriever never sees it — never "fix" `DefaultRagRetriever`'s filter), content-hash `corpusVersion` re-ingestion on startup/config change/`POST /admin/help-agent/reindex` under a per-org distributed lock, the docs-only multi-turn chat runtime (`HelpChatPromptRenderer` owns its own template — never `SystemPromptRenderer`, whose `{{sql}}` guard rejects it; model emits `[n]` indices, server resolves citations, no tools, no data access), `help_chat_sessions`/`help_chat_messages` persistence with `HelpChatRetentionJob`, per-user `HelpChatRateLimiter` on top of `AiRateLimiter`, help tokens counted in the monthly budget, optional off-by-default gh-pages corpus refresh (`HelpCorpusRemoteRefresher`, `ACCESSFLOW_HELP_CORPUS_*`). `AiRateLimiter` and `ChatModelInvoker` are `public` only so the sub-package can reach them. Every `website/**` edit regenerates `help-corpus/` (see "Don't let these drift")
│   ├── api/
│   └── internal/   # + help/ (config service, indexer, retriever, chat runtime, sessions, retention, remote refresh)
├── security/       # JWT config, Spring Security filters, SAML 2.0 SSO
│   ├── api/
│   └── internal/
├── notifications/  # Email, Slack, Webhook dispatchers
│   ├── api/
│   └── internal/
├── realtime/       # The `/ws` WebSocket: pushes other modules' events to signed-in clients, relays collaborative editing (AF-441) and tracks open query pages (#1366); nothing imports it. Its registries are in memory, so a push reaches only the sockets of its own replica; a push about a query, request group, access request or schema change promotion must name its `NetworkZoneSubject`, or it also reaches sessions outside the network zone; after a review decision, who decided and the comment go to the submitter only and everyone else gets a bare refetch trigger; and an event that any publisher sends without a transaction needs `@Async @TransactionalEventListener(fallbackExecution = true)`, because an `@ApplicationModuleListener` is then silently never called. Read docs/05 → "Realtime / WebSocket" and docs/07 → "Network zones (#1423)"
│   └── internal/   # event dispatcher, ws/ (handshake, sessions, collaboration rooms, query watches)
├── audit/          # Audit log service, ApplicationEvent consumers
│   ├── api/
│   └── internal/
├── scheduling/     # Scheduler and `@Async` setup, the Redis lock provider behind `@SchedulerLock`, `api.DistributedLockService` and job monitoring (`/platform/jobs`, #923); the jobs themselves stay in their own modules, and this one imports only `core.api`. Keep the one `@EnableScheduling` here (a second one starts every job even with `accessflow.scheduling.enabled=false`) and the one `LockingTaskExecutorListener` bean (a second one makes every locked job fail). A programmatic lock shares one namespace with `@SchedulerLock`, so give it its own unique name (a job that asks for its own lock again is refused and skips that work); `lockAtMostFor` must exceed the longest run, and `false` from `runLocked` means the action did not run. Read docs/05 → "Scheduled jobs and clustering" and "Job execution monitoring (#923)"
│   ├── api/
│   └── internal/   # lock + async + scheduler setup, run recorder, config, persistence, scheduled (retention), web
├── bootstrap/      # Applies the admin configuration declared under `accessflow.bootstrap.*` at startup (off by default), through the other modules' `api` services and under the `bootstrapReconcile` distributed lock; nothing may import it, so the event `audit` consumes lives in `audit.events`. A resource whose declared spec is unchanged is skipped by fingerprint, so a new spec field must join the fingerprint (or a change to it alone is never applied), but only when it is declared: a null entry changes every stored fingerprint, and the upgrade re-applies the spec over edits made in the UI; publish through `BootstrapStateTracker`, because an event sent outside a transaction loses its audit row. Never delete an undeclared row or reset an existing admin's password. Read docs/05 → "Startup bootstrap"
│   └── internal/   # runner, fingerprint + state tracker, reconcile/, spec/, persistence
├── compliance/     # Compliance reports + signed PDF/CSV exports over query snapshots (AF-459); result-export governance & DLP — export policies, watermarked result exports, RESULT_EXPORTED audit (#626); DEPLOYMENT_METRICS report — one row per pipeline × environment, each from `deploygov.api.DeploymentMetricsService.organizationMetrics`, never re-derived, not datasource-scoped (#986)
│   ├── api/
│   └── internal/
├── dashboard/      # Personalized self-scoped dashboard: summary, query trends, AI-suggestion backlog, weekly digest/export (AF-498)
│   ├── api/
│   ├── events/
│   └── internal/
├── attestation/    # Access recertification: scheduled attestation campaigns over standing grants, certify/revoke worklist, CSV evidence (AF-384)
│   ├── api/
│   ├── events/
│   └── internal/
├── access/         # Time-boxed access requests for a datasource or an API connector (AF-378, AF-567), plus the over-provisioned (#625) and privileged-access (#968) reports. Approval writes the permission row in the same transaction; it refuses to replace a standing direct permission (409), and the restrictions of a replaced time-boxed row must carry over, or an approval would lift them (datasource: denials, masked columns, row and bytes-scanned caps; connector: masked response fields). A connector keeps one row per user, so when a request ends, a row that a newer request holds, or that an admin let last longer than the request, must stay, and any other is removed. What stays is reported (`AccessPermissionOutcome`, `permission_retained` in the response and the audit row) from the row the requester holds now, never from the request's own permission id. It imports `apigov.api` and `audit.api`, so neither may import it; that is why the expiry audit row is written here. Read docs/05 → "JIT time-bound access requests", "Least-privilege intelligence (#625)" and "Privileged-access report (#968)"
│   ├── api/
│   ├── events/
│   └── internal/   # request / review / state services, grant materializer, usage aggregation, config, persistence, scheduled, web
├── lifecycle/      # Retention policies and right-to-erasure requests (AF-499, AF-519). Every path that returns rows to a user must apply this module's masks and soft-delete filter, and every path that changes data its soft-delete filter and rewrite, or pseudonymized values show in the clear and a `DELETE` really deletes; `proxy` cannot import `lifecycle`, so it asks through `core.api.DataLifecycleDirectiveService`. Keep it failing closed: the datasource's organization is checked again before a delete, soft delete is an allow-list of JDBC engines, and a run whose policy is gone or off, or an erasure with no table in scope, ends `FAILED`. Read docs/05 → "Data Lifecycle Manager"
│   ├── api/
│   ├── events/
│   └── internal/   # policy / erasure / directive services, predicate compiler, config, persistence, scheduled, web
├── apigov/         # API Access Governance: govern outbound REST/SOAP/GraphQL/gRPC calls — connectors, schema ingestion, permissions, submit→AI→review→execute pipeline, masking, break-glass, text-to-API (AF-500); connector-level response masking policies + data-classification tags with auto-derived masking & AI-risk bump (schema-field/JSON-path/XML-path/regex matchers — AF-518); read-only decision trace over a pure `ApiDecisionEvaluator` — `POST /admin/api-call-simulations` replays one hypothetical call through the nine stages the live pipeline runs, never contacting the governed API (#967); replay of a terminal request as a new submitter-only submission (`DefaultApiRequestReplayService`, provenance in audit metadata, no column — #886) and a read-time structural JSON/XML diff of two stored masked snapshots (`DefaultApiResponseDiffService` + `ApiResponseStructuralDiffer`, previous run derived at read time, never unmasks or calls upstream — #887); read [`docs/17-api-governance.md`](docs/17-api-governance.md) §8 before touching either; opt-in scheduled schema refresh of URL-sourced schemas into hash-deduplicated `api_schema_revisions` with drift findings from the pure `OperationCatalogDiff` over the import-filtered catalog — the governed catalog changes only on an admin accept, in place on the existing `api_schemas` row (never a new row: `listOperations` reads the newest by `created_at`), a failed fetch is never drift, and grant impact is advisory — plus opt-in scheduled connector health (`ApiConnectorHealthJob` reuses `ApiConnectorProber` and only the prober — never the OAuth2 token fetch; one alert per outage, recovery audited not notified; the status is advisory and no request path reads it) (epic #890); read docs/17 §9 before touching either; per-connector rate limits, cost attribution and monthly call budgets (epic #970) — `ApiConnectorRateLimiter` (one atomic Lua script, enforced in `ApiExecutionService` at execution, never at submission) **fails OPEN** on Redis loss, deliberately unlike `DefaultAiRateLimiter` — do not "fix" it; a throttled request stays `APPROVED` with `throttled_until` and is retried by the existing `ApiRequestRunJob` (no `THROTTLED` status, no new job); `DefaultApiConnectorUsageService` accrues the `api_connector_usage_daily` rollup in the transaction that records the outcome with UTC boundaries from the `Clock`; the budget **never blocks** — it is a routing fact (`budgetExhausted` / `minBudgetUsedPercent`) and a once-a-month notification; read docs/17 §10 before touching any of it; admin CRUD + UI for API routing policies (#1330) — `DefaultApiRoutingPolicyService` behind `/admin/api-routing-policies` (`API_CONNECTOR_MANAGE`, org-scoped, foreign connector → 404-never-403, `PUT` is a full replace under an optimistic `version` → 409 `API_ROUTING_POLICY_CONCURRENT_UPDATE`, controller-side audit `API_ROUTING_POLICY_CREATED/_UPDATED/_DELETED` on resource `api_routing_policy`) validates at write time what `ApiRoutingPolicyEngine` reads leniently: typed conditions via `ApiRoutingConditionCodec` (the six stored camelCase keys, unknown stored keys reported as `unknown_condition_keys`, never preserved), and a `@JsonAnySetter` map on every request record that must stay empty — the app mapper ignores unknown properties, so without it a misspelled condition key becomes a policy that matches every call; never remove it; equal priorities are ordered `created_at`, then `id` (priority is deliberately not unique); read docs/17 §4 → "Routing policies" before touching it; connector auth material (epic #1016 — #1017–#1021) — `client/ApiConnectorSslContextProvider` is the **only** place a connector `SSLContext` is built (per-JVM cache validated by a hash of the stored material, bounded by `accessflow.apigov.mtls-context-ttl`; no cross-replica eviction bus, by design), an `MTLS` connector without usable material **fails closed** everywhere (execution, test connection, health probe, a same-origin schema fetch) and mTLS deliberately never covers the OAuth2 token endpoint, the gRPC TCP probe or an off-origin schema URL — do not "extend" it; every write-only connector secret may be a secret reference, resolved through `core.api.SecretResolutionService.resolveForApiConnector` at each use and **never cached** in `apigov` (audited `API_CONNECTOR_SECRET_RESOLVED` / `_RESOLUTION_FAILED`; one row per referenced value per call is the accepted cost); after the insert, `credentials_rotated_at` is moved only by `ApiConnectorRepository.markCredentialsRotated` (the row has no `@Version`), `ApiConnectorSecretAgeJob` warns once per episode as `API_CONNECTOR_SECRET_STALE` — advisory, no PagerDuty trigger, no request path reads it — and certificate expiry has no notification of its own; read docs/17 §1 before touching any of it; #977 (epic #976) lands storage only for saved call templates, recurring API requests and paginated fetch — `api_call_templates` / `api_call_template_versions`, the #627-shaped recurrence columns on `api_requests` (V222), and `api_operation_pagination` keyed `(connector_id, operation_id)` with `api_connectors.pagination_defaults` as the fallback; never move that config into `api_schemas.parsed_operations`: an upload adds a new row that becomes the catalog and an accepted revision overwrites the column, so it would be lost either way; #978 implements the templates — `DefaultApiCallTemplateService` + `DefaultApiCallTemplateVersioningService` behind `/api-call-templates` (create needs `QUERY_SUBMIT_DML`; another user's `PRIVATE` template is 404, a `TEAM` one is 403 on change, admins included; `PUT` is a full replace; access follows the template's current visibility, never a snapshot's): the unchanged check compares **decoded** JSON because `jsonb` reorders keys, the tag filter is `array_position(…) > 0` and never `IS NOT NULL` (Hibernate wraps it in `coalesce(…, 0)`, which matches every row), an unknown body field such as `variable_overrides` is 400 through the `@JsonAnySetter` map (never remove it), and `ApiRequestCompositionRules` is the one copy of the body-size and catalog checks shared with submission; read docs/17 §4 → "Saved call templates" before touching it; #979 implements recurring API requests — `RecurringApiRequestRunJob` → `ApiRecurringOccurrenceService` (never `@Transactional`: the child row and the moved cursor commit in `ApiRequestStateService.createRecurringOccurrence` before the upstream call, so a crash loses a run and never repeats one); the recheck and submission share `ApiRequestAccessGuard`, it is the only gate per slot (routing is not re-evaluated), a halt is final, only a deterministic failure halts, an unexpected error after the child row exists goes to `ApiExecutionService.failOccurrence` (never leave the child `APPROVED`: no job picks it up), a slot is skipped while an earlier occurrence is still throttled, and it is the one place a used-up budget stops a call; `ApiRequestRunJob` must ask `admitRetry` before retrying a throttled request; `cancel` takes the row lock first; the rule parser is `core.api.RecurrenceRuleService`, shared with `workflow`; a client-sent `submission_reason=RECURRING` is 403; read docs/17 §4 → "Recurring requests" before touching it; #980 implements paginated fetch — `DefaultApiOperationPaginationAdminService` behind `/api-connectors/{id}/operations/pagination?operation_id=` (a query parameter because an id may contain slashes) and `pagination_defaults` on the connector PUT (null = unchanged, `{}` = clear, unknown keys 400 through the `@JsonAnySetter` map — never remove it, a misspelled key would clear the default); the default applies only to a REST catalog read that is sent as a `GET` (`ApiExecutionService.paginationConfig` checks the verb — the operation id is only the submitter's claim); `client/ApiPaginationFollower` holds the rules and never calls upstream itself; each further page takes its own rate-limit slot (break-glass skips it), the merged body never exceeds the response cap and stays valid JSON, `units` and `cost_micros` count merged pages; every stop reason but `END` sets `response_truncated` — never report a partial list as complete; a `Link` target must keep the base URL's origin and stay below its path; `ApiRequestRunJob` stops starting requests before its batch lock could lapse; `ApiResponseMasker.mask(…, itemsPath)` rewrites dot-path masks for lifted items — dropping that argument stores raw values; read docs/17 §4 → "Paginated fetch" before touching it; every run claims its request first — `ApiExecutionRecorder.claim` stamps `api_requests.execution_started_at` (V224) in its own committed transaction before the first upstream call, so a second execute is 409 `API_REQUEST_EXECUTION_IN_PROGRESS`; `ApiExecutionService.execute` is never `@Transactional` (no DB connection is held during the call), the column is the only claim — never add a Redis lock, the connector limiter fails open on Redis loss — and `StrandedApiExecutionJob` ends a dead run `FAILED` by age and never re-sends it; read docs/17 §4 → "One run per request" before touching it; a request that names an `operation_id` must *be* that operation — `ApiOperationMatcher` (REST verb + path template, the single GraphQL operation and its root field via `GraphQlDocumentInspector`, the SOAP body element) is asked by `ApiRequestAccessGuard.requireSendsWhatItNames` at submission and again in `ApiExecutionService.executeCall` after variable substitution; read/write, `allowed_operations` and the routing conditions all read that claim, so never relax a rule to cure a false refusal (a caller can submit free-form), REST reads are the safe-list `GET`/`HEAD`/`OPTIONS` and never a deny-list of mutating verbs, and a free-form call is refused under a non-empty `allowed_operations`; read docs/17 §4 step 2 before touching it; the same rules hold wherever a call is stored — a request-group API member goes through `api.ApiCallAccessPolicy` when the draft is saved and again when the group is submitted (never classify a member by its verb alone), and the recurring recheck asks `ApiRequestAccessGuard.sendsWhatItNames` and halts the series with `OPERATION_MISMATCH` rather than leaving every tick to end `FAILED`; on a connector with a schema, a call that names no catalog operation always goes to review — `ApiDecisionEvaluator` does not apply an `AUTO_APPROVE` match to it, and neither the require-review flags nor a plan that waives approval approves it (a connector with no schema is unaffected); `ApiExecutionRecorder.claim` ends a request `FAILED` without a call when the connector or the submitter's account is no longer active, before the rate-limit slot is taken; `GET /api-connectors/{id}/schemas` needs the same active permission as the operations list and returns `source_url` / `last_refresh_error` only to `API_CONNECTOR_MANAGE` holders (the URL may carry a token and the error quotes it); response masking — `ApiMaskingFieldRefValidator` refuses a `JSON_PATH` / `SCHEMA_FIELD` reference that is not a dot-path of field names (`$.a.b` or `a[0].b` would save and then match nothing), `ApiResponseMasker` evaluates each `XML_PATH` on the body as parsed and on the `XmlLocalNameView` local-name copy and masks what either selects (parsing stays namespace-unaware: a namespace-aware parse stops matching default-namespace elements), `GraphQlAliasGuard` refuses, before the call goes out, an alias on a field named in a dot-path mask and any document it cannot read, a `206` or `multipart/byteranges` answer is redacted whole while any mask applies to the caller, as is a body that is neither JSON nor XML while a structural mask does (the submitter picks the format — never pass such a body through), and the audit row lists only the policies that changed the body; connector secrets — `DefaultApiConnectorAdminService` refuses (422 `API_CONNECTOR_SECRET_REQUIRED`) an update that moves the origin of `base_url` or `oauth2_token_uri` unless it replaces or clears every stored secret sent there, and `ApiConnectorDefaultHeaders` refuses well-known credential header names (422 `API_CONNECTOR_HEADER_NOT_ALLOWED`) because default headers are stored unencrypted and shown, values included, to everyone who can use the connector; read docs/17 §1, §4 and §5 before touching any of these
│   ├── api/
│   ├── events/
│   └── internal/   # persistence, client (per-protocol exec + auth + prober), schema (parsers), routing, scheduled, web
├── deploygov/      # Deployment approval governance (epic AF-682): gate CI/CD deployments behind approval workflows. #684 landed the persistence foundation — pipelines/environments/freeze windows/requests/decisions/routing/grants (reusing query_status, submission_reason, decision, api_routing_action) + DEPLOYMENT_PIPELINE_MANAGE / DEPLOYMENT_REVIEW permissions; #688 adds the admin surface — pipeline/environment/permission/freeze-window CRUD services + controllers, the effective-permission resolver (most-permissive union of direct + unexpired group grants), and the fail-closed FreezeWindowEvaluator; #691 adds the submission half — the API-key-authenticated trigger endpoint (idempotent on the CI run), `ai.api.DeploymentAnalyzer` + the deploygov-side analysis listener, the typed-conditions DeploymentRoutingPolicyEngine with admin CRUD, and the transition-validating DeploymentRequestStateService; #692 adds the human half — the review decision endpoints (`/api/v1/deployment-reviews`, single-stage, idempotent, self-approval → 409, plan-approver eligibility without delegation), deployment break-glass (can_break_glass grant AND environment allow_break_glass, no admin bypass; force-approve, freeze bypass audited via DEPLOYMENT_BREAK_GLASS_EXECUTED, mandatory retro-review in break_glass_events via the synchronous workflow listener), and the plan-driven DeploymentTimeoutJob (`accessflow.deploygov.timeout-check`); #693 adds the machine contract — the fail-closed gate (`GET /api/v1/deployment-gate`, one pure releasable function: APPROVED, no active freeze window (HOLD or REJECT; break-glass exempt), scheduled_for passed; any error → not releasable; 404-never-403 visibility), confirm-execution (`APPROVED → EXECUTED`, releasable-gated, audited DEPLOYMENT_EXECUTED trigger=pipeline), idempotent outcome reporting (conflict → 409 DEPLOYMENT_OUTCOME_CONFLICT; FAILED flips EXECUTED → FAILED; ROLLED_BACK on a require_review environment opens a deployment_rollback_reviews follow-up the submitter can never acknowledge), and the notify-only ScheduledDeploymentReleaseJob (`accessflow.deploygov.release-check`, one-shot DeploymentReleasableEvent via release_notified_at); #694 adds the CI wrappers — the `.github/actions/deployment-gate` + `deployment-outcome` composite actions, the `.accessflow_deployment_gate`/`_outcome` GitLab hidden jobs (`ci-templates/gitlab/accessflow-deployment.gitlab-ci.yml`), the Azure step template (`ci-templates/azure/`), and the generic curl walkthrough — all submit-idempotently-by-run-id → poll-gate → confirm → report-outcome, fail-closed (gate 404 or any non-retryable error fails the job), pipeline identified by UUID (a trigger-only key cannot resolve names), offline-tested via the fake-curl harness in `.github/actions/tests/`; #695 adds the human fan-out — five `DEPLOYMENT_*` NotificationEventType values (submitted-on-PENDING_REVIEW → eligible reviewers, approved/rejected → submitter, outcome-failed → the granting approvers, break-glass → all admins + PagerDuty via the existing BREAK_GLASS trigger), `notifications/internal/DeploymentNotificationListener` + `deploygov/api/DeploymentNotificationLookupService`, `user_notifications.deployment_request_id` (V155), audit actions for every remaining transition (SUBMITTED/APPROVED/REJECTED/TIMED_OUT/CANCELLED + DEPLOYMENT_BREAK_GLASS_REVIEWED; system rows carry null actor + `trigger=routing|freeze|timeout|environment_policy`), and no ticketing (queries never ticket on submission either; admin-CRUD audit moved to a follow-up); #696 adds the web UI — `/deployments`, `/deployments/:id`, `/deployment-reviews` (with the rollback worklist; since #772 both are tabs of the unified `/reviews` hub — `?tab=deployments|rollbacks` — and the old URL redirects), `/admin/deployment-pipelines` and its settings tabs (environments, permissions, freeze windows, routing policies, CI snippet panel), all `t()`-keyed under `deploygov.*`; #697 is the docs/website sweep and adds [`docs/18-deployment-governance.md`](docs/18-deployment-governance.md) — read that chapter before touching the module; #741 adds multi-environment version tracking — free-form `tags` on deployment_environments (≤10, ≤32 chars, the query_templates.tags precedent) and the one-row-per-environment `deployment_environment_versions` read model maintained by the module-private DeploymentVersionTrackerService inside the EXECUTED/outcome transactions (shift-on-execute, single-level revert on FAILED/ROLLED_BACK for the current request, non-current outcomes no-op; never feeds gate/approval/routing; UI follows in #743); #742 adds the read-only version inventory & drift API — `deploygov/api/DeploymentVersionInventoryService` behind three endpoints (per-pipeline matrix, org-wide filterable matrix, per-environment history straight from deployment_requests), drift computed at read time only (no job, no notifications, no semver — plain string inequality vs the pipeline's newest successful deploy over the UNFILTERED row set), timed by `deployment_requests.executed_at` (V157, stamped at the state-service EXECUTED chokepoint); per-pipeline visibility = MANAGE/REVIEW/QUERY_ADMIN/effective can_trigger failing 404-never-403, org-wide matrix functional-permission-only; #967 adds the decision trace — a pure `DeploymentDecisionEvaluator` split out of the review state machine, and `POST /admin/deployment-simulations`, which walks the trigger grant, freeze window, routing, environment policy, approvers, schedule and the gate's own `releasable` function at an optional hypothetical instant `at`; #877 (epic #870, schema change sets) makes environments schema-promotion targets — nullable `deployment_environments.datasource_id` (bare UUID, no FK, validated via `core.api.DatasourceAdminService.getForAdmin` → the existing `404 DATASOURCE_NOT_FOUND`; `clearDatasource` unbinds) and a **real ladder**: V177 backfills `sort_order` to distinct contiguous values per pipeline and adds `UNIQUE (pipeline_id, sort_order)`; the service appends an omitted position at `max+1`, pre-checks an explicit duplicate and translates the raced unique violation to `409 DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT` (never default `sort_order` to `0` again — a "lower-ordered environments applied" gate over all-zero rows evaluates the empty set and fails open); two narrow api lookups — `DeploymentEnvironmentLookupService` (ladder + one-by-id, not org-scoped: resolve the pipeline first) and `DeploymentFreezeLookupService` (pure delegation to the package-private `FreezeWindowEvaluator`, preserving fail-closed `HOLD` / most-specific / `REJECT`-beats-`HOLD`) — exist so `schemachange` never imports `deploygov.internal`; #992 adds ticket-driven decisions — `api.DeploymentExternalDecisionService` (system-attributed: no decision row, null actor, `trigger=ticket`, `false` on a lost race) reached only through `workflow.api.ExternalDecisionService.applyDeploymentTicketDecision`, because `workflow → deploygov` already exists and the reverse is a cycle; the inbound webhook stamps `deployment_tickets.decision` on every verified callback and decides only with `bidirectional_sync`; #993 makes the ticket a control — a fourth conjunct of the gate's pure `releasable` function on `change_ticket_required` environments, read from `deployment_tickets` rows only (≥ 1 `APPROVED`, none `REJECTED`; no row, unresolved rows or a lookup error → not releasable, so a flagged environment with no ticketing channel carrying the trigger never releases), skipped for break-glass and audited on `DEPLOYMENT_EXECUTED` as `change_ticket_key` / `change_ticket_bypassed=break_glass`; an `APPROVED` stamp is sticky in `DefaultDeploymentTicketService.updateStatus` (an unmapped later status keeps it, only a `REJECTED` mapping overrides it — never revert to "null always replaces", or a change moving to *Implement* closes an opened gate); the decision trace always answers not releasable there (a hypothetical request has no ticket); #984 (epic #983) adds the read-time DORA metrics — `api.DeploymentMetricsService` behind `GET /deployment-pipelines/{id}/metrics` (inventory visibility: 404-never-403, `can_trigger` included, via the shared package-private `DeploymentPipelineVisibility`) and the functional-permission-only `GET /deployment-metrics`, native SQL in `persistence/repo/DeploymentMetricsRepositoryImpl` (explicit enum casts, UTC day buckets via `AT TIME ZONE 'UTC'` — never a bare `date_trunc`, which buckets in the session zone), no metrics table or job; V203 adds `deployment_requests.review_started_at`, stamped at the `DeploymentRequestStateService` chokepoint on entry to `PENDING_REVIEW`, deliberately not backfilled; #985 adds idle-review escalation — `DeploymentReviewEscalationJob` (`accessflow.deploygov.escalation-poll-interval`) stamps V204's `escalated_at` / `last_nudged_at` via `markEscalated` / `markNudged` (row-locked, system audit `DEPLOYMENT_REVIEW_ESCALATED/_NUDGED`, `trigger=escalation|nudge`), notify-only, reusing `REVIEW_ESCALATED` / `REVIEW_NUDGE` (no new `NotificationEventType`) with explicit `deploymentRecipients` cases — undecided eligible reviewers, plus active admins on escalation, never the submitter (the switch's `default` is the submitter); deployment contexts fan out org-wide and never email those two query-shaped templates; `internal/config/DeploygovProperties` is the module's one properties record (one constructor); #986 exports the same numbers as the signed `DEPLOYMENT_METRICS` compliance report (owned by `compliance`, which calls `organizationMetrics` and never re-derives — `deploygov` never imports `compliance`); #987 adds the UI — `/deployment-metrics` (tiles, daily chart, per-environment breakdown via `GET /deployment-metrics/environments`), the pipeline settings *Metrics* tab, the unguarded `/deployment-metrics/:pipelineId` route for `can_trigger` holders, and the auditor page's *Deployment metrics (DORA)* tab; #988 is the docs/website sweep — read [`docs/18-deployment-governance.md`](docs/18-deployment-governance.md) §10a before touching the metrics; #1361 names the approvers on the detail read — every decision carries a nested `reviewer` with the role held when deciding (`reviewer_role_name`, #1368 — the *current* role only for an older row) (the flat `reviewer_email` / `reviewer_display_name` stay, the gate shares the record), and `GET /deployment-requests/{id}` alone carries `review_progress` while `PENDING_REVIEW`, built by the package-private `DeploymentReviewProgressService` at rule level (a role is never expanded into members) against the plan `DefaultDeploymentReviewService.resolvePlanId` picks; advisory display data — it never decides eligibility; #1030 (epic #1029, linked deployment changes) lands storage only — the `deployment_request_queries` link table (V210; cascade FK to `deployment_requests`, bare `query_request_id` / `organization_id`, unique per pair and per `sequence_order`) with `api.DeploymentLinkedQueryView` and an always-empty `linked_queries` on every response; the table never stores a query's status or SQL — later parts read them live through `core.api.QueryRequestLookupService`, because a denormalised status would make the gate lie; #1031 has the trigger write it — optional ordered `query_request_ids` (≤ 50, distinct), validated in list order **after** the trigger grant and **after** the replay lookup (a replay never re-validates; it compares the stored set with the submitted one order-insensitively → 409 `DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH`, also on the unique-index race branch): missing / foreign-org / not visible (submitter, else `QUERY_VIEW_ALL` — the `workflow.api.QueryReadAccessService` rule, never `QUERY_REVIEW`, whose distinct 422 reasons would leak an unreadable query's type/status/datasource — carried as `SubmitDeploymentRequestCommand.canViewAllQueries`) is one indistinguishable 404 `DEPLOYMENT_LINKED_QUERY_NOT_FOUND`, never 403; `SELECT` / `OTHER`, a `CANCELLED`/`REJECTED`/`TIMED_OUT`/`FAILED` query, an unbound environment and a datasource other than the environment's are 422 `DEPLOYMENT_LINKED_QUERY_INVALID` with a `reason`; `sequence_order` is the 0-based list position; the links commit **inside `DeploymentRequestInserter`'s `REQUIRES_NEW` boundary with the request row** (never in the caller's transaction — a racing or retried replay would read the row without its links and answer a false 409); break-glass deploys may carry links and never force-approve them; single-request views read each link live (a deleted query keeps a null-status entry), the list stays `[]`; #1032 makes the links count — the gate's pure `releasable` gains a fifth conjunct `linkedQueriesReady` (every link `APPROVED`/`EXECUTED`, read live inside `evaluate`'s fail-closed try; break-glass never skips it), the gate view/response carry `linked_queries_ready` + `linked_queries`, and the simulator reports a `LINKED_QUERIES` step as `SKIP`; `confirmExecution` is deliberately **not** `@Transactional` — the writes live in the package-private `DeploymentExecutionRecorder` (short row-locked transactions), and with `execute_linked_queries=true` the still-`APPROVED` links run in `sequence_order` between them under a `deploymentConfirm:<id>` `DistributedLockService` lock (`accessflow.deploygov.confirm-lock-ttl`; not acquired → 409 `DEPLOYMENT_CONFIRMATION_IN_PROGRESS`) through `core.api.LinkedQueryExecutionService`, which `workflow` implements over `DefaultQueryLifecycleService.executeLinked` → `doExecute` (submitter as actor, `trigger=linked_query`) — never inject `workflow` into `deploygov`, the arrow already points the other way; releasability is re-checked before every link and before the write; a link that comes back still `APPROVED` (deferred, recurring, claimed elsewhere) is a retryable 409 `DEPLOYMENT_NOT_RELEASABLE` that changes nothing — never turn it into a terminal `FAILED`; a link that ran and did not end `EXECUTED` fails the deployment with a null-actor `DEPLOYMENT_LINKED_QUERY_FAILED` row and 409 `DEPLOYMENT_LINKED_QUERY_FAILED` (only when the recorder actually moved the row — otherwise 409 `DEPLOYMENT_REQUEST_INVALID_STATE`), later links untouched, no rollback; #1033 feeds the links to the analyzer — `DeploymentAnalysisListener` renders a *Linked database changes* prompt section (SQL, status, the query's own prior AI verdict, 8 000 chars per statement / 24 000 per section) read live through `core.api` in its own transaction, passed to `ai` as plain text (`ai` never learns what a link is); #1034 has every gate wrapper accept the ids (`query-request-ids` / `AF_QUERY_REQUEST_IDS` / `queryRequestIds`) and the opt-in `execute-linked-queries` flag, fail closed when the request is `EXECUTED` but a link is not, and gives `run-query` `execute: "false"` (stop at `APPROVED`) — `ci-templates/examples/github-migrations-workflow.yml` is the recipe; #1035 adds the UI — the *Linked changes* card on `/deployments/:id` and the *Ships in deployment* callout on the query page, read through the `query_request_id` filter on `GET /deployment-requests` (no existence oracle: the query is never looked up), display only; #1036 is the docs sweep — read [`docs/18-deployment-governance.md`](docs/18-deployment-governance.md) §8b before touching linked changes; #1331 adds pipeline-pushed verification samples — `POST /deployment-requests/{id}/verification-samples` behind `api.DeploymentVerificationSampleService` (`internal/verification/DefaultDeploymentVerificationSampleService`, the shared `DeploymentRequestActorGuard` actor rule of confirm/outcome), accepted only while `verification_status = RUNNING` (409 `DEPLOYMENT_VERIFICATION_NOT_RUNNING`), idempotent on `step_key` (V215: `deployment_verifications.source` JOB/PIPELINE + `step_key`, partial unique index; a replay is answered **before** the window check so the retry of the breaching sample still succeeds; the opposite result → 409 `DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT`); failed samples are counted **per source** — every failed `PIPELINE` row toward one `pipeline` pseudo-check against the config's optional `pipelineFailureThreshold` (fallback `failureThreshold`), `JOB` rows per check name — never drop the `source` from either count, or a pipeline can fail a scheduled check by pushing samples under its name; a pushed failure reaching the threshold calls `markVerificationFailed` at once (`trigger=pipeline_sample`, actor = the caller — the one non-system `DEPLOYMENT_VERIFICATION_FAILED` row), a pushed pass never ends the window early, a push never touches `last_verified_at`, a request holds at most 500 pushed samples (409 `DEPLOYMENT_VERIFICATION_SAMPLE_LIMIT`), and `markVerificationFailed` flushes the `FAILED` flip **before** its audit write — keep that order, a push waiting on the row lock must never read `RUNNING` after a breach
│   ├── api/
│   ├── events/
│   └── internal/   # persistence, services, resolver/evaluator, scheduled, web
├── requestgroups/  # Request chaining & grouping: bundle ordered query + API-call members into one grouped request — aggregated AI/review/approval (union of approvers, satisfy every plan), ordered executor with NO distributed rollback (AF-501); #1362 puts the review timeline on the detail read — `RequestGroupService.getDetail` (behind `GET /request-groups/{id}` only; `get` keeps the submitter-or-admin rule and no decisions, because `schemachange` calls it) returns every decision with a nested `reviewer` (the role held when deciding — `reviewer_role_name`, #1368; the *current* role only for an older row) / `on_behalf_of` (always the *current* role) and, while `PENDING_REVIEW`, `review_progress` from the package-private `GroupReviewProgressService` — rule level over every member plan (`GroupReviewPlanResolver.memberPlans`, rules of any stage, datasource reviewer assignments not listed), advisory display data that never decides eligibility; `getDetail` is also readable by anyone with a decision row on the group and, while pending, anyone `DefaultGroupReviewService.canReview` accepts — the decision guard's own predicate, never a looser one; an `API_CALL` member brings its connector's own review settings into the group through `apigov.api.ApiCallAccessPolicy.reviewNeed` — the require-review flag for its kind of call when the connector has no plan, and "a call naming no catalog operation is always reviewed" even under a plan that waives approval — so never go back to reading only `reviewPlanId` in `GroupReviewPlanResolver`: a group of API calls on a plan-less connector would be auto-approved whatever the flags say
│   ├── api/
│   ├── events/
│   └── internal/   # persistence, scheduled (run + timeout jobs), web
├── discovery/      # Automated sensitive-data discovery (AF-623): DiscoveryScanJob samples column data via the engine sampling path, regex+checksum detectors (email, PAN+Luhn, SSN, IBAN, phone) + optional fail-safe AI pass propose classification tags an admin confirms (AF-447 derivation) or dismisses; a post-scan sweep retires findings the scan stops proposing as STALE, only for tables it actually sampled (#659)
│   ├── api/
│   └── internal/   # config, persistence, detect (pure detectors), scheduled, web
├── sqlreview/      # Deterministic SQL review rules with per-environment severity (epic #860). #861 lands the persistence foundation only — PG enums datasource_environment + sql_review_severity (OFF/WARN/BLOCK), the nullable datasources.environment column, sql_review_rulesets (one per environment per org + at most one org default, two partial unique indexes) / sql_review_rule_configs / query_sql_review_findings, the api contracts (SqlReviewService, SqlReviewRulesetService — unimplemented until #862/#863) and the SQL_REVIEW_MANAGE permission (WORKFLOW_ADMIN, ADMIN-only, seeded by V171). Cross-module refs are bare UUIDs. BLOCK never rejects — it only suppresses auto-approval (#864). #862 adds the engine — `internal/rules/SqlRule` (internal, not api: rules import JSqlParser) with fourteen AST-only built-ins in `SqlRuleCatalog` (eighteen since #1079, which adds the structured-DDL rules on JSqlParser 5.4 and `SqlRule.appliesTo(DbType)` — the evaluator skips a rule for an engine it does not apply to, as if `OFF`; `create_index_without_concurrently` is PostgreSQL-only), the pure `SqlReviewEvaluator` (OFF skipped, a throwing rule skipped per statement, findings ordered statement → line → rule id), `DefaultSqlReviewService` (explicit relational allow-list → `applicable:false` for every plugin DbType before parsing; datasource environment ruleset → org default → none; a disabled bound ruleset = no rules, no fall-through; unconfigured rules run at their built-in default severity), `SqlRuleParamsCodec` (`params` JSONB = object of string arrays) and the write-time `SqlRuleParamsValidator` for #863; 42 `sqlreview.rule.<id>.{name,description,message}` keys in every messages file; envelope members carry null line numbers. #863 adds the REST surface — `/admin/sql-review-rulesets` CRUD (`SQL_REVIEW_MANAGE`; pre-checked 409 `SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` / `_DEFAULT_CONFLICT` with the raced unique violation translated to the same, 422 `SQL_REVIEW_RULESET_INVALID` for unknown/duplicate rule ids or bad params, controller-side audit `SQL_REVIEW_RULESET_CREATED/_UPDATED/_DELETED`, PUT total at the web layer), `GET /sql-review/rules` (localized catalog, `SQL_REVIEW_MANAGE`) and the read-only `POST /sql-review/evaluate` (any user; `evaluateForUser` resolves the datasource `isAdmin ? getForAdmin : getForUser` like dry-run → 404-never-403; renders messages through `sqlreview.api.SqlReviewFindingRenderer`; no persistence, no audit row). #864 adds the enforcement — `sqlreview.api.SqlReviewFindingService` (`DefaultSqlReviewFindingService`, read-write; `recordForQuery` / `recordForGroupItem` replace the owner's `query_sql_review_findings` rows wholesale, V172 widens the table to request-group members with a `num_nonnulls = 1` CHECK) called synchronously at the three submission chokepoints (`DefaultQuerySubmissionService.submit`, `DefaultBreakGlassService.breakGlassExecute` — records, never gates — and `DefaultRequestGroupService.submit` per QUERY member); the guard lives in `workflow.internal.QueryDecisionEvaluator` as an explicit `blockingRuleIds` input (the state machine reads persisted findings at all three entry points, the access simulator evaluates live) — a `BLOCK` turns routing AUTO_APPROVE into `ROUTING_AUTO_APPROVE_SUPPRESSED` (policy still recorded, query to review), declines a covering grant, and holds the plan's own approvals; AUTO_REJECT untouched; new `SQL_REVIEW` trace step; one `SQL_REVIEW_BLOCKED` audit row (null actor, `trigger=sql_review`) only when the guard changed the outcome, also for a group whose member BLOCK forced review in `GroupAiAnalysisListener`; reviewer surfaces `sql_review_findings` (query detail, break-glass, group item) and `sql_review_blocking_count` (review queue), rendered per locale; no new NotificationEventType. #865 adds the web UI — live editor lint (`@codemirror/lint` diagnostics + findings strip, debounced `POST /sql-review/evaluate`, Submit never disabled by a BLOCK), the `/admin/sql-review` rulesets page (catalog-driven severity table, sparse rule rows), the datasource `environment` select, and the reviewer surfaces (`sql_review_findings` card on query detail, `sql_review_blocking_count` pill on the review queue). #866 is the docs/website sweep and adds [`docs/19-sql-review.md`](docs/19-sql-review.md) — read that chapter, then `docs/05-backend.md` → "Deterministic SQL review rules", before touching a rule. #1009 (epic #1008) adds organization-defined custom rules — `sql_review_custom_rules` (V201, `rule_id` CHECK `custom_<slug>`), the JDK-only `api.SqlRuleCondition` tree (a *peer* of `workflow.api.ConditionNode`, never a reuse — that would be a module cycle), `internal/rules/condition/` (codec, validator, evaluator with no `default`, `SafeRegex` step budget, `CustomSqlRule`), `StatementFacts` memoised on `SqlRuleContext.facts()` over helpers shared with the built-ins (`WhereClauses`, `CartesianJoins`, `LeadingWildcards`), and `internal.SqlRuleSource` — built-ins + the org's enabled custom rules, cached per org (evicted on `events.SqlReviewCustomRuleChangedEvent` after commit, else `accessflow.sqlreview.custom-rule-cache-ttl`) — which evaluation, the catalog endpoint and the params validator read instead of `SqlRuleCatalog`; the renderer returns a `custom_` finding's snapshotted `args.message` verbatim. `SqlRuleConditionEvaluator` is three-valued: for a statement that reaches data it does not name (`SqlParseResult.reachesUnnamedData` — a function that runs SQL text) a `referenced_table` / `referenced_column` leaf no name matched is *unknown*, and a rule fires unless its condition is certainly false — never turn it back into a boolean walk, under which a rule on `payroll.*` misses `query_to_xml('select * from payroll.salaries', …)`. #1010 adds the admin surface — `api.SqlReviewCustomRuleService` / `DefaultSqlReviewCustomRuleService` behind `/admin/sql-review-rules` (`SQL_REVIEW_MANAGE`; ≤ 50 rules per org, `rule_id` immutable → 422, duplicate → 409 `SQL_REVIEW_RULE_CONFLICT` incl. the raced unique violation, delete also removes the rule's `sql_review_rule_configs` rows, every write publishes `SqlReviewCustomRuleChangedEvent`), the side-effect-free `POST /admin/sql-review-rules/test` (transient `CustomSqlRule` through the pure evaluator — no repository, event or audit), controller-side audit `SQL_REVIEW_RULE_CREATED/_UPDATED/_DELETED` (resource `sql_review_rule`), and the `accessflow_sql_review_rule` Terraform resource. #1011 adds the UI — the **Custom rules** tab of `/admin/sql-review` (`?tab=rules`, `SqlReviewCustomRulesTab` + `SqlReviewCustomRuleDrawer`), built on the shared `components/conditions/ConditionTreeEditor` that routing policies also use (operands in `pages/admin/sqlRuleOperands.ts`); the builder edits a single-level ALL/ANY list, so a deeper API/Terraform-authored tree is flagged and replaced on save; the drawer's *Test against SQL* panel calls the test endpoint. #1012 is the docs/website sweep — read [`docs/19-sql-review.md`](docs/19-sql-review.md) → "Custom rules" before touching a custom rule
│   ├── api/
│   └── internal/   # rules/ (SPI + catalog), evaluator, services, renderer, params codec/validator, persistence, web
├── schemachange/   # Governed DDL change sets (epic #870): author once, promote along a `deploygov` pipeline's environment ladder as ordered `requestgroups` groups, and a scheduled schema-drift job. #878 lands the persistence foundation — V178 creates the pg enums `schema_change_set_status` / `schema_change_promotion_status` / `schema_drift_baseline` / `schema_drift_finding_kind` / `schema_drift_finding_status` and the `schema_change_sets` → `schema_change_set_statements` / `schema_change_set_promotions` and `schema_drift_scans` → `schema_drift_findings` tables (intra-module `ON DELETE CASCADE`; every cross-module ref — org, pipeline, environment, datasource, request group, user — is a bare UUID with no FK, the `deploygov` convention); a partial unique index keeps at most one non-terminal (`PENDING`/`IN_REVIEW`/`APPROVED`) promotion per `(change_set_id, environment_id)` and `SchemaChangePromotionStatus.isTerminal()` is its one code-side mirror; `statements_checksum` is `CHAR(64)` (SHA-256 hex) mapped with `@JdbcTypeCode(SqlTypes.CHAR)` — a plain `String` fails `ddl-auto=validate` against `bpchar`; the `SCHEMA_CHANGE_MANAGE` permission (WORKFLOW_ADMIN, ADMIN-only, seeded by V179). #879 adds the authoring half — `DefaultSchemaChangeSetService` behind `/api/v1/schema-change-sets` (`SCHEMA_CHANGE_MANAGE`; org-scoped, a foreign change set or pipeline reads 404-never-403; `(organizationId, changeSetId)` parameter order) and the validation gate `SchemaChangeStatementGate`: targets = every environment of the pipeline that binds a datasource (all rungs, not just the entry rung; none + statements → 409 `SCHEMA_CHANGE_SET_NO_TARGET_DATASOURCE`), JDK-only envelope / multi-statement pre-checks (`SchemaChangeStatementScanner` — proxy's marker scanner is module-private), `proxy.api.QueryParser` per distinct target `DbType`, **gate rule (a): refuse `SELECT`/`INSERT`/`UPDATE`/`DELETE`, admit `DDL` and `OTHER`** (a strict `== DDL` gate would refuse `GRANT` / `COMMENT ON`; the cost — `MERGE`/`CALL`/unrecognised text pass authoring — is documented in `docs/20-schema-change-governance.md`; never "tighten" it silently), then `sqlreview.api.SqlReviewService.evaluate` per target datasource — a `BLOCK` **refuses the save** (422 with `findings`; the one place BLOCK rejects, because a set being saved has no reviewer to escalate to), `WARN`s ride on the write view's `reviewWarnings` and are never persisted. Statements are stored normalised (trim, one trailing `;` off) and `statements_checksum` = SHA-256 hex over them joined by `\n` (null when empty) so #880 recomputes the same value. Freeze: statements and delete are refused (409 `SCHEMA_CHANGE_SET_FROZEN`) while any promotion is not `FAILED`/`CANCELLED`; `ARCHIVED` refuses statement edits; `PUT /{id}` may only move `status` to `ARCHIVED` (`ACTIVE` belongs to #880, no un-archive). Cap `accessflow.schemachange.max-statements` (50) is service-enforced (a `@Size` cannot read a property). Locale is resolved web-side through `SqlReviewFindingRenderer` + `LocaleContextHolder` (controller and `SchemaChangeExceptionHandler`); the service is locale-free. The listing is a criteria `Specification` — never a JPQL `(:status is null or …)` against the PG enum. #880 adds the promotion half — `DefaultSchemaChangePromotionService` behind `POST /schema-change-sets/{id}/promotions` (202), `GET /schema-change-sets/{id}/promotions`, `GET /schema-change-promotions/{id}` and `POST /schema-change-promotions/{id}/cancel` (204): twelve fail-closed checks in a **fixed, test-pinned order** — set 404 → archived → empty → environment on this pipeline (404 via `findEnvironment`) → bound datasource (422) → datasource still exists (409) → **`can_ddl` on the target for the promoter, no admin exemption** (403, via `core.api.DatasourceUserPermissionLookupService.findFor`) → distinct `sort_order` (409; asserted even though V177 made it unique, because over an all-equal column the ladder gate evaluates the empty set and fails open) → **the ladder gate** (every lower rung *that binds a datasource* needs an `APPLIED` promotion of this set; unbound rungs skipped) → freeze (any window refuses, `HOLD` included — an unevaluable window degrades to `HOLD`) → **review enforceability** (422 when the environment requires review but the target datasource's plan does not require human approval — `GroupReviewPlanResolver` reads the datasource plan only, so a plan-less datasource would auto-approve) → open-promotion conflict (pre-check + the raced `uq_schema_change_set_promotions_open` violation translated to the same 409). The row is flushed **before** `createDraft` so a lost race never orphans a group; the group is one `QUERY` member per statement in authored order (`RequestGroupItemInput.sequenceOrder` is ignored downstream), `continueOnError=false`, created and submitted with **`admin=true` deliberately** — `DefaultRequestGroupService.validatePermission` exempts `QUERY_ADMIN` and would demand `can_write` for an `OTHER` statement, so schemachange owns the authorization decision; never "fix" this to `admin=false`. Submitted with **`scheduledFor = clock.instant()`** so the existing `ScheduledGroupRunJob` is the durable execution trigger (approval alone never executes a group; an event-driven `execute` would be lost on a crash — there is no event-publication registry). Cost: an `APPROVED` promotion is no longer cancellable. `SchemaChangePromotionStatusListener` projects `requestgroups.events.RequestGroupStatusChangedEvent` (`PENDING_REVIEW→IN_REVIEW`, `EXECUTED→APPLIED`, `PARTIALLY_EXECUTED→PARTIALLY_APPLIED`, `REJECTED`/`TIMED_OUT`/`CANCELLED→CANCELLED`; others ignored) as `@Async @Transactional(REQUIRES_NEW) @TransactionalEventListener(AFTER_COMMIT, fallbackExecution=true)` — **not** `@ApplicationModuleListener`, because `GroupExecutionService` publishes the execution transitions with no transaction and a plain after-commit listener would strand the promotion at `APPROVED`; monotonic (terminal is final) under `findByRequestGroupIdForUpdate`, since events reorder. On `APPLIED` it stores the `introspectSchemaForSystem` snapshot (`PROMOTION_SNAPSHOT` baseline for #881; a failure keeps the transition and leaves the snapshot null). Audit: `SCHEMA_CHANGE_PROMOTION_SUBMITTED`/`_CANCELLED` carry the actor, `_APPLIED`/`_PARTIALLY_APPLIED`/`_FAILED` are null-actor rows with `trigger=request_group`; no migration (`VARCHAR(100)`). Read `docs/20-schema-change-governance.md` before touching the gate or the promotion path. #881 adds the **drift half**: `schema_drift_configs` (V180) is an opt-in row per pipeline that `SchemaDriftJob` *drains* — `deploygov` exposes no cross-organization pipeline or environment listing, so an opt-in row is the only thing that makes a scheduled scan discoverable, and `enabled` defaults FALSE because drift opens connections to customer databases on a timer (the `discovery_scan_config` precedent). Applicability is an **allow-list** of catalog-backed `DbType`s on `SchemaDriftScanService` — never `QueryEngineCatalog.isEngineManaged` (Cassandra, Elasticsearch, Snowflake, BigQuery and Databricks are engine-managed *and* catalog-backed), and five engines sample, not the two V178's comment names (MongoDB, Redis, Couchbase, DynamoDB, Neo4j — `docs/03-data-model.md` is the authority). `@SchedulerLock(name="schemaDriftJob")` guards the tick and a `schemaDriftScan:<envId>` lock guards each environment; the manual path **commits** its scan row via `SchemaDriftScanStore.open` (REQUIRES_NEW) before handing off, since `runLockedAsync` starts the executor immediately, and its in-flight 409 pre-check is bounded by the lock ceiling so a dead replica's orphan row does not block an environment forever (404 is always resolved before 409). `SchemaDriftDiffer` is pure and **never descends past an absence** (a dropped 400-column table is one finding, not 401) with one finding per `(path, kind)` and the table cap over the **union** of both sides; foreign keys are suppressed scan-wide when one side reports none at all, because the JDBC introspector swallows a failed `getImportedKeys`. Both live baseline modes require the **same `DbType`** or every column mismatches forever, the baseline is resolved **before** the target is contacted, and an unresolved baseline records zero findings **with a reason** and resolves nothing; `PROMOTION_SNAPSHOT` uses the **newest** applied promotion only (no snapshot → `BASELINE_SNAPSHOT_MISSING`, never an older snapshot). Only resolve what the scan could have re-observed (the AF-659 eligibility coupling): a finding's table is the **longest known table key prefixing its path — never split `object_path` on dots** (Elasticsearch/BigQuery nested fields and dated index names contain them), and a scan that suppressed FKs leaves `FOREIGN_KEY_MISMATCH` findings alone. Findings carry `@Version` (V181) so a scan's stale save skips rather than overwriting an acknowledgement (acknowledge → 409 `SCHEMA_DRIFT_CONCURRENT_UPDATE`). `last_scan_at`/`last_scan_error` are per pipeline, so **only `SchemaDriftScanCoordinator` stamps them, once per run** — never a single scan, never *Scan now*, and not at all when an environment was lock-skipped. `findings_count` is observed, not new, counted from the rows at finish; audit metadata keys are snake_case; `SCAN_FAILED` (AccessFlow) is kept apart from `TARGET_INTROSPECTION_FAILED` (customer DB). `core.api.SchemaFingerprintService` replaces the deleted `workflow/internal/SchemaHasher` (pre-#881 `query_snapshots.schema_hash` values came from the narrower algorithm — cosmetic, nothing compares them). **Drift never writes**. #882 adds the fan-out — `notifications` and `realtime` depend on `schemachange` (never the reverse, `requestgroups` has no notification path so a promotion notifies on its own `SchemaChangePromotionStatusChangedEvent`): `SCHEMA_CHANGE_PROMOTION_SUBMITTED` fires on `IN_REVIEW`, not submission (→ every approver rule of the datasource's plan ∪ its reviewer assignments — the `GroupReviewPlanResolver` set, since a group has one stage — else `REVIEW_OVERRIDE` holders, via `api.SchemaChangeNotificationLookupService`, never the promoter), `_APPLIED` / `_FAILED` (`PARTIALLY_APPLIED` folds in, payload `promotion_status` says which) → the promoter, and `SCHEMA_DRIFT_DETECTED` → `SCHEMA_CHANGE_MANAGE` holders, published by the scan as `events.SchemaDriftDetectedEvent` **only for findings it opened** (any transition into `OPEN` — created, reopened from `RESOLVED`, or an `ACKNOWLEDGED` finding whose values changed — reported by the reconciler through a callback so a part-way failure still counts; a finding re-seen while already open never notifies) and consumed with `fallbackExecution` because the scan holds no transaction; all four fan out org-wide, never page, never ticket; `user_notifications.schema_change_promotion_id` (V182 widens `chk_user_notifications_target`); `schema_change_promotion.status_changed` WS push to the promoter; audit adds `SCHEMA_CHANGE_PROMOTION_APPROVED` (system row) and `SCHEMA_CHANGE_SET_CREATED/_UPDATED/_STATEMENTS_REPLACED/_DELETED` (resource `schema_change_set`, so `SchemaChangeSetService.update/replaceStatements/delete` take an `actorId`). #883 adds the web UI (`/schema-change-sets`, `/schema-change-sets/:id`, `/schema-drift` — drift config stays API-only). #884 is the docs/website/e2e sweep that closes the epic — read `docs/20-schema-change-governance.md` before touching the module
│   ├── api/
│   ├── events/
│   └── internal/   # config, persistence (entity, repo), gate + services, scheduled, web
├── serviceaccounts/ # First-class non-human identities (epic #867). #868 lands the foundation only — PG enum principal_type (HUMAN/SERVICE_ACCOUNT) + users.principal_type (DEFAULT HUMAN, V173 backfills the bootstrap_state SERVICE_ACCOUNT rows), the 1:1 service_accounts detail table (PK user_id → users, real FKs; managed_by UI/BOOTSTRAP; mcp_tool_allow_list TEXT[] where NULL = all tools and '{}' = none; rate limits; nothing reads them until #872/#873), api contracts ServiceAccountLookupService (read) + ServiceAccountProvisioningService.ensureRegistered (the ONLY chokepoint that flips the discriminator — it calls core's UserAdminService.setPrincipalType — PrincipalTypeChokepointTest (ArchUnit) fails the build on any other caller — and upserts the detail row in one transaction, re-asserting managed_by and never touching the UI-owned fields, so a UI edit survives a bootstrap re-run), McpToolName (the thirteen @Tool names — here, not mcp/api, so mcp → serviceaccounts and never the reverse; McpToolNameParityTest pins it), and the SERVICE_ACCOUNT_MANAGE permission (USERS, ADMIN-only, V174). ServiceAccountReconciler calls ensureRegistered(BOOTSTRAP) inside its changed branch only, so an unchanged spec still short-circuits; toolAllowList/rateLimit stay OUT of ServiceAccountSpec and the fingerprint. security must never depend on serviceaccounts (it reads principalType off core.api.UserView). #869 adds the two halves the later sub-issues build on — `security.api.ApiKeyAuthentication.apiKeyId()` (the filter resolves via `ApiKeyService.resolve` → `ResolvedApiKey(apiKeyId, userId)`; `resolveUserId` is a `default` over it; the key id rides on the token BESIDE `JwtClaims`, which stays byte-for-byte unchanged — `JwtClaimsTest` pins its component list), and the interactive sign-in block: `ServiceAccountSignInException` (401 `SERVICE_ACCOUNT_SIGN_IN_BLOCKED`) from `LocalAuthenticationService.login` (before the password check) / `refresh` / `issueForUser`, the SAML + OAuth2 success handlers redirecting with the same code (on `core.api.ServiceAccountUserException` from `findOrProvision`, thrown AHEAD of the LOCAL-conflict rule so a bootstrap bot never reports a conflict) before group sync / exchange code / audit, and password reset silently skipping service accounts. A service account's API key is its only credential. No UserRoleType.AGENT — ever. #871 adds the admin surface — `api.ServiceAccountAdminService` / `DefaultServiceAccountAdminService` behind `/admin/service-accounts` (`SERVICE_ACCOUNT_MANAGE`; list/get/create/update/deactivate + key issue/rotate/revoke on the account's behalf): create mints the user via `UserAdminService.createUser` with an unusable hash, defaults the role to `READONLY` (never the reconciler's `ADMIN`), then `ensureRegistered(UI)`; on a `BOOTSTRAP` account a *changed* declared field (display name / role) is 409 `SERVICE_ACCOUNT_BOOTSTRAP_MANAGED` (an equal value is a no-op; `active` and every UI-owned field stay editable; every update field is null-means-unchanged, UI-owned resets go through the `clear` list / `ServiceAccountClearableField`, so an omitted allow-list never widens); rotation issues the replacement and *expires* the old key after a grace (`accessflow.serviceaccounts.rotation-grace`, default PT24H, or a per-request `grace_period`) via `ApiKeyService.expireAt` — never an instant revoke; the bootstrap-declared key (`api_keys.bootstrap_declared`, V175, set by `importOrUpdate` which also clears it on siblings) can be neither revoked nor rotated — guarded at `DefaultApiKeyService.revoke` too, because the account can reach `/me/api-keys` with its own key and `importOrUpdate` resurrects a revoked declared key on the next changed reconcile; audit is controller-side (`SERVICE_ACCOUNT_*` against resource `service_account`), never carrying a raw key. `PUT` / `DELETE /admin/users/{id}` refuse a `SERVICE_ACCOUNT` with 409 `USER_IS_SERVICE_ACCOUNT` (#1130) through `UserAdminService.updateHumanUser` / `deactivateHumanUser` — never move that check into `updateUser` / `deactivateUser`, which the service-account admin service and the reconciler write through; the users page (#875) badges service accounts, filters by `?principal_type=`, and routes their row action to `/admin/service-accounts/{id}` instead of the edit modal, with no Deactivate item on that row. #872 adds the enforcement — `api.ServiceAccountToolPolicyService` / `DefaultServiceAccountToolPolicyService` (unknown name → denied before any lookup; no detail row or NULL list → allowed; `'{}'` → nothing; else listed), consulted by `mcp.internal.tools.GuardedToolCallback` around every callback on every `tools/call`; `tools/list` stays unfiltered by SDK design (the stateless list handler ignores the transport context), so document the allow-list as an enforcement boundary, never a discovery filter. #873 adds the per-identity rate limit — `internal.ServiceAccountRateLimiter` / `DefaultServiceAccountRateLimiter` (the `DefaultAiRateLimiter` Redis idiom on two fixed windows, minute then day; limits from the `service_accounts` row when set, else `ServiceAccountRateLimitProperties` at `accessflow.serviceaccounts.rate-limit.*`, 120/min and 0/day; NULL on the row = the deployment default, so a human's personal key is capped too) enforced by `internal.web.ApiKeyRequestFilter` on EVERY `security.api.ApiKeyAuthentication` request (`/mcp/**` and `/api/v1/**`, never a JWT session) — a plain `OncePerRequestFilter`, NOT a `@Component`, registered by `ServiceAccountsConfiguration` through a `FilterRegistrationBean` at order 0 (Spring Security's proxy is at -100, so it runs inside the chain after authentication + authorization; registering it here rather than in `SecurityConfiguration` is what keeps `security → serviceaccounts` off the graph); it writes the RFC 9457 `429 SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` itself (`MessageSource` + `request.getLocale()`, `limit` / `retryAfterSeconds` / `timestamp`, real `Retry-After` header). It **fails OPEN** on `DataAccessException` (throttled WARN, request allowed) — a deliberate divergence from `DefaultAiRateLimiter`: a rate limiter is a resource guardrail, not authorization, and failing closed would halt every agent and CI pipeline on a Redis blip. Do not "fix" it. Every CI wrapper (gate/outcome + provision-datasource/run-query actions, the GitLab hidden jobs, Azure) and the Terraform provider's HTTP client treat 429 as retryable honouring `Retry-After` (bounded: the wrapper's own timeout / `retry-timeout`, five attempts and a 2-minute per-wait cap in Go); the fake-curl harness under `.github/actions/tests/` scripts headers via `headers/<n>` sidecars and runs the extracted GitLab/Azure bodies too, so keep a new wrapper call site behind its retry helper and add a scenario. #874 adds on-behalf-of attribution — an API-key request may carry `X-AccessFlow-On-Behalf-Of: <uuid|email>` naming the human the agent acts *for*; resolved in the same `ApiKeyRequestFilter` (after the 429 check) through `internal.DefaultOnBehalfOfResolver` against `service_account_delegated_principals` (V176; a human's *consent to be named*, granted at `/me/service-account-delegations` or by a `SERVICE_ACCOUNT_MANAGE`/`USER_MANAGE` admin at `/admin/service-accounts/{id}/delegated-principals` via `api.ServiceAccountDelegationService`; soft-revoked, one live row per pair) and parked in a request attribute — **never on the `Authentication`**, so `JwtClaims` and the permission set stay the key owner's; the only reader is `api.OnBehalfOfPrincipalService`, consumed by the submission controllers (`QuerySubmissionController`, `BreakGlassController`, `QueryReplayController`, `ApiRequestController`, `DeploymentRequestController`, `RequestGroupController` draft + submit) and `McpToolService.submitQuery` to stamp `on_behalf_of_user_id` on `query_requests` / `api_requests` / `deployment_requests` (+ `deployment_rollback_reviews`) / `request_groups`, and by `internal.ServiceAccountProvenanceContributor` (the one `audit.api.AuditMetadataContributor`, merged by `DefaultAuditLogService` before hashing — explicit keys win, a throwing contributor never loses the row, empty off-thread) to put `on_behalf_of_user_id` / `api_key_id` / `service_account` on every audit row of the request. Any miss is one opaque `403 ON_BEHALF_OF_NOT_PERMITTED` (`reason=not_api_key|not_permitted` — never silently dropped); every review / decision path (`internal.web.OnBehalfOfDecisionPaths`) refuses it with `403 ON_BEHALF_OF_REVIEW_FORBIDDEN`, and `GuardedToolCallback` refuses `review_query` whenever a principal is present. The named human is a **second submitter identity** for the self-approval ban (`isSubmitterIdentity` in the four review services + the rollback review, the delegated-candidate exclusions and the four queue filters) — the approval-laundering hole the epic closes — while `*_review_decisions.on_behalf_of_user_id` (#622 provenance, confers eligibility) is never written from it; the reverse direction is barred too (`DefaultReviewDelegationService` refuses a non-`HUMAN` delegate). Break-glass retro-review acknowledgement keeps the submitter-only guard (follow-up). #876 is the docs sweep and adds [`docs/22-service-accounts.md`](docs/22-service-accounts.md) — read it before touching the module
│   ├── api/
│   └── internal/   # persistence, Default* services
├── scim/           # SCIM 2.0 provisioning server (#621): /scim/v2 Users+Groups behind a per-org bearer-token filter chain (@Order(0), SCIM error envelope), attribute-mapping config, show-once tokens; deactivation fans out via core.events.UserDeactivatedEvent (security revokes sessions, access revokes JIT grants); a `POST` with `active: false` creates the user deactivated, and a PatchOp path is read by its parts through `protocol/ScimPatchPath` — only a path naming the one address AccessFlow keeps (work / primary / current entry, or a whole list) writes the email, and only the resource's own core schema URN is stripped from a name — never go back to matching `path.startsWith("emails")` or stripping at the last colon
│   ├── api/
│   └── internal/   # config (own SecurityFilterChain), persistence, protocol (wire records, filter/patch parsing), web (scim + admin controllers)
├── netzone/        # Network zones (#1423): per-org `network_zone_settings` (V220, `NETWORK_ZONE_MANAGE` V221, `/admin/network-zones` + `/network-zone/me`) map client CIDRs (longest prefix wins, `unmatched_environments` otherwise) to reachable datasource `environment` values incl. `UNSET`; off by default, `restrict_admins` binds admins. Client IP = the TCP peer read ahead of Tomcat's `RemoteIpValve` (`NetworkZonePeerValve`), `X-Forwarded-For` believed only from listed trusted proxies and read right-to-left — never the first-hop reading the `source_ip` routing condition uses. Enforced by `NetworkZoneAdvisingPostProcessor` advising other modules' services without changing them: every method of a guarded interface needs a `NetworkZoneRules` entry (`NetworkZoneRulesTest`, unclassified = refused at run time) and ids are read by parameter and record-component name, in arguments and results, collections and maps included (`NetworkZoneNamingConventionTest`, per-interface ignore lists); out of zone = the owning module's not-found (404-never-403). Only authenticated request threads are bound — jobs and async listeners never are; revoking access is allowed from any network. Organization-wide lists are narrowed in their own query (`Rule.LIST_FILTER`: a list filter's `restrictedTo`, else a `Set<UUID> datasourceIds` parameter — null = unrestricted, every caller outside the guard passes null), so the zone never skews their totals — the group review queue's total stays the upper bound its in-memory approver check already gives; any other list the guard must filter after the call is rebuilt from at most 5,000 rows and refused past that (`NetworkZoneIncompleteScopeException.forList()` → 403 `reason=LIST_TOO_LONG`, decided up front from the page's total when it is known), never cut; denials are logged per organization (throttled, zone name sanitised) and deliberately never audited; a settings save that rolls back after its audit row is answered by `NETWORK_ZONE_SETTINGS_UPDATE_REVERTED`, a commit Spring reports as unknown only by an ERROR log, and a connection lost during `COMMIT` counts as a rollback although the database may have committed (#1541). Read [`docs/07-security.md`](docs/07-security.md) → "Network zones (#1423)" (incl. the *Not covered* list) before touching it
│   ├── api/
│   └── internal/   # rules + guard + advising post-processor, settings/status services, config (peer valve), persistence, web
├── changeledger/   # Data change ledger (#1656): opt-in per datasource (`change_ledger_settings`, `/datasources/{id}/change-ledger`, `RETENTION_POLICY_MANAGE`; the settings page also needs `DATASOURCE_MANAGE`), PostgreSQL / MySQL / MariaDB only — keeps the row values an `UPDATE` / `DELETE` changed, before and after. `proxy` captures (`DataChangeCapture`, on the statement's own connection and in its transaction) and this module stores, as the implementation of `proxy.api.DataChangeRecorder`: no module imports `changeledger`, and `lifecycle` asks through `core.api.RecordedChangeValuesLookupService` because the direct call would be a cycle. Only an execution with a `core.api.DataChangeOrigin` is recorded (a request-group member carries one too, but is refused or listed as `REQUEST_GROUP`, not recorded yet); `lifecycle` never sets one — never add it, or an erasure would keep what it erases. Fails closed: unreadable settings stop the statement, a record that cannot be stored rolls the change back. `prepare` / `confirm` commit on their own (`REQUIRES_NEW`) around the customer commit, so a set left `PENDING` means "outcome unknown" — never confirm or discard it later; only its expiry or a purge removes it, like any other. Values are masked before they leave the capture and a `denied_columns` column is left out entirely — never store a real value to mask it on read. Values are read by the submitter (with `can_read` at that moment, within their row limit and data budget) or a `QUERY_ADMIN` holder (a page read by anyone but the submitter is audited as `DATA_CHANGE_VALUES_READ`, and not returned without that row). `expires_at` is fixed when recorded; an early purge (#1680) removes the values and keeps the entry; an erasure run only reports what is left and never purges. The submission check (`proxy.api.DataChangeSubmissionGuard`, #1683) and the capture must keep asking the same `DataChangePlan`. Every rule of the capture closes a confirmed defect: a wrong record (keys, count), needless blocking (lock) or unbounded memory (streaming) — read [`docs/05-backend.md`](docs/05-backend.md) → "Data change ledger" and [`docs/07-security.md`](docs/07-security.md) → "Data change ledger" before touching it
│   ├── api/
│   └── internal/   # recorder, settings / read / purge services, rollback audit, persistence, scheduled (retention), web
├── api/            # Cross-cutting system endpoints with no natural owner: admin setup progress, and the lazy, fail-soft release update check behind GET /system/update-status (#836 — readable by every signed-in user; polls website/version.json at most daily, no telemetry); the quick-start governance presets behind `/admin/governance-presets` (#1434 preview, #1435 `POST /{key}/apply` — presets are code, `GovernancePresetPlanner` is the one create-or-skip decision for both; apply only adds, in one transaction, appends routing priorities after the highest existing one and never re-maps the owning modules' conflicts; `GovernancePresetAuditWriter` audits each created object with the hand-built action plus `source=governance_preset` / `preset`; every preset must keep passing `GovernancePresetNoAiLifecycleIntegrationTest` — read docs/05 → "Governance presets"); the configuration checkup behind `GET /admin/configuration-checkup` (#1462, epic #1461) — `DefaultConfigurationCheckupService` collects the `core.api.ConfigurationHealthContributor` beans, each owning its `ConfigurationCheck` values (a module reports through its own contributor, never by importing that module into `api`; a contributor never connects to a governed database, downloads or calls out — #1464), and is deliberately **not** `@Transactional` (a joined contributor that throws would turn a caught failure into a 500 — never add it); read docs/05 → "Configuration checkup" before adding a check
│   └── internal/
└── mcp/            # Spring AI stateless MCP server — @Tool callbacks for AI agents; every callback is wrapped in `GuardedToolCallback` (#872), which returns the documented `{"code":"permission_denied"}` when `serviceaccounts.api.ServiceAccountToolPolicyService` denies the tool — safe to read the SecurityContext there only because the stateless auto-config sets `immediateExecution(true)` in a servlet environment (pinned by `McpToolAllowListIntegrationTest`); an exception from a tool is mapped by `McpToolErrorMapper` to the documented `{code, message}` and *thrown* as `McpToolFailedException`, which keeps `isError: true` — never return it, and never let an unmapped exception's message through (it is `internal_error` with a generic text)
    ├── api/
    └── internal/
```

#### Key Rules

- **Module boundaries are enforced.** `ApplicationModulesTest` must exist and pass in CI. Run it after every change: `mvn -f backend/pom.xml test -Dtest=ApplicationModulesTest`.
- **No cyclic dependencies between modules.** If two modules need each other, extract a shared interface or communicate through events.
- **`internal` sub-packages are module-private.** Only types in `api` (or the module root package) are accessible to other modules.
- **Spring configuration placement:** all `@Configuration` classes belong in the owning module's `internal` package.
- **Cross-module communication** uses `ApplicationEventPublisher` (fire-and-forget) or `@ApplicationModuleListener` (transactional event listeners). Direct injection of another module's internal beans is forbidden.
- **Module API purity.** Types in `com.bablsoft.accessflow.<module>.api` packages may import **only** `java.*`, `javax.*` (JDK), and other `com.bablsoft.accessflow.*` project types. No Spring, no Spring Data, no Spring Security, no Jackson, no Jakarta Servlet, no Hibernate, no JSqlParser, no Lombok, no third-party library at all — including in Javadoc references. The sole allowed third-party reference is `org.springframework.modulith.NamedInterface` on `package-info.java` (it's a meta-marker that designates the package as the module's exposed named interface — not a runtime contract type). For paginated reads, services accept `core.api.PageRequest` and return `core.api.PageResponse<T>` and adapt to Spring Data inside the service implementation (`core.internal.PageAdapter` for `core` itself; an `internal/web/SpringPageableAdapter` in each module's web layer for the controller side). Enforced by `ApiPackageDependencyTest` (ArchUnit) — the build fails when a new external import appears in any `api/` package. The rule matches `com.bablsoft.accessflow.*.api..` by wildcard, so a new module is covered automatically with no registration step. Run it after every change touching an api package: `mvn -f backend/pom.xml test -Dtest=ApiPackageDependencyTest`.

#### Layering Within a Module

| Layer | Package | Responsibility |
|-------|---------|----------------|
| API | `api/` | Service interfaces, DTOs, and enums exposed to other modules |
| Internal – Persistence – Entity | `internal/persistence/entity/` | JPA entity classes; every class **must** carry the `Entity` suffix (e.g. `UserEntity`) |
| Internal – Persistence – Repo | `internal/persistence/repo/` | Spring Data JPA repository interfaces |
| Internal – Service | `internal/` (root) | Business logic, state machines, orchestration |
| Internal – Web | `internal/web/` | REST controllers, request/response models, web mappers |
| Events | `events/` | Published and consumed domain events |

- Controllers delegate to services; they never contain business logic. "Business logic" here covers anything beyond parameter binding, calling a service, and mapping the result onto the HTTP envelope — including but not limited to: CSV / Excel / PDF / report assembly, paginated slicing, value formatting (timestamp stamping, filename construction), branching on domain state (e.g. status guards, ownership checks), event publishing, encryption / hashing, retry loops, JSON tree rewriting, or stateful caching. All of that lives in a `<module>.api` service interface with a `Default*` implementation under `<module>.internal/`. When you find yourself wanting a `StringWriter`, a per-row `Consumer<T>`, a `DateTimeFormatter`, or a `for` loop over domain entities inside a controller method, that is the signal to introduce or extend a service.
- Controllers expose dedicated request/response models defined in `internal/web/`; they must not return `api/` DTOs or entities directly.
- `@RestController` classes live under `<module>.internal.web`, not the module root.
- JPA entity classes live in `internal/persistence/entity/` and **must** carry the `Entity` suffix (e.g. `UserEntity`, `QueryRequestEntity`). Never place entities in the persistence root package.
- Spring Data JPA repository interfaces live in `internal/persistence/repo/`. Never place repositories in the persistence root package.
- Repositories are Spring Data JPA interfaces — no custom JDBC unless justified.
- Mappers (MapStruct preferred) convert between entities and DTOs. No entity ever leaks into a controller response.

---

### Code Standards

#### Java 25

- Use **records** for DTOs, events, and value objects.
- Use **sealed interfaces/classes** where a closed type hierarchy is appropriate.
- Use **pattern matching** (`switch` expressions, `instanceof` patterns) over manual type checks.
- Use **text blocks** for multi-line strings (SQL, JSON templates).
- Prefer `var` for local variables where the type is obvious from the right-hand side.
- Use **virtual threads** (`spring.threads.virtual.enabled=true`) — never create platform threads manually. The proxy engine and AI calls must not block platform threads.
- Keep method cognitive complexity within Sonar thresholds.

#### Naming Conventions

- Classes: `PascalCase`.
- Methods / variables: `camelCase`.
- Constants: `UPPER_SNAKE_CASE`.
- Packages: all lowercase, no underscores.
- REST endpoints: `kebab-case` paths — `/api/v1/query-requests`.
- Database tables / columns: `snake_case`.
- Test classes: `<ClassUnderTest>Test` (unit), `<ClassUnderTest>IntegrationTest` (integration).

#### REST API Design

All endpoints `/api/v1/...`, `kebab-case`. Proper status codes (201 create, 202 async, 204
delete, 422 SQL parse error). All errors are RFC 9457 `ProblemDetail` via `@ControllerAdvice`.
Every controller method needs Springdoc `@Operation` + `@ApiResponse`. Request DTOs use Bean
Validation. **Document a new endpoint in `docs/04-api-spec.md` before writing it.**

→ `.claude/patterns/rest-controller.md`

#### Database & JPA

UUID PKs, `snake_case` tables, `TIMESTAMPTZ` timestamps, `@Access(AccessType.FIELD)`, explicit
`@Table`/`@Column`, `FetchType.LAZY` always, `@Version` where concurrent. PG enum types are
`snake_case` with **no** `_enum` suffix and the `columnDefinition` must match exactly.
`ddl-auto` is `validate` everywhere real.

→ `.claude/patterns/jpa-entity-migration.md`


#### Dependency Injection

- **Constructor injection exclusively.** No `@Autowired` on fields. All dependencies must be `final`.
- Use `@RequiredArgsConstructor` (Lombok) or explicit constructors.

#### JSON Mapping

- Always import `tools.jackson.databind.ObjectMapper` (not `com.fasterxml.jackson.databind.ObjectMapper`).
- For tree parsing, use `tools.jackson.databind.JsonNode`.
- When touching existing code that still uses `com.fasterxml.jackson.databind.*`, migrate imports in the same change.

#### Logging

- Use SLF4J (`LoggerFactory.getLogger(...)`) — never `System.out.println`.
- `ERROR` for failures needing attention, `WARN` for recoverable issues, `INFO` for business events, `DEBUG`/`TRACE` for development.

#### Exception Handling

Module-specific hierarchies over a common base. **Never catch `Exception` or `Throwable`
broadly** (the documented carve-out is a scheduled job's per-row `RuntimeException`). A global
`@ControllerAdvice` maps to `ProblemDetail`; module advices need
`@Order(Ordered.HIGHEST_PRECEDENCE)` or the security catch-all wins. Never expose stack traces.


#### Internationalisation (i18n)

**Never hardcode a user-facing string in Java.** Exception details and validation messages live
in `i18n/messages.properties`; Bean Validation uses `message = "{key}"`; handlers resolve through
`MessageSource` with `LocaleContextHolder.getLocale()` (`SecurityExceptionHandler` must use
`request.getLocale()`). A new key must be added to **all seven** locale files —
`MessagesParityTest` enforces it. SLF4J log messages stay English.

→ `.claude/patterns/backend-i18n.md`

---


### Configuration

`application.yml` carries no secrets — `${ENV_VAR}` placeholders only.

**The operator reference is [docs/09-deployment.md](docs/09-deployment.md) — the single
authoritative copy of all ~280 env vars.** Don't duplicate it here; grep it instead.

Adding a knob: bind `accessflow.<module>.<kebab-name>` on a `<Module>Properties` record in
`<module>/internal/config/`; use an ISO-8601 `Duration` for cadences with the default inline
(`${accessflow.x.y:PT5M}`); document the row in `docs/09-deployment.md` in the same commit.
Spring's relaxed binding gives you the `UPPER_SNAKE_CASE` env form for free — never add an
`@Value` alias for it. Per-engine plugin tuning needs no host code at all: anything under
`accessflow.proxy.engines.<id>.*` is passed verbatim into the engine's `QueryEngineContext`,
reachable as `ACCESSFLOW_PROXY_ENGINES_<ID>_<KEY>`.

The five referenced by the non-negotiable Security Rules below: `ENCRYPTION_KEY` (32-byte hex,
AES-256-GCM for datasource credentials), `JWT_PRIVATE_KEY` (RSA-2048 PEM, RS256 signing),
`DB_URL`/`DB_USER`/`DB_PASSWORD`, `AUDIT_DB_USER`/`AUDIT_DB_PASSWORD` (the dedicated
audit-writer role — the app role has SELECT-only on `audit_log`), and `REDIS_URL`.

---

### Database Migrations (Flyway)

Flyway only, in `backend/src/main/resources/db/migration/`, named `V{n}__{snake_case}.sql`.
**Never modify a migration that already exists on `main`** — Flyway checksums applied migrations,
so a change makes every existing deployment fail to start, with no rollback. Every added column is
nullable or has a DEFAULT. `ALTER TYPE … ADD VALUE` needs a `.sql.conf` sidecar with
`executeInTransaction=false`.

→ `.claude/patterns/jpa-entity-migration.md`

---

### Domain Invariants

- `datasource.password_encrypted` — **always `@JsonIgnore`**; never serialized in any response.
- A stored datasource secret stays with the target it was saved for: an update that changes `host`, `port`, `database_name` or `jdbc_url_override` — or puts a read replica on a password at a URL that has not used it — without that secret in the same request is 422 `DATASOURCE_SECRET_REQUIRED`. Never narrow the comparison to host and port: the database name is concatenated into the URL unvalidated. See [docs/07-security.md](docs/07-security.md) → "The same rule for other write-only secrets".
- `notification_channels.config` — sensitive sub-fields (SMTP password, webhook secret) AES-256-GCM encrypted before persistence; never returned in GET responses.
- `audit_log` — INSERT-only; the DB user has no UPDATE/DELETE privilege on this table.
- `query_requests.status` transitions must follow the state machine exactly:

  ```
  PENDING_AI → PENDING_REVIEW → APPROVED → EXECUTED
                             ↘ REJECTED   (manual reviewer rejection)
                             ↘ TIMED_OUT  (approval-timeout auto-reject by QueryTimeoutJob; a datasource
                                           with NO review plan uses accessflow.workflow.default-
                                           approval-timeout — #1517)
             ↘ PENDING_REVIEW or APPROVED (if AI not required —
                                            datasource.ai_analysis_enabled=false;
                                            APPROVED only when plan.requires_human_approval=false,
                                            or for a SELECT under auto_approve_reads=true with
                                            requires_ai_review=false — #1518)
  PENDING_AI → APPROVED  (routing-policy AUTO_APPROVE — AF-379)
  PENDING_AI → APPROVED  (grant-covered auto-approval — #582; an active APPROVED JIT grant with
                          pre_approve_queries=true covers the query (capability + table scope).
                          Loses to any matching routing policy, suppressed on HIGH/CRITICAL risk,
                          open anomaly, SQL re-parse failure, and the AI-failed path)
  PENDING_AI → APPROVED  (break-glass — submitter holds can_break_glass; bypasses AI + review,
                          submission_reason=EMERGENCY_ACCESS, no QuerySubmittedEvent — AF-385)
  PENDING_AI → PENDING_REVIEW (SQL review BLOCK — #864; any BLOCK finding recorded at submission
                          suppresses EVERY PENDING_AI → APPROVED auto path above except break-glass:
                          routing AUTO_APPROVE (policy still recorded on routing_decision), the
                          grant fast path, and the plan's requires_human_approval=false /
                          auto_approve_reads. Never rejects — AUTO_REJECT still rejects. Audited
                          once as SQL_REVIEW_BLOCKED when it changed the outcome)
  PENDING_AI → REJECTED  (routing-policy AUTO_REJECT — AF-379; no review_decisions row,
                          audited via QueryAutoRejectedEvent)
  PENDING_AI → REJECTED  (bytes-scanned cap — #941; the warehouse's pre-flight bytes estimate
                          exceeds the datasource/grant cap, or there is none and the datasource's
                          bytes_cap_missing_estimate=REJECT. Decided before routing and the
                          AI-failed path, no routing_decision row, QueryAutoRejectedEvent with a
                          null policy id; audited as QUERY_BYTES_SCANNED_CAP_ENFORCED)
  PENDING_AI → PENDING_REVIEW (bytes-scanned cap, no estimate, bytes_cap_missing_estimate=
                          REQUIRE_REVIEW — #941; suppresses the same auto-approve paths as a SQL
                          review BLOCK, never softens AUTO_REJECT)
  PENDING_AI → REJECTED  (data budget — #942; a SELECT whose submitter has used up an applying
                          per-user data budget with breach_action=REJECT. Decided right after the
                          bytes-scanned cap, no routing_decision row, QueryAutoRejectedEvent with a
                          null policy id; audited as QUERY_DATA_BUDGET_ENFORCED)
  PENDING_AI → PENDING_REVIEW (data budget used up, breach_action=REQUIRE_REVIEW — #942; suppresses
                          the same auto-approve paths as a SQL review BLOCK, never softens
                          AUTO_REJECT)
  PENDING_AI → REJECTED  (external decision hook REJECT — #945; consulted only when no routing
                          policy matched, just before the grant fast path. Recorded on
                          routing_decision with source=DECISION_HOOK, QueryAutoRejectedEvent carries
                          the hook id; audited QUERY_DECISION_HOOK_EVALUATED)
  PENDING_AI → PENDING_REVIEW (external decision hook ESCALATE / REQUIRE_APPROVALS — #945;
                          REQUIRE_APPROVALS is clamped to max(requested, plan minimum) — or ANY hook
                          failure: timeout, non-2xx/redirect, bad response signature, unknown
                          decision, SSRF-blocked address, open circuit. A failure joins the SQL
                          review BLOCK guard and suppresses the grant fast path and the plan's
                          approvals. A hook can NEVER approve — RoutingDecisionService refuses it)
  PENDING_REVIEW → APPROVED or REJECTED (external ticket resolution — AF-453; a channel with
                          bidirectional_sync=true maps a ServiceNow/Jira ticket resolution onto a
                          decision via workflow.api.ExternalDecisionService. System-attributed:
                          no review_decisions row, publishes QueryAutoApproved/RejectedEvent with
                          the ticket provenance as reason; no-op when a manual decision raced)
  PENDING_REVIEW → CANCELLED (submitter only)
  APPROVED       → CANCELLED (submitter only, when scheduled_for is set and the
                              deferred run has not yet fired — AF-345; for a recurring
                              series (recurrence_rule set, #627) also any QUERY_REVIEW
                              holder — the reviewer kill-switch stops the whole series)
  APPROVED       → EXECUTED  (ScheduledQueryRunJob at scheduled_for ≤ now() —
                              system-initiated, audit metadata trigger=scheduled)
  APPROVED       → EXECUTED / FAILED (recurring occurrence rows — #627. RecurringQueryRunJob
                              INSERTS child rows directly in APPROVED (submission_reason=
                              RECURRING, recurring_parent_id set, no QuerySubmittedEvent) and
                              executes them with trigger=recurring; the series parent stays
                              APPROVED for its lifetime and can never be executed manually.
                              Fail-closed: a failed per-tick recheck (permission gone/expired,
                              submitter inactive, SQL unparseable, datasource inactive) clears
                              recurrence_next_run_at, records recurrence_halted_reason, and
                              audits RECURRING_SERIES_HALTED)
  APPROVED       → EXECUTED  (break-glass run — audit action QUERY_BREAK_GLASS_EXECUTED — AF-385)
  APPROVED       → FAILED    (execution error; also the bytes-scanned cap re-checked just before
                              execution refusing the run — #941, scheduled / recurring /
                              break-glass included; an exhausted data budget re-checked there —
                              #942, REJECT always, REQUIRE_REVIEW unless the exhausted budget
                              itself forced the review (data_budget_review_forced); break-glass
                              is counted but never capped or refused by a budget)
  APPROVED       → FAILED    (deferred-run recheck — a scheduled, deployment-linked or recurring-
                              occurrence run whose submitter is no longer active, or whose
                              datasource is switched off, ends FAILED without running; decided
                              before the bytes-scanned cap. A manual execute or break-glass run
                              skips the submitter check — docs/05-backend.md#deferred-run-recheck)
  APPROVED       → FAILED    (outcome unknown — #1398; execution_started_at is stamped in its own
                              transaction just before the target is called, so a run whose
                              outcome cannot be saved stays APPROVED + stamped, is never run
                              again by any path, and StrandedQueryExecutionJob records it FAILED
                              with a null-actor QUERY_FAILED audit row, outcome_unknown=true)
  ```

  **AI is optional (#580).** Nothing may stay in `PENDING_AI`: an analyzer failure must surface as an
  `AiAnalysisException` or an `AiAnalysisParseException` (not a subtype; the listeners catch both), and a `Stranded*AnalysisJob` per pipeline
  (`ai`, `apigov`, `deploygov`, `requestgroups`) moves on requests whose analysis was lost in a crash,
  as *skipped* when AI is off for the target and as *failed* (human review) otherwise. The jobs never
  call a model. See [docs/05-backend.md](docs/05-backend.md) → "Running without AI (#580)".

  A query on a datasource with **no review plan** goes to `PENDING_REVIEW`, where only a
  holder of `REVIEW_OVERRIDE` (plus the usual `QUERY_REVIEW`) can decide it (one stage, one approval unless routing raised the count;
  never through a delegation), and it times out after the default above (#1517). A request-group
  `QUERY` member on such a datasource makes the group require review. See
  [docs/05-backend.md](docs/05-backend.md) → "Requests on a datasource with no review plan".

  **A nudge confers nothing (#1455).** `last_nudged_at` is only the reminder cursor and the rate limit
  of the submitter's manual nudge (`core.api.ManualNudgePolicy`, one rule for queries, API requests
  and deployments, decided under the row lock). No eligibility, self-approval or decision path may
  read it, and the API-request and deployment `nudge` services must stay non-transactional. See
  [docs/05-backend.md](docs/05-backend.md) → "Review escalation and nudges (#622)".

  **A resubmission inherits nothing (#1456).** `resubmission_of_id` on `query_requests` /
  `api_requests` is display data: no decision, routing or execution path may read it, and replay
  leaves it null. `core.api.ResubmissionPolicy` is the one rule for both. `GET
  /api-requests/{id}/composition` returns the stored headers and body, exactly as typed, to the
  submitter in a signed-in session only — never let an API key in, never give it a permission, and
  never add those fields to another view. See
  [docs/17-api-governance.md](docs/17-api-governance.md) §8.

  Illegal transitions must throw a domain exception, not silently succeed. **Break-glass /
  emergency access (AF-385):** a distinct submission mode gated by a per-user/per-datasource
  `can_break_glass` permission (required for everyone, including admins). It persists the query as
  `EMERGENCY_ACCESS` without publishing `QuerySubmittedEvent`, force-approves it
  (`PENDING_AI → APPROVED`), and executes it immediately through all the usual proxy guards
  (allow-list, masking, row-security, row caps). Compensating controls: instant fanout to all org
  admins (incl. PagerDuty), a prominent `QUERY_BREAK_GLASS_EXECUTED` audit row, and a mandatory
  retro-review tracked in `break_glass_events` (the executed query is never re-opened) that an admin
  — never the submitter — must acknowledge (`BREAK_GLASS_REVIEWED`). See
  [docs/05-backend.md](docs/05-backend.md) → "Break-glass / emergency access".

---

### Scheduled Jobs (clustered-safe)

**Every `@Scheduled` method MUST also carry `@SchedulerLock`.** Without it, a multi-replica
deployment runs the job once per replica per tick — for the erasure and retention jobs that is
data loss. Jobs live in `<module>/internal/scheduled/`, take a `Clock`, swallow per-row
`RuntimeException`s, and take their cadence from an ISO-8601 property with the default inline.
For non-periodic critical sections use `scheduling.api.DistributedLockService`.

→ `.claude/patterns/scheduled-job.md`; job registry in `docs/05-backend.md`

---

### Security Rules — Non-Negotiable

1. **No string-concatenation SQL** — `PreparedStatement` exclusively for anything the proxy engine *executes*. One documented non-executing carve-out: the SQL Server dry-run plan read (`SqlServerDryRunPlanner`, AF-762) uses a plain `Statement`, because `mssql-jdbc` returns no `SET SHOWPLAN_ALL` rows at all over the prepared/RPC path. It never carries binds (row-security dry-runs degrade to *unsupported*) and never executes. Do not add a second one — see [docs/07-security.md](docs/07-security.md) → SQL Injection Prevention.
2. **JSqlParser validation first** — parse every submitted SQL before any execution path. Reject unparseable SQL with HTTP 422. Multi-statement input is rejected, **except** for `BEGIN; … COMMIT;` envelopes wrapping a homogeneous INSERT/UPDATE/DELETE batch — those are executed under a single JDBC transaction (`autoCommit=false` + commit on success / rollback on `SQLException`). Inside the envelope, SELECT, DDL, `ROLLBACK`, `SAVEPOINT`, and nested `BEGIN` are all rejected with distinct 422 messages. One documented engine-plugin exception (#1264): the MongoDB engine's own parser accepts a batch of insert / update / replace / delete operations (`;`-separated statements, `bulkWrite`, a multi-element JSON `update` / `delete`). Without an envelope that batch is ordered and deliberately **not atomic** (mongosh parity; the failure message says what stayed applied); inside `BEGIN; … COMMIT;` or `session.startTransaction(); … session.commitTransaction();` it is one MongoDB transaction. Do not "fix" either, and do not add a second engine — see [docs/05-backend.md](docs/05-backend.md) → "MongoDB engine". One documented relational exception to *JSqlParser first* (#1246): on MySQL and MariaDB the metadata statements `SHOW TABLES`, `SHOW COLUMNS`, `SHOW INDEX` / `SHOW KEYS`, `SHOW CREATE TABLE` and `DESCRIBE` are recognised by the closed-grammar `MetadataStatementParser` ahead of JSqlParser, which has no syntax tree for most of them. They classify `SELECT`, are gated on the table they name like `SELECT *`, and the proxy executes the statement **re-rendered from the parsed form**, never the submitted text; a `SHOW TABLES` listing is filtered to the tables the submitter's grant covers. Do not widen the grammar (no `WHERE`, no comments, no other `SHOW` family) and do not add a dialect — see [docs/05-backend.md](docs/05-backend.md) → "MySQL / MariaDB metadata statements". Because the proxy executes the *submitted text*, the dialect parse also refuses (422 `error.sql_lexical_ambiguous`, `proxy/internal/DialectSqlLexGuard`, repeated as an executor backstop) any statement whose comments or string literals the target server could read differently from JSqlParser — executable `/*! … */` comments, `--` with no whitespace after it, `#`, nested comments, backslash and `"…"` strings on MySQL / MariaDB, `E'…'` escapes and a quote directly after an odd run of backslashes on PostgreSQL, `//` outside a string or comment and `q'…'` / `nq'…'` on every dialect, invisible separators. Never relax a rule to cure a false positive: each closes a confirmed gate/server disagreement — see [docs/07-security.md](docs/07-security.md) → SQL Injection Prevention.
3. **Schema allow-list at AST level** — walk the parsed AST to validate referenced tables, not string matching. A built-in function that runs SQL text or reads a relation by name (`query_to_xml`, `dblink`, `OPENQUERY`, `DBMS_XMLGEN` — `proxy/internal/SqlTextFunctions`) names no table, so a statement that calls one reports the marker `*`: the allow-list and deny-lists refuse it, `RowSecurityRewriter` refuses it under any directive, and a mask covers its whole result. Never drop a name from that list to cure a false refusal, and never read the list as complete — views and user-defined functions are still not seen. See [docs/05-backend.md](docs/05-backend.md) → "Functions that reach data without naming it".
4. **`password_encrypted` never in heap beyond pool init** — decrypt credentials once inside `QueryProxyService`, pass to HikariCP, do not store the plaintext.
5. **A user can never approve their own query**, regardless of role. Enforce in the workflow service, not just the UI.
6. **`@JsonIgnore` on all encrypted/sensitive fields** — entity-level, not just controller-level.
7. **CORS** — only the configured `CORS_ALLOWED_ORIGIN` is allowed. No wildcard in production.
8. **Refresh token cookies** — `HttpOnly; Secure; SameSite=Strict`.
9. **WebSocket handshake auth** — `/ws` is exempt from `JwtAuthenticationFilter`; the upgrade is authenticated by `realtime/internal/ws/JwtHandshakeInterceptor`, which calls the public `AccessTokenAuthenticator` (`security/api/`) on the `?token=<JWT>` query param. Same RSA key, same expiry rules — never a separate WS token. Browsers cannot set custom headers on a WS upgrade, which is why this path exists.
10. **One outbound address classifier** — every guard on an admin-supplied URL classifies addresses with `core.api.OutboundAddressClassifier` (#1332); never copy the ranges into a module. A call site with no policy of its own injects the baseline `core.api.OutboundTargetGuard` (loopback, link-local and cloud metadata always refused, private ranges allowed, no switch) and must not follow redirects. Which call site has which policy: [docs/07-security.md](docs/07-security.md) → Outbound address policy.
11. **A pooled session starts clean** — a governed statement borrows its customer-database connection only through `proxy/internal/RoutingDataSourceResolver.acquire`, which runs `PooledSessionReset` before handing it over (PostgreSQL: `DISCARD ALL`; a connection that cannot be reset is closed and the statement fails). A statement can change the session — `SELECT set_config('search_path', …)` is an ordinary read — and an unqualified table name then resolves through that setting, not to the table the allow-list checked. Never borrow from `DatasourceConnectionPoolManager` directly for a statement a user wrote, and never move the reset after `setReadOnly` or `setAutoCommit(false)`. The other dialects are not reset — see [docs/07-security.md](docs/07-security.md) → SQL Injection Prevention (8).

---

### Testing (Backend)

| Type | Suffix | Framework | Scope |
|------|--------|-----------|-------|
| Unit | `*Test.java` | JUnit 5 + Mockito | Single class, no Spring context |
| Integration | `*IntegrationTest.java` | `@SpringBootTest` + Testcontainers | Full context, real DB |
| Module | `*ModuleTest.java` | `@ApplicationModuleTest` | Single module isolation |
| Architecture | `ApplicationModulesTest`, `ApiPackageDependencyTest` | Modulith + ArchUnit | Boundary + api/ purity |

**Coverage ≥ 90% lines / ≥ 80% branches** (a target the backend build reports but does not
enforce), and **every concrete class ships its own test in the same change** — do not assume coverage arrives from callers, because controller tests
`@MockitoBean` the service so the implementation never runs. Use the shared
`TestcontainersConfig` (it provisions the audit role and pgvector); **never H2**.

→ `.claude/patterns/backend-test-parity.md`

---

### Maven Build Configuration

| Plugin | Purpose |
|--------|---------|
| `spring-boot-maven-plugin` | Packaging & running |
| `maven-surefire-plugin` | **All** tests — `*Test.java` and `*IntegrationTest.java` alike, in one fork (there is no failsafe plugin) |
| `jacoco-maven-plugin` | Coverage **report** under `-Pcoverage` — it has no `check` goal, so nothing fails the build below the 90% / 80% target; CI posts the figure on the PR |
| `maven-compiler-plugin` | Java 25, enable preview features if used |

### Dependency Management

When adding a new dependency to `backend/pom.xml` (or `frontend/package.json`), always pin to the **latest stable version** available at the time of the change. Verify on Maven Central / npm before committing — do not blindly trust versions referenced in the design docs under `docs/`, which may have drifted. If the docs cite an older pin for the same library, update the doc in the same change so the codebase and docs stay consistent.

### Build Commands

There is **no Maven wrapper** in this repo — use plain `mvn`, as CI does.

```bash
cd backend
mvn verify                       # full build + tests
mvn verify -Pcoverage            # with JaCoCo coverage report
mvn spring-boot:run              # run locally (requires env vars set)
mvn -q test -Dtest='ApplicationModulesTest,ApiPackageDependencyTest'  # architecture gates
```

Engine plugins build separately against the backend's installed plain jar:

```bash
mvn -f backend/pom.xml install -DskipTests   # publish the plain (non-exec) jar
mvn -f engines/<id>/pom.xml clean verify     # one plugin
```

---

### Event-Driven Patterns

```java
// Publishing
applicationEventPublisher.publishEvent(new QuerySubmittedEvent(request.id()));

// Consuming
@ApplicationModuleListener
void onQuerySubmitted(QuerySubmittedEvent event) { ... }
```

---

## Frontend

React 19 / Vite / TypeScript SPA at `frontend/`, with real API wiring throughout (77 modules go
through `src/api/client.ts`). `src/mocks/` is test-only. Full reference: `docs/06-frontend.md`.

> Writing a page or a form? Read `.claude/patterns/frontend-page.md` and
> `.claude/patterns/frontend-form.md`. Adding anything a user clicks, or a status indicator?
> `.claude/patterns/frontend-a11y.md`. Touching a covered flow? `.claude/patterns/e2e-spec.md`.
### Tech Stack (required libraries — version: always latest stable)

For all frontend dependencies, pin to the **latest stable** version available on npm at the time of `npm install`. Re-verify with `npm view <pkg> version` before adding or upgrading. If a newer major has shipped since the last check, prefer it unless a specific incompatibility is documented in the same change. Do not substitute the libraries themselves — but always take the newest stable major of each.

| Technology | Snapshot (latest stable as of 2026-05-06) | Role |
|-----------|-------------------------------------------|------|
| React + ReactDOM | 19.x | UI framework |
| Vite + @vitejs/plugin-react | 8.x | Build tool |
| TypeScript | 6.x | Language (`strict: true`) |
| Ant Design | 6.x | Component library |
| @ant-design/charts | 2.x | Admin dashboard charts (AI analyses history) |
| Bklit UI (vendored) | shadcn registry `@bklit/*` | User-dashboard charts (AF-498 redesign) — area/line/ring/heatmap, vendored under `src/components/charts/`; pulls `@visx/*@4.0.1-alpha.0` (pinned as Bklit requires — sanctioned exception to the latest-stable rule) + `motion` |
| Tailwind CSS + @tailwindcss/vite | 4.x | **Only** for the vendored Bklit components — `src/styles/bklit.css` imports theme+utilities without preflight (AntD owns base styles) and binds dark mode to `[data-theme='dark']` |
| @xyflow/react | 12.x | ER diagram on `DatasourceSettingsPage` |
| dagre | 0.8.x | Auto-layout for the ER diagram graph |
| @dnd-kit/core + @dnd-kit/sortable + @dnd-kit/utilities | 6.x / 10.x / 3.x | Drag-and-drop reorder of personalized dashboard widgets (AF-498) |
| CodeMirror + @codemirror/lang-sql | 6.x | SQL editor (PostgreSQL/MySQL dialects) |
| @codemirror/lang-javascript + @codemirror/lang-json | 6.x | MongoDB query highlighting — shell (JS) and JSON-command modes |
| @codemirror/merge | 6.x | Side-by-side Git-style diff for saved-query version history (AF-442) |
| @codemirror/lint | 6.x | One diagnostics surface for live deterministic SQL review findings and AI issues — lint gutter + hover tooltips, pushed by `setDiagnostics` without rebuilding the view (#865) |
| yjs + y-codemirror.next + y-protocols | 13.x / 0.3.x / 1.x | CRDT collaborative editing of a query in review — shared doc, remote cursors, awareness (AF-441) |
| vite-plugin-pwa | 1.x | PWA build — `injectManifest` mode; Workbox injects the precache list, custom `src/sw.ts` serves the page and the hashed assets offline (never `/api/**` or `/runtime-config.js`) and owns the push / notificationclick handlers (AF-444) |
| cmdk | 1.x | Command palette (`components/command/`) — Ctrl/Cmd+K search over the permission-filtered nav tree |
| motion | 14.x | App-level animation through `src/motion/` (`LazyMotion`, `m` from `motion/react-m`); also used by the vendored charts |
| @fontsource-variable/geist + geist-mono | 5.x | Self-hosted Geist — the app makes no font-CDN request |
| Zustand | 5.x | Auth + UI state |
| TanStack Query | 5.x | Server state (replaces `useEffect` for data fetching) |
| Axios | 1.x | HTTP client |
| React Router | 7.x (data router, one catch-all route) | Routing — `createBrowserRouter` in `main.tsx` so `useBlocker` works; the route table stays the `<Routes>` tree in `App.tsx` |
| sql-formatter | 15.x | SQL formatting |
| Vitest | latest stable | Unit/component tests |
| React Testing Library | latest stable | Component tests |
| Playwright | latest stable | E2E tests |

When you bump a major in `frontend/package.json`, update this snapshot row in the same change so the doc stays consistent with the lockfile.

### Directory Structure

Follow `docs/06-frontend.md` exactly. Key conventions:

```
src/
├── api/          # One Axios module per domain (queries.ts, datasources.ts, etc.)
├── components/   # Shared UI — common/, layout/ (page primitives), auth/, command/, editor/, review/, datasources/, …
├── hooks/        # Custom hooks — useLoadFailure, useWebSocket, useListUrlState, etc.
├── layouts/      # AppLayout — the signed-in shell; signed-out pages use components/auth/AuthLayout
├── pages/        # One directory per route group (auth, editor, queries, reviews, admin)
├── store/        # Zustand stores (authStore, preferencesStore, setupStore)
├── types/        # TypeScript types — api.ts, ws.ts
└── utils/        # Pure functions (riskColors, statusColors, dateFormat, sqlFormat)
```

### Non-negotiables

Everything else — state management, routing, WebSocket conventions, error envelopes, loading
states, code splitting, theming, a11y — is in `docs/06-frontend.md` and the pattern files. These
nine are the rules an agent needs *before* it knows which pattern to open:

1. **`strict: true`.** Never `as any` to silence a type error — fix the type. API shapes live in
   `src/types/api.ts`.
2. **Every user-visible string through `t()`** — labels, placeholders, titles, column headers,
   `aria-label`s, and backend enum values (via `src/utils/enumLabels.ts`, never an inline
   `{ value: 'EMAIL', label: 'EMAIL' }`).
3. **TanStack Query for all server data.** No `useEffect` fetching, and **no server data in
   Zustand** — only `authStore`, `preferencesStore`, `setupStore` are legitimate.
4. **JWT access token in memory** (Zustand), never `localStorage`/`sessionStorage`. The refresh
   token is an `HttpOnly; Secure; SameSite=Strict` cookie the frontend never reads.
5. **Config via `getApiBaseUrl()`/`getWsUrl()`** from `src/config/runtimeConfig.ts` — never
   `import.meta.env` in a component, never `process.env`.
6. **All requests through `src/api/client.ts`** — never a bare `fetch`. 401 is the interceptor's
   job; components must not catch it.
7. **Never `dangerouslySetInnerHTML`, `eval`, or `new Function`.** No hardcoded hex colours —
   use the tokens in `src/styles/tokens.css` (`--bg`, `--fg-*`, `--accent`, `--danger`, …;
   there is no `--af-` prefix), and `src/utils/{statusColors,riskColors}.ts` for status/risk.
   Carve-out: the **vendored Bklit chart components** (`src/components/charts/**`,
   `src/components/shimmering-text.tsx`) are third-party registry code — excluded from ESLint,
   re-vendorable, and themed exclusively through the CSS-variable bridge in
   `src/styles/bklit.css` (whose oklch chart ramps are the one sanctioned token extension
   outside `tokens.css`). App code imports them only via the `src/components/charts/index.ts`
   barrel and never edits vendored files beyond annotated local patches.
8. **Validation parity.** Every backend Bean Validation constraint has a matching `Form.Item`
   rule and vice versa, changed in the same commit
   (`.claude/patterns/frontend-form.md`).
9. **Accessible by default (WCAG 2.2 AA).** A new route or dialog joins the axe guard
   (`e2e/tests/a11y.spec.ts`) and passes it, nothing is a bare `<div onClick>` (one without a
   role, a tab stop and a key handler), and text and control contrast come from the tokens
   `tokenParity.test.ts` checks (`.claude/patterns/frontend-a11y.md`).

Commands: `npm run lint`, `npm run typecheck`, `npm run test:coverage` (≥90% lines / ≥80%
branches), `npm run build`. Note `build` is **stricter than `typecheck`** — it enforces
`noUncheckedIndexedAccess` on test files too, so a green typecheck is not sufficient.

---
## API Contract

Base path: `/api/v1`. All requests need `Authorization: Bearer <JWT>` except `/auth/*`.

The full API spec is in `docs/04-api-spec.md`. Key points:

- Use HTTP 202 (Accepted) for async operations (query submission).
- Use HTTP 204 for successful DELETE.
- Use HTTP 422 for SQL parse errors.
- Pagination params: `page` (0-indexed) and `size` (default 20, max 100).
- WebSocket at `/ws?token=<JWT>` — JWT in query param on connect.

**Never add endpoints not in the spec without noting the addition.** If a feature requires a new endpoint, document it in `docs/04-api-spec.md` first.

---

## AI Analyzer Integration

The `AiAnalyzerStrategy` interface must be implemented by all three adapters:

```java
public interface AiAnalyzerStrategy {
    AiAnalysisResult analyze(String sql, DbType dbType, String schemaContext,
                             String costEstimateContext, String language, UUID aiConfigId);
}
```

`schemaContext` may be `null` or empty when introspection is unavailable; the prompt template
substitutes `(no schema introspection available)` in that case. `costEstimateContext` (AF-624)
carries the same contract for the pre-flight cost estimate — `null`/empty substitutes
`(no cost estimate available)`.

- Adapters route their HTTP calls through **Spring AI 2.0** (`spring-ai-bom:2.0.0`). The autowired `AiAnalyzerStrategy` is `AiAnalyzerStrategyHolder` — it builds `AnthropicChatModel` / `OpenAiChatModel` / `OllamaChatModel` per-org from the `ai_config` row, caches the delegate, and evicts on `AiConfigUpdatedEvent` (no Spring context refresh, no restart).
- The same Spring AI BOM also pins `spring-ai-starter-mcp-server-webmvc` (`2.0.0`) — the stateless MCP server starter used by the `mcp` module. The starter ships with `spring-ai-autoconfigure-mcp-server-common` as an explicit dependency in `backend/pom.xml` to work around a missing transitive in the starter POM (`McpServerStdioDisabledCondition` lives in the common artifact). See `docs/13-mcp.md` and `docs/05-backend.md` → "MCP server and user API keys".
- Active provider per org is the `ai_config.provider` column. There is no `accessflow.ai.provider` property and no `@ConditionalOnProperty` on the strategy classes — they are plain classes, not Spring beans.
- Connection settings (API key, base URL, model, max-tokens, timeout) come from `ai_config`, not from `spring.ai.*` properties. `application.yml` sets `spring.ai.model.{chat,embedding,image,audio.speech,audio.transcription,moderation,decision}=none` so no `ChatModel` is auto-built at startup.
- The default system prompt template (`SystemPromptRenderer.DEFAULT_TEMPLATE`) is in `docs/05-backend.md` — use it verbatim; do not invent a different prompt. It uses named placeholders `{{db_type}}`, `{{schema_context}}`, `{{rag_context}}`, `{{cost_estimate}}` (AF-624 — the pre-flight estimate summary), `{{sql}}`, `{{language}}` (substituted at render time; `{{sql}}` replaced last). Admins may override the prompt **per `ai_config` row** via the nullable `system_prompt_template` column (blank ⇒ default); a custom template **must contain `{{sql}}`** or the service throws `AiConfigInvalidPromptException` (HTTP 400 `AI_CONFIG_INVALID_PROMPT`). The default is served to the admin UI via `GET /admin/ai-configs/prompt-default`.
- **An AI configuration is used only by its own organization.** The holder resolves a configuration by id alone, so the organization is checked by its callers, twice. Every path that calls `AiAnalyzerStrategy` for a stored binding first calls `AiConfigOrganizationGuard.requireOwnedBy(aiConfigId, organizationId)`; a refusal is an `AiNotConfiguredException`, so the async paths record a failed analysis (human review, never an auto-approval, never left in `PENDING_AI`). `AiConfigOrganizationChokepointTest` (ArchUnit) keeps the list of strategy callers closed — a new caller fails the build until it is added there, which is when to make it ask the guard. A datasource, an API connector and a deployment pipeline each refuse an `ai_config_id` their organization does not have with 422 `ILLEGAL_AI_CONFIG_BINDING` (`core.api.IllegalAiConfigBindingException`): datasources through the `core.api.DatasourceAiBindingPolicy` SPI, which `ai` implements because `core` may not import `ai`; API connectors and deployment pipelines through `ai.api.AiConfigLookupService.existsInOrganization` — those two check only a new or changed id, because their columns have no foreign key, a deleted configuration leaves its id behind and the settings forms send it back with every save (do not make that strict: it would block every later save of such a connector). An unknown id and another organization's must stay indistinguishable to the caller — never give the two different answers. (The help agent's own binding answers `404 AI_CONFIG_NOT_FOUND` for both, which is just as indistinguishable; leave it.) See [docs/05-backend.md](docs/05-backend.md) → "An AI configuration is used only by its own organization".
- AI calls are asynchronous — publish a `QuerySubmittedEvent` and handle in the strategy asynchronously using virtual threads.
- The response must be parsed strictly as JSON matching the `AiAnalysisResult` schema. If the AI returns non-JSON or an unexpected schema, log and mark the analysis as failed; do not propagate the exception to the query request.
- The model is always admin-supplied (`ai_config.model`, required). Neither the backend nor the create wizard defaults or suggests a model ID — fixed IDs go stale with every provider release, so never reintroduce a pre-filled or placeholder model name (the one exception is the Voyage embedding pre-fill, coupled to its 1024 dimensions).
- For Hugging Face: reuse `OpenAiAnalyzerStrategy` (OpenAI-compatible wire format) with the Inference Providers router base URL `https://router.huggingface.co/v1` (default; override with a local TGI / Dedicated Endpoint URL). Keyless-capable (placeholder key when no HF token is stored).

---

## Notification System

- All notification delivery is **async and non-blocking** — failures must not affect query workflow state.
- `NotificationDispatcher` listens to Spring `ApplicationEvent` objects; never called synchronously from the workflow engine.
- A handler that calls `NotificationDispatcher` opens no transaction — so it is never an `@ApplicationModuleListener` — and is `@Async` whenever it waits for a commit. The dispatcher writes the in-app rows first: inside a handler-wide transaction an exception that crosses a `@Transactional` method rolls them back even when it is caught, and in an after-commit callback without `@Async` they are never committed (`NotificationHandlerTransactionTest`; [docs/08-notifications.md](docs/08-notifications.md) → "In-app Inbox").
- Personal preferences (#1484) take a user off the inbox, the email and web push; they never change who the recipients are, who may review, or what a shared channel gets. `NotificationDeliveryPlanner` is the only place that applies them, a mandatory notification (`MandatoryNotifications`, decided per context) ignores them, and a failed lookup delivers as if none were stored. The one path a preference adds is the personal Slack direct message (#1486, `SlackDirectMessageSender`): off by default, also for a mandatory notification, and never with decision buttons. An email held for the daily digest or quiet hours goes to `notification_digest_items`, and `NotificationDigestJob` sends one summary per user (#1485) — straight to the mailbox, never through the dispatcher, with no `NotificationEventType` and no attachment. A handler that asks the planner holds no transaction either, like one that calls the dispatcher ([docs/08-notifications.md](docs/08-notifications.md) → "Personal preferences").
- Email bodies use Thymeleaf templates in `resources/templates/email/` — one template per event type.
- Slack messages use Block Kit format (see `docs/08-notifications.md`).
- Webhooks must include `X-AccessFlow-Signature: sha256=<HMAC-SHA256>` on every delivery.
- Webhook retry policy: 1 initial attempt + up to 3 scheduled retries at +30 s, +2 min, +10 min (4 total attempts). Retry delays are configurable via `accessflow.notifications.retry.{first,second,third}`. On exhaustion the dispatcher logs `ERROR`; audit-log integration is deferred until the audit module exists.
- Sensitive channel config fields (`smtp_password`, `webhook_secret`) must be AES-256 encrypted before persistence; never returned in API responses.

Adding a `NotificationEventType` or `NotificationChannelType` value touches thirteen switches, a
Thymeleaf template, sixteen message files and the frontend union — and five of the switches have a
`default`, so the compiler will not find them all → `.claude/patterns/notification-fanout.md`

---

## Git Workflow

Trunk-based: **`main` is the only long-lived branch.** There is no `develop`. Every
branch is cut from `main` and merged back into `main` by PR.

```
main                          → the trunk; production-ready, tagged releases
feature/AF-{n}-description    → from main   (new capability, tied to issue #n)
fix/AF-{n}-description        → from main   (bug fix, tied to issue #n)
chore/AF-{n}-description      → from main   (tooling, docs, release prep)
```

`gh-pages` is release output only (Helm index, connector bundle, help-agent corpus bundle) — never
hand-edited, and **never engine jars**: every clone downloads the branch. Each engine version is a
GitHub Release of its own (`engine-<id>-<version>`, immutable), and `pages.yml` deploys the site,
adding the frozen `legacy-engine-jars.json` set that older backends still fetch from it (#1880). So
the newest GitHub Release is not always the app's — filter on `v*` tags. `dependabot/*` branches are
machine-generated and exempt from the naming rule.

Where no issue exists, a descriptive slug replaces the number
(`fix/AF-security-txt-expiry-guard`) — but the numbered form is strongly preferred, and
`impl-gh-issue` always produces it.

**PR requirements:** passing CI (the single required check is `CI / CI Gate`), ≥ 1 approval, PR description references the issue number. Checkstyle and Spotless run in Maven's `validate` phase, so any `mvn verify` already enforces them — see [docs/11-development.md](docs/11-development.md) → Coding Standards. There is no auto-formatter profile; match the surrounding file's style.

Branch names must match the pattern above. Commit messages should be imperative mood, ≤ 72 chars subject line.

---

## CI / CD

`.github/workflows/ci.yml` — one workflow, conditional area jobs gated by `dorny/paths-filter`,
so branch protection requires exactly **one** check.

- Area jobs: `backend`, `frontend` (includes the `website/` guards), `helm`, `e2e` (3-variant
  matrix), `connectors`, `help-corpus` (regenerates the bundle, fails on drift), `engines`
  (10-engine matrix, fails on SHA pin drift), `terraform`, `actions`. Each runs only when its
  paths changed.
- **`CI / CI Gate` is the only check to mark required.** It `needs` every area job with
  `if: always()` and passes when each is `success` or `skipped`. Never require an individual
  area job — it reports `skipped` on unrelated PRs and would block them.

`.github/workflows/release.yml` is **manual** (`workflow_dispatch`) with a semver `version`
input. A `-suffix` (e.g. `1.2.3-beta.1`) makes it a pre-release: moving tag `:beta` instead of
`:latest`, GitHub "Pre-release" badge, and the stable connectors-index pointer on `gh-pages` is
left untouched. It bumps `backend/pom.xml` + `frontend/package.json` on a **detached** commit and
pushes only the tag, so `main` always reads `1.0.0-SNAPSHOT`. It publishes multi-arch GHCR images,
new engine plugin versions, and the Helm chart (whose `version`/`appVersion` track the app
version 1:1 — the committed `0.1.0` is a placeholder).

`.github/workflows/release-terraform-provider.yml` is separate, fires on
`terraform-provider-vX.Y.Z`, and git-subtree-splits `terraform-provider/` into the
`bablsoft/terraform-provider-accessflow` mirror. Full detail: `docs/11-development.md`,
`docs/16-iac.md`.

Docker images: `backend/Dockerfile` (maven:3-eclipse-temurin-25-alpine → temurin:25-jre-alpine,
non-root) and `frontend/Dockerfile` (node:24-alpine → nginx:alpine, with `frontend/nginx.conf`
handling SPA routing and `no-store` on `runtime-config.js`).

---

## What to Avoid

Each line is a hard rule. Where a pattern file expands on it, follow the arrow.

**Backend**
- `@Autowired` field injection — constructor injection only *(Checkstyle-enforced)*.
- Returning JPA entities from controllers → `patterns/rest-controller.md`.
- `@Transactional` on a controller.
- **Modifying an existing Flyway migration** → `patterns/jpa-entity-migration.md` *(hook-blocked)*.
- `ddl-auto: create`/`update` outside Testcontainers tests.
- `@Scheduled` without `@SchedulerLock` → `patterns/scheduled-job.md` *(hook-blocked)*.
- A third-party import in an `api/` package → `patterns/modulith-module.md`.
- `com.fasterxml.jackson.databind` imports — Jackson 3 is `tools.jackson.*` *(Checkstyle-enforced)*.
  The annotation package `com.fasterxml.jackson.annotation.*` is unaffected and still correct.
- `System.out` / `printStackTrace` — SLF4J only *(Checkstyle-enforced)*.
- Hardcoded user-facing strings in Java → `patterns/backend-i18n.md`.
- Shipping a `Default*Service` without its test → `patterns/backend-test-parity.md`.

**Security**
- Storing the decrypted DB password beyond HikariCP pool init.
- Exposing `password_encrypted` in any response.
- Approving your own query — enforce in the service, not just the UI.
- Hard-coded secrets.

**Frontend**
- `useEffect` for data fetching — TanStack Query → `patterns/frontend-page.md`.
- JWT access tokens in `localStorage`/`sessionStorage`.
- `onError: () => message.error(t('…'))` that discards the server `detail` → `patterns/frontend-page.md`.

**Don't let these drift** — same commit set, always:
- `README.md`, when the pitch, tech-stack versions, quick-start, structure, or top-level
  features change.
- `e2e/tests/`, when a frontend change touches a covered route/form/selector, or adds a
  user-facing flow → `patterns/e2e-spec.md`.
- `website/` + its `sitemap.xml` `<lastmod>` and JSON-LD `dateModified`, and the
  `frontend/src/config/docs.ts` ↔ `website/app.js` anchor contract →
  `patterns/website-drift.md`. Every `frontend/src/pages/admin/` page header passes `docsAnchor`
  (the *View docs* link) — `docs.test.ts` fails on a new admin page without one.
- `docs/09-deployment.md`, when you add a config knob.
- `help-corpus/`, when you edit `website/**`, `docs/09-deployment.md`, `frontend/src/App.tsx`,
  `frontend/src/locales/en.json`, `frontend/src/components/common/Sidebar.tsx`,
  `frontend/src/utils/reviewHubTabs.ts` or a `connectors/*/connector.json` — regenerate with
  `node .github/scripts/build-help-corpus.mjs` and commit the result; the `help-corpus` CI job
  fails on drift. A new route needs a line in that script's `ROUTES` table, a new `website/` area
  needs a `SECTION_RULES` entry, a renamed or regrouped menu entry re-derives the corpus's UI
  vocabulary, and a new connector must be named on `website/docs/integrations/index.html` (its
  engine list claims to be complete); the generator fails loudly on all four.

**Process**
- Multi-paragraph comments or doc comments on obvious methods.
- Features beyond what was requested; designing for hypothetical future requirements.