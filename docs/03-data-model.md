# 03 — Data Model

All entities are stored in AccessFlow's **internal PostgreSQL database**. Customer databases are never written to except through the proxied, approved query path.

> **Naming convention:** All tables use `snake_case`. All primary keys are `UUID`. All timestamps are `TIMESTAMPTZ`.

> **Startup bootstrap.** The `bootstrap` module (see [docs/05-backend.md → "Startup bootstrap"](05-backend.md#startup-bootstrap-env-driven-admin-config) and [docs/09-deployment.md → "Bootstrap configuration"](09-deployment.md#bootstrap-configuration)) seeds the rows below from `ACCESSFLOW_BOOTSTRAP_*` env vars on every backend start. No new tables / columns / enums are introduced for that feature — bootstrap reuses the existing unique constraints (`(organization_id, name)`, `(organization_id, provider)`, or singleton-per-org) as the upsert keys.

---

## organizations

Represents a tenant. A deployment hosts **one or more** organizations, each fully isolated — every
other entity is scoped by `organization_id`, and the request principal's org is always derived from
the JWT, never from the request body. Organizations are first-class, manageable resources: platform
admins (see `users.platform_admin`) create, configure, disable, and enable them across the cluster
through the `/api/v1/platform/organizations` endpoints (see [04-api-spec.md → Platform Organizations](04-api-spec.md#platform-organizations) and [07-security.md → Multi-tenant isolation](07-security.md#multi-tenant-isolation-af-456)). Per-org quotas cap how much each tenant may consume.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `name` | VARCHAR(255) NOT NULL |
| `slug` | VARCHAR(100) UNIQUE — URL-safe identifier |
| `disabled` | BOOLEAN NOT NULL DEFAULT false (AF-456) — when true the tenant is kill-switched: its users are blocked at login (local + SSO) and every authenticated request is rejected by a lightweight per-request org-status lookup, so disabling takes effect immediately (no cache). |
| `max_datasources` | INTEGER nullable (AF-456) — per-org cap on datasources. NULL or 0 = unlimited. Enforced at datasource creation; breach → HTTP 409 `QUOTA_EXCEEDED`. |
| `max_users` | INTEGER nullable (AF-456) — per-org cap on active users. NULL or 0 = unlimited. Enforced at user creation and invitation issuance (counts active users); breach → HTTP 409 `QUOTA_EXCEEDED`. |
| `max_queries_per_day` | INTEGER nullable (AF-456) — per-org cap on query submissions. NULL or 0 = unlimited. Enforced as a rolling trailing-24h count over `query_requests` (no counter table, no reset job); breach → HTTP 409 `QUOTA_EXCEEDED`. |
| `governs_apis` | BOOLEAN NOT NULL DEFAULT false (AF-898) — the org opted into API access governance in the first-run wizard. A **visibility hint, not an entitlement**: it adds the "create your first API connector" step to `GET /admin/setup-progress` and, since #926, decides whether the SPA offers the API sidebar sub-sections, the API review-hub tab and the API dashboard widgets. It gates no route, permission or endpoint authorization — `apigov` stays fully usable either way and every deep link keeps working. Settable at `POST /auth/setup`, changeable by an org admin via `PUT /admin/governance-domains` or by a platform admin via `PUT /platform/organizations/{id}`. |
| `governs_deployments` | BOOLEAN NOT NULL DEFAULT false (AF-898) — the same for deployment approval governance: the "create your first deployment pipeline" step, plus the Deployments sidebar sub-sections, the Deployments/Rollbacks review-hub tabs and the three deployment dashboard widgets (#926). |
| `offers_access_requests` | BOOLEAN NOT NULL DEFAULT true — the org offers the self-service just-in-time **Request access** surface (`/access-requests`, AF-378 / #582). Visibility only, like the two `governs_*` flags: when false the SPA hides the navigation entries, the *My access requests* dashboard widget and the editor / *My access* request shortcuts (the review page returns while requests are pending), but no route, permission, endpoint or submission reads it — access requests stay fully usable. Changeable by an org admin via `PUT /admin/governance-domains`, by a platform admin via `PUT /platform/organizations/{id}`, or declared at bootstrap. |
| `offers_erasure_requests` | BOOLEAN NOT NULL DEFAULT true — the self-service **Request erasure** surface (`/lifecycle/erasure`, AF-499 / AF-519). Visibility only: when false the SPA hides the *Request erasure* and *Erasure review* navigation entries — the first returns while the user has erasure requests of their own, the second while requests are pending. It has no dashboard widget. |
| `created_at` | TIMESTAMPTZ |
| `updated_at` | TIMESTAMPTZ |

The `disabled` / `max_*` columns are added by `V87__org_isolation_quotas_platform_admin.sql`. The two
`governs_*` columns are added by `V158__organization_governance_domains.sql`, whose backfill sets each
flag to `true` for any organization that already owns an `api_connectors` / `deployment_pipelines`
row — an upgraded tenant never gets its checklist re-opened with a step it has already satisfied.
The two `offers_*` columns are added by `V235__organization_self_service_surfaces.sql`; they default
to `true`, so every existing organization keeps offering both surfaces and no backfill is needed.

---

## users

Platform users. Can be created locally, auto-provisioned via SAML/OIDC login, or provisioned by
an identity provider over SCIM 2.0 (#621).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `email` | VARCHAR(255) UNIQUE NOT NULL |
| `display_name` | VARCHAR(255) |
| `password_hash` | VARCHAR — null if SSO-only user |
| `auth_provider` | ENUM: `LOCAL` \| `SAML` \| `OAUTH2` \| `SCIM` (`SCIM` added in V141, #621 — IdP-provisioned, no password, signs in via SSO) |
| `saml_subject` | VARCHAR — SAML NameID, nullable |
| `role` | ENUM: `ADMIN` \| `REVIEWER` \| `ANALYST` \| `READONLY` \| `AUDITOR` (`AUDITOR` added in V91 — dedicated read-only compliance role, AF-459). **Nullable since V114 (AF-522)** — populated (and kept in sync) for users on a system role, NULL for users on a custom role; `role_id` is the source of truth. |
| `role_id` | FK → `roles`, nullable (AF-522, V114) — the user's assigned role (system or custom). Backfilled from the legacy `role` enum for pre-existing rows. Indexed (`idx_users_role_id`). |
| `platform_admin` | BOOLEAN NOT NULL DEFAULT false (AF-456) — orthogonal super-admin flag (**not** a fifth role). A platform admin keeps their home-org `role` and is additionally granted the Spring Security authority `PLATFORM_ADMIN`, which unlocks the cross-org `/api/v1/platform/organizations` management plane. The JWT carries a `platform_admin` claim and the login / `GET /me` user object includes a `platform_admin` boolean. The bootstrap admin and the first-run setup-wizard admin are provisioned as platform admins (a pre-existing bootstrap admin is promoted on an upgrade re-run). Added by `V87__org_isolation_quotas_platform_admin.sql`. |
| `is_active` | BOOLEAN DEFAULT true |
| `last_login_at` | TIMESTAMPTZ |
| `preferred_language` | VARCHAR(20) — BCP-47 code (`en`, `es`, `de`, `fr`, `zh-CN`, `ru`, `hy`, `ko`); nullable, falls back to the org default |
| `totp_secret_encrypted` | VARCHAR(512) — AES-256-GCM ciphertext of the TOTP shared secret. Set during enrolment, cleared on disable. Null when 2FA is not enabled. |
| `totp_enabled` | BOOLEAN NOT NULL DEFAULT false — flipped to true only after the user confirms enrolment with a valid code |
| `totp_backup_codes_encrypted` | TEXT — AES-256-GCM ciphertext of a JSON array of bcrypt hashes (one per single-use recovery code). Codes are removed from the array as they're consumed. Null when 2FA is not enabled. |
| `attributes` | JSONB NOT NULL DEFAULT `'{}'` (AF-380) — admin-editable per-user attribute map, resolvable in row-security predicates as `:user.<key>`. Set via the user admin API; **not** synced from the IdP. Added by `V61__add_users_attributes.sql`. |
| `principal_type` | ENUM `principal_type`: `HUMAN` \| `SERVICE_ACCOUNT`, NOT NULL DEFAULT `HUMAN` (#868, V173, epic #867) — the person-vs-non-human discriminator. A service account is **still a `users` row** (every actor FK points at `users(id)`; the self-approval invariant is a `UUID.equals` on it) with a 1:1 detail row in [`service_accounts`](#service_accounts-serviceaccounts-868--epic-867). At runtime only `UserAdminService.setPrincipalType`, called from `ServiceAccountProvisioningService.ensureRegistered` in the same transaction as the detail row, ever flips it; the one other writer is the V173 backfill, which flipped exactly the users recorded in `bootstrap_state` as `SERVICE_ACCOUNT`. Enforced on the sign-in surface since #869 — password login, refresh and the SAML / OAuth2 exchanges all reject a `SERVICE_ACCOUNT` (401 `SERVICE_ACCOUNT_SIGN_IN_BLOCKED`); API-key authentication is the only way in. #872 enforces the MCP tool allow-list at every `tools/call` (`serviceaccounts.api.ServiceAccountToolPolicyService`); #873 caps every API-key-authenticated request per identity (`service_accounts.rate_limit_*` when set, the deployment default otherwise — humans' personal keys included). |
| `scim_external_id` | VARCHAR(255), nullable (#621, V139) — the IdP-side SCIM `externalId`. Partial unique index `uq_users_org_scim_external_id ON (organization_id, scim_external_id) WHERE scim_external_id IS NOT NULL`. |
| `created_at` | TIMESTAMPTZ |
| `updated_at` | TIMESTAMPTZ NOT NULL (#621, V139; backfilled from `created_at`) — maintained by JPA `@PreUpdate`, feeds SCIM `meta.lastModified`. |

---

## user_preferences

One JSON document of UI preferences per user, behind `GET` / `PUT` / `PATCH /me/preferences`
(#1503, V232; see [04-api-spec.md → Me Preferences](04-api-spec.md#me-preferences-mepreferences)).
A user who has never written a preference has no row. The UI language is not in it: it stays in
`users.preferred_language`.

| Column | Type / Notes |
|--------|-------------|
| `user_id` | UUID PK, FK → `users` ON DELETE CASCADE |
| `document` | JSONB NOT NULL DEFAULT `'{}'` — a flat map from namespaced key (`ui.theme`, `dashboard.layout`) to any JSON value but `null`. At most 64 keys, 16 KiB per value and 64 KiB in total, enforced by the service. |
| `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT `now()` — the last write |

**The document is opaque UI state.** The server never interprets a value, and nothing outside
`/me/preferences` reads the document: no authorization, routing, masking or notification decision may
depend on it. It must never hold a credential, a token, SQL text, result data or any other domain
data — only ids and UI flags. A new namespace is one more constant in
`core.api.UserPreferenceNamespace`.

There is no version column. Every write takes a row lock. With `PATCH` the last write wins for each
key; `PUT` replaces the whole document, including keys another client has just written.

---

## saved_views

A user's named views of a list — filters, sort and hidden columns — behind `/me/saved-views` (#1505,
V234; see [04-api-spec.md → Me Saved Views](04-api-spec.md#me-saved-views-mesaved-views)). A table of
its own rather than a key in `user_preferences`: a view has an identity, a unique name and a default
flag, and is edited from several browsers.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `user_id` | UUID NOT NULL, FK → `users` ON DELETE CASCADE — the owner, and the only user who can read or change the view |
| `list_key` | VARCHAR(64) NOT NULL — `queries`, `audit_log` or `reviews_queries`, the query review queue (`core.api.SavedViewList`). Not a PostgreSQL enum, so a new list needs no migration. Never changes after the insert |
| `name` | VARCHAR(80) NOT NULL |
| `state` | JSONB NOT NULL — an object of at most 8 KiB and 32 nesting levels, enforced by the service |
| `is_default` | BOOLEAN NOT NULL DEFAULT FALSE — the view the list opens with |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT `now()`. Losing the default to another view does not change `updated_at` |

Indexes:

- `uq_saved_views_user_list_name` — UNIQUE `(user_id, list_key, lower(name))`
- `uq_saved_views_user_list_default` — UNIQUE `(user_id, list_key) WHERE is_default`: at most one
  default per user and list

**`state` is opaque UI state.** The frontend owns its shape. The server never interprets it, and
nothing outside `/me/saved-views` reads the table: a view is never an input to a list query, so it
cannot widen what a user may see. It must never hold a credential, a token, SQL text or result data.

There is no version column. Every write takes a transaction-scoped advisory lock on the user, so
concurrent requests cannot exceed the cap of 20 views per user and list. The last write to a view wins.

---

## roles

Roles composable from the fixed, code-defined functional-permission catalog (AF-522, V114). The 5
system roles are immutable **global** rows shared by every organization; custom roles are
org-scoped. An organization's visible roles = global system roles ∪ its custom roles.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK — system roles use fixed literal UUIDs seeded by V114 |
| `organization_id` | FK → `organizations` ON DELETE CASCADE, **nullable** — NULL = global system role. `CHECK (is_system = (organization_id IS NULL))` |
| `name` | VARCHAR(100) NOT NULL — unique case-insensitively among global rows (`uq_roles_system_name`) and per org (`uq_roles_org_name`) |
| `description` | VARCHAR(500), nullable |
| `is_system` | BOOLEAN NOT NULL DEFAULT false — system roles reject update/delete (`409 ROLE_SYSTEM_IMMUTABLE`) |
| `created_at` / `updated_at` | TIMESTAMPTZ |
| `version` | BIGINT — optimistic lock |

## role_permissions

One row per permission granted to a role. Permission values are `core.api.Permission` enum names
stored as text — the catalog itself is fixed in code and not editable via API. For **system**
roles these rows are display/catalog data only (runtime resolution answers from
`core.api.SystemRolePermissions`; a parity test keeps the seeds in sync with the code map).

| Column | Type / Notes |
|--------|-------------|
| `role_id` | FK → `roles` ON DELETE CASCADE (composite PK with `permission`) |
| `permission` | VARCHAR(100) NOT NULL — a `Permission` enum name |

Catalog values added after `V114` are seeded for the system roles that hold them by their own
one-file migration (`V134`, `V146`, `V148`, `V151`, `V171`, `V174`, `V179` — the last three seed
`SQL_REVIEW_MANAGE` (#861), `SERVICE_ACCOUNT_MANAGE` (#868) and `SCHEMA_CHANGE_MANAGE` (#878)
for `ADMIN`; later additions follow the same pattern, e.g. `V194` seeds `DATA_BUDGET_MANAGE`, #942);
`SystemRoleSeedParityIntegrationTest` fails when a value lands without its seed.

---

## api_keys

Per-user API keys used to authenticate the AccessFlow MCP server and other programmatic clients
without a browser session. Keys are issued once (plaintext shown on creation only), stored as a
SHA-256 hash, and revocable individually. A key inherits the owning user's role and datasource
permissions exactly — there is no separate scope model.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `user_id` | FK → `users` ON DELETE CASCADE — the owning user |
| `name` | VARCHAR(100) NOT NULL — user-supplied label (UNIQUE per `user_id`) |
| `key_prefix` | VARCHAR(16) NOT NULL — first 12 chars of the raw key (e.g. `af_kQ7abcde`), shown in the UI for identification |
| `key_hash` | VARCHAR(128) NOT NULL UNIQUE — SHA-256 hex of the raw key; the source of truth used by the auth filter |
| `expires_at` | TIMESTAMPTZ — optional expiry; nullable for non-expiring keys |
| `last_used_at` | TIMESTAMPTZ — bumped on each successful authentication |
| `revoked_at` | TIMESTAMPTZ — non-null when the key has been revoked; revoked keys never authenticate |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |
| `application_name` | VARCHAR(100) nullable (#938, V189) — the calling application this key identifies (e.g. `reporting-service`). Set at issue time only (`POST /me/api-keys`, `POST /admin/service-accounts/{id}/api-keys`; a rotation inherits it unless the request names another); there is no update path, and the bootstrap-declared key carries none. Recorded on every request the key authenticates as the **trusted** `API_KEY` application source — it cannot be forged without the key. Identification and audit only, never an authorization input |
| `bootstrap_declared` | BOOLEAN NOT NULL DEFAULT FALSE (#871, V175) — `TRUE` on the one key the bootstrap reconciler declares for a service account (`accessflow.bootstrap.service-accounts[].api-key`). Set by `ApiKeyService.importOrUpdate`, which in the same transaction clears it on the user's other keys, so a renamed `api-key-name` turns the previous row into an ordinary revocable key. A declared key can be neither revoked nor rotated (`409 API_KEY_BOOTSTRAP_DECLARED` on `/me/api-keys`, `409 SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED` on the admin surface): `importOrUpdate` clears `revoked_at` on every changed reconcile, so a revoke would only appear to succeed until the next restart. **Backfill (V175):** every key already owned by a `managed_by = BOOTSTRAP` service account is marked — deliberately conservative, because the reconciler short-circuits on an unchanged fingerprint and would otherwise never re-import (and re-flag) an existing declared key; any extra key such an account already holds (a pre-#868 adopted human's personal key, or one the bot minted for itself via `/me/api-keys`) is over-marked, and the remediation the 409 names — rotate the declared secret at the bootstrap source and restart — is also what fixes it, since that changed reconcile re-flags exactly the declared key and demotes the rest. `ServiceAccountKeyBackfillIntegrationTest` replays the shipped statement |

**Indexes**
- `idx_api_keys_user (user_id)` — user-scoped list view
- `idx_api_keys_org (organization_id)` — org-scoped cleanup on org delete
- `idx_api_keys_active_hash (key_hash) WHERE revoked_at IS NULL` — fast filter lookups

The raw key uses the format `af_<32-byte base64url, no padding>` (~38 chars). The plaintext is
**never persisted** — only the `key_hash` and `key_prefix` are. See `docs/07-security.md` →
"API key authentication" and `docs/13-mcp.md` for the full lifecycle and auth flow.

---

## service_accounts (`serviceaccounts`, #868 / epic #867)

The 1:1 detail row of a non-human identity — an MCP-connected agent, the Terraform provider, a CI
job. #868 lands the schema, the discriminator on `users`, the backfill, the module's read-side
lookup (`ServiceAccountLookupService`), the single write chokepoint
(`ServiceAccountProvisioningService.ensureRegistered` — flips `users.principal_type` and upserts
this row in one transaction) and the `SERVICE_ACCOUNT_MANAGE` permission (`USERS` group, `ADMIN`
only, seeded by `V174`). #871 adds the second caller of the chokepoint — `ServiceAccountAdminService`
behind `/admin/service-accounts` (create / update / deactivate and key issue / rotate / revoke on the
account's behalf, see [04-api-spec.md](04-api-spec.md#service-accounts-adminservice-accounts-service_account_manage-871)) —
and populates `description` / `owner_user_id`; `mcp_tool_allow_list` is enforced at MCP invocation since
#872 and the rate limits by #873. The detail row **is part of the identity**, so unlike other modules' cross-module
references these are real foreign keys: deleting the user deletes the account, deleting the owning
human only detaches ownership. Created by `V173`.

| Column | Type / Notes |
|--------|-------------|
| `user_id` | UUID PK, FK → `users` ON DELETE CASCADE — the `users` row this extends; there is no separate identity id |
| `organization_id` | FK → `organizations` ON DELETE CASCADE. Indexed (`idx_service_accounts_org`) |
| `description` | VARCHAR(500), nullable — free text set from the admin surface (#871) |
| `owner_user_id` | FK → `users` ON DELETE SET NULL, nullable — the human the account acts for (#871). The admin surface only accepts an active `HUMAN` user of the same organization (`422 SERVICE_ACCOUNT_OWNER_INVALID`); it confers nothing — on-behalf-of attribution is #874 |
| `managed_by` | ENUM `service_account_source`: `UI` \| `BOOTSTRAP`, NOT NULL — which surface owns the account's *declared* fields: email, display name and role on `users`, and the `bootstrap_declared` key in `api_keys`. The bootstrap reconciler stamps `BOOTSTRAP` on every create and changed re-run; `POST /admin/service-accounts` stamps `UI` (#871). Note the reconciler only *uses* display name and role when it creates the user — it never re-asserts them on an existing one — so what keeps a `BOOTSTRAP` account's declared fields in sync with the YAML is the admin surface refusing to change them (`409 SERVICE_ACCOUNT_BOOTSTRAP_MANAGED`; sending the current value is a no-op). `active` is not declared: the reconciler never resurrects a deactivated account, and `PUT { "active": true }` is the remediation. The remaining columns are UI-owned on both and are never touched by a bootstrap re-run |
| `mcp_tool_allow_list` | TEXT[], nullable — MCP tool names the account may invoke (set via the admin surface since #871, validated against the catalog — `422 SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL`; enforced at every MCP `tools/call` since #872 by `ServiceAccountToolPolicyService` behind the `mcp` module's `GuardedToolCallback` — `tools/list` is not filtered). **`NULL` = every tool, `'{}'` = none.** Tool names rather than an enum type, so a renamed tool never makes a row unreadable; the catalog is `serviceaccounts.api.McpToolName`, kept equal to the registered `@Tool` set by `McpToolNameParityTest` |
| `rate_limit_per_minute` | INTEGER, nullable — set via the admin surface (#871, `@Positive`), enforced on every API-key request by `DefaultServiceAccountRateLimiter` (#873); `NULL` = the deployment default `accessflow.serviceaccounts.rate-limit.requests-per-minute` (120) |
| `rate_limit_per_day` | INTEGER, nullable — set via the admin surface (#871, `@Positive`), enforced by #873; `NULL` = the deployment default `accessflow.serviceaccounts.rate-limit.requests-per-day` (0 = unlimited) |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT `CURRENT_TIMESTAMP` — `updated_at` maintained by JPA `@PreUpdate` |

> **Backfill (V173):** `BootstrapStateTracker` records every reconciler-created service account as a
> `bootstrap_state` row with `resource_type = 'SERVICE_ACCOUNT'` and `resource_id = users.id`, so
> the pre-existing set is exactly identifiable: those users are flipped to `SERVICE_ACCOUNT` and get
> a `managed_by = 'BOOTSTRAP'` row; every other user stays `HUMAN`.
> `ServiceAccountIdentityBackfillIntegrationTest` replays the shipped statements.

---

## service_account_delegated_principals (`serviceaccounts`, #874)

Which humans a service account may name in `X-AccessFlow-On-Behalf-Of`. A row is **consent to be
named**, never a transfer of anything: the agent's effective permissions stay its own (the resolved
principal lives in a request attribute that nothing on the authorization path reads), and it confers
no review authority in either direction. It is the mirror image of [`review_delegations`](#review_delegations-622),
which borrows a human's review *authority* — the two must never be confused, which is also why a
reviewer delegation can never target a service account (`DefaultReviewDelegationService` refuses a
non-`HUMAN` delegate). Rows are inserted and soft-revoked, never edited (no optimistic lock), so the
grant that authorised a past submission survives as evidence. Flyway V176 — which also retires
(`revoked_at = now()`, `revoked_by` NULL) any pre-existing `review_delegations` row whose delegate is
a service account, the direction the service refuses from now on.

| Column | Type |
|--------|------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL, FK → `organizations` `ON DELETE CASCADE` |
| `service_account_user_id` | UUID NOT NULL, FK → `users` `ON DELETE CASCADE` — the agent; must already be `principal_type = SERVICE_ACCOUNT` (a human id is a 404 at grant time) |
| `principal_user_id` | UUID NOT NULL, FK → `users` `ON DELETE CASCADE` — the human; must be active and `HUMAN` at grant time. `CHECK (service_account_user_id <> principal_user_id)` |
| `granted_by` | UUID nullable, FK → `users` `ON DELETE SET NULL` — the human themself (`/me/service-account-delegations`) or an admin |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT `now()` |
| `expires_at` | TIMESTAMPTZ nullable — NULL = open-ended; the header check treats `expires_at <= now()` as absent |
| `revoked_at` / `revoked_by` | TIMESTAMPTZ / UUID, nullable — soft revoke |

Indexes: `uq_sa_delegated_principals_live` — **partial UNIQUE** `(service_account_user_id, principal_user_id) WHERE revoked_at IS NULL`, so at most one live grant exists per pair (the service pre-checks and translates the raced violation to `409 SERVICE_ACCOUNT_DELEGATION_EXISTS`); `idx_sa_delegated_principals_principal` on `(organization_id, principal_user_id)` for the self-service list. The header hot path is `findLive(service_account_user_id, principal_user_id, now)` — unrevoked and unexpired — after the principal has already passed the organization / active / `HUMAN` checks.

---

## datasources

A customer database that AccessFlow proxies. Credentials are stored encrypted.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `name` | VARCHAR(255) — human-readable label; **UNIQUE per organization** (case-insensitive at the service layer) |
| `db_type` | ENUM: `POSTGRESQL` \| `MYSQL` \| `MARIADB` \| `ORACLE` \| `MSSQL` \| `CUSTOM` \| `MONGODB` \| `COUCHBASE` \| `REDIS` \| `CASSANDRA` \| `SCYLLADB` \| `ELASTICSEARCH` \| `OPENSEARCH` \| `DYNAMODB` \| `NEO4J` \| `SNOWFLAKE` \| `BIGQUERY` \| `DATABRICKS` — `CUSTOM` is paired with either `connector_id` (a catalog connector such as ClickHouse) or `custom_driver_id` + `jdbc_url_override` (an uploaded driver). `MONGODB` is the NoSQL document engine: a native (non-JDBC) connector whose engine plugin is resolved on demand through the connector catalog (AF-414), using the standard `host`/`port`/`database_name`/`username`/`password`/`ssl_mode` fields (no `connector_id`, no `jdbc_url_override`). `COUCHBASE` is the second NoSQL document engine (AF-412, migration `V72`): the SQL++ engine plugin, same on-demand model, with `database_name` holding the bucket. `REDIS` is the NoSQL **key-value** engine (AF-419, migration `V74`, category `KEY_VALUE`): the native Jedis engine plugin, same on-demand model, with `database_name` holding the numeric DB index (default `0`). `CASSANDRA` is the NoSQL **wide-column** engine (AF-421, migration `V75`, category `WIDE_COLUMN`): the native DataStax-driver CQL engine plugin, same on-demand model, with `database_name` holding the keyspace and the `local_datacenter` column required. `SCYLLADB` (migration `V76`) is CQL-compatible and served by the very same Cassandra plugin JAR (which registers a second `QueryEngine` provider with `engineId="scylladb"`); it has its own `db_type` only because the catalog allows one connector per non-`CUSTOM` dialect. `ELASTICSEARCH` is the NoSQL **search** engine (AF-420, migration `V78`, category `SEARCH`): the native low-level-REST-client engine plugin, same on-demand model, queried with a JSON envelope; `database_name` is optional (it only scopes introspection — the index is named in the query) and the optional `api_key_encrypted` column carries an API key as an alternative to `username`/`password`. `OPENSEARCH` (migration `V79`) is wire-compatible and served by the very same Elasticsearch plugin JAR (which registers a second `QueryEngine` provider with `engineId="opensearch"`); it has its own `db_type` for the same one-connector-per-dialect reason. `DYNAMODB` is the NoSQL **key-value** engine (AF-422, migration `V81`, category `KEY_VALUE`): the native AWS-SDK-v2 PartiQL engine plugin, same on-demand model, but its connection is **cloud credentials + region, not host/port** — `database_name` holds the AWS region, `username` the access key id, `password_encrypted` the secret access key, and `jdbc_url_override` an optional custom endpoint (DynamoDB Local / VPC); `host`/`port` are unused. `NEO4J` is the NoSQL **graph** engine (AF-423, migration `V82`, category `GRAPH`): the native Neo4j-Java-driver Cypher engine plugin over Bolt, same on-demand model, with `database_name` holding the Neo4j database (required) and the SSL mode encoded in the Bolt scheme; like DynamoDB it also accepts a full `bolt://` / `neo4j+s://` URI in `jdbc_url_override` (Aura / clustered routing) in place of host/port. `SNOWFLAKE`, `BIGQUERY`, and `DATABRICKS` are the cloud **data-warehouse** engines (AF-629, migrations `V124`/`V125`/`V126`, category `WAREHOUSE` — SQL-dialect but engine-managed, since their auth models don't fit pooled JDBC): `SNOWFLAKE` uses `host` (account host), `database_name` (database), `username`, and `password_encrypted` holding a password **or** a PKCS#8 private-key PEM (key-pair JWT; a passphrase-protected PEM additionally needs `private_key_passphrase_encrypted`), with `jdbc_url_override` an optional full `jdbc:snowflake://` URL carrying warehouse/role/schema parameters (`port` unused); `BIGQUERY` is cloud-credentials only — `database_name` holds the GCP project (optionally `project.dataset` to pin a default dataset), `password_encrypted` the service-account key JSON, and `jdbc_url_override` an optional custom endpoint (emulator) — `host`/`port`/`username` unused; `DATABRICKS` uses `host` (workspace host), `password_encrypted` (personal access token), a **required** `jdbc_url_override` holding the SQL-warehouse HTTP path (`/sql/1.0/warehouses/<id>`), and an optional `database_name` (Unity Catalog catalog). See [14-connectors.md](./14-connectors.md), [05-backend.md → MongoDB engine](./05-backend.md#mongodb-engine), [05-backend.md → Couchbase engine](./05-backend.md#couchbase-engine), [05-backend.md → Redis engine](./05-backend.md#redis-engine), [05-backend.md → Cassandra engine](./05-backend.md#cassandra-engine), [05-backend.md → Elasticsearch engine](./05-backend.md#elasticsearch-engine), [05-backend.md → DynamoDB engine](./05-backend.md#dynamodb-engine), [05-backend.md → Neo4j engine](./05-backend.md#neo4j-engine), [05-backend.md → Snowflake engine](./05-backend.md#snowflake-engine), [05-backend.md → BigQuery engine](./05-backend.md#bigquery-engine), and [05-backend.md → Databricks engine](./05-backend.md#databricks-engine). Added by migration `V71`. |
| `host` | VARCHAR(255) — nullable; required for bundled `db_type`s, absent when `db_type=CUSTOM` |
| `port` | INTEGER — nullable; same rule as `host` |
| `database_name` | VARCHAR(255) — nullable; same rule as `host` |
| `username` | VARCHAR(255) — service account username |
| `password_encrypted` | TEXT — AES-256-GCM encrypted at rest, **or** a verbatim external secret reference (`vault:<mount>/<path>#<field>` / `aws:<name-or-arn>[#jsonField]` / `azure:<secret-name>`, AF-448) resolved through the deployment's enabled secret store at credential-use time. Detection is by prefix — AES ciphertext is Base64 and never contains `:`. |
| `ssl_mode` | ENUM: `DISABLE` \| `REQUIRE` \| `VERIFY_CA` \| `VERIFY_FULL` |
| `connection_pool_size` | INTEGER DEFAULT 10 |
| `max_rows_per_query` | INTEGER DEFAULT 1000 — hard cap on SELECT result rows. Surfaced to the proxy module via `DatasourceConnectionDescriptor.maxRowsPerQuery` and clamped at execution time to `accessflow.proxy.execution.max-rows`. |
| `require_review_reads` | BOOLEAN NOT NULL DEFAULT false — **deprecated, no effect.** Stored and returned for older API clients and Terraform providers; no query decision reads it. The review plan decides (`review_plan_id`). To be dropped in a later release |
| `require_review_writes` | BOOLEAN NOT NULL DEFAULT true — **deprecated, no effect**, as `require_review_reads` |
| `review_plan_id` | FK → `review_plans` NULL — the review plan that governs this datasource's queries; NULL means none ([05-backend.md → Requests on a datasource with no review plan](05-backend.md#requests-on-a-datasource-with-no-review-plan-1517)). The service layer refuses a plan of another organization when the datasource is saved (404 `REVIEW_PLAN_NOT_FOUND`). The foreign key compares the plan id alone, so a row saved before that check existed can still name one. |
| `ai_analysis_enabled` | BOOLEAN DEFAULT true |
| `ai_config_id` | FK → `ai_config(id)` NULL, ON DELETE SET NULL — which AI configuration runs analysis (and text-to-SQL generation) for this datasource. Required (and enforced by the service layer) when `ai_analysis_enabled = true` **or** `text_to_sql_enabled = true`. The foreign key does not compare organizations: the service layer refuses a configuration of another organization when the binding is saved (422 `ILLEGAL_AI_CONFIG_BINDING`) and again before it is used — see [05-backend.md → An AI configuration is used only by its own organization](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization). |
| `text_to_sql_enabled` | BOOLEAN DEFAULT false — when true, users may generate a SQL draft from a natural-language prompt via `POST /api/v1/queries/generate-sql` (AF-335). Reuses `ai_config_id`; independent of `ai_analysis_enabled`. The generated SQL is only a draft — it is still submitted through the normal pipeline, so all governance applies. |
| `custom_driver_id` | FK → `custom_jdbc_driver(id)` NULL, ON DELETE RESTRICT — when set, the proxy uses the uploaded driver's per-driver classloader instead of a catalog connector. A `CUSTOM` datasource sets exactly one of `custom_driver_id` or `connector_id`. |
| `connector_id` | VARCHAR(64) NULL — references a catalog connector by its manifest id (e.g. `clickhouse`; see [14-connectors.md](./14-connectors.md)). Set for a `CUSTOM` datasource backed by an installed connector: the proxy loads the connector's cached driver into a per-connector classloader and builds the JDBC URL from the connector's template + host/port/database. Null for the five dialects and for uploaded-driver datasources. Only allowed when `db_type=CUSTOM`. |
| `jdbc_url_override` | TEXT NULL — free-form JDBC connection string; used by an uploaded-driver `CUSTOM` datasource (required there, rejected for any bundled `db_type` and for connector-backed datasources, which build their URL from the connector template). Stored as plain text, so it **must not carry a credential**: the service refuses one with 422 `DATASOURCE_URL_CONTAINS_CREDENTIALS` and reads mask any already stored (#1520 — see [07-security.md](./07-security.md#credentials-in-connection-urls-1520)). |
| `local_datacenter` | VARCHAR(255) NULL (AF-421, migration `V77`) — the Cassandra / ScyllaDB driver's load-balancing datacenter (`withLocalDatacenter(...)`). NULL for every other dialect; the service layer **requires** it when `db_type` is `CASSANDRA` or `SCYLLADB`. |
| `result_cache_enabled` | BOOLEAN NOT NULL DEFAULT false (AF-457, migration `V115`) — opt-in SELECT result caching for this datasource. Entries live in Redis and are invalidated on any write to a referenced table; see [05-backend.md → SELECT result caching](./05-backend.md#select-result-caching). |
| `result_cache_ttl_seconds` | INTEGER NULL (AF-457, migration `V115`) — per-datasource cache TTL. NULL falls back to the deployment default (`ACCESSFLOW_PROXY_CACHE_DEFAULT_TTL`). |
| `api_key_encrypted` | TEXT NULL (AF-420, migration `V80`) — AES-256-GCM-encrypted API key for the search engines (`ELASTICSEARCH` / `OPENSEARCH`), sent as `Authorization: ApiKey`. `@JsonIgnore`, never returned in an API response. NULL for basic-auth search datasources and every other dialect; the service layer requires **either** `username`+`password` **or** `api_key` for a search datasource. May also hold an external secret reference (AF-448), same semantics as `password_encrypted`. |
| `private_key_passphrase_encrypted` | TEXT NULL (#632, migration `V163`) — AES-256-GCM-encrypted passphrase for a passphrase-protected (encrypted) PKCS#8 private key held in `password_encrypted`, used by `SNOWFLAKE` key-pair auth. `@JsonIgnore`, never returned in an API response. NULL for password credentials, unencrypted PEMs, and every other dialect; the service layer rejects it for any `db_type` other than `SNOWFLAKE`. May also hold an external secret reference (AF-448), same semantics as `password_encrypted`. |
| `environment` | ENUM `datasource_environment` NULL (#861, migration `V170`): `DEVELOPMENT` \| `TEST` \| `STAGING` \| `PRODUCTION`. Optional — an unset environment is a legitimate state. It keys per-environment SQL review severity: a datasource resolves to the [`sql_review_rulesets`](#sql-review-sqlreview-861--epic-860) row bound to its environment, else the organization-wide default (`environment IS NULL`), else no rules. Existing rows stay NULL. Set on create, and on update via `environment` (null = unchanged) / `clear_environment` (unset). |
| `max_bytes_scanned_per_query` | BIGINT nullable, `CHECK > 0` (#941, V192) — the **bytes-scanned cap**: the largest pre-flight scan estimate a query on this datasource may have, in raw bytes. NULL = no cap. Configurable only on the engines whose dry-run reports a bytes estimate — BigQuery, Snowflake, Databricks (`core.api.BytesScannedCapSupport`); any other engine is refused with 422 `BYTES_SCANNED_CAP_NOT_SUPPORTED`. Set on create; on update `max_bytes_scanned_per_query` (null = unchanged) / `clear_max_bytes_scanned_per_query` (remove). Enforced when the query leaves `PENDING_AI` and again just before execution — see [05-backend.md → Bytes-scanned cost caps](05-backend.md#bytes-scanned-cost-caps-941) |
| `bytes_cap_missing_estimate` | ENUM `bytes_cap_missing_estimate_action` NOT NULL DEFAULT `REQUIRE_REVIEW` (#941, V192) — what the cap does when a query has **no** bytes estimate (the estimate failed, DDL, a shape the engine cannot plan): `REQUIRE_REVIEW` suppresses every automatic approval so a person decides; `REJECT` refuses the query. Inert while no cap applies |
| `is_active` | BOOLEAN DEFAULT true |
| `created_at` | TIMESTAMPTZ |

> **Constraint:** `UNIQUE (organization_id, name)` — added in `V10__datasource_unique_name_per_org.sql`. Attempting to create or rename a datasource into an existing name in the same organization returns HTTP 409 with `error: DATASOURCE_NAME_ALREADY_EXISTS`.

> **Migration note (AF-457, `V115`):** the pre-2.2 single-replica columns `read_replica_jdbc_url` / `read_replica_username` / `read_replica_password_encrypted` were **dropped** in favour of the `datasource_read_replicas` child table below. `V115` copies any existing single-replica config into the child table before dropping the columns, so no replica configuration is lost on upgrade.

---

## datasource_read_replicas

Read-replica endpoints of a datasource (AF-457, migration `V115`). A datasource may have any number of endpoints (the API caps a payload at 5); SELECT queries load-balance round-robin across the healthy ones. Replaces the pre-2.2 single `read_replica_*` columns on `datasources`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `datasource_id` | FK → `datasources` NOT NULL, ON DELETE CASCADE. Indexed (`idx_datasource_read_replicas_datasource`). |
| `jdbc_url` | TEXT NOT NULL — the endpoint's JDBC URL. Must run the same engine as the primary (the replica pool reuses the primary's driver class). Plain text, so it must not carry a credential — same rule as `datasources.jdbc_url_override` (#1520). |
| `username` | VARCHAR(255) NULL — username for this endpoint's pool. When `NULL` the primary `username` is reused. |
| `password_encrypted` | TEXT NULL — AES-256-GCM encrypted (same `ENCRYPTION_KEY` as the primary) or an external secret reference (AF-448). When `NULL`, the primary `password_encrypted` is reused. `@JsonIgnore` on the entity; never returned in an API response. |
| `position` | INT NOT NULL DEFAULT 0 — display / round-robin seed order. |
| `created_at` | TIMESTAMPTZ |

---

## custom_jdbc_driver

Per-organization admin-uploaded JDBC driver JARs. Powers both:
1. **Drop-in overrides** — uploaded entries take precedence over the bundled registry when a
   datasource sets `custom_driver_id`. Useful for community-driver forks, vendor builds, or
   newer driver versions.
2. **Fully dynamic datasources** — when `target_db_type=CUSTOM`, the upload backs a
   `db_type=CUSTOM` datasource with a free-form JDBC URL (no host/port/database_name).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `vendor_name` | VARCHAR(100) — display label (e.g. "Snowflake", "Acme Custom Build") |
| `target_db_type` | `db_type` ENUM — the dialect the upload speaks. `CUSTOM` means free-form JDBC URL. |
| `driver_class` | VARCHAR(255) — fully-qualified Java class name of the JDBC driver inside the JAR |
| `jar_filename` | VARCHAR(255) — original filename for display |
| `jar_sha256` | VARCHAR(64) — hex SHA-256; verified server-side at upload and at every classloader hit |
| `jar_size_bytes` | BIGINT |
| `storage_path` | TEXT — relative path under `${ACCESSFLOW_DRIVER_CACHE}` (typically `custom/<org_id>/<driver_id>.jar`) |
| `uploaded_by` | FK → `users(id)` |
| `created_at` | TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP |

**Constraints**
- `UNIQUE (organization_id, jar_sha256)` — re-upload of the same JAR returns HTTP 409 with `CUSTOM_DRIVER_DUPLICATE`.
- Index `idx_custom_jdbc_driver_org_dbtype (organization_id, target_db_type)` — powers `GET /datasources/types` org-scoped lookup.
- Datasources reference this table via `datasources.custom_driver_id` with `ON DELETE RESTRICT`; deleting a driver that any datasource still binds to returns HTTP 409 with `CUSTOM_DRIVER_IN_USE` (body includes `referencedBy` array of datasource ids).

The JAR file on disk is **not** encrypted — it is byte-identical to what the admin uploaded.
SHA-256 + admin-only RBAC are the trust anchors; the file is re-verified on every classloader
load to detect on-disk tampering.

---

## datasource_user_permissions

Grants a specific user access to a specific datasource with granular controls.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `datasource_id` | FK → `datasources` |
| `user_id` | FK → `users` |
| `can_read` | BOOLEAN DEFAULT false |
| `can_write` | BOOLEAN DEFAULT false |
| `can_ddl` | BOOLEAN DEFAULT false — CREATE/ALTER/DROP |
| `can_break_glass` | BOOLEAN NOT NULL DEFAULT false (AF-385, Flyway V94) — grants the emergency break-glass submission mode on this datasource. Required for everyone (including admins); time-boxed via `expires_at`. |
| `row_limit_override` | INTEGER nullable — lowers the datasource's `max_rows_per_query` for this grantee, never raises it; the global `ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS` ceiling still applies. Across a user's direct and group grants the **smallest** non-null value wins (#933). A JIT approval that replaces a time-boxed row carries the replaced row's value over. Enforced on direct, scheduled, recurring, break-glass and grouped executions and on the table-preview endpoint. Must be NULL or ≥ 1: `CHECK (row_limit_override IS NULL OR row_limit_override >= 1)` (#1085, V199, which first set any existing non-positive value to NULL); `DatasourceAdminService` refuses a value below 1 with 400 `INVALID_ROW_LIMIT_OVERRIDE`, and `DatasourceUserPermissionLookupService` reads a non-positive stored value as "no override" and logs a `WARN` |
| `bytes_scanned_limit_override` | BIGINT nullable, `CHECK > 0` (#941, V192) — a bytes-scanned cap for this grantee. Combined with the datasource's `max_bytes_scanned_per_query`, the **smallest** applies; across a user's direct and group grants the smallest non-null value wins, like `row_limit_override`. A JIT approval that replaces a time-boxed row carries the replaced row's value over, so an approval never widens it. Refused with 422 `BYTES_SCANNED_CAP_NOT_SUPPORTED` on an engine without a bytes estimate |
| `allowed_schemas` | TEXT[] — null means all schemas permitted |
| `allowed_tables` | TEXT[] — null means all tables permitted |
| `restricted_columns` | TEXT[] nullable — fully-qualified `schema.table.column` entries whose values are masked in SELECT results before persistence and surfaced to the AI analyzer; null/empty means no column restrictions. A column listed here with no matching `masking_policy` row uses the static `FULL` mask (`***`); a `masking_policy` for the same column overrides it with the configured strategy. A JIT approval that replaces a time-boxed row carries the replaced row's entries over. |
| `denied_columns` | TEXT[] nullable (#935, Flyway V186) — `table.column` / `schema.table.column` entries, stored normalised (unquoted, lowercase). A query that references one (including through `*`, `t.*` or a column-list-less `INSERT` on its table) is rejected with 403 before it is persisted. Relational engines only: a non-empty list is refused at grant time for an engine-managed datasource. Deny beats mask when a column is in both lists. Null/empty means nothing denied. |
| `denied_schemas` | TEXT[] nullable (#939, Flyway V190) — schemas the grantee may not touch, stored normalised (unquoted, lowercase). A reference qualified with a denied schema (as any non-final segment) is rejected with 403, and so is **every unqualified reference** while any schema is denied, because the gate cannot know which schema the database resolves it to — grantees must schema-qualify table names. A denial always beats `allowed_schemas` / `allowed_tables`. Null/empty means nothing denied. |
| `denied_tables` | TEXT[] nullable (#939, Flyway V190) — `table` or `schema.table` entries, stored normalised. An entry denies a reference when either name is a dot-aligned suffix of the other: bare `salary` denies `salary` in every schema; `crm.salary` denies `crm.salary`, `db.crm.salary` and an unqualified `salary`. Evaluated after the allow-list, so `allowed_schemas=[crm]` + `denied_tables=[crm.salary]` means "all of `crm` except `crm.salary`", including tables created later. Null/empty means nothing denied. |
| `denied_shapes` | TEXT[] nullable (#940, Flyway V191) — query shapes the grantee may not use, stored as `QueryShape` names in declaration order: `JOIN`, `UNION` (every set operation — `UNION` / `INTERSECT` / `EXCEPT` / `MINUS`), `SUBQUERY`, `CTE`, `GROUP_BY`, `HAVING`, `AGGREGATE` (the standard aggregate set by name, plus any ordered-set `WITHIN GROUP` or `FILTER`ed call — user-defined aggregates are not detected) and `WINDOW_FUNCTION`. The shape is detected from the JSqlParser AST anywhere in the statement — subqueries, CTE bodies, `INSERT … SELECT` and every statement of a `BEGIN … COMMIT` batch — and a query with a denied shape is rejected with 403 before it is persisted. **Fails closed**: a statement whose shape could not be analysed has every denied shape. Relational engines only: a non-empty list is refused at grant time (422 `DENIED_SHAPES_NOT_SUPPORTED`) for an engine-managed datasource. Null/empty means nothing denied. |
| `expires_at` | TIMESTAMPTZ nullable — time-limited access grants |
| `access_grant_request_id` | UUID nullable, FK → `access_grant_request` `ON DELETE SET NULL` (#969, Flyway V169) — the JIT request this row materialises; null on an admin-created row. Read by the effective-access report (#859) to label a source `JIT_GRANT`. Partial index on `(access_grant_request_id) WHERE access_grant_request_id IS NOT NULL`. Backfilled once by V169 from `access_grant_request.granted_permission_id` (datasource requests only) |
| `created_by` | FK → `users` |
| `created_at` | TIMESTAMPTZ |

---

## datasource_group_permissions (AF-530, Flyway V111)

Grants a **user group** access to a datasource; every member inherits the grant. Parallel table to
`datasource_user_permissions` (keeping the per-user table's `(user_id, datasource_id)` unique
constraint and restriction columns clean), keyed on `group_id` instead of `user_id`. A user's
**effective** permission is the most-permissive union of their direct grant and every unexpired group
grant they belong to — resolved in `DefaultDatasourceUserPermissionLookupService` (flags OR-ed;
allow-lists unioned; `restricted_columns` intersected so a column is masked only when every
contributing grant masks it; each grant's `expires_at` honoured independently). Two deliberate inversions:
`row_limit_override` and `bytes_scanned_limit_override` (#941) merge to the **smallest** non-null
value so a wide group grant can never raise a tight per-user cap (#933), and the deny-lists — `denied_schemas` / `denied_tables` (#939),
`denied_columns` (#1099) and `denied_shapes` (#940) — merge to their **union**, so a permissive grant can never lift another
grant's denial and a group grant's denial binds every member. A denial
lives on its row, so revoking or expiring that row (including an attestation revoke) drops the denial
and can widen the user's effective access through their remaining grants. Mirrors how groups already drive
masking-reveal and row-security.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `datasource_id` | FK → `datasources` ON DELETE CASCADE |
| `group_id` | FK → `user_groups` ON DELETE CASCADE |
| `can_read` / `can_write` / `can_ddl` / `can_break_glass` | BOOLEAN NOT NULL DEFAULT false — same semantics as the per-user table |
| `row_limit_override` | INTEGER nullable, `CHECK (row_limit_override IS NULL OR row_limit_override >= 1)` (#1085, V199) — same semantics and validation as the per-user table; merged most-restrictive (smallest non-null wins) |
| `bytes_scanned_limit_override` | BIGINT nullable (#941, V192) — same semantics as the per-user table; merged most-restrictive |
| `allowed_schemas` / `allowed_tables` / `restricted_columns` / `denied_columns` / `denied_schemas` / `denied_tables` / `denied_shapes` | TEXT[] nullable — same semantics as the per-user table (`denied_columns` added by V186, #935; `denied_schemas` / `denied_tables` by V190, #939; `denied_shapes` by V191, #940 — deny-lists merge as a union across a user's grants) |
| `expires_at` | TIMESTAMPTZ nullable — honoured per grant (an expired grant contributes nothing) |
| `created_by` | FK → `users` |
| `created_at` | TIMESTAMPTZ |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |

Unique `(datasource_id, group_id)`; index on `(datasource_id)`.

---

## masking_policy

Conditional / role-based dynamic data masking (AF-381). Each row binds a masking **strategy** to one
datasource column, with an optional **reveal condition** evaluated per query submitter. A submitter
whose role, one of whose group ids, or whose user id appears in any `reveal_to_*` column sees the
unmasked value; everyone else gets the strategy output. This *enhances* `restricted_columns` masking —
it governs *how* a visible value is rendered, applied at result-read time in the proxy **before
serialization and before the result snapshot is stored**, so a value masked for the submitter is stored
masked; a revealed value is stored as it is. Created by
`V58__create_masking_policy.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `datasource_id` | FK → `datasources` |
| `column_ref` | TEXT — `schema.table.column` (matched with the same `schema.table.column` → `table.column` → bare-column precedence as `restricted_columns`) |
| `strategy` | ENUM `masking_strategy`: `FULL` \| `PARTIAL` \| `HASH` \| `EMAIL` \| `FORMAT_PRESERVING` \| `REGEX_REPLACE` \| `CONSTANT` \| `NULLIFY` \| `KEEP_FIRST` \| `NUMERIC_BUCKET` \| `DATE_GENERALIZE` (the last six added by V196, #944) |
| `strategy_params` | JSONB DEFAULT `'{}'` — string-valued strategy parameters, e.g. `{"visible_suffix": "4"}` for `PARTIAL`; the accepted keys per strategy are listed below and validated at save time |
| `reveal_to_roles` | TEXT[] nullable — `user_role_type` values that see the unmasked value |
| `reveal_to_group_ids` | UUID[] nullable — user-group ids that see the unmasked value |
| `reveal_to_user_ids` | UUID[] nullable — individual user ids that see the unmasked value |
| `enabled` | BOOLEAN DEFAULT true — disabled policies are ignored during resolution |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexed by `(organization_id, datasource_id, enabled)` to back the per-execution resolution scan.

**`masking_strategy` values:** `FULL` (whole value → `***`, identical to legacy `restricted_columns`),
`PARTIAL` (keep the last N characters per `visible_suffix`, default 4), `HASH` (stable SHA-256 hex of
the value), `EMAIL` (`j***@domain` — preserve the first local-part character and the domain),
`FORMAT_PRESERVING` (preserve length/shape: digits and letters replaced, separators kept),
`KEEP_FIRST` (keep the first N characters per `visible_prefix`, default 4), `CONSTANT` (the fixed
`replacement`), `NULLIFY` (`null`), `REGEX_REPLACE` (`pattern` + `replacement` template; an unmatched
value is fully masked), `NUMERIC_BUCKET` (`bucket_size` floor, or `boundaries` bands) and
`DATE_GENERALIZE` (`precision` `YEAR` / `QUARTER` / `MONTH`). Every strategy fails closed to `***` on a
value it cannot apply to. Accepted `strategy_params` keys — any other key is rejected at save time:

| Strategy | Keys |
|---|---|
| `PARTIAL` | `visible_suffix` (1–256, optional) |
| `KEEP_FIRST` | `visible_prefix` (1–256, optional) |
| `HASH` | `salt` (optional; set by lifecycle pseudonymization) |
| `CONSTANT` | `replacement` (1–256 chars, required) |
| `REGEX_REPLACE` | `pattern` (≤ 512, required), `replacement` (≤ 256, required, may be empty) |
| `NUMERIC_BUCKET` | exactly one of `bucket_size` (positive decimal) or `boundaries` (1–50 strictly ascending decimals, comma-separated) |
| `DATE_GENERALIZE` | `precision` (`YEAR` \| `QUARTER` \| `MONTH`, required) |
| `FULL`, `EMAIL`, `FORMAT_PRESERVING`, `NULLIFY` | none |

---

## row_security_policy

Per-table **row-level security** predicates (AF-380). Each row binds a structured predicate
(`column operator value`) to one datasource table, evaluated per query submitter so a scoped user
only **sees** (SELECT) or **affects** (UPDATE/DELETE) the rows they are authorised for. Enforcement
runs in the proxy at the **AST layer**: for each referenced policied table, the predicate is injected
as a security-barrier subquery (SELECT) or a `WHERE` conjunct (UPDATE/DELETE), with the comparison
value **bound as a JDBC parameter** — never string-concatenated. Created by
`V60__create_row_security_policy.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `datasource_id` | FK → `datasources` |
| `table_name` | TEXT — `schema.table` (or bare `table`); matched case-insensitively against parsed table references, schema-optional |
| `column_name` | TEXT — the column the predicate filters on |
| `operator` | ENUM `row_security_operator`: `EQUALS` \| `NOT_EQUALS` \| `LESS_THAN` \| `LESS_THAN_OR_EQUAL` \| `GREATER_THAN` \| `GREATER_THAN_OR_EQUAL` \| `IN` \| `NOT_IN` |
| `value_type` | ENUM `row_security_value_type`: `VARIABLE` \| `LITERAL` |
| `value_expression` | TEXT — for `VARIABLE`, a `user.<key>` reference (built-ins `user.id` / `user.email` / `user.role` / `user.groups`, or a `users.attributes` key); for `LITERAL`, the fixed value |
| `applies_to_roles` | TEXT[] nullable — `user_role_type` values the policy applies to |
| `applies_to_group_ids` | UUID[] nullable — user-group ids the policy applies to |
| `applies_to_user_ids` | UUID[] nullable — individual user ids the policy applies to |
| `enabled` | BOOLEAN DEFAULT true — disabled policies are ignored during resolution |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexed by `(organization_id, datasource_id, enabled)` to back the per-execution resolution scan.

**`applies_to_*` polarity (note the inversion vs. masking).** Where `masking_policy.reveal_to_*`
*exempts* the listed targets, `row_security_policy.applies_to_*` *applies* to them. All three
`applies_to_*` empty ⇒ the policy filters **every** submitter (governance-safe default); a non-empty
list narrows it to submitters whose role / group / user id matches. There is **no implicit ADMIN
bypass** — when `applies_to_*` are empty, admins are filtered too, exactly as masking masks admins
unless `reveal_to` lists them.

**Fail-closed.** When a `VARIABLE` cannot be resolved (a missing `users.attributes` key, or
`user.groups` for a user in no groups), the predicate collapses to an always-false `1=0`, so the
submitter sees nothing rather than everything. Query shapes the proxy cannot provably filter (a
policied table inside a `UNION`, a CTE, a sub-select, an `INSERT … SELECT`, or an `UPDATE … FROM` /
`DELETE … USING` join onto another policied table) are **rejected with HTTP 422**, never run
unfiltered. Applied policy ids ride on the `QUERY_EXECUTED` audit metadata
(`applied_row_security_policy_ids`) — no row data is stored.

---

## row_limit_policy

Per-table **SELECT row caps** (#934). Each row caps how many rows a SELECT may return when it
references one table, optionally only for the submitters named in `applies_to_*`. It layers on top
of the existing caps and only ever lowers them: the effective limit is the minimum of the global
`ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS`, the datasource's `max_rows_per_query`, the grantee's merged
`row_limit_override` and every matching policy. Created by `V184__create_row_limit_policy.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `datasource_id` | FK → `datasources` `ON DELETE CASCADE` |
| `schema_name` | VARCHAR(255) nullable — NULL matches the table in any schema |
| `table_name` | VARCHAR(255) — stored lowercased with quotes stripped, the same normalization as the parser's referenced tables |
| `max_rows` | INTEGER NOT NULL, `CHECK (max_rows > 0)`; the API caps it at 1,000,000 |
| `applies_to_roles` | TEXT[] nullable — role names the policy applies to |
| `applies_to_group_ids` | UUID[] nullable — user-group ids the policy applies to |
| `applies_to_user_ids` | UUID[] nullable — individual user ids the policy applies to |
| `enabled` | BOOLEAN DEFAULT true — disabled policies are ignored during resolution |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexed by `(organization_id, datasource_id, enabled)` to back the per-execution resolution scan.

**Scope.** `applies_to_*` has the `row_security_policy` polarity: all three empty ⇒ the policy caps
**every** submitter, admins included; otherwise it applies to submitters whose role / group / user
id matches.

**Table matching is deliberately lenient**, because a match can only lower the cap. A policy matches
a referenced table when the table names are equal and either both name the same schema, the query
names no schema, or the policy names no schema. A database or project prefix in front of the schema
(`mydb.crm.customer`) still matches. So `crm.customer` also matches an unqualified `customer` in the
SQL: neither leaving the schema off nor adding a database name loosens the cap. References are
compared case-insensitively and suffix-wise, never by splitting them on dots, so a policy whose table
name contains dots (an Elasticsearch index, a BigQuery table) is compared as one name.

**Multi-table queries and empty references.** A query touching several limited tables takes the
**lowest** matching `max_rows`. A query whose referenced tables the parser could not determine
matches no policy and falls back to the datasource cap. Only SELECT result sets are capped;
the ids of the lowest-cap matching policies ride on `QUERY_EXECUTED` (and
`QUERY_BREAK_GLASS_EXECUTED`) metadata as `applied_row_limit_policy_ids` — recorded only when that
cap is at or below both the grant override and the datasource's `max_rows_per_query`, so a policy
that something tighter undercut is not named (the global ceiling is not compared). Grouped
executions enforce the cap but, like masking and row-security ids, write only the group-level audit
row. The table preview (`GET /datasources/{id}/sample-rows`) is capped the same way.

---

## data_budgets

Per-user **data-volume budgets** (#942, `V193__create_data_budgets.sql`). A budget bounds how many
result rows and/or result bytes **each** targeted user may read from one datasource over a rolling
window. Per-query caps (`max_rows_per_query`, `row_limit_policy`, the byte cap) bound one read; a
budget bounds the sum of many — the slow-exfiltration control. Owned by `core`; see
[05-backend.md → Per-user data-volume budgets](05-backend.md#per-user-data-volume-budgets-942).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `datasource_id` | FK → `datasources` `ON DELETE CASCADE` |
| `name` | VARCHAR(120) NOT NULL — shown to the user in the editor, the notifications and the refusal message |
| `max_rows` | BIGINT nullable, `CHECK (max_rows > 0)` — rows the user may read in the window |
| `max_bytes` | BIGINT nullable, `CHECK (max_bytes > 0)` — result bytes the user may read in the window (the proxy's estimated in-memory result size, not wire bytes) |
| `window_minutes` | INTEGER NOT NULL DEFAULT `1440`, `CHECK BETWEEN 60 AND 44640` — the **rolling** window, trailing back from now: 1 hour to 31 days. No calendar day, no timezone, no reset job |
| `breach_action` | ENUM `data_budget_breach_action`: `REJECT` \| `REQUIRE_REVIEW`, NOT NULL DEFAULT `REQUIRE_REVIEW` — what happens to a SELECT once the budget is used up |
| `warn_threshold_percent` | SMALLINT nullable, `CHECK BETWEEN 1 AND 99` — crossing it sends `DATA_BUDGET_THRESHOLD_REACHED` to the user; NULL = no warning |
| `applies_to_roles` | TEXT[] nullable — role names the budget applies to |
| `applies_to_group_ids` | UUID[] nullable — user-group ids |
| `applies_to_user_ids` | UUID[] nullable — individual user ids |
| `enabled` | BOOLEAN NOT NULL DEFAULT true — a disabled budget neither counts nor bounds |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

`CONSTRAINT chk_data_budgets_has_limit CHECK (max_rows IS NOT NULL OR max_bytes IS NOT NULL)` — a
budget sets at least one limit. Indexed by `(organization_id, datasource_id, enabled)`.

**Scope** follows `row_limit_policy`: all three `applies_to_*` empty ⇒ every user of the datasource,
admins included; otherwise users whose role / group / id matches. **Each targeted user gets their own
allowance** — a group target is not a shared pool. When several budgets apply to one user, each is
evaluated on its own window and the most constrained wins: the smallest remaining rows and remaining
bytes, exhausted when any one is, and `REJECT` beats `REQUIRE_REVIEW` among exhausted budgets.

---

## data_budget_usage

Append-only **usage ledger** behind data budgets (#942, V193). One row per delivered SELECT result for
a user on a datasource where at least one budget applies to them; a read with no applying budget writes
nothing. Usage is therefore charged from the moment a budget exists — reads before it are not counted.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL |
| `user_id` | UUID NOT NULL — the reader (a query's submitter, a group's submitter, the previewing user) |
| `datasource_id` | UUID NOT NULL |
| `rows_read` | BIGINT NOT NULL, `CHECK >= 0` — rows actually delivered: after row security, with masked rows still counted, after every cap and truncation |
| `bytes_read` | BIGINT NOT NULL, `CHECK >= 0` — the delivered result's estimated in-memory size, measured host-side for JDBC and engine-plugin results alike |
| `source` | ENUM `data_budget_usage_source`: `QUERY` \| `REQUEST_GROUP` \| `SAMPLE_DATA` |
| `query_request_id` | UUID nullable — provenance for `QUERY` rows (no FK) |
| `request_group_id` | UUID nullable — provenance for `REQUEST_GROUP` rows (no FK) |
| `occurred_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

Deliberately no foreign keys: the provenance ids are bare UUIDs so an erasure or retention delete of
the source never blocks on the ledger. `idx_data_budget_usage_user_ds_time (user_id, datasource_id,
occurred_at)` backs the trailing-window `SUM`; `idx_data_budget_usage_occurred_at` backs
`DataBudgetUsagePruneJob`, which deletes rows older than `accessflow.core.data-budget.usage-retention`
(default `P32D`, never below 31 days + 1 hour, so a row always outlives the longest window). Writes are
never charged.

---

## export_policy

Per-datasource **result-export governance / DLP** policies (#626). Each row governs how a query's
persisted result set may leave AccessFlow — via `GET /queries/{id}/results/export` (CSV/PDF) and via
the results-CSV attachment on recurring-execution emails. Resolution runs at **export time**, not
execution time: the exporter's applicable policies are combined most-restrictive-wins
(`ALLOW < WATERMARK < ROW_CAP < DENY_CLASSIFIED`), classification presence is computed by matching the
persisted result's column names and the query's referenced tables against `data_classification_tag`
(table-level tags classify every returned column of the table; column-level tags match by name,
case-insensitively). Created by `V145__create_export_policy.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `datasource_id` | FK → `datasources` (ON DELETE CASCADE) |
| `mode` | ENUM `export_policy_mode`: `ALLOW` \| `WATERMARK` \| `ROW_CAP` \| `DENY_CLASSIFIED` |
| `row_cap` | INT nullable — required when `mode = ROW_CAP` (service-validated); effective cap is the minimum across applicable `ROW_CAP` policies |
| `deny_classifications` | TEXT[] nullable — `data_classification` values; only meaningful for `DENY_CLASSIFIED`, empty/NULL = deny on **any** classified column |
| `applies_to_roles` | TEXT[] nullable — role names (system or custom, matched case-insensitively) |
| `applies_to_group_ids` | UUID[] nullable — user-group ids the policy applies to |
| `applies_to_user_ids` | UUID[] nullable — individual user ids the policy applies to |
| `enabled` | BOOLEAN DEFAULT true — disabled policies are ignored during resolution |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexed by `(organization_id, datasource_id, enabled)` to back the per-export resolution scan.

**Polarity.** Same as `row_security_policy.applies_to_*`: all three lists empty ⇒ the policy applies
to **every** exporter (governance-safe default); non-empty narrows by role / group / user id. There is
**no implicit ADMIN bypass**. A `DENY_CLASSIFIED` policy only participates in the combination when the
result actually contains a matching classified column — otherwise it drops out and the remaining
policies decide. No applicable policy ⇒ `ALLOW`, unwatermarked. `WATERMARK` and `ROW_CAP` exports are
both watermarked (a capped file must carry its cap provenance); the watermark (exporter email, UTC
timestamp, query request id) is baked into the bytes **before** signing.

---

## data_classification_tag

Data-classification tags on datasource tables/columns (AF-447). Each row binds one classification to
one object (a table, or a specific column) so a single column may carry several classes via several
rows. Tags drive automatic derivation of stricter handling: a column-level tag auto-applies a
`masking_policy`, the AI analyzer raises a query's risk score when it references a tagged table, and a
read-only derivation preview suggests a stricter review posture. Tags are immutable (create / delete
only) and queryable org-wide for compliance reporting. Created by
`V90__create_data_classification_tags.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` (`ON DELETE CASCADE`) |
| `datasource_id` | FK → `datasources` (`ON DELETE CASCADE` — tags are datasource-scoped child config) |
| `table_name` | TEXT NOT NULL — `schema.table` or bare `table` |
| `column_name` | TEXT nullable — the tagged column; **NULL = a table-level tag** (informational; derives no masking) |
| `classification` | ENUM `data_classification`: `PII` \| `PCI` \| `PHI` \| `GDPR` \| `FINANCIAL` \| `SENSITIVE` |
| `note` | TEXT nullable — optional free-text note |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexed by `(organization_id, datasource_id)` for the per-datasource scan and `(organization_id)` for
the org-wide reporting scan. A unique expression index on
`(organization_id, datasource_id, table_name, COALESCE(column_name, ''), classification)` rejects
duplicate tags — the `COALESCE` collapses NULL column names so duplicate table-level tags are caught
too.

**Derivation.** Each classification maps to a default masking strategy and review posture
(PII/GDPR/FINANCIAL → `PARTIAL`, PCI/PHI → `FULL` + 2 approvals, SENSITIVE → `HASH`). On creating a
column-level tag with `apply_masking` on, the service idempotently creates a `masking_policy` for
`table_name.column_name` (skipped when an enabled policy already covers it). **Deleting a tag does not
delete the derived masking policy.** Tag changes are audited via `DATA_CLASSIFICATION_TAG_ADDED` /
`DATA_CLASSIFICATION_TAG_REMOVED` (resource `data_classification_tag`).

---

## change_ledger_settings

Per-datasource settings of the data change ledger (#1656), owned by the `changeledger` module. One
row per datasource; no row means the ledger is off. Created by
`V229__create_change_ledger_settings.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare UUID, no FK (the cross-module convention) |
| `datasource_id` | UUID NOT NULL — bare UUID, no FK; `uq_change_ledger_settings_datasource` UNIQUE |
| `enabled` | BOOLEAN NOT NULL DEFAULT FALSE |
| `max_rows` | INT NOT NULL DEFAULT 10000 — most rows one query may change while it is recorded (1–100000, CHECK) |
| `retention_days` | INT NOT NULL DEFAULT 365 — how long a recorded change is kept (1–3650, CHECK) |
| `reject_unrecordable` | BOOLEAN NOT NULL DEFAULT TRUE — refuse an `UPDATE` / `DELETE` that cannot be recorded, at submission if its text already shows it (#1683) |
| `updated_by` | UUID nullable — last editor |
| `version` | BIGINT — optimistic lock, round-tripped by the API |
| `created_at` / `updated_at` | TIMESTAMPTZ |

---

## data_change_entries

The data change ledger (#1656), owned by the `changeledger` module: one row per `UPDATE` / `DELETE`
statement that ran while the ledger was on. The values its rows had before and after are in
[`data_change_row_chunks`](#data_change_row_chunks). A statement that ran without being recorded has
an entry too, with the reason and no values. Created by `V230__create_data_change_entries.sql`.
Written through `proxy.api.DataChangeRecorder`, the only
thing the proxy knows about it.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `change_set_id` | UUID NOT NULL — the statements of one execution share it; UNIQUE with `statement_index` |
| `organization_id` / `datasource_id` | UUID NOT NULL — bare UUIDs, no FK |
| `db_type` | `db_type` NOT NULL — the engine the statement ran on |
| `query_request_id` | UUID nullable — bare UUID; the query the change belongs to |
| `request_group_item_id` | UUID nullable — bare UUID; reserved for request-group members, which are not recorded yet. Exactly one of the two is set (`chk_data_change_entries_origin`) |
| `statement_index` | INT NOT NULL — position in the executed batch, `0` for a single statement |
| `table_name` | TEXT NOT NULL — as the statement names it |
| `operation` | `data_change_operation` NOT NULL — `UPDATE` \| `DELETE`; a soft-deleted `DELETE` runs, and is recorded, as `UPDATE` |
| `row_count` | BIGINT NOT NULL — recorded rows; for an unrecorded statement, the affected rows the database reported |
| `after_state` | `data_change_after_state` nullable — `RECORDED` \| `NO_PRIMARY_KEY` \| `PRIMARY_KEY_CHANGED` (the rows could not be read again; only the values before are kept) \| `DELETED` |
| `unrecorded_reason` | `data_change_unrecorded_reason` nullable — why the values are missing: `UNSUPPORTED_STATEMENT` \| `UNSTABLE_ROWS` \| `NO_TRANSACTIONS` \| `UPSERT` \| `REQUEST_GROUP` \| `TOO_MANY_ROWS` \| `TOO_LARGE` \| `ROWS_DIFFER` \| `READ_FAILED`. Exactly one of `after_state` and `unrecorded_reason` is set (`chk_data_change_entries_recorded`) |
| `column_names` / `primary_key_columns` / `masked_columns` | TEXT[] NOT NULL — the table's columns in value order, its key (empty when it has none), and the columns stored masked; all empty for an unrecorded statement |
| `state` | `data_change_entry_state` NOT NULL DEFAULT `'PENDING'` — stored as `PENDING` just before the customer commit, `COMMITTED` right after it. A row still `PENDING` later is a change whose outcome AccessFlow does not know |
| `captured_at` | TIMESTAMPTZ NOT NULL |
| `expires_at` | TIMESTAMPTZ NOT NULL — `captured_at` + the datasource's `retention_days` at that moment; `DataChangeRetentionJob` deletes the row after it. A later change of the setting applies to later records only |
| `purged_at` / `purged_by` | TIMESTAMPTZ / UUID, nullable — when, and by whom, the values were purged before `expires_at` (#1680, `V239__add_data_change_entries_purge.sql`). The row stays; its chunks are gone. `purged_by` is a bare UUID, no FK |

---

## data_change_row_chunks

The row values of a recorded statement, up to 100 rows or 256 Ki characters per chunk, so that
reading a page decrypts the rows around it and not the whole statement. Created by
`V230__create_data_change_entries.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `entry_id` | FK → `data_change_entries` (`ON DELETE CASCADE`) |
| `first_row` | INT NOT NULL — position of the chunk's first row in the statement; UNIQUE with `entry_id` |
| `row_count` | INT NOT NULL |
| `rows_encrypted` | TEXT NOT NULL — JSON, AES-256-GCM encrypted with `ENCRYPTION_KEY`; never serialized. Per row: the values before, the values after, and the positions of the columns that changed. Masked columns hold masked values only: the real ones are never stored |

---

## discovery_scan_config

Per-datasource settings for automated sensitive-data discovery (AF-623). One row per datasource;
absence means discovery is disabled with defaults. The `DiscoveryScanJob` drains enabled rows whose
`last_scan_at` is older than their own `scan_interval_hours`. Created by
`V129__create_discovery.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` (`ON DELETE CASCADE`) |
| `datasource_id` | FK → `datasources` (`ON DELETE CASCADE`), UNIQUE |
| `enabled` | BOOLEAN NOT NULL DEFAULT FALSE — opt-in for scheduled scans |
| `sample_size` | INT NOT NULL DEFAULT 100 — rows sampled per table (10–1000); the proxy clamps it to the datasource's `max_rows_per_query` and the global row ceiling (#933) |
| `scan_interval_hours` | INT NOT NULL DEFAULT 24 — per-datasource cadence (1–720) |
| `ai_classification_enabled` | BOOLEAN NOT NULL DEFAULT FALSE — opt-in AI pass (redacted samples only) |
| `last_scan_at` | TIMESTAMPTZ nullable — stamped after every scan (scheduled or on-demand) |
| `last_scan_error` | TEXT nullable — failure summary / partial-run note of the most recent scan |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexed by `(organization_id)`.

---

## discovery_finding

Proposed sensitive-column classification worklist (AF-623). One row per
`(column, classification, detector)`; rescans refresh `PENDING` rows in place and never touch
`CONFIRMED`/`DISMISSED` rows — a dismissal is a permanent suppression. `sample_redacted` only ever
holds a redacted value (raw sampled data never persists). Confirming a finding applies the tag
through the AF-447 service (deriving masking); enums `discovery_detector`
(`EMAIL` | `CREDIT_CARD` | `SSN` | `IBAN` | `PHONE` | `AI`) and `discovery_finding_status`
(`PENDING` | `CONFIRMED` | `DISMISSED` | `STALE`). A scan that samples a finding's table without
re-proposing the column counts a miss in `missed_scan_count`; at
`accessflow.discovery.stale-scans-before-expiry` consecutive misses the row becomes `STALE` and
leaves the active worklist (AF-659). `STALE` is an aged `PENDING`, not a decision — it stays
listable and decidable, and re-detection revives it to `PENDING` with the counter reset. Created by
`V129__create_discovery.sql`; `STALE` added by `V164__add_discovery_finding_stale_status.sql` and
`missed_scan_count` by `V165__add_discovery_finding_missed_scan_count.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` (`ON DELETE CASCADE`) |
| `datasource_id` | FK → `datasources` (`ON DELETE CASCADE`) |
| `schema_name` | TEXT nullable — NULL for engines without a schema concept |
| `table_name` / `column_name` | TEXT NOT NULL — `column_name` may be a **dot-path pseudo-column** (`profile.contact.email`) when the scan flattened a nested document value (AF-658), not only a real column |
| `classification` | ENUM `data_classification` — the proposed classification |
| `detector` | ENUM `discovery_detector` — which detector produced the proposal |
| `confidence` | INT (0–100) — match ratio for regex detectors, model confidence for `AI` |
| `sample_redacted` | TEXT nullable — redacted evidence sample |
| `rationale` | TEXT nullable — `AI` findings only |
| `match_count` / `sample_count` | INT — matched / examined values (`match_count` 0 for AI rows) |
| `status` | ENUM `discovery_finding_status` DEFAULT `'PENDING'` |
| `missed_scan_count` | INT NOT NULL DEFAULT 0 — consecutive scans that sampled this table without re-proposing the column (AF-659); reset to 0 on re-detection |
| `decided_by` | FK → `users` (`ON DELETE SET NULL`) nullable |
| `decided_at` | TIMESTAMPTZ nullable |
| `first_detected_at` / `last_detected_at` | TIMESTAMPTZ NOT NULL |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Unique expression index `(organization_id, datasource_id, COALESCE(schema_name, ''), table_name,
column_name, classification, detector)` (the V90 COALESCE pattern) is the rescan upsert key;
`(datasource_id, status)` serves the worklist scan.

---

## review_plans

Defines an approval policy. Assigned to datasources.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `name` | VARCHAR(255) |
| `description` | TEXT |
| `requires_ai_review` | BOOLEAN DEFAULT true — on a datasource with `ai_analysis_enabled=false`, `true` stops `auto_approve_reads` from approving (the read goes to review); `false` lets it approve every SELECT without an AI verdict (#1518). Never gates `requires_human_approval=false`. Read by SQL query decisions only. Whether AI runs is the datasource's `ai_analysis_enabled`, not this flag |
| `requires_human_approval` | BOOLEAN DEFAULT true |
| `min_approvals_required` | INTEGER DEFAULT 1 |
| `approval_timeout_hours` | INTEGER DEFAULT 24 — see *Approval timeout* below |
| `escalation_after_hours` | INTEGER nullable (#622) — hours a request may sit in `PENDING_REVIEW` before `ReviewEscalationJob` notifies the reviewers at its **current** stage (`core.api.ReviewStages`) plus every org admin. **NULL disables escalation**, so every pre-existing plan keeps its current behaviour on upgrade. Validated to be strictly less than `approval_timeout_hours`: a longer window is auto-rejected before it can fire |
| `nudge_interval_hours` | INTEGER nullable (#622) — hours between reminders to the reviewers at the request's **current** stage. **NULL disables nudges** |
| `auto_approve_reads` | BOOLEAN DEFAULT false — bypass review for a SELECT the AI rates LOW or MEDIUM risk; with AI off for the datasource, for every SELECT, but only when `requires_ai_review=false` (#1518) |
| `notify_channels` | TEXT[] — values: `email` \| `slack` \| `webhook` |
| `created_at` | TIMESTAMPTZ |

### Escalation and nudges (#622)

Between submission and the hard `approval_timeout_hours` auto-reject, nothing used to happen: a
stalled chain was silent until the submitter was rejected. These two nullable columns add the
warning shots, and three clustered-safe jobs act on them — `ReviewEscalationJob` (query requests),
`ApiReviewEscalationJob` (API requests), and `GroupReviewEscalationJob` (grouped requests).

Per-request state lives on the request, not the plan: `escalated_at` and `last_nudged_at` on
`query_requests` and `api_requests`, backed by partial indexes covering only rows still in
`PENDING_REVIEW`. `request_groups` gets `escalated_at` **and no `last_nudged_at`** — a nudge needs
somebody to remind, and grouped requests have no notification path, so a cursor there could only be
written and never acted on. Stamping is what makes the jobs idempotent — each mark re-checks
status and the prior stamp **under a row lock**, so a decision racing the scan produces no stray
notification and a second replica cannot double-fire.

**A submitter can nudge by hand (#1455)**, and `last_nudged_at` is then the whole rate limit: allowed
once `COALESCE(last_nudged_at, created_at)` plus
`ACCESSFLOW_CORE_MANUAL_NUDGE_COOLDOWN` ([environment variables](09-deployment.md)) has passed. Both kinds of reminder stamp
the same column, so each postpones the other. `deployment_requests` works the same way.

**Recipients are the stage the request is blocked on**, resolved through
`core.api.ReviewStages.current` — the same definition the workflow module uses to decide who may
act, shared rather than copied. An escalation adds every active org admin; a nudge does not.

**Escalation is notify-only.** Neither column is read by any eligibility path. Idleness never widens
who may approve — that would let waiting bypass the configured approver set.

**A grouped request has no plan of its own**, so its window is the **minimum** non-null
`escalation_after_hours` across its members' plans: the strictest member decides, matching the
weakest-link union `GroupReviewPlanResolver` already applies to approvers. A member whose plan has
escalation off contributes nothing to that minimum rather than disabling it for the bundle — which
is why the scan pairs `MIN(...)` with an `EXISTS` guard, since `COALESCE(MIN(...), 0)` alone would
make every bundle instantly due.

⚠️ For grouped requests the stamp is **write-only today**: nothing reads `request_groups.escalated_at`
back. There is no notification — the `requestgroups` module has no notification path at all (no
listener, no context builder), so it has never emitted a submitted or approved message either — and
the group review queue carries no escalated flag. The column records which bundles went idle so the
history is already there when either surface arrives.

### Approval timeout

`QueryTimeoutJob` (workflow module) scans every `accessflow.workflow.timeout-poll-interval`
(default 5 minutes). Any `query_requests` row in `PENDING_REVIEW` whose
`created_at + approval_timeout_hours` is in the past — or, on a datasource with no review plan,
`created_at + accessflow.workflow.default-approval-timeout` (default 24 hours, #1517) — is
auto-transitioned to the dedicated
`TIMED_OUT` terminal status and a `QueryTimedOutEvent` is published. **No `review_decisions` row
is inserted.** The status field is the authoritative signal for distinguishing auto-rejections from
manual rejections (manual rejections land in `REJECTED`); the audit listener still emits a
`QUERY_REJECTED` audit row with metadata `{auto_rejected: true, reason: "approval_timeout",
timeout_hours: N}` for backward compatibility with external audit consumers. The job uses
ShedLock-on-Redis so only one node in a cluster runs each tick. See
[05-backend.md → Scheduled jobs and clustering](05-backend.md#scheduled-jobs-and-clustering).

---

## review_delegations (#622)

Out-of-office reviewer delegation (Flyway `V142`). While the window is open and the row is not
revoked, `delegate_id` is an eligible approver everywhere `delegator_id` was — query review
(`workflow`), governed API-request review (`apigov`), and grouped requests (`requestgroups`).

Owned by `core` rather than `workflow`: all three review modules already depend on `core.api`, and
`QueryRequestRepository.findPendingForReviewer` — which must filter on these rows — lives in `core`.
A workflow-owned entity would still resolve in that JPQL (one persistence unit, and JPQL is a string
rather than an import), so Spring Modulith would not catch the coupling.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `delegator_id` | FK → `users` — the reviewer handing over duty |
| `delegate_id` | FK → `users` — the person covering. `CHECK (delegator_id <> delegate_id)` |
| `scope_kind` | ENUM `review_delegation_scope_kind`: `DATASOURCE` \| `API_CONNECTOR`, nullable |
| `scope_id` | UUID nullable — polymorphic over `datasources` / `api_connectors` by `scope_kind`, so no FK. `CHECK (num_nonnulls(scope_kind, scope_id) IN (0, 2))`; both null = every review queue |
| `reason` | TEXT nullable |
| `starts_at` / `ends_at` | TIMESTAMPTZ. Half-open `[starts_at, ends_at)`; `CHECK (ends_at > starts_at)` |
| `revoked_at` / `revoked_by` | TIMESTAMPTZ / UUID nullable — soft revocation; the row is never deleted |
| `created_by` | FK → `users` |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Partial indexes on `(organization_id, delegate_id, starts_at, ends_at)` and
`(organization_id, delegator_id, starts_at, ends_at)`, both `WHERE revoked_at IS NULL`, back the
eligibility hot path; `(organization_id, created_at DESC)` backs the admin listing.

**The delegator's role name is deliberately not stored** — it is resolved by joining `users` at
lookup time, so a role change or role removal mid-window takes effect immediately. A delegation is a
pointer to an identity, never a frozen copy of its powers. For the same reason both parties'
`is_active` flags are re-checked on every read rather than cleaned up by a listener, so a
deactivation fails closed at once.

**Status is derived, never stored:** `SCHEDULED` → `ACTIVE` → `EXPIRED` from the window, or
`REVOKED`. No job ages a delegation.

**Grouped requests** mix datasources and API connectors, so a scoped delegation covers a bundle when
its resource is one of the bundle's members — consistent with `GroupReviewPlanResolver`'s
union-over-members eligibility, and never broader than what the delegator could do alone.

**Delegation is not transitive.** The lookup reads this table exactly once and never follows a
delegator's own delegations, so A→B→C confers nothing on C. Enforcing that by construction rather
than on write matters: a creation-time check is defeated by creating the two rows in the other order.

### Reviewer role at decision time

`review_decisions`, `api_review_decisions`, `group_review_decisions` and
`deployment_review_decisions` each carry a nullable `reviewer_role_name VARCHAR(100)` (Flyway `V208`,
#1368), sized like `roles.name`. It is written once, when the decision row is inserted, and never
updated: a query decision takes the role on the reviewer's user row, the other three take the role
the caller was authenticated with. It is always the acting reviewer's **own** role — for a decision
cast under a delegation it is not the delegator's role, and it is not a record of which approver
rule made the reviewer eligible. Readers show it in
place of the reviewer's current role, so a later role change or role rename cannot rewrite who
approved as what. There is no backfill: `NULL` marks a decision recorded before V208, for which
readers fall back to the reviewer's current role. The delegator named by `on_behalf_of_user_id` has
no stored role and is always shown with their current one.

### Decision provenance

`review_decisions`, `api_review_decisions` and `group_review_decisions` each gain nullable
`on_behalf_of_user_id` and `delegation_id` (Flyway `V143`). `reviewer_id` stays the **acting** human;
these name whose authority was borrowed and under which grant, so a revoke cannot erase the evidence.

The existing `UNIQUE (request, reviewer_id, stage)` index is deliberately left keyed on the acting
reviewer — that is what keeps **one human to one vote**: a delegate holding delegations from two
absent approvers cannot single-handedly satisfy `min_approvals = 2`, because the second insert
collides. **Do not widen that index to include `on_behalf_of_user_id`.** It does not cover the case
where a delegator votes personally and their delegate then votes for them (different `reviewer_id`);
a service-layer guard handles both orders and returns 403 rather than surfacing a constraint
violation as a 500.

---

## review_plan_approvers

Maps users or roles to a review plan, with support for multi-stage sequential approval.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `review_plan_id` | FK → `review_plans` |
| `user_id` | FK → `users` nullable — specific user |
| `role` | VARCHAR(100), nullable — a role **name** (system or custom, matched case-insensitively): any user whose effective role name matches can approve. Widened from the `user_role_type` enum in V114 (AF-522); validated against the org's role catalog on write. |
| `stage` | INTEGER — enables multi-stage sequential approval (stage 1 before stage 2) |

---

## routing_policy

Ordered, attribute-based **policy-as-code routing rules** (AF-379, Flyway `V59__create_routing_policy.sql`). Evaluated by the workflow state machine after AI analysis and before reviewer fan-out: the **first enabled policy by ascending `priority` whose `condition` matches** decides how the query is routed; on no match the query falls through to the datasource's review plan exactly as before. A policy with a null `datasource_id` is org-wide; otherwise it is scoped to that datasource.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` NOT NULL |
| `datasource_id` | FK → `datasources` NULL — null means org-wide; otherwise scopes the policy to one datasource |
| `name` | VARCHAR(255) NOT NULL |
| `description` | VARCHAR(2000) nullable |
| `priority` | INTEGER NOT NULL — evaluation order, lowest first; **UNIQUE per `organization_id`** |
| `enabled` | BOOLEAN NOT NULL DEFAULT true — disabled policies are skipped during evaluation |
| `condition` | JSONB NOT NULL DEFAULT `'{}'` — typed condition tree (wire format below) |
| `action` | ENUM `routing_action`: `AUTO_APPROVE` \| `AUTO_REJECT` \| `REQUIRE_APPROVALS` \| `ESCALATE` |
| `required_approvals` | INTEGER nullable — non-null only for `REQUIRE_APPROVALS` (absolute minimum) and `ESCALATE` (delta added to the review-plan minimum; default 1) |
| `reason` | VARCHAR(500) nullable — recorded on the resulting `routing_decision` and audit row |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

**Indexes**
- `(organization_id, enabled, priority)` — backs the per-submission ascending-priority evaluation scan.
- UNIQUE `(organization_id, priority)` — each priority is used at most once per org; the reorder API rewrites the full set atomically.

**`routing_action` values:** `AUTO_APPROVE` (short-circuit straight to `APPROVED`), `AUTO_REJECT` (short-circuit straight to `REJECTED` — a new `PENDING_AI → REJECTED` state-machine edge), `REQUIRE_APPROVALS` (force human review with an absolute minimum of `required_approvals` approvers), `ESCALATE` (force human review with effective minimum = the review plan's minimum + `required_approvals` delta, default delta 1).

### `condition` JSONB wire format

The condition is a polymorphic, `"type"`-discriminated tree (snake_case, no external policy engine, no raw SQL). Logical combinators nest arbitrarily; the UI's guided builder authors a single-level `and` / `or` of (optionally `not`-wrapped) leaf conditions, while API/bootstrap-authored policies may nest freely.

| `"type"` | Fields | Matches when |
|----------|--------|--------------|
| `and` | `children: []` | all children match |
| `or` | `children: []` | any child matches |
| `not` | `child` | the child does not match |
| `query_type` | `any_of: [QueryType]` | the query's type is in the set. A batch that mixes kinds of write is read once for each kind: a policy that rejects, escalates or requires approvals matches when any kind matches, an `AUTO_APPROVE` policy only when every kind does ([details](05-backend.md#routing-a-batch-that-mixes-kinds-of-write)). So is one statement that makes several kinds — a `MERGE`, an upsert, `INSERT OVERWRITE` ([details](05-backend.md#routing-one-statement-several-kinds-of-write)) |
| `referenced_table` | `globs: [string]` | a referenced table matches a glob (e.g. `payroll.*`, `*.users`) |
| `risk_level` | `any_of: [RiskLevel]` | the AI risk level is in the set |
| `risk_score` | `operator` (`LT`/`LTE`/`GT`/`GTE`/`EQ`), `value` | the AI risk score satisfies the comparison |
| `requester_role` | `any_of: [Role]` | the submitter's role is in the set |
| `requester_group` | `group_ids: [uuid]` | the submitter belongs to one of the groups |
| `time_of_day` | `start_minute_of_day`, `end_minute_of_day` | the submission time (server local timezone) falls in the window; supports overnight wrap-around |
| `day_of_week` | `any_of: [DayOfWeek]` | the submission day is in the set |
| `has_where` | `expected: bool` | presence of a WHERE clause equals `expected`. For a `BEGIN…COMMIT` envelope it is present only when the envelope contains an UPDATE or DELETE and every one of them has a WHERE — an INSERT-only envelope has none, and one unfiltered UPDATE or DELETE makes it absent for the whole batch. Read by the datasource's own engine, where an UPDATE / DELETE that names its records another way counts as having one: Redis keys, Couchbase `USE KEYS`, or a Neo4j property map or inline `WHERE` in every pattern |
| `has_limit` | `expected: bool` | presence of a LIMIT clause equals `expected` |
| `query_shape` (#940) | `any_of: [QueryShape]` | the query has **any** of the listed shapes — `JOIN`, `UNION` (any set operation), `SUBQUERY`, `CTE`, `GROUP_BY`, `HAVING`, `AGGREGATE`, `WINDOW_FUNCTION` — anywhere in the statement, unioned across a `BEGIN…COMMIT` batch (the same detection as a grant's `denied_shapes`). Re-derived from the SQL text at routing time like `has_where`, so nothing is persisted on the query. `any_of` must be non-empty (422). **Fails closed**: false when the shape could not be analysed — shapes are always read by JSqlParser, whatever the engine, so this is a statement JSqlParser cannot parse (any MongoDB / Redis command, a warehouse-specific construct) or one its walker cannot traverse |
| `transactional` | `expected: bool` | the `BEGIN…COMMIT` transactional flag equals `expected`. Also set by a MongoDB transaction envelope (#1264); a MongoDB write batch *without* an envelope is not transactional, so it matches only `expected: false` |
| `source_ip` (AF-446) | `cidrs: [string]` | the submission source IP falls within any CIDR (IPv4 or IPv6). CIDR syntax is validated on create / update (422 on a malformed block). **Fails closed**: false when no source IP was captured |
| `user_agent` (AF-446) | `patterns: [string]` | the submission user-agent matches any glob (`*` wildcard, case-insensitive). **Fails closed**: false when no user-agent was captured |
| `time_since_last_approval` (AF-446) | `operator` (`LT`/`LTE`/`GT`/`GTE`/`EQ`), `minutes` | minutes since the requester's last APPROVED/EXECUTED query **on the same datasource** satisfy the comparison. **Fails closed**: false when the requester has no prior approval there |
| `cicd_origin` (AF-446) | `expected: bool` | whether the request came from a CI/CD pipeline (submitted via an API key or with the `X-AccessFlow-CI` header) equals `expected`. Deterministic — the flag defaults to `false` |
| `anomaly_detected` (AF-383) | `expected: bool` | whether the submitter currently has an `OPEN` `behavior_anomaly` on the target datasource equals `expected`. The UBA detector is a periodic batch over **past** data, so this signal escalates the flagged user's **next** query — pair it with `ESCALATE`. Deterministic — false when the user has no open anomaly there |
| `estimated_rows` (AF-624) | `operator` (`LT`/`LTE`/`GT`/`GTE`/`EQ`), `value` | the query's pre-flight estimated row impact (the exact affected-row count for UPDATE/DELETE when available, else the EXPLAIN estimate) satisfies the comparison. Read live from `query_estimates` at routing time. **Fails closed**: false when no estimate signal exists (not yet computed, unsupported engine, or failed). A transaction envelope and a multi-operation MongoDB write batch (#1264) never have one; to catch estimate-less submissions wrap the leaf — `{"type":"not","child":{"type":"estimated_rows","operator":"GTE","value":0}}` matches exactly those |
| `data_budget_used_percent` (#942) | `operator` (`LT`/`LTE`/`GT`/`GTE`/`EQ`), `value` (whole percent, ≥ 0) | the share of the submitter's most-used applying data budget on the datasource, floored to a whole percent (may exceed 100), satisfies the comparison. An advisory escalation trigger — the hard limit is the budget itself. **Fails closed**: false when no budget applies, for a non-SELECT, and on the policy simulator's historical replay |
| `estimated_bytes_scanned` (#941) | `operator` (`LT`/`LTE`/`GT`/`GTE`/`EQ`), `value` (raw bytes) | the warehouse's pre-flight bytes-scanned estimate (`query_estimates.estimated_bytes_scanned`) satisfies the comparison. An advisory escalation trigger — the hard cap is `datasources.max_bytes_scanned_per_query`. **Fails closed**: false when no bytes estimate exists (every engine other than BigQuery / Snowflake / Databricks, and a failed or unsupported estimate) |
| `scan_type` (AF-624) | `patterns: [string]` | the pre-flight plan's root operation (e.g. `Seq Scan`, `COLLSCAN`) matches any glob (`*` wildcard, case-insensitive). **Fails closed**: false when no plan was captured |

On the AI-skipped path (`datasource.ai_analysis_enabled=false`) the risk-based operands (`risk_level`, `risk_score`) evaluate to **false** — there is no AI signal. Routing is **not** run on the AI-failure path.

The client-context operands (`source_ip`, `user_agent`, `cicd_origin`, `time_since_last_approval`) are **fail-closed**: when the required signal is absent the leaf evaluates to `false`, so a permissive `AUTO_APPROVE` policy keyed on a positive match never fires on missing context. Express escalation of unknown context as `not(source_ip(...))` (true on a missing IP) — on an `AUTO_REJECT`, `ESCALATE` or `REQUIRE_APPROVALS` policy. An **`AUTO_APPROVE`** policy is read differently: a leaf whose signal is absent is *unknown*, unknown stays unknown through `not`, and the policy matches only when its condition is true whatever the missing signals would have been — so `not(estimated_rows > 1000)` approves nothing while there is no estimate, and `or(requester_role(DBA), estimated_rows < 1000)` still approves a DBA. The AI rating is the one exception: routing runs without it only where AI analysis is switched off, so `not(risk_level(HIGH))` is true there for every action. The rule covers every other signal that can be absent: the cost estimate, bytes scanned and scan type, data-budget usage, query shape, source IP, user agent, time since last approval, and — when the statement could not be re-read at routing time, or reads a table its engine cannot name — `referenced_table`, `has_where` and `has_limit`. The IP / user-agent / CI-CD flag are captured at submission and persisted on `query_requests` (`submitted_ip`, `submitted_user_agent`, `cicd_origin`) — routing runs asynchronously after AI completion, where no HTTP request exists.

Example:

```json
{
  "type": "and",
  "children": [
    { "type": "query_type", "any_of": ["DELETE"] },
    { "type": "referenced_table", "globs": ["payroll.*"] }
  ]
}
```

**Policy simulator (AF-630).** The dry run of a draft `routing_policy`, `row_security_policy` or
`masking_policy` **persists nothing**: it reads `query_requests` (plus `query_request_results` for
masking), evaluates the draft as a detached, never-written entity, and returns the diff in the HTTP
response. There is no simulation table, no new column, no Flyway migration and no new permission —
each endpoint reuses the permission that already governs its policy kind. Stop looking for one; see
[docs/05-backend.md → Policy simulator](05-backend.md#policy-simulator-af-630).

---

## routing_decision

Records the outcome of routing a single query request (AF-379, Flyway `V59__create_routing_policy.sql`). One row per query that reached the routing stage.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` NOT NULL — **UNIQUE** (one decision per query) |
| `matched_policy_id` | FK → `routing_policy` NULL, `ON DELETE SET NULL` — null when no policy matched (fall-through) or the policy was later deleted |
| `action` | ENUM `routing_action` — the action that fired |
| `effective_min_approvals` | INTEGER nullable — resolved absolute approver count for `ESCALATE` / `REQUIRE_APPROVALS`; read by the review service as the per-stage minimum override |
| `reason` | VARCHAR(500) nullable — copied from the matched policy, or the decision hook's reason |
| `source` | ENUM `routing_decision_source` NOT NULL DEFAULT `POLICY` (#945, `V197`) — `POLICY` when a routing policy matched, `DECISION_HOOK` when the external decision hook escalated, required approvals or rejected. Every pre-#945 row is `POLICY` |
| `decision_hook_id` | UUID nullable (#945) — the hook that decided when `source = DECISION_HOOK`; bare UUID so the decision outlives a deleted hook. `matched_policy_id` is then null |
| `created_at` | TIMESTAMPTZ |

A decision hook's `REJECT`, `ESCALATE` and `REQUIRE_APPROVALS` answers are stored with the routing
action they map onto (`AUTO_REJECT`, `ESCALATE`, `REQUIRE_APPROVALS`) so the review service's
approval-count override works unchanged. A hook can never produce an `AUTO_APPROVE` row —
`RoutingDecisionService.applyHookDecision` refuses one. A hook `ALLOW` or failure writes no
`routing_decision` row; those are recorded in `decision_hook_results`.

---

## decision_hooks (#945)

An external policy decision hook: an operator-run HTTPS endpoint the routing chain consults when no
routing policy matched, immediately before the grant-covered fast path (`V197`). Admin-managed via
[`/admin/decision-hooks`](04-api-spec.md#external-decision-hooks-admindecision-hooks-routing_policy_manage-945).
Semantics: [docs/05-backend.md → External decision hook](05-backend.md#external-decision-hook-945).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` NOT NULL, `ON DELETE CASCADE` |
| `datasource_id` | FK → `datasources` NULL, `ON DELETE CASCADE` — null for the organization default |
| `name` | VARCHAR(255) NOT NULL |
| `endpoint_url` | VARCHAR(2048) NOT NULL — `https://`, checked by the SSRF guard at save time and again, after DNS resolution, on every call |
| `timeout_ms` | INTEGER NOT NULL DEFAULT 2000, `CHECK (timeout_ms BETWEEN 100 AND 10000)` — the whole call |
| `secret_encrypted` | TEXT NOT NULL — AES-256-GCM ciphertext of the HMAC signing secret; `@JsonIgnore`, never returned |
| `include_sql` | BOOLEAN NOT NULL DEFAULT FALSE — whether the payload carries the SQL text |
| `enabled` | BOOLEAN NOT NULL DEFAULT TRUE |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Two partial unique indexes keep at most one hook per datasource (`uq_decision_hooks_org_datasource`,
`WHERE datasource_id IS NOT NULL`) and one organization default (`uq_decision_hooks_org_default`,
`WHERE datasource_id IS NULL`) — the `sql_review_rulesets` precedent. A datasource resolves to its
own hook, else the default; a **disabled** datasource hook means no hook for that datasource and does
not fall back to the default.

## decision_hook_results (#945)

One row per query the decision hook was consulted for, whatever it answered — `ALLOW` and failures
included, which `routing_decision` alone would not record. Surfaced as `decision_hook` on
`GET /queries/{id}`. Simulations never write one.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` NOT NULL, `ON DELETE CASCADE`, **UNIQUE** |
| `decision_hook_id` | UUID NOT NULL — bare UUID, survives the hook's deletion |
| `decision_hook_name` | VARCHAR(255) NOT NULL — the name at the time of the call |
| `outcome` | ENUM `decision_hook_outcome` NOT NULL — `ALLOW`, `ESCALATE`, `REQUIRE_APPROVALS`, `REJECT`, `FAILED` |
| `failure` | ENUM `decision_hook_failure` nullable — set exactly when `outcome = FAILED` (`CHECK`): `TIMEOUT`, `TRANSPORT_ERROR`, `NON_2XX`, `UNPARSEABLE`, `SIGNATURE_MISMATCH`, `INVALID_DECISION`, `SSRF_BLOCKED`, `CIRCUIT_OPEN` |
| `requested_approvals` | INTEGER nullable — the count the hook asked for (1–10) |
| `reason` | VARCHAR(500) nullable — the hook's reason, truncated |
| `http_status` | INTEGER nullable — null when no response arrived |
| `latency_ms` | BIGINT NOT NULL |
| `created_at` | TIMESTAMPTZ |

---

## query_decision_explanations (#1449)

Why a query was approved automatically, rejected automatically or sent to review, in the form its
submitter may read (Flyway `V228__create_query_decision_explanations.sql`). One row per query the review state machine decided,
written in the same transaction as the status change and never updated. Returned as
`decision_explanation` on `GET /queries/{id}`. Break-glass queries, recurring occurrences, queries
cancelled while `PENDING_AI` and queries decided before `V228` have no row.

The row is redacted when it is written: both value columns hold only the enum values listed here, so
the table contains nothing a submitter may not read.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` NOT NULL, `ON DELETE CASCADE`, **UNIQUE** |
| `cause` | VARCHAR(64) NOT NULL — `QueryDecisionCause`: `ROUTING_POLICY_APPROVED`, `ROUTING_POLICY_REJECTED`, `ROUTING_POLICY_REQUIRED_REVIEW`, `DECISION_HOOK_REJECTED`, `DECISION_HOOK_REQUIRED_REVIEW`, `GRANT_PRE_APPROVED`, `REVIEW_PLAN_APPROVED`, `REVIEW_PLAN_REQUIRES_REVIEW`, `AI_ANALYSIS_FAILED`, `BYTES_SCANNED_CAP_REJECTED`, `DATA_BUDGET_REJECTED` |
| `factors` | TEXT[] NOT NULL DEFAULT `'{}'` — `QueryDecisionFactor`, in this order: `SQL_REVIEW_BLOCK`, `BYTES_ESTIMATE_MISSING`, `DATA_BUDGET_EXHAUSTED`, `DECISION_HOOK_FAILED`, `PRE_APPROVAL_WITHHELD`, `PRE_APPROVAL_NOT_COVERING`, `NO_REVIEW_PLAN` |
| `created_at` | TIMESTAMPTZ NOT NULL |

`cause` is `VARCHAR` and `factors` is `TEXT[]` rather than PG enums, so a new value needs no
`ALTER TYPE … ADD VALUE` migration.

---

## user_groups

Named, organisation-scoped collections of users. Groups are used as the indirection layer for reviewer assignment (see `datasource_reviewers`), may be auto-synced from OAuth2 / SAML IdP claims, and can be created and member-synced by an identity provider over SCIM 2.0 (#621).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `name` | VARCHAR(128) NOT NULL — unique per `(organization_id, lower(name))` |
| `description` | VARCHAR(512) NULL |
| `scim_external_id` | VARCHAR(255), nullable (#621, V139) — the IdP-side SCIM `externalId`; partial unique index per org, mirroring `users.scim_external_id` |
| `default_for_new_users` | BOOLEAN NOT NULL DEFAULT FALSE (#1490, V237) — every newly created person joins the group once, at creation. Changing it touches no existing membership. A group with a `scim_external_id` cannot be marked, and a marked group is skipped once an identity provider sets one |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic locking |
| `created_at`, `updated_at` | TIMESTAMPTZ |

## user_group_memberships

Composite-key join table that bundles users into groups.

| Column | Type / Notes |
|--------|-------------|
| `user_id` | FK → `users` ON DELETE CASCADE — part of PK |
| `group_id` | FK → `user_groups` ON DELETE CASCADE — part of PK |
| `source` | ENUM: `MANUAL` \| `IDP` \| `SCIM` — `IDP` rows are owned by the OAuth2 / SAML login sync flow; `MANUAL` rows are owned by admins via the API and also cover the default groups a new person joins (#1490); `SCIM` rows (V140, #621) are owned by the IdP's SCIM provisioning engine |
| `joined_at` | TIMESTAMPTZ |

The SSO group-sync flow replaces only `source = 'IDP'` rows per user on each login; SCIM member operations touch only `source = 'SCIM'` rows. The **automated sync paths** are blind to each other — first source wins on membership, so neither sync can wipe or duplicate the other's rows (or MANUAL ones). The admin remove-member API is deliberately source-agnostic: an admin can remove any membership, including IDP/SCIM-owned rows (the owning sync will re-add it on its next push if the IdP still asserts it).

---

## datasource_reviewers

Per-datasource reviewer assignment. Each row attaches **either** a user or a group to a datasource as an eligible reviewer. When a datasource has at least one row in this table, **only** listed reviewers (and members of listed groups) can see and decide its queries, and only when the review plan also makes them approvers: the two sets are intersected. A review delegate is checked as the person they stand in for. Datasources with zero rows fall back to the plan's approvers alone. On a datasource with no review plan the rows do not affect query review. In a request group the listed reviewers of a member datasource that has a plan are *added* to the plans' approvers (`GroupReviewPlanResolver`). The same rows also scope access-request, erasure and recertification reviewers.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `datasource_id` | FK → `datasources` ON DELETE CASCADE |
| `user_id` | FK → `users` ON DELETE CASCADE — exactly one of `user_id` / `group_id` must be set (CHECK constraint) |
| `group_id` | FK → `user_groups` ON DELETE CASCADE |
| `created_by` | FK → `users` — admin who created the assignment |
| `created_at` | TIMESTAMPTZ |

Unique constraints: `(datasource_id, user_id)` where `user_id IS NOT NULL` and `(datasource_id, group_id)` where `group_id IS NOT NULL`.

---

## query_templates

Saved SQL snippets that analysts load into `/editor`. Pure save / load surface — submission still goes through `POST /api/v1/queries` (AI analysis + review). `:param` placeholders are stored verbatim and substituted client-side before submission.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `owner_id` | FK → `users` ON DELETE CASCADE — the analyst who created the template |
| `datasource_id` | FK → `datasources` ON DELETE SET NULL — optional "pinned" datasource for which the template was authored |
| `name` | VARCHAR(128) NOT NULL |
| `body` | TEXT NOT NULL — raw SQL, may contain `:param` placeholders |
| `description` | VARCHAR(1000) nullable |
| `tags` | TEXT[] NOT NULL DEFAULT `ARRAY[]::TEXT[]` — free-form tags, capped at 10 per template, 32 chars each |
| `visibility` | ENUM `query_template_visibility`: `PRIVATE` (owner only) \| `TEAM` (every user in the org) |
| `version` | BIGINT NOT NULL DEFAULT 0 — JPA optimistic-locking version |
| `created_at` | TIMESTAMPTZ |
| `updated_at` | TIMESTAMPTZ |

Unique index `(organization_id, owner_id, LOWER(name))` — an owner may not have two templates with the same case-insensitive name, but two owners in the same org may. Filter indexes on `(organization_id, owner_id)`, `(organization_id, visibility)`, and `(organization_id, datasource_id) WHERE datasource_id IS NOT NULL`; GIN index on `tags` for tag filtering. Visibility enforcement (PRIVATE → owner only; TEAM → org-readable, owner-mutable) lives in `DefaultQueryTemplateService` — controllers do not implement it.

---

## query_suggestions

Precomputed automatic query suggestions (#776, Flyway `V166`) — one row per distinct approved query *shape* on a datasource, rebuilt each pass by `QuerySuggestionAggregationJob`. Derived state, not a record: nothing here is authored by a user, nothing is consulted by any decision path, and a pass that produces a different set simply replaces it.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `datasource_id` | FK → `datasources` ON DELETE CASCADE — a suggestion has no meaning without its datasource |
| `canonical_hash` | VARCHAR(64) NOT NULL — SHA-256 hex of the `SqlCanonicalizer` output; the group key. Hashed rather than stored as text because a btree key caps at ~2704 bytes |
| `sql_text` | TEXT NOT NULL — the raw text of the most recent approved request in the group, which is what the editor loads. Never the canonical form, which is upper-cased and whitespace-collapsed |
| `query_type` | ENUM `query_type` — reuses the type shared with `query_requests`; no second enum |
| `referenced_tables` | TEXT[] NOT NULL — lower-cased `schema.table` / `table` from `SqlParseResult.referencedTables()`. **Never empty**: the aggregation drops a group whose tables it could not resolve, because the read-side allow-list check treats an empty set as "nothing to reject" |
| `submitter_ids` | UUID[] NOT NULL — capped list of who ran the shape, read back only to build the viewer's own table affinity for the ranking. Never returned by the API |
| `approved_count` | INTEGER NOT NULL DEFAULT 0 |
| `distinct_submitter_count` | INTEGER NOT NULL DEFAULT 0 — counted over every submitter seen, not over the capped `submitter_ids` |
| `first_submitted_at` / `last_submitted_at` | TIMESTAMPTZ NOT NULL — `query_requests.created_at` of the earliest / most recent request in the group. Submission times, not approval times: `query_requests` has no approved-at column (`updated_at` is the `@Version` field, which on an `EXECUTED` row holds the execution time) |
| `computed_at` | TIMESTAMPTZ NOT NULL — stamp of the pass that wrote the row; rows older than the current pass are swept |
| `version` | BIGINT NOT NULL DEFAULT 0 — JPA optimistic-locking version |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Unique index `(datasource_id, canonical_hash)` is both the upsert key and the sweep's leading column. Ranking index on `(datasource_id, last_submitted_at DESC)`, a plain index on `organization_id`, and a GIN index on `referenced_tables`.

The corpus is `query_requests` in `APPROVED` or `EXECUTED` — reached through the organisation's approval path, which includes its configured auto-approvals — excluding `EMERGENCY_ACCESS` (break-glass went around that path entirely), `RECURRING` and any row with a `recurring_parent_id` (machine-generated occurrences would inflate `approved_count`), and any row with a `recurrence_rule` (a series parent is a schedule definition, not an authored query). See [docs/05-backend.md](05-backend.md) → "Automatic query suggestions" and [docs/07-security.md](07-security.md) → "Automatic query suggestion visibility".

---

## query_template_versions

Immutable version history of saved query templates (AF-442). A snapshot is written on every content-changing save and on restore; rows are INSERT-only and never updated. `version_number` is contiguous per template starting at 1.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `template_id` | FK → `query_templates` ON DELETE CASCADE — deleting a template discards its history |
| `organization_id` | UUID NOT NULL — denormalised so version reads filter by org without joining the template |
| `version_number` | INTEGER NOT NULL — per-template sequence starting at 1 (read-then-increment, guarded by the unique index) |
| `datasource_id` | UUID nullable — the pinned datasource at snapshot time |
| `name` | VARCHAR(128) NOT NULL — snapshot of the template name |
| `body` | TEXT NOT NULL — snapshot of the SQL body |
| `description` | VARCHAR(1000) nullable |
| `tags` | TEXT[] NOT NULL DEFAULT `ARRAY[]::TEXT[]` |
| `visibility` | ENUM `query_template_visibility` — point-in-time visibility (**not** used for access control; the current template's visibility is) |
| `change_type` | ENUM `query_template_change_type`: `CREATED` \| `UPDATED` \| `RESTORED` |
| `author_id` | UUID NOT NULL — the user who triggered the save/restore. No FK: an audit-style immutable row must outlive user deletion |
| `created_at` | TIMESTAMPTZ |

Unique index `(template_id, version_number)` enforces contiguous, non-duplicated numbering and is the race safety-net for the `max + 1` numbering in `DefaultQueryTemplateVersioningService`. Filter index on `(template_id)` for the newest-first list. Snapshot writing, the no-op-on-unchanged check, and visibility-enforced reads live in `DefaultQueryTemplateVersioningService`; restore (which reuses the template's owner + name-uniqueness guards) lives in `DefaultQueryTemplateService`.

---

## query_snapshots

Immutable, sanitized snapshot of an **executed** query (AF-449). Exactly one row is written when a query transitions to `EXECUTED` — `DefaultQuerySnapshotService.recordOnExecution`, invoked by the workflow module's synchronous `@EventListener` on `QueryExecutedEvent` (only when `finalStatus = EXECUTED`; FAILED executions get no snapshot). Rows are INSERT-only and never updated. The snapshot is a forensic/compliance record **and** the exact-replay artifact for `POST /queries/{id}/replay` (see [docs/05-backend.md → "Query snapshots & replay"](05-backend.md)).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | UUID NOT NULL **UNIQUE** FK → `query_requests` ON DELETE CASCADE. The UNIQUE constraint is the idempotency backstop for redelivered events (one snapshot per executed query) |
| `organization_id` | UUID NOT NULL — denormalised for org-scoped reads |
| `datasource_id` | UUID NOT NULL — the **source** datasource the query executed against |
| `submitted_by` | UUID NOT NULL — the original submitter. No FK: an immutable record must outlive user deletion (like `audit_log.actor_id`) |
| `sql_text` | TEXT NOT NULL — the exact SQL captured for replay (AccessFlow inlines literals into `sql_text`; there is no separate bound-parameter store, so this is the complete replay artifact) |
| `effective_sql` | TEXT nullable (V187, #937) — the statement **as it actually executed**: `sql_text` with row-security predicates and soft-delete rewrites spliced in by `RowSecurityRewriter`, with every bound value left as a `?` placeholder (predicate values such as user attributes are never stored). A transactional batch stores every statement's effective form joined by `;` + newline. **NULL** when no rewrite occurred (and on every row written before V187, and always for engine-plugin datasources, which have no redacted form). Written once at insert and mapped `updatable = false`, so editing or deleting a policy later never changes the historical statement. Not used by replay, which re-runs `sql_text` under the policies in force at replay time |
| `query_type` | ENUM `query_type` |
| `statement_types` | VARCHAR(16)[] nullable (V227) — every kind of statement the submission made, as `query_type` names in enum order (`{INSERT,DELETE}`), from `SqlParseResult.statementTypes` at execution time. `query_type` is always one of them. A batch that inserts and deletes, a `MERGE` with a `DELETE` branch and an `INSERT OVERWRITE` carry `DELETE` here while `query_type` says `INSERT`, `UPDATE` or `OTHER`; the regulatory audit-trail report selects on both columns. **NULL** on every row written before V227 (no backfill) and when the SQL could not be parsed again. Written once at insert, `updatable = false` |
| `transactional` | BOOLEAN NOT NULL DEFAULT FALSE |
| `db_type` | ENUM `db_type` — the source engine; the replay gate requires the target datasource to match |
| `referenced_tables` | TEXT[] NOT NULL DEFAULT `ARRAY[]::TEXT[]` — tables the query touched (normalized `schema.table`/`table`), used by the replay schema-compatibility gate |
| `schema_hash` | VARCHAR(64) nullable — SHA-256 fingerprint of the source schema at execution time (forensic only; null when introspection was unavailable). Both source and target hashes are recorded in the replay audit row so drift is visible. **Rows written before #881** came from the narrower `SchemaHasher`, which covered only column name and type; `core.api.SchemaFingerprintService` replaced it and also covers nullability, primary keys and foreign keys. Nothing compares the two hashes programmatically — they are shown side by side for a human — so an old source hash simply will not match a freshly computed target hash even on an identical schema. There is no backfill |
| `ai_analysis` | JSONB nullable — snapshot of the AI verdict at execution time (null when AI was skipped/absent) |
| `review_decisions` | JSONB NOT NULL DEFAULT `'[]'` — snapshot of the approval decisions at execution time |
| `rows_affected` | BIGINT nullable |
| `execution_duration_ms` | INTEGER nullable |
| `executed_at` | TIMESTAMPTZ NOT NULL |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT `CURRENT_TIMESTAMP` |

Filter index on `(organization_id)`. No special DB-role grant (a normal app-role table; only `audit_log` has the writer-role separation).

---

## query_requests

The central entity. Represents a single SQL submission through the platform.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `datasource_id` | FK → `datasources` |
| `submitted_by` | FK → `users` |
| `on_behalf_of_user_id` | UUID nullable (V176, #874) — the human an API-key submitter acted *for*, taken from a validated `X-AccessFlow-On-Behalf-Of` header. No FK (attribution must survive deletion of either party, as with the V143 decision provenance). Attribution and a **second submitter identity** for the self-approval ban — never anything else. Copied onto recurring occurrences. NULL for every human submission |
| `sql_text` | TEXT — the raw submitted SQL (including any `BEGIN; … COMMIT;` envelope, verbatim, for audit and AI prompting) |
| `query_type` | ENUM: `SELECT` \| `INSERT` \| `UPDATE` \| `DELETE` \| `DDL` \| `OTHER`. A MySQL / MariaDB metadata statement (`SHOW TABLES`, `DESCRIBE`, … — #1246) is stored as `SELECT`. For a transactional submission, holds the *representative* type — the first inner statement (INSERT/UPDATE/DELETE) on a relational datasource; on MongoDB, for a write batch or a transaction (#1264), the strongest write in it (`DELETE` over `UPDATE` over `INSERT`) — so permission checks (`can_write`) and state-machine fast-path logic continue to work unchanged. Routing policies do not rely on this one value for a batch: they read every kind of write in it. |
| `transactional` | BOOLEAN NOT NULL DEFAULT FALSE — true when `sql_text` is a `BEGIN; … COMMIT;` envelope wrapping a homogeneous INSERT/UPDATE/DELETE batch. The executor re-parses `sql_text` at execute time to recover the individual statements and runs them inside a single JDBC transaction (`autoCommit=false` + sum of `executeLargeUpdate` + commit/rollback). `rows_affected` then holds the sum across inner statements. For a MongoDB datasource the flag marks a transaction envelope in either spelling (#1264), run by the engine as one multi-document transaction; a MongoDB write batch without an envelope leaves it `false`, because that batch is not atomic. |
| `status` | ENUM: `PENDING_AI` \| `PENDING_REVIEW` \| `APPROVED` \| `REJECTED` \| `TIMED_OUT` \| `EXECUTED` \| `FAILED` \| `CANCELLED` |
| `submission_reason` | ENUM `submission_reason`: `USER_SUBMITTED` (default) \| `AI_SUGGESTION` (AF-451) \| `EMERGENCY_ACCESS` (AF-385, Flyway V93) \| `RECURRING` (#627, Flyway V133) \| `HISTORY_SUGGESTION` (#776, Flyway V167). `AI_SUGGESTION` marks a draft created by applying an AI optimization suggestion in the editor; `HISTORY_SUGGESTION` marks one created by applying an automatic suggestion mined from the organisation's approved history — kept distinct from `AI_SUGGESTION` so the audit trail can still say which of the two a draft came from; `EMERGENCY_ACCESS` marks a query that bypassed pre-approval through the break-glass path; `RECURRING` marks a child occurrence row created by the `RecurringQueryRunJob` for an approved recurring series (never user-submitted). Both suggestion reasons are client-supplied provenance and, unlike `RECURRING` and `EMERGENCY_ACCESS`, are not rejected as reserved by the submission service. Recorded in the `QUERY_SUBMITTED` audit metadata. NOT NULL DEFAULT `'USER_SUBMITTED'`. |
| `justification` | TEXT nullable — requester's stated reason for the query |
| `ai_analysis_id` | FK → `ai_analyses` nullable |
| `query_estimate_id` | FK → `query_estimates` nullable (AF-624, Flyway `V128`) — the query's persisted pre-flight cost estimate; bare-UUID back-pointer mirroring `ai_analysis_id` (the real NOT NULL FK lives on `query_estimates.query_request_id`) |
| `execution_started_at` | TIMESTAMPTZ nullable — written in its own transaction just before the statement is sent to the target (#1398), and written again, with the same value, when the outcome is recorded. On an `APPROVED` row it means "sent to the target, outcome not recorded": the query may have run, so `findScheduledDueIds` skips it, every execute path refuses it (`409 QUERY_EXECUTION_IN_PROGRESS` for a caller), the submitter cannot cancel it, and `StrandedQueryExecutionJob` moves it to `FAILED` once no run holds its execution claim (a run that outlives `ACCESSFLOW_WORKFLOW_EXECUTION_LOCK_TTL` forfeits it). Partial index `idx_query_requests_stranded_execution ON query_requests(execution_started_at) WHERE status = 'APPROVED' AND execution_started_at IS NOT NULL` (`V219`) backs that job's scan. |
| `execution_completed_at` | TIMESTAMPTZ nullable |
| `rows_affected` | BIGINT nullable |
| `error_message` | TEXT nullable |
| `execution_duration_ms` | INTEGER nullable |
| `scheduled_for` | TIMESTAMPTZ nullable — when set on submission, defers execution: once the query reaches `APPROVED`, the `ScheduledQueryRunJob` picks it up at `scheduled_for ≤ now()` and triggers execution via `QueryLifecycleService.executeScheduled`. A partial index `idx_query_requests_scheduled_for ON query_requests(scheduled_for) WHERE scheduled_for IS NOT NULL` keeps the scan cheap. |
| `recurrence_rule` | TEXT nullable (#627, `V132`) — the recurring-series cadence on a **parent** row: a 6-field Spring cron expression evaluated in UTC, or an ISO-8601 duration (`P` prefix). Mutually exclusive with `scheduled_for` (service-enforced). Validated at submission (`RecurrenceRule.parse`); minimum gap `accessflow.workflow.recurrence-min-interval` (default PT5M). |
| `recurrence_until` | TIMESTAMPTZ nullable (`V132`) — mandatory series expiry when `recurrence_rule` is set; the reviewer approves query + cadence + expiry as one unit. Occurrences stop once `now > recurrence_until` (derived "Series completed" — no status change). |
| `recurrence_next_run_at` | TIMESTAMPTZ nullable (`V132`) — the scheduler cursor: next occurrence instant, advanced atomically with each occurrence-row insert via a locked compare-and-set on the observed due value (racing callers fire each due window exactly once). Cleared (`NULL`) on series completion, fail-closed halt, or cancellation. Partial index `idx_query_requests_recurrence_due ON query_requests(recurrence_next_run_at) WHERE recurrence_next_run_at IS NOT NULL` backs the `RecurringQueryRunJob` poll. |
| `recurrence_halted_reason` | TEXT nullable (`V132`) — set only when the series was halted fail-closed (submitter's permission removed/expired/insufficient, SQL no longer re-parses, datasource deactivated); accompanied by a `RECURRING_SERIES_HALTED` audit row. NULL for active, completed, or cancelled series. |
| `recurring_parent_id` | UUID nullable, FK → `query_requests(id)` (`V132`) — set on **occurrence** rows: points at the recurring-series parent. Occurrence rows are created directly in `APPROVED` with `submission_reason = 'RECURRING'` and executed immediately (`"trigger": "recurring"` audit metadata). Partial index `idx_query_requests_recurring_parent ON query_requests(recurring_parent_id, created_at DESC) WHERE recurring_parent_id IS NOT NULL` backs `GET /queries/{id}/occurrences`. |
| `resubmission_of_id` | UUID nullable, FK → `query_requests(id)` `ON DELETE SET NULL` (#1456, `V231`) — the submitter's own declined query that this one replaces, set at submission. Display data: no decision reads it. Partial index `idx_query_requests_resubmission_of ON query_requests(resubmission_of_id, created_at DESC) WHERE resubmission_of_id IS NOT NULL` backs `resubmitted_as_id` on `GET /queries/{id}`. |
| `previous_run_id` | UUID nullable, FK → `query_requests(id)`. Set on a successful execution (AF-361) when an earlier `EXECUTED` row exists for the same `(submitted_by, datasource_id, canonical_sql)`. Used by `GET /queries/{id}/diff` to compute the rows-affected / execution-ms / row-count deltas surfaced on `QueryDetailPage`. Rows that executed before the feature shipped have `canonical_sql = NULL` and never match — diff is unavailable for those queries. |
| `canonical_sql` | TEXT nullable — populated on each successful execution with the output of `SqlCanonicalizer.canonicalize(sql_text)` (strip comments, collapse whitespace, upper-case). Lookup key for `previous_run_id`. A partial index `idx_query_requests_diff_lookup ON query_requests(submitted_by, datasource_id, canonical_sql_hash, execution_completed_at DESC) WHERE status = 'EXECUTED' AND canonical_sql IS NOT NULL` keeps the per-execution lookup a single indexed scan. It indexes a hash of the text (`V209`, #1382): a btree row holds at most 2704 bytes, so indexing the full text (`V47`) failed the `EXECUTED` write of any long statement. The lookup matches on the hash and on the full text, so a hash collision never links the wrong run. |
| `canonical_sql_hash` | CHAR(64) nullable (`V209`, #1382) — lowercase SHA-256 hex of the UTF-8 bytes of `canonical_sql`, computed in Java by `recordExecutionOutcome` whenever `canonical_sql` is set (NULL otherwise). The fixed-width key of `idx_query_requests_diff_lookup`. `V209` backfilled existing rows with `encode(sha256(convert_to(canonical_sql, 'UTF8')), 'hex')`, which yields the same value. SHA-256 rather than `md5()`, which PostgreSQL refuses on FIPS-mode servers. |
| `submitted_ip` | VARCHAR(45) nullable (AF-446, Flyway `V88`) — source IP captured at submission (`X-Forwarded-For` first hop when it is an IP address literal, else remote address; NULL when neither is an address). Read by the `source_ip` routing condition (routing runs asynchronously, after submission). |
| `submitted_user_agent` | TEXT nullable (AF-446, `V88`) — the submission `User-Agent` header. Read by the `user_agent` routing condition. |
| `cicd_origin` | BOOLEAN NOT NULL DEFAULT FALSE (AF-446, `V88`) — true when the query was submitted via an API key or with the `X-AccessFlow-CI` header. Read by the `cicd_origin` routing condition. |
| `application_name` | VARCHAR(100) nullable (#938, V189) — the calling application, resolved at submission by `security.api.RequestApplicationService`: the presenting API key's `application_name` when it has one, else the sanitised `X-AccessFlow-Application` header (trimmed; dropped when blank or containing control characters; truncated to 100 chars), else NULL. Copied onto recurring occurrences. Partial index `idx_query_requests_application_name ON query_requests(application_name) WHERE application_name IS NOT NULL` backs the `application_name` list filter. Identification and audit only — **not** a routing operand (a future operand must fail closed on a `HEADER` source, like `cicd_origin`'s header path) |
| `application_name_source` | ENUM `application_name_source`: `API_KEY` \| `HEADER`, nullable (#938, V189) — where `application_name` came from. `API_KEY` is trustworthy; `HEADER` is entirely client-controlled and the UI labels it *Untrusted*. NULL exactly when `application_name` is NULL |
| `bytes_scanned_cap` | BIGINT nullable (#941, V192) — the bytes-scanned cap that bound the submitter when the query left `PENDING_AI`: the smaller of the datasource cap and the merged grant override. Stamped by `QueryReviewStateMachine` before the decision is applied, whatever the outcome; NULL when no cap applied. Surfaced as `bytes_scanned_cap` on `GET /queries/{id}` |
| `bytes_scanned_cap_source` | ENUM `bytes_scanned_cap_source`: `DATASOURCE` \| `GRANT`, nullable (#941) — which setting supplied the cap; on a tie the datasource. NULL exactly when `bytes_scanned_cap` is NULL |
| `bytes_scanned_cap_outcome` | ENUM `bytes_scanned_cap_outcome`: `WITHIN` \| `EXCEEDED` \| `NO_ESTIMATE_REVIEW` \| `NO_ESTIMATE_REJECTED`, nullable (#941) — how the persisted estimate compared. `EXCEEDED` and `NO_ESTIMATE_REJECTED` accompany a `PENDING_AI → REJECTED` transition. The re-check just before execution does not update it: a refusal there is recorded as the `FAILED` row's `error_message` |
| `data_budget_review_forced` | BOOLEAN NOT NULL DEFAULT FALSE (#942, V195) — set when an exhausted `REQUIRE_REVIEW` data budget sent the query to `PENDING_REVIEW` as it left `PENDING_AI`. Only a query carrying it (or, for a recurring occurrence, whose series parent carries it) may run past an exhausted budget once approved |
| `approved_by_grant_id` | UUID nullable (#582, `V112`) — id of the `access_grant_request` whose pre-approval fast-path auto-approved this query. Bare UUID (no FK, mirroring `granted_permission_id`): the grant's lifecycle (expiry, revocation) is independent of the query's audit trail. Stamped atomically with the `PENDING_AI → APPROVED` transition by `QueryRequestStateService.approveByAccessGrant`; surfaced as `approved_by_grant` on `GET /queries/{id}`. |
| `created_at` | TIMESTAMPTZ |
| `updated_at` | TIMESTAMPTZ |

### Status Transitions

```
PENDING_AI → PENDING_REVIEW → APPROVED → EXECUTED
                           ↘ REJECTED   (manual reviewer rejection)
                           ↘ TIMED_OUT  (approval-timeout auto-reject, see review_plans → Approval timeout)
           ↘ PENDING_REVIEW (if no AI)
           ↘ APPROVED       (no AI, and the plan waives human approval or auto-approves the SELECT with requires_ai_review=false — #1518)
           ↘ APPROVED       (routing policy AUTO_APPROVE — see routing_policy)
           ↘ REJECTED       (routing policy AUTO_REJECT — see routing_policy)
           ↘ REJECTED       (bytes-scanned cap, #941 — estimate over the cap, or none under
                             bytes_cap_missing_estimate=REJECT; decided before routing)
           ↘ PENDING_REVIEW (bytes-scanned cap with no estimate under REQUIRE_REVIEW — every
                             auto-approve path is held for a person, like a SQL review BLOCK)
           ↘ REJECTED       (data budget, #942 — a SELECT whose submitter has used up a budget
                             with breach_action=REJECT; decided right after the bytes-scanned cap)
           ↘ PENDING_REVIEW (data budget used up under REQUIRE_REVIEW — every auto-approve path
                             is held for a person, like a SQL review BLOCK)
           ↘ REJECTED       (external decision hook REJECT, #945 — only when no routing policy
                             matched; recorded on routing_decision with source=DECISION_HOOK)
           ↘ PENDING_REVIEW (external decision hook ESCALATE / REQUIRE_APPROVALS, or any hook
                             failure — a failure holds every auto-approve path for a person. A
                             hook can never approve)
PENDING_REVIEW → CANCELLED (by submitter)
APPROVED       → CANCELLED (submitter, when scheduled_for is set and run hasn't fired yet;
                            for a recurring series — recurrence_rule set, #627 — also any
                            QUERY_REVIEW holder, stopping the whole series)
APPROVED       → EXECUTED  (ScheduledQueryRunJob at scheduled_for ≤ now())
APPROVED       → EXECUTED / FAILED (recurring occurrence rows — created directly in APPROVED
                            by RecurringQueryRunJob with submission_reason=RECURRING and
                            executed in the same tick; the series parent stays APPROVED)
APPROVED       → FAILED    (on execution error; also a bytes-scanned cap or an exhausted data
                            budget re-checked just before execution — #941, #942)
APPROVED       → FAILED    (outcome unknown — #1398: sent to the target, execution_started_at
                            set, but no outcome could be recorded; StrandedQueryExecutionJob,
                            system-attributed, never re-runs it)
```

**Recurring occurrence rows (#627)** are *inserted* in `APPROVED` (an insert, not a transition — no
`QuerySubmittedEvent`, no AI, no review): the human approval happened once, on the parent, covering
query + cadence + expiry. The parent row never leaves `APPROVED` while the series runs; series end is
derived (`recurrence_next_run_at IS NULL`), a fail-closed halt additionally sets
`recurrence_halted_reason`, and a kill-switch cancel transitions the parent to `CANCELLED`.

**Auto-approve fast path (`PENDING_AI → APPROVED` directly).** When the datasource's review plan has `auto_approve_reads=true`, a SELECT whose AI analysis returns LOW or MEDIUM risk skips `PENDING_REVIEW` entirely. HIGH/CRITICAL risk SELECTs and all non-SELECT queries still go through human review. Plans with `requires_human_approval=false` always auto-approve on AI completion. When the datasource has AI off (`AiAnalysisSkippedEvent`), `requires_human_approval=false` still approves, and `auto_approve_reads` approves every SELECT only if the plan has `requires_ai_review=false`; with `true` the read goes to `PENDING_REVIEW` (#1518). AI failure (`AiAnalysisFailedEvent`) never auto-approves — the query always lands in `PENDING_REVIEW` so a human can inspect.

---

## query_request_results

JSONB snapshot of the SELECT result of a query request (migration `V15`), read by `GET /queries/{id}/results`. Values are post-mask — restricted columns are stored as `"***"`, never raw.

An executed request cannot run again, so every run keeps its own row: running the same SQL again is a new request, and each occurrence of a recurring query has its own.

The values are **not encrypted** by AccessFlow, and **nothing deletes them**: there is no retention setting or job, so a row lives as long as its query request. `api_requests.response_snapshot` and `request_group_items.result_snapshot` are the same in both respects. A `QUERY` member of a request group stores only its row count, not its rows.

| Column | Notes |
|--------|-------|
| `query_request_id` | UUID PK, FK → `query_requests` ON DELETE CASCADE |
| `columns` | JSONB NOT NULL — `[{name, type, restricted}]` |
| `rows` | JSONB NOT NULL — array of row arrays |
| `row_count` | BIGINT NOT NULL |
| `truncated` | BOOLEAN NOT NULL DEFAULT FALSE — result was cut short by a cap |
| `truncated_reason` | TEXT NULL (`V116`, #49) — `ROW_LIMIT` \| `BYTE_LIMIT` \| `DATA_BUDGET` (#942 — the reader's remaining data-budget allowance was the binding cap); NULL when not truncated or persisted pre-V116 |
| `duration_ms` | INTEGER NOT NULL |
| `recorded_at` | TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP |

---

## ai_analyses

Stores the result of an AI analysis run for a query request.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` nullable (V101). |
| `api_request_id` | FK → `api_requests` nullable (V101, AF-500). |
| `request_group_item_id` | FK → `request_group_items` nullable (V106, AF-501). |
| `deployment_request_id` | FK → `deployment_requests` `ON DELETE CASCADE`, nullable (V152, #691). `chk_ai_analyses_target` enforces exactly one of (`query_request_id`, `api_request_id`, `request_group_item_id`, `deployment_request_id`) — every governed surface's analyses live on one table. Indexed. Note the monthly token-budget aggregate (`AiAnalysisStatsRepository.sumTokensSince`) inner-joins `query_requests`, so only query analyses count toward it; API, grouped-request and deployment analyses are checked against the budget but never increment it (a pre-existing AF-500/AF-501 gap). |
| `ai_provider` | ENUM: `OPENAI` \| `ANTHROPIC` \| `OLLAMA` \| `OPENAI_COMPATIBLE` \| `HUGGING_FACE` \| `VOYAGE` (V161) — in practice never `VOYAGE` here, which is an embedding-only provider and can never produce an analysis. |
| `ai_model` | VARCHAR(100) — e.g. `claude-sonnet-4-20250514`, `gpt-4o` |
| `risk_score` | INTEGER 0–100 |
| `risk_level` | ENUM: `LOW` \| `MEDIUM` \| `HIGH` \| `CRITICAL` |
| `summary` | TEXT — short human-readable analysis summary |
| `issues` | JSONB — array of `{ severity, category, message, suggestion }` |
| `optimizations` | JSONB DEFAULT `'[]'` (AF-451) — array of `{ type (`INDEX`\|`REWRITE`), title, rationale, sql }`. Concrete, dialect-aware optimization suggestions; `sql` is a ready-to-run index DDL or rewritten query the editor can "Apply as draft". Empty array when none. |
| `missing_indexes_detected` | BOOLEAN |
| `affects_row_estimate` | BIGINT nullable — estimated rows impacted |
| `prompt_tokens` | INTEGER — summed across all participating models when orchestration is enabled (AF-450) |
| `completion_tokens` | INTEGER — summed across all participating models when orchestration is enabled (AF-450) |
| `failed` | BOOLEAN DEFAULT false — `true` when the AI provider call failed and the row is a sentinel placeholder (per AF-249). The detail / list APIs surface this flag so the frontend can render an "AI analysis failed" state instead of treating the sentinel `risk_level=CRITICAL` as a real risk verdict. |
| `error_message` | TEXT nullable — the analyzer failure reason when `failed=true`. Mirrors the `reason` field of `AiAnalysisFailedEvent`. Null on successful analyses. |
| `created_at` | TIMESTAMPTZ |

### `issues` JSONB Structure

```json
[
  {
    "severity": "HIGH",
    "category": "MISSING_WHERE_CLAUSE",
    "message": "UPDATE without WHERE clause will affect all rows",
    "suggestion": "Add a WHERE clause to limit the scope of the update"
  },
  {
    "severity": "MEDIUM",
    "category": "MISSING_INDEX",
    "message": "Column 'email' in WHERE clause has no index",
    "suggestion": "CREATE INDEX idx_users_email ON users(email)"
  }
]
```

---

## query_estimates

Persisted pre-flight cost / blast-radius estimate for a submitted query (AF-624, Flyway `V127`/`V128`). Computed asynchronously right after submission by the proxy's `QueryCostEstimateService` — the AF-445 dry-run machinery (relational dialect `EXPLAIN`, engine `dryRun` overrides) plus, for UPDATE/DELETE, a governed non-mutating affected-row count (relational `SELECT COUNT(*)` rewrite; MongoDB `countDocuments`, SQL++ `SELECT COUNT(*)`, Cypher `MATCH … RETURN count(*)`, Elasticsearch `_count` via the engines' `countAffectedRows` SPI overrides). One row per query request; every computation path persists a row (success, unsupported-engine degrade, or `failed=true` sentinel), mirroring `ai_analyses`. Read by reviewers (`GET /queries/{id}` → `cost_estimate`), by the routing-policy engine (`estimated_rows` / `estimated_bytes_scanned` / `scan_type` conditions), by the bytes-scanned cap (#941), and folded into the AI analyzer's prompt (`{{cost_estimate}}`). When AI analysis is skipped, the state machine computes it (insert-once) before routing, so a condition never races the asynchronous listener.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` NOT NULL **UNIQUE** ON DELETE CASCADE (one estimate per query; deleted with its query) |
| `engine_id` | VARCHAR(64) nullable — connector id (e.g. `postgresql`, `mongodb`); null on the failed-sentinel path |
| `query_type` | ENUM `query_type` nullable |
| `supported` | BOOLEAN NOT NULL DEFAULT false — false when the engine has no plan concept or the statement shape isn't explainable |
| `estimated_rows` | BIGINT nullable — the plan's root row estimate |
| `affected_row_count` | BIGINT nullable — exact governed count for UPDATE/DELETE; null when the shape can't be provably counted (joins, `USING`, MERGE, …) or the engine doesn't support counting |
| `scan_type` | VARCHAR(128) nullable — the plan's root operation (e.g. `Seq Scan`, `COLLSCAN`) |
| `estimated_cost` | DOUBLE PRECISION nullable — the plan's root cost when the engine exposes one |
| `estimated_bytes_scanned` | BIGINT nullable (#941, V192) — the warehouse engine's native pre-flight scan estimate in raw bytes (AF-634: BigQuery dry-run `totalBytesProcessed`, Snowflake `bytesAssigned`, Databricks `sizeInBytes`); NULL for every other engine. Read by the `estimated_bytes_scanned` routing condition and the bytes-scanned cap |
| `plan` | JSONB nullable — the snake_case plan-node tree (same shape as the dry-run endpoint's `plan`). Since #1341 a node may carry `attributes` (the engine's native structural plan fields — omitted when empty, and absent on rows stored earlier; JSONB does not keep key order, so a stored node lists them in PostgreSQL's order rather than the engine's); they never hold predicate text, so the redaction below leaves them alone. The MySQL / MariaDB native `plan_table` is not stored. When a row-security value was bound for the submitter, no node's `detail` carries it: PostgreSQL keeps the predicate text with `$n` placeholders taken from a generic plan when the two plans have the same shape (#1093); otherwise each value reads `<row-security>` (#1094), and a `detail` that may still show one is null. Every `detail` is null on Elasticsearch / OpenSearch, Snowflake and Databricks (#1092; V188 stripped all rows stored earlier) |
| `raw_plan` | TEXT nullable — the engine's raw plan output. When row security applied — a value bound for the submitter on a relational datasource, or any resolved directive or applied policy on an engine-managed one — each value reads `<row-security>` (#1094); null when one may still show, always on MongoDB (index bounds can encode the value) and on the engines whose `detail` is dropped (#1092) |
| `unsupported_reason` | VARCHAR(500) nullable — localized reason when `supported=false` |
| `failed` | BOOLEAN NOT NULL DEFAULT false — true when the computation hit an unexpected error (sentinel row) |
| `error_message` | VARCHAR(500) nullable — failure reason when `failed=true` |
| `duration_ms` | INTEGER nullable |
| `created_at` | TIMESTAMPTZ |

---

## ai_config

Per-organization AI provider configurations. Many rows per organization — admins create
as many configurations as they need, and each datasource binds to a single configuration via
`datasources.ai_config_id`. The active `AiAnalyzerStrategy` delegate is built on demand by
`AiAnalyzerStrategyHolder` from the bound row; changes are picked up at runtime via an
`AiConfigUpdatedEvent` / `AiConfigDeletedEvent`. See [docs/05-backend.md → "AI Query
Analyzer Service"](05-backend.md#ai-query-analyzer-service).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` (not unique — many configs per org) |
| `name` | VARCHAR(255) — display name; `(organization_id, lower(name))` is UNIQUE |
| `provider` | ENUM `ai_provider`: `OPENAI` \| `ANTHROPIC` \| `OLLAMA` \| `OPENAI_COMPATIBLE` \| `HUGGING_FACE`. Must be chat-capable — `VOYAGE` is rejected with HTTP 400 `AI_CONFIG_PROVIDER_INVALID` (AF-918), as it publishes embeddings only. See `core.api.AiProviderCapabilities`. |
| `model` | VARCHAR(100) — provider-specific model name |
| `endpoint` | VARCHAR(500) nullable — base URL, honored at runtime for **every** provider. **Required** for `OPENAI_COMPATIBLE`, which has no built-in default. Optional everywhere else, falling back to `http://localhost:11434` (`OLLAMA`), `https://router.huggingface.co/v1` (`HUGGING_FACE`) or Spring AI's built-in provider default (`OPENAI`, `ANTHROPIC`) when blank — set it to front OpenAI or Anthropic with a gateway or proxy. |
| `api_key_encrypted` | TEXT nullable — AES-256-GCM ciphertext; `@JsonIgnore` |
| `timeout_ms` | INTEGER — call timeout, CHECK 1000–600000 |
| `max_prompt_tokens` | INTEGER — CHECK 100–200000. The model's usable context, converted to a character budget for the in-app help agent's prompt (see [docs/05-backend.md](05-backend.md) → "In-app help agent"); the SQL analysis path does not consult it. |
| `max_completion_tokens` | INTEGER — CHECK 100–200000 |
| `system_prompt_template` | TEXT nullable — admin-editable analyzer prompt override. `NULL`/blank means "use the built-in default". A custom value must contain the `{{sql}}` placeholder (other tokens — `{{schema_context}}`, `{{db_type}}`, `{{language}}` — are optional) and is substituted at render time. Editing it evicts the cached delegate via `AiConfigUpdatedEvent`. Max 20,000 chars. |
| `langfuse_prompt_name` | VARCHAR(255) nullable — when set **and** the org's `langfuse_config` has `prompt_management_enabled`, the analyzer fetches its system prompt from Langfuse by this name at render time (falling back to `system_prompt_template` / the built-in default on miss). `NULL` = do not use Langfuse for this config. |
| `langfuse_prompt_label` | VARCHAR(255) nullable — Langfuse label/version selector for `langfuse_prompt_name` (defaults to `production` when a name is set with no label). Cleared automatically when the name is cleared. |
| `rag_enabled` | BOOLEAN DEFAULT false — when true, RAG retrieval augments analysis / text-to-SQL for this config (AF-336). The remaining `rag_*` / `embedding_*` columns are validated only when this is true. |
| `rag_store_type` | ENUM `rag_store_type`: `PGVECTOR` (in-app, shared Postgres + `vector` extension) \| `QDRANT` (external). Nullable; required when `rag_enabled`. |
| `rag_top_k` | INTEGER DEFAULT 4 — number of chunks retrieved per query, CHECK 1–20. |
| `rag_similarity_threshold` | DOUBLE PRECISION DEFAULT 0.5 — minimum cosine similarity, CHECK 0–1. |
| `rag_endpoint` | VARCHAR(500) nullable — external store endpoint (QDRANT host[:port] or URL). Required for `QDRANT`. |
| `rag_collection` | VARCHAR(255) nullable — external collection/index name. Required for `QDRANT`. |
| `rag_api_key_encrypted` | TEXT nullable — AES-256-GCM ciphertext for the external store API key; `@JsonIgnore`. |
| `embedding_provider` | ENUM `ai_provider` nullable — dedicated embedding provider, independent of the chat `provider`. Must be embedding-capable: `ANTHROPIC` is rejected (no embeddings API), `VOYAGE` is accepted and is the recommended pairing for an Anthropic chat config (AF-918). Required when `rag_enabled`. |
| `embedding_model` | VARCHAR(100) nullable — embedding model name. Required when `rag_enabled`. |
| `embedding_endpoint` | VARCHAR(500) nullable — custom embedding base URL (OLLAMA / OPENAI_COMPATIBLE / HUGGING_FACE / VOYAGE, the last defaulting to `https://api.voyageai.com/v1`). |
| `embedding_api_key_encrypted` | TEXT nullable — AES-256-GCM ciphertext for the embedding provider key; `@JsonIgnore`. Voyage is a separate vendor: this is a Voyage key, never an Anthropic one. |
| `embedding_dimensions` | INTEGER nullable (V162, AF-918) — requested embedding vector length; `NULL` = the provider's default. Validated on write: a `VOYAGE` row must pick one of 256 / 512 / 1024 / 2048, and any row bound to the `PGVECTOR` store must match `ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS` (a Voyage row with no value is checked against Voyage's 1024 default). Violations return HTTP 400 `RAG_CONFIG_INVALID`. Part of the cached-delegate fingerprint, so changing it rebuilds the embedding model. |
| `orchestration_enabled` | BOOLEAN DEFAULT false (AF-450) — when true, the primary model votes alongside the enabled `ai_config_model` members; analysis fans out in parallel and aggregates. |
| `voting_strategy` | ENUM `voting_strategy`: `WEIGHTED_AVERAGE` (default) \| `MAX_RISK` \| `MAJORITY` (AF-450). How members' risk verdicts combine. |
| `voting_weight` | DOUBLE PRECISION DEFAULT 1.0, CHECK > 0 (AF-450) — the primary model's weight in the vote. |
| `guardrail_patterns` | JSONB DEFAULT `'[]'` (AF-450) — array of case-insensitive regex strings; a submitted SQL / NL prompt matching any is blocked before the model call (HTTP 422 `AI_GUARDRAIL_BLOCKED`). Empty = guardrails off. Each pattern must compile as a regex (else HTTP 400 `AI_CONFIG_ORCHESTRATION_INVALID`). |
| `fallback_priority` | INTEGER nullable, CHECK >= 0 (AF-458) — marks the config as an org-wide **fallback**: when the config bound to a request fails at call time, fallbacks are retried once each in ascending `(fallback_priority, name)` order. NULL = not a fallback. Partial index `idx_ai_config_org_fallback` on `(organization_id, fallback_priority) WHERE fallback_priority IS NOT NULL`. |
| `version` | BIGINT — optimistic locking |
| `created_at` | TIMESTAMPTZ |
| `updated_at` | TIMESTAMPTZ |

`OPENAI_COMPATIBLE` targets any OpenAI API–compatible backend (vLLM, LM Studio, Together, Groq,
OpenRouter, …): it reuses the OpenAI Spring AI client against the configured `endpoint` and may run
keyless (`api_key_encrypted` null) for self-hosted servers that need no auth. Creating or updating a
row with `provider = OPENAI_COMPATIBLE` and a blank `endpoint` is rejected (HTTP 400
`AI_CONFIG_ENDPOINT_REQUIRED`).

`HUGGING_FACE` also reuses the OpenAI Spring AI client (Hugging Face speaks the OpenAI-compatible
`/v1/chat/completions` wire format) and is keyless-capable. It defaults `endpoint` to the hosted
Inference Providers router (`https://router.huggingface.co/v1`, authenticated with a HF token) and
accepts a custom base URL to target a **local / self-hosted Text Generation Inference (TGI ≥ 1.4)**
server (e.g. `http://localhost:3000/v1`, tokenless) or a Dedicated Inference Endpoint. Unlike
`OPENAI_COMPATIBLE`, a blank `endpoint` is accepted (the router default applies).

Deletion is rejected (HTTP 409 `AI_CONFIG_IN_USE`) while any datasource of the same organization
still references the row. Unbind first (by switching the datasource to a different config or
disabling `ai_analysis_enabled`) before deleting. A datasource of another organization that carries
the id does not count and has it cleared by the delete — see
[05-backend.md → An AI configuration is used only by its own organization](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization).

Invalid RAG settings on create/update are rejected with HTTP 400 `RAG_CONFIG_INVALID` (e.g. RAG
enabled without a store type or embedding model, an embedding provider with no embeddings API
(`ANTHROPIC`), a `QDRANT` backend missing its endpoint/collection, or — AF-918 — an
`embedding_dimensions` the provider cannot emit, one requested of a provider with no such knob
(`OLLAMA`), or one that disagrees with the `PGVECTOR` column width).

A `provider` that cannot drive a chat model (`VOYAGE`) is rejected on create **and** update with
HTTP 400 `AI_CONFIG_PROVIDER_INVALID` (AF-918).

Invalid orchestration / guardrail settings are rejected with HTTP 400
`AI_CONFIG_ORCHESTRATION_INVALID` (a guardrail pattern that is not a valid regex, a non-positive
voting weight, an orchestration member missing its provider/model, a member whose provider cannot
drive a chat model — `VOYAGE`, which cannot vote — or an `OPENAI_COMPATIBLE` member with no
endpoint).

---

## ai_config_model

Additional orchestration members of a parent `ai_config` (AF-450). Each carries its own
provider/model/endpoint/key + voting weight and inherits the parent's `timeout_ms`,
`max_completion_tokens`, prompt template and RAG retriever — only the model varies. Members are
managed inline through the parent's create/update payload (full-replace, id-matched to preserve a
masked key).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `ai_config_id` | FK → `ai_config(id)` NOT NULL, ON DELETE CASCADE |
| `provider` | ENUM `ai_provider` |
| `model` | VARCHAR(100) |
| `endpoint` | VARCHAR(500) nullable — required for an `OPENAI_COMPATIBLE` member |
| `api_key_encrypted` | TEXT nullable — AES-256-GCM ciphertext; `@JsonIgnore` |
| `weight` | DOUBLE PRECISION DEFAULT 1.0, CHECK > 0 — this member's weight in the vote |
| `enabled` | BOOLEAN DEFAULT true — disabled members are skipped at analysis time |
| `sort_order` | INTEGER DEFAULT 0 — display / iteration order |
| `created_at` | TIMESTAMPTZ |

---

## ai_analysis_model_result

Per-model breakdown of a single `ai_analyses` row (AF-450) — one row per participating model, written
for **every** analysis (single-model configs get exactly one). Powers the admin dashboard's per-model
cost / latency view.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `ai_analysis_id` | FK → `ai_analyses(id)` NOT NULL, ON DELETE CASCADE |
| `ai_provider` | ENUM `ai_provider` |
| `ai_model` | VARCHAR(100) |
| `risk_score` | INTEGER 0–100 nullable — null when this member failed |
| `risk_level` | ENUM `risk_level` nullable — null when this member failed |
| `weight` | DOUBLE PRECISION DEFAULT 1.0 — the member's voting weight at analysis time |
| `prompt_tokens` | INTEGER DEFAULT 0 |
| `completion_tokens` | INTEGER DEFAULT 0 |
| `latency_ms` | BIGINT DEFAULT 0 — wall-clock of this member's provider call |
| `failed` | BOOLEAN DEFAULT false — true when this member's call/parse failed (others may still have succeeded) |
| `error_message` | TEXT nullable — the member's failure reason when `failed=true` |
| `created_at` | TIMESTAMPTZ |

---

## behavior_baseline

Rolling per-`(organization, user, datasource)` behavioural baseline for user-behaviour analytics
(UBA, AF-383). One row per principal/datasource pair; the `ai` module's `BehaviorAnomalyDetectionJob`
upserts it each cycle from `audit_log` **metadata only** (never query result data). The `features`
blob holds the rolling per-feature observation windows (capped at `accessflow.ai.anomaly.max-baseline-samples`),
the 24-bucket active-hour histogram used for off-hours detection, and the query-type / table
frequency maps used for categorical-novelty and unseen-table detection. Created by
`V92__create_behavior_baselines_and_anomalies.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `user_id` | FK → `users` — the principal the baseline profiles |
| `datasource_id` | FK → `datasources` — the datasource the baseline is scoped to |
| `features` | JSONB NOT NULL DEFAULT `'{}'` — rolling per-feature observation windows (query count, distinct tables, rows returned, error rate), the 24-bucket active-hour histogram, and the query-type / table frequency maps |
| `sample_size` | INTEGER NOT NULL DEFAULT 0 — number of windows aggregated into the baseline; detection stays dormant until it reaches `accessflow.ai.anomaly.min-sample-size` (cold-start guard) |
| `last_window_start` | TIMESTAMPTZ nullable — start of the most recently aggregated lookback window; the watermark the job advances from |
| `version` | BIGINT — optimistic locking |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Unique index on `(organization_id, user_id, datasource_id)` — one baseline per principal/datasource.

---

## behavior_anomaly

A single flagged out-of-pattern event (UBA, AF-383). Inserted by `BehaviorAnomalyDetectionJob` when a
feature's observed value crosses the configured z-score threshold (with an IQR robust fallback and a
constant-baseline guard) against the principal's `behavior_baseline`. Rows are immutable except for the
acknowledge / dismiss status transition. Created by `V92__create_behavior_baselines_and_anomalies.sql`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `user_id` | FK → `users` — the principal whose activity was flagged |
| `datasource_id` | FK → `datasources` — the datasource the anomalous activity targeted |
| `feature` | TEXT NOT NULL — the tracked feature that triggered the anomaly (`query_count`, `active_hour`, `distinct_tables`, `query_types`, `new_tables`, `rows_returned`, `error_rate`) |
| `score` | DOUBLE PRECISION NOT NULL — the anomaly score (z-score, or the IQR-derived score on the robust fallback) |
| `observed_value` | DOUBLE PRECISION nullable — the observed feature value in the flagged window |
| `baseline_mean` | DOUBLE PRECISION nullable — the baseline mean for the feature at detection time |
| `baseline_stddev` | DOUBLE PRECISION nullable — the baseline standard deviation for the feature at detection time |
| `detail` | JSONB NOT NULL DEFAULT `'{}'` — structured per-feature evidence (e.g. the off-hours bucket, the unseen tables / query types, the contributing window counts) |
| `ai_summary` | TEXT nullable — optional AI-generated natural-language explanation of why the event is anomalous (null when `accessflow.ai.anomaly.summary-enabled=false` or the summary call failed — fully fail-safe, never blocks detection) |
| `status` | ENUM `behavior_anomaly_status`: `OPEN` \| `ACKNOWLEDGED` \| `DISMISSED` — defaults `OPEN` |
| `detected_at` | TIMESTAMPTZ NOT NULL — when the job flagged the event |
| `acknowledged_by` | FK → `users` nullable — the admin who acknowledged / dismissed the anomaly |
| `acknowledged_at` | TIMESTAMPTZ nullable |
| `window_start` / `window_end` | TIMESTAMPTZ — the lookback window the anomaly was detected over |
| `version` | BIGINT — optimistic locking |

**Indexes**
- `(organization_id, status, detected_at DESC)` — the admin list view (status filter, newest first).
- `(organization_id, user_id, datasource_id, status)` — the per-principal / per-datasource badge lookup and the `anomalyActive` routing signal.
- UNIQUE `(organization_id, user_id, datasource_id, feature, window_start)` — dedup so a re-run over the same window never double-inserts the same anomaly.

**`behavior_anomaly_status` values:** `OPEN` (just detected, raises the `anomalyActive` routing signal
and the badge count), `ACKNOWLEDGED` (an admin has triaged it; no longer raises the routing signal),
`DISMISSED` (an admin marked it a false positive).

---

## approval_prediction_model

Per-organization approval-outcome prediction model (AF-645, Flyway `V130`). One row per org holding
a hand-rolled logistic regression trained daily on the org's historical **human** review decisions
(auto-approval paths — routing policies, grant coverage, break-glass, external tickets — are
excluded from training). Serves an advisory-only "historical approval likelihood" triage signal to
reviewers; it is never an input to routing, grant coverage, or any decision path. Rewritten by the
retrain job.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` NOT NULL **UNIQUE** ON DELETE CASCADE — one model per org |
| `feature_schema_version` | INTEGER NOT NULL — the feature-extractor schema the model was trained against |
| `coefficients` | JSONB NOT NULL — the full standardized model as a unit: `{feature_schema_version, feature_names: [...], intercept, weights: {name: value}, means: {...}, stddevs: {...}}`. `'{}'` on a row that failed the sample gates (see below) |
| `training_samples` | INTEGER NOT NULL — decided samples the model was trained on |
| `positive_samples` | INTEGER NOT NULL — approved-label subset of `training_samples` |
| `auc` | DOUBLE PRECISION nullable — holdout AUC (null when holdout evaluation was unavailable) |
| `accuracy` | DOUBLE PRECISION nullable — holdout accuracy |
| `serving` | BOOLEAN NOT NULL DEFAULT false — true only when the quality gate passed (≥ 50 decided samples, ≥ 10 per class, holdout AUC over threshold); non-serving models never produce predictions |
| `trained_at` | TIMESTAMPTZ NOT NULL |
| `version` | BIGINT — optimistic locking |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Two things about `coefficients` are easy to get wrong. Its `feature_names` array is **load-bearing,
not documentation**: serving refuses the model and skips with `MODEL_NOT_SERVING` when the array does
not equal the current schema, which is what stops a stale model from being scored against reordered
features. And its `feature_schema_version` is the **string** `"v1"`, a different thing from the
sibling `feature_schema_version` INTEGER column (`1`) — the JSONB is a serialized value object, the
column is the queryable projection of it.

A model that fails the sample gates — fewer decided samples than `min-training-samples` (default 50),
or fewer than 10 in either class (a compiled-in floor, not a property) — is still written, with
`coefficients = '{}'`, `auc`/`accuracy` NULL and `serving=false` — but with the **real**
`training_samples` / `positive_samples` counts, so an admin can tell "not enough history yet" apart
from "trained, but below the AUC gate".

---

## approval_predictions

One advisory approval-likelihood prediction per query request (AF-645, Flyway `V131`), persisted
when the query lands in `PENDING_REVIEW`. Every scoring path persists a row — success, `skipped=true`
("not enough history yet" — model missing or not serving), or `failed=true` sentinel — mirroring
`query_estimates`. Read by the query detail / review queue only (advisory-only guarantee).

Rows are insert-once with exactly **one** replace path: when the persisted `features` snapshot recorded
`estimate_missing=true` and the pre-flight cost estimate (AF-624) arrives afterwards, the row is
rewritten in place (`id` and `created_at` stable). Sentinel rows are never replaced. See
[docs/05-backend.md](05-backend.md) → "Approval-outcome prediction".

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` NOT NULL **UNIQUE** ON DELETE CASCADE (one prediction per query; deleted with its query) |
| `probability` | DOUBLE PRECISION nullable — predicted approval probability in [0,1]; NULL on skipped/failed sentinel rows |
| `model_id` | UUID nullable — bare back-pointer to the `approval_prediction_model` row that scored it (no FK — models are rewritten by the retrain job) |
| `feature_schema_version` | INTEGER nullable — the feature schema used at serving time |
| `features` | JSONB nullable — the serving-time feature snapshot, kept for explainability: all 21 schema-v1 feature names → number, **in schema order** (the order is the contract — see [docs/05-backend.md](05-backend.md) → "Feature schema v1"). The sole exception is `estimate_missing`, written as a JSON **boolean** in its own position; it is what gates the single replace path (see below) |
| `skipped` | BOOLEAN NOT NULL DEFAULT false — true when the feature is off, or no serving model existed for the org |
| `skipped_reason` | VARCHAR(500) nullable — machine-readable token when `skipped=true`, localized by the frontend (never localized at write time: the row is written once by an async listener and read later by any reviewer). The closed set is `DISABLED` (`accessflow.ai.approval-prediction.enabled=false`) and `MODEL_NOT_SERVING` (cold start, quality gate failed, or the stored model was trained against a different feature schema — the schema versions go to the log) |
| `failed` | BOOLEAN NOT NULL DEFAULT false — true when scoring hit an unexpected error (sentinel row) |
| `error_message` | VARCHAR(500) nullable — failure reason when `failed=true` |
| `created_at` | TIMESTAMPTZ |

---

## break_glass_events

Mandatory retrospective review opened by a break-glass / emergency-access execution (AF-385, Flyway
V95). One row per break-glass target: originally a query, widened to API requests (AF-500, V101)
and deployment requests (#692, V153) — `chk_break_glass_target` enforces exactly one of
`query_request_id` / `api_request_id` / `deployment_request_id` non-null. Owned by the `workflow`
module (`workflow/internal/persistence/`); cross-aggregate references are stored as bare UUIDs (no
FK) like `query_snapshots` / `audit_log`, so deleting a user never erases the forensic record. The
executed query lands in its normal terminal `EXECUTED`/`FAILED` state and is never re-opened — this
row tracks the review alongside it.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | UUID nullable `UNIQUE` FK → `query_requests(id)` ON DELETE CASCADE — one event per query (idempotency backstop) |
| `api_request_id` | UUID nullable `UNIQUE` FK → `api_requests(id)` ON DELETE CASCADE (AF-500, V101) |
| `deployment_request_id` | UUID nullable `UNIQUE` FK → `deployment_requests(id)` ON DELETE CASCADE (#692, V153) |
| `organization_id` | UUID NOT NULL — bare (no FK) |
| `datasource_id` | UUID nullable — bare (no FK); null unless the target is a query |
| `connector_id` | UUID nullable — bare (no FK); set for API targets (AF-500) |
| `pipeline_id` | UUID nullable — bare (no FK); set for deployment targets (#692) |
| `submitted_by` | UUID NOT NULL — bare (no FK); the user who broke glass |
| `on_behalf_of_user_id` | UUID nullable — bare (no FK); the human an agent broke glass for (`X-AccessFlow-On-Behalf-Of`, #874), copied from the target's `on_behalf_of_user_id` at creation for all three kinds. A second submitter identity: they can never acknowledge the row (#1129, V200 — which backfills existing rows from their target) |
| `justification` | TEXT NOT NULL — mandatory reason captured at submission |
| `status` | ENUM `break_glass_status`: `PENDING_REVIEW` (default) \| `REVIEWED` |
| `reviewed_by` | UUID nullable — bare (no FK); the admin who acknowledged (never the submitter nor `on_behalf_of_user_id`) |
| `review_comment` | TEXT nullable — optional reconciliation note |
| `reviewed_at` | TIMESTAMPTZ nullable |
| `version` | BIGINT — optimistic lock |
| `created_at` | TIMESTAMPTZ DEFAULT now() |

Indexes: `UNIQUE(query_request_id)`; `(organization_id, status, created_at DESC)` for the admin
"Break-glass log" (status-filtered, newest first).

**`break_glass_status` values:** `PENDING_REVIEW` (unreconciled — surfaced on the admin log),
`REVIEWED` (an admin has acknowledged the emergency execution after the fact).

---

## push_subscriptions

Per-user, per-device W3C Push API subscriptions for the mobile/PWA one-tap approve/reject flow
(AF-444, Flyway V96). A user may hold several rows (one per browser/device). Owned by the
`notifications` module. The `endpoint + p256dh_key + auth_key` tuple is what `WebPushSender` needs to
deliver an encrypted push; these are device push keys (not AccessFlow credentials) and are stored in
clear — a DB read already exposes far more, and the self-approval / step-up guards live in the app.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `user_id` | UUID NOT NULL FK → `users(id)` ON DELETE CASCADE |
| `organization_id` | UUID NOT NULL FK → `organizations(id)` ON DELETE CASCADE |
| `endpoint` | TEXT NOT NULL `UNIQUE` — the push-service URL; upsert key (re-subscribing the same browser updates the row) |
| `p256dh_key` | TEXT NOT NULL — subscription public key (base64url) |
| `auth_key` | TEXT NOT NULL — subscription auth secret (base64url) |
| `user_agent` | TEXT nullable — display/diagnostics only |
| `created_at` | TIMESTAMPTZ DEFAULT now() |
| `last_used_at` | TIMESTAMPTZ nullable |

Indexes: `UNIQUE(endpoint)`; `(user_id)`; `(organization_id)`. A `404`/`410` from the push service
prunes the row (the subscription expired).

## dashboard_suggestion_state

Per-item lifecycle override for a personalized-dashboard AI optimization suggestion (AF-498, Flyway
V98). Owned by the `dashboard` module. A suggestion is implicitly `OPEN`; a row exists **only** when the
user diverged from that default (DISMISSED or APPLIED) for a specific `(ai_analysis_id, suggestion_index)`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL FK → `organizations(id)` ON DELETE CASCADE |
| `user_id` | UUID NOT NULL FK → `users(id)` ON DELETE CASCADE |
| `ai_analysis_id` | UUID NOT NULL FK → `ai_analyses(id)` ON DELETE CASCADE |
| `suggestion_index` | INTEGER NOT NULL — index into the analysis's `optimizations[]` array |
| `status` | ENUM `dashboard_suggestion_status`: `OPEN` \| `APPLIED` \| `DISMISSED` |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |
| `version` | BIGINT — optimistic lock |

Indexes: `UNIQUE(organization_id, user_id, ai_analysis_id, suggestion_index)`. The enum type is named
`dashboard_suggestion_status` (distinct from the table name — in Postgres a table and a type share one
namespace).

## dashboard_digest_subscription

A user's opt-in for the scheduled weekly-digest email (AF-498, Flyway V98). One row per user. Owned by
the `dashboard` module; `WeeklyDigestJob` stamps `last_sent_at` so the digest fires at most once per the
configured period regardless of poll cadence or restarts.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `user_id` | UUID NOT NULL `UNIQUE` FK → `users(id)` ON DELETE CASCADE |
| `organization_id` | UUID NOT NULL FK → `organizations(id)` ON DELETE CASCADE |
| `enabled` | BOOLEAN NOT NULL DEFAULT false |
| `last_sent_at` | TIMESTAMPTZ nullable |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |
| `version` | BIGINT — optimistic lock |

Indexes: `UNIQUE(user_id)`; partial `(last_sent_at) WHERE enabled = true` for the job's "due" scan.

## push_vapid_config

The single deployment-level VAPID keypair used to sign Web Push requests (AF-444, Flyway V96). One
row. Auto-generated and persisted on first use (mirrors `saml_config`) unless the
`ACCESSFLOW_PUSH_VAPID_*` env overrides are set. The public key is exposed to browsers via
`GET /push/vapid-public-key`; the private key is AES-256-GCM encrypted with `ENCRYPTION_KEY`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `public_key` | TEXT NOT NULL — base64url uncompressed P-256 point |
| `private_key_encrypted` | TEXT NOT NULL — AES-256-GCM ciphertext of the base64url private scalar (`@JsonIgnore`) |
| `subject` | TEXT NOT NULL — VAPID `sub` claim (`mailto:` / `https:` contact URL) |
| `created_at` | TIMESTAMPTZ DEFAULT now() |

---

## knowledge_document

RAG knowledge-base documents attached to a RAG-enabled `ai_config` (AF-336). The raw `content` is
the admin-managed source of truth; on ingestion it is chunked, embedded with the config's embedding
model, and upserted into the configured vector store. Deleting a row removes its stored chunks.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `ai_config_id` | FK → `ai_config(id)` NOT NULL, ON DELETE CASCADE |
| `organization_id` | FK → `organizations` NOT NULL |
| `title` | VARCHAR(255) NOT NULL |
| `content` | TEXT NOT NULL — capped by `ACCESSFLOW_RAG_MAX_DOCUMENT_CHARS` (default 100,000) |
| `char_count` | INTEGER NOT NULL |
| `chunk_count` | INTEGER NOT NULL — number of embedded chunks produced |
| `status` | VARCHAR(20) — `INDEXED` \| `FAILED` |
| `error_message` | TEXT nullable |
| `version` | BIGINT — optimistic locking |
| `created_at` / `updated_at` | TIMESTAMPTZ |

## vector_store

Spring AI `PgVectorStore` table for the in-app (`PGVECTOR`) backend. Created by Flyway V69 with
`initializeSchema=false`; the `vector` extension itself is provisioned by a superuser init script
(`deploy/postgres-init/02-pgvector.sql` / the Helm initContainer / Testcontainers init), **not** by
Flyway. The embedding dimension is a Flyway placeholder (`ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS`,
default 1536). Rows are partitioned per config via an `ai_config_id` metadata entry. The `QDRANT`
backend stores vectors externally instead of here.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK DEFAULT `gen_random_uuid()` |
| `content` | TEXT — chunk text |
| `metadata` | JSON — `{ai_config_id, document_id, organization_id, title}` |
| `embedding` | `vector(N)` — N = `ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS`; HNSW cosine index |

---

## review_decisions

Records a reviewer's decision on a query request.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | FK → `query_requests` |
| `reviewer_id` | FK → `users` |
| `decision` | ENUM: `APPROVED` \| `REJECTED` \| `REQUESTED_CHANGES` |
| `comment` | TEXT nullable |
| `stage` | INTEGER — which stage of multi-stage plan this decision belongs to |
| `reviewer_role_name` | VARCHAR(100) nullable — the reviewer's role name when the decision was recorded (Flyway V208, #1368). See [Reviewer role at decision time](#reviewer-role-at-decision-time) |
| `decided_at` | TIMESTAMPTZ |

A unique index on `(query_request_id, reviewer_id, stage)` (Flyway V11) enforces single-decision-per-stage at the database level — a reviewer cannot record two decisions for the same query at the same stage. The service layer translates a duplicate insert attempt into an idempotent replay, returning the existing decision unchanged.

---

## query_comments

Inline collaboration comment threads anchored to a line range of a query's SQL while it is in a
co-authorable state (AF-441, Flyway V86). A thread is a root comment (`parent_comment_id IS NULL`) plus
replies pointing at the root. Owned by the `workflow` module; cross-aggregate references are bare UUIDs
(no JPA relationship across the module boundary). The live co-editing buffer is an ephemeral Yjs CRDT
relayed over `/ws` and is **not** stored here — only the durable discussion is.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | UUID FK → `query_requests` (`ON DELETE CASCADE`) |
| `author_id` | UUID FK → `users` |
| `parent_comment_id` | UUID nullable, self-FK (`ON DELETE CASCADE`) — root thread = null; replies point at the root |
| `anchor_start_line` / `anchor_end_line` | INTEGER — 1-based line range of the anchored SQL. `CHECK (anchor_end_line >= anchor_start_line)`, `CHECK (anchor_start_line >= 1)` |
| `anchor_snapshot` | TEXT nullable — the anchored SQL text at creation, so the thread stays meaningful after the buffer is resubmitted |
| `body` | TEXT — the comment text |
| `status` | ENUM `comment_status`: `OPEN` \| `RESOLVED` (meaningful only on the root) |
| `resolved_by` | UUID nullable FK → `users` |
| `resolved_at` | TIMESTAMPTZ nullable |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Indexes on `(query_request_id, status)` and `(query_request_id, parent_comment_id)`, plus a partial index
on `(parent_comment_id) WHERE parent_comment_id IS NOT NULL`. Authorization (submitter / eligible reviewer
/ admin) and audit (`QUERY_COMMENT_*` actions) live in the service layer.

---

## access_grant_request

Just-in-time (JIT) time-bound access request (AF-378, Flyway V56). A user self-requests temporary, scoped access to **exactly one of a datasource or an API connector** (AF-567, Flyway V113); on final-stage approval the `access` module materialises a time-boxed `datasource_user_permissions` (datasource kind) or `api_connector_user_permissions` (connector kind) row and `AccessGrantExpiryJob` revokes it on expiry. Owned by the `access` module; cross-aggregate references are stored as bare UUIDs (no JPA relationship across the module boundary).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID FK → `organizations` |
| `requester_id` | UUID FK → `users` |
| `datasource_id` | UUID FK → `datasources`, nullable since V113 — set for datasource requests |
| `connector_id` | UUID nullable, **bare UUID (no FK)** (AF-567, Flyway V113) — set for API-connector requests. No FK because `api_connectors` rows are hard-deleted (unlike soft-deleted datasources); the access-request history survives a connector's deletion rather than blocking it. `CHECK chk_access_grant_request_resource` enforces exactly one of `datasource_id` / `connector_id`, and that connector requests carry no `can_ddl`, no `pre_approve_queries`, and no schema/table scope, while datasource requests carry no `allowed_operations`. A partial index on `(connector_id) WHERE connector_id IS NOT NULL` backs connector-side lookups |
| `can_read` / `can_write` / `can_ddl` | BOOLEAN — requested capabilities. `CHECK (can_read OR can_write OR can_ddl)`. Connector requests use `can_read`/`can_write` only (`can_break_glass` is deliberately not self-requestable) |
| `allowed_schemas` / `allowed_tables` | TEXT[] nullable — optional scope (null = all); datasource requests only |
| `allowed_operations` | TEXT[] nullable (AF-567, Flyway V113) — optional operation allow-list mirroring `api_connector_user_permissions.allowed_operations` (null = all operations); connector requests only. Entries are validated against the connector's operation catalog at submission |
| `requested_duration` | TEXT — ISO-8601 period (e.g. `PT4H`, `P1D`); bounded by `accessflow.access.min-duration`/`max-duration` |
| `justification` | TEXT |
| `pre_approve_queries` | BOOLEAN NOT NULL DEFAULT false — opt-in query pre-approval (#582, Flyway V112): while the grant is `APPROVED` and unexpired, a query it covers (capability + table scope) is auto-approved by the workflow state machine instead of routing to human review. A partial index on `(requester_id, datasource_id) WHERE status = 'APPROVED' AND pre_approve_queries` backs the per-submission lookup |
| `status` | ENUM `access_grant_status`: `PENDING` \| `APPROVED` \| `REJECTED` \| `EXPIRED` \| `REVOKED` \| `CANCELLED` |
| `expires_at` | TIMESTAMPTZ nullable — set to `now + requested_duration` on grant |
| `granted_permission_id` | UUID nullable — id of the materialised `datasource_user_permissions` (datasource kind) or `api_connector_user_permissions` (connector kind, AF-567) row. Bare UUID (no FK; the permission is hard-deleted on revoke), mirroring the `ai_analysis_id` convention. A connector row keeps its id when a newer request or an admin grant reuses it, so this id alone does not mean that the row is still this request's. Since V169 the datasource-kind permission row carries the reverse link as a real FK (`datasource_user_permissions.access_grant_request_id`, #969) |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Status transitions: `PENDING → APPROVED` (final-stage approval, materialises the permission) `→ EXPIRED` (job) or `→ REVOKED` (admin early-revoke); `PENDING → REJECTED` (reviewer) or `→ CANCELLED` (requester). A partial index on `(expires_at) WHERE status = 'APPROVED'` backs the expiry scan.

---

## access_grant_decision

Per-stage reviewer decisions on an access request, mirroring `review_decisions` for the multi-stage approval chain (Flyway V57). Reuses the existing `decision` PG enum.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `access_grant_request_id` | FK → `access_grant_request` (`ON DELETE CASCADE`) |
| `reviewer_id` | UUID FK → `users` |
| `decision` | ENUM `decision`: `APPROVED` \| `REJECTED` \| `REQUESTED_CHANGES` (only APPROVED/REJECTED used) |
| `stage` | INTEGER — which stage of the resource's review plan (the datasource's plan, or the connector's `review_plan_id` for connector requests — AF-567) |
| `comment` | TEXT nullable |
| `decided_at` | TIMESTAMPTZ |

A unique index on `(access_grant_request_id, reviewer_id, stage)` enforces single-decision-per-stage and drives idempotent-replay handling, exactly as `review_decisions` does for query review.

---

## audit_log

Append-only tamper-evident log of every meaningful action in the system. **No query result data is stored here — metadata only.**

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID — references `organizations(id)` semantically; the SQL FK was dropped in V14 so audit history survives org deletion and the entity can live in the `audit` module without cross-module JPA joins |
| `actor_id` | UUID — references `users(id)` semantically; the SQL FK was dropped in V14. NULL for system-generated rows |
| `action` | VARCHAR(100) — e.g. `QUERY_SUBMITTED`, `QUERY_APPROVED`, `DATASOURCE_CREATED` |
| `resource_type` | VARCHAR(100) — e.g. `query_request`, `datasource`, `user` |
| `resource_id` | UUID |
| `metadata` | JSONB — context-specific details (no query result data). Since #874 also the **request provenance** an `audit.api.AuditMetadataContributor` adds on the request thread: on every API-key request `api_key_id` and `service_account` (boolean), plus `on_behalf_of_user_id` when the request named a human. Since #938, on **any** request that names a calling application (a named API key, or the `X-AccessFlow-Application` header — JWT sessions included), `application_name` and `application_name_source` (`api_key` \| `header`, lowercase) from `security.internal.ApplicationAuditMetadataContributor`; `audit_log` has no column for it, because `AuditChainHasher` canonicalises a fixed ten-field list. Explicit keys the caller placed on the entry always win on a collision (`trigger=` is never clobbered). Rows written off the request thread (after-commit listeners, scheduled jobs) get nothing from the contributor — the query-lifecycle rows carry `on_behalf_of_user_id` explicitly from the request row instead. A synchronous **null-actor** row written inside an agent's request (e.g. `SQL_REVIEW_BLOCKED`, `trigger=sql_review`) also carries these keys: they describe the request the system action ran in, never an actor claim. `jsonb` cannot hold U+0000 and an unpaired surrogate is no character, so in any value or member name the first is stored as U+FFFD and the second as `?`, which is what the JDBC driver writes for it in any column, and that is the text the row's hash covers. A single sign-on row whose `User-Agent` Spring Security's firewall refused carries `user_agent_refused: true` |
| `ip_address` | INET — the first `X-Forwarded-For` value when it is an IP address literal, else the connection's address; NULL for system rows and when neither is an address. Always written in the spelling PostgreSQL prints, which is the text the row's hash covers (see [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity)) |
| `user_agent` | TEXT — the request's `User-Agent`; NULL for system rows, and on a single sign-on whose header Spring Security's firewall refuses (`metadata.user_agent_refused` then says so). A U+0000 is stored as U+FFFD and an unpaired surrogate as `?` (see [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity)) |
| `created_at` | TIMESTAMPTZ |
| `previous_hash` | BYTEA — HMAC-SHA256 of the immediately preceding row in the same org's chain (NULL for the anchor row and for any row written before V26) |
| `current_hash` | BYTEA — HMAC-SHA256(key, canonical(row) ‖ previous_hash). NULL only for rows written before V26 (skipped by the verifier) |

The hash chain (added in V26) is per organization. Inserts are serialized by a Postgres advisory lock keyed on the org id so each row deterministically chains to the prior one. The verifier (`GET /admin/audit-log/verify`) walks the chain in `(created_at ASC, id ASC)` order and returns the first row whose recomputed `current_hash` or recorded `previous_hash` does not match. Rows persisted before V26 keep NULL hashes and are treated as "pre-chain" — the verifier skips them up to the first chained row.

### Audit Action Types

| Action | Trigger |
|--------|---------|
| `QUERY_SUBMITTED` | User submits a query |
| `QUERY_AI_ANALYZED` | AI analysis completes successfully |
| `QUERY_AI_FAILED` | AI analysis errors (model timeout, malformed JSON, etc.) — extension to the original catalog so the read API can filter without parsing metadata |
| `QUERY_REVIEW_REQUESTED` | Query enters pending review |
| `QUERY_APPROVED` | Reviewer approves |
| `QUERY_REJECTED` | Reviewer rejects |
| `QUERY_EXECUTED` | Proxy executes approved query. Metadata is enriched (AF-383) with `datasource_id`, `query_type`, `referenced_tables`, `distinct_table_count`, and `rows_returned` so the UBA behavioural baselines (`behavior_baseline`) are derivable from `audit_log` alone — no query result data. Also carries `applied_masking_policy_ids` / `applied_row_security_policy_ids` when policies fired, and `applied_row_limit_policy_ids` (#934) on a SELECT when the lowest matching per-table row-limit cap is at or below both the grant override and the datasource cap. |
| `QUERY_BREAK_GLASS_EXECUTED` | Proxy executes a break-glass / emergency-access query (AF-385), bypassing pre-approval. Prominently distinct from `QUERY_EXECUTED`; metadata carries `break_glass=true` plus the same UBA enrichment. Resource: `query_request`. |
| `BREAK_GLASS_REVIEWED` | An admin acknowledges (reconciles) a break-glass retro-review (AF-385). Resource: `break_glass_event`. Metadata: `query_request_id`, `datasource_id`, `submitted_by`. |
| `QUERY_FAILED` | Execution error. Metadata is enriched (AF-383) with `datasource_id` and `query_type` for UBA error-rate tracking. `outcome_unknown=true` means the change may have been applied: either the connection to the target was lost before it answered (`driver_error` holds the driver's message, when it gave one), or the run was interrupted (`trigger=stranded_execution`). |
| `QUERY_CANCELLED` | Submitter cancels. For a recurring series (#627) also written when a `QUERY_REVIEW` holder uses the kill-switch — metadata then carries `cancelled_by_reviewer=true`. |
| `QUERY_REVIEW_NUDGED` / `API_REQUEST_REVIEW_NUDGED` | The submitter reminded the reviewers of their own request (#1455). Resource: `query_request` / `api_request`. Actor = the submitter. Metadata: `trigger: "manual"`; the API row also carries `connector_id`, `path` and `operation_id` (when known). Scheduled reminders of these two kinds are not audited. |
| `RECURRING_SERIES_HALTED` | A recurring series (#627) was halted fail-closed by `RecurringQueryRunJob` — the submitter's permission disappeared/expired/lost coverage, the submitter went inactive, the SQL no longer re-parses, or the datasource was deactivated. Metadata: `reason`, `recurrence_rule`, `recurrence_until`, `datasource_id`. Resource: the parent `query_request` (which stays `APPROVED`). |
| `RECURRING_API_SERIES_HALTED` | A recurring API request (#979) was halted fail-closed by `RecurringApiRequestRunJob`. No actor. Metadata: `reason` (the stored `recurrence_halted_reason` code), `connector_id`, `recurrence_rule`, `recurrence_until`. Resource: the parent `api_request` (which stays `APPROVED`). |
| `DATASOURCE_CREATED` | Admin creates datasource |
| `DATASOURCE_UPDATED` | Admin updates datasource config |
| `DATASOURCE_SECRET_RESOLVED` | A datasource credential secret reference was resolved through its external store (AF-448). Metadata: `provider`, `reference` — never the secret value. Resource: `datasource`. System-initiated (`actorId=null`). |
| `DATASOURCE_SECRET_RESOLUTION_FAILED` | Resolving a datasource credential secret reference failed (store unreachable, secret/field missing, provider disabled). Metadata: `provider`, `reference`, `error`. Resource: `datasource`. |
| `PERMISSION_GRANTED` | Admin grants user access to datasource |
| `PERMISSION_REVOKED` | Admin revokes access |
| `USER_LOGIN` | Successful login |
| `USER_LOGIN_FAILED` | Failed login attempt |
| `USER_CREATED` | New user created |
| `USER_GROUP_CREATED` / `USER_GROUP_UPDATED` | Admin creates / updates a user group. Resource: `user_group`; metadata `name` and `default_for_new_users` (#1490). |
| `USER_GROUP_MEMBER_ADDED` | A user joined a group. Resource: `user_group`; metadata `user_id`. Null actor and `trigger=default_group` when a newly created person joined a default group (#1490). Not written for groups that came with an invitation: see `USER_INVITATION_ACCEPTED`. |
| `USER_INVITED` / `USER_INVITATION_ACCEPTED` | An invitation was sent / accepted. Metadata `group_ids` (#1491): the groups named in the invitation / the groups the new user joined through it. `USER_INVITED` also carries `bulk=true` when it came from a bulk invite (#1492). |
| `USER_INVITATION_RESENT` / `USER_INVITATION_REVOKED` | An invitation was sent again / revoked. Resource: `user_invitation`. Metadata `bulk=true` when it came from a bulk action (#1492), which writes one row per invitation it changed. |
| `USER_DEACTIVATED` | User account deactivated |
| `API_KEY_CREATED` | A service-account API key was provisioned (e.g. by the `bootstrap` reconciler for CI/IaC — AF-452). Metadata: `email`, `api_key_name`, `role`. The raw key is never logged. |
| `API_KEY_UPDATED` | A declared service-account API key was rotated in place. |
| `USER_PASSWORD_RESET_REQUESTED` | User submitted the public forgot-password form for a real LOCAL account. Metadata: `email`, `source: "self_service"`. |
| `USER_PASSWORD_RESET_COMPLETED` | User successfully set a new password via the reset link. Metadata: `source: "self_service"`. All refresh tokens for the user are revoked. |
| `AI_CONFIG_CREATED` | Admin creates a new `ai_config` row via `POST /admin/ai-configs`. Metadata: `name`, `provider`, `model`. |
| `AI_CONFIG_UPDATED` | Admin updates an `ai_config` row via `PUT /admin/ai-configs/{id}`. Metadata includes only the fields that changed (`old_provider`, `new_provider`, `old_model`, `new_model`, `old_name`, `new_name`, `api_key_changed`, `prompt_changed`). |
| `AI_CONFIG_DELETED` | Admin deletes an `ai_config` row via `DELETE /admin/ai-configs/{id}`. |
| `KNOWLEDGE_DOCUMENT_CREATED` | Admin adds a RAG knowledge document via `POST /admin/ai-configs/{id}/knowledge-documents`. Metadata: `ai_config_id`, `title`, `chunk_count`. |
| `KNOWLEDGE_DOCUMENT_DELETED` | Admin deletes a RAG knowledge document. Metadata: `ai_config_id`. |
| `ORGANIZATION_CREATED` | Emitted when an organization is provisioned — by the env-driven bootstrap reconciler (metadata `source: "BOOTSTRAP"`, `change_kind: "CREATE"`, `name`, `slug`), or by a platform admin via `POST /api/v1/platform/organizations` (AF-456). Audited against the target org. |
| `ORGANIZATION_UPDATED` | Platform admin updates an org's name / quotas via `PUT /api/v1/platform/organizations/{id}` (AF-456). Audited against the target org. |
| `ORGANIZATION_DISABLED` | Platform admin disables a tenant via `POST /api/v1/platform/organizations/{id}/disable` (AF-456). Audited against the target org. |
| `ORGANIZATION_ENABLED` | Platform admin re-enables a tenant via `POST /api/v1/platform/organizations/{id}/enable` (AF-456). Audited against the target org. |
| `NOTIFICATION_CHANNEL_CREATED` / `NOTIFICATION_CHANNEL_UPDATED` | Emitted by the bootstrap reconciler when it creates or updates a `notification_channels` row from `accessflow.bootstrap.notificationChannels[*]`. Metadata: `source: "BOOTSTRAP"`, `change_kind`, `name`, `channel_type`, optional `changed_fields`. |
| `NOTIFICATION_DELIVERY_EXHAUSTED` | Emitted by the notifications dispatcher after a webhook, PagerDuty, ServiceNow or Jira channel exhausts its retry budget (1 initial attempt + 3 scheduled retries at +30 s / +2 min / +10 min). Resource: `notification_channel`, `actor_id = NULL`. Metadata: `source: "DISPATCHER"`, `channel_id`, `channel_type`, `event_type`, `attempt_count`, optional `last_http_status`, optional `last_error` (truncated to 500 chars). Other channels (Slack/Discord/Teams/Telegram/Email) are not yet audited on exhaustion. |
| `OAUTH2_CONFIG_UPDATED` | Emitted by the bootstrap reconciler when it applies a per-provider OAuth2 config from `accessflow.bootstrap.oauth2[*]`. Metadata: `source: "BOOTSTRAP"`, `change_kind: "UPDATE"`, `provider`, `config_type: "oauth2"`, optional `changed_fields`. |
| `SAML_CONFIG_UPDATED` | Emitted by the bootstrap reconciler when it applies the SAML configuration from `accessflow.bootstrap.saml`. Metadata: `source: "BOOTSTRAP"`, `change_kind: "UPDATE"`, `config_type: "saml"`, optional `changed_fields`. |
| `ACCESS_SIMULATION_RUN` | An admin traced a hypothetical request through the live evaluators, or read who can reach a table (AF-859, AF-967). Always read-only. **The resource names the kind asked about**: `datasource` for `POST /admin/access-simulations` and `GET /admin/effective-access`, `api_connector` for `POST /admin/api-call-simulations`, `deployment_pipeline` for `POST /admin/deployment-simulations`. Metadata differs by endpoint — every trace records `simulated_user_id`, `ai_outcome`, `step_count` and optional `risk_level` / `resulting_status`; the deployment trace adds `environment_id`, `evaluated_at` and `releasable`; the reverse index records `table`, `capability` and `row_count` (total matching users, not the page size). **None carries the governed content** — not the SQL, not the API request path, headers or body: the kind's manage permission does not otherwise grant read access to it. |
| `EFFECTIVE_PERMISSION_VIEWED` | An admin read one user's effective access on one datasource through the effective-permission explorer (#946). Read-only, but it discloses masking and row-security configuration. Resource: `datasource`. Metadata: `target_user_id`. |
| `PRIVILEGED_ACCESS_REPORT_VIEWED` | An admin or auditor read the privileged-access report — who can reach data with no permission row (#968). Read-only. Resource: `organization`, `resource_id` = the caller's organization. Metadata: `row_count` (total matching identities, not the page size), plus `kind` and `user_id` when the read was filtered. Never carries an email or a role name. |
| `AUDIT_LOG_EXPORTED` | Admin called `GET /admin/audit-log/export.csv`. Resource: `audit_log`, no resource id. Metadata captures the export filter (`action`, `resource_type`, `actor_id`, `resource_id`, `from`, `to`, `filter_on_behalf_of_user_id` — never the `on_behalf_of_user_id` attribution key, #875 — and `filter_application_name`, never the `application_name` key, which names the application that made the export request itself, #938) and the row counts (`matched_rows`, `truncated`). |
| `SLACK_APP_CONFIG_UPDATED` / `SLACK_APP_CONFIG_DELETED` | Admin creates/updates (`PUT`) or deletes (`DELETE`) the org's `slack_app_config` row. Resource: `slack_app_config`. Metadata on update: `app_id`, `active`. |
| `ACCESS_REQUEST_SUBMITTED` | User submits a JIT access-grant request. Resource: `access_grant_request`. Metadata: `datasource_id`, `requested_duration`, `can_read`/`can_write`/`can_ddl`. |
| `ACCESS_REQUEST_APPROVED` / `ACCESS_REQUEST_REJECTED` | Reviewer approves/rejects an access request. Metadata: `resulting_status`, optional `comment`. |
| `ACCESS_REQUEST_CANCELLED` | Requester cancels their own pending access request. |
| `ACCESS_GRANT_EXPIRED` | `AccessGrantExpiryJob` revokes a grant past its `expires_at` (system-driven, `actor_id = NULL`). Metadata: `reason: "expiry"`, optional `granted_permission_id`. |
| `ACCESS_GRANT_REVOKED` | Admin early-revokes an active grant via `POST /admin/access-requests/{id}/revoke`. Metadata: optional `comment`. |
| `REVIEW_PLAN_CREATED` / `REVIEW_PLAN_UPDATED` / `REVIEW_PLAN_DELETED` | Admin creates / updates / deletes a review plan via the `/review-plans` CRUD endpoints. Bootstrap writes the first two as well (see below). Resource: `review_plan`. Metadata on create / update: `name`. When the object was created by applying a governance preset (#1435), the row also carries `source` = `governance_preset` and `preset` = the preset key. |
| `ROUTING_POLICY_CREATED` / `ROUTING_POLICY_UPDATED` / `ROUTING_POLICY_DELETED` | Admin creates / updates / deletes a routing policy via the `/admin/routing-policies` CRUD endpoints. Resource: `routing_policy`. Metadata on create / update: `name`, `action`. When the object was created by applying a governance preset (#1435), the row also carries `source` = `governance_preset` and `preset` = the preset key. |
| `ROUTING_POLICY_REORDERED` | Admin reorders the org's routing policies via `PUT /admin/routing-policies/reorder`. Resource: `routing_policy`. |
| `SQL_REVIEW_RULESET_CREATED` / `SQL_REVIEW_RULESET_UPDATED` / `SQL_REVIEW_RULESET_DELETED` | Admin creates / updates / deletes a SQL review ruleset via the `/admin/sql-review-rulesets` CRUD endpoints (#863). Resource: `sql_review_ruleset`. Metadata on create / update: `name`, `environment` (`DEFAULT` for the organization-wide default), `enabled`, `rule_count`. When the object was created by applying a governance preset (#1435), the row also carries `source` = `governance_preset` and `preset` = the preset key. The read-only `POST /sql-review/evaluate` writes no audit row. |
| `SQL_REVIEW_RULE_CREATED` / `SQL_REVIEW_RULE_UPDATED` / `SQL_REVIEW_RULE_DELETED` | Admin creates / updates / deletes a custom SQL review rule via the `/admin/sql-review-rules` CRUD endpoints (#1010). Resource: `sql_review_rule`. Metadata on create / update: `rule_id`, `name`, `category`, `default_severity`, `enabled`. The draft run `POST /admin/sql-review-rules/test` writes no audit row. |
| `SERVICE_ACCOUNT_CREATED` / `SERVICE_ACCOUNT_UPDATED` / `SERVICE_ACCOUNT_DEACTIVATED` | Admin creates / updates / deactivates a service account via `/admin/service-accounts` (#871). Resource: `service_account`, `resource_id` = the account's `users.id`. Metadata on create: `email`, `role`; on update: `fields` (the request fields that were present) and `cleared` (the UI-owned fields reset through `clear`) — never their values. Accounts reconciled from bootstrap YAML keep auditing as `API_KEY_CREATED` / `API_KEY_UPDATED` with `source = BOOTSTRAP`. |
| `SERVICE_ACCOUNT_DELEGATION_GRANTED` / `SERVICE_ACCOUNT_DELEGATION_REVOKED` | A human (`channel=self_service`, via `/me/service-account-delegations`) or an admin (`channel=admin`) let a service account act on a human's behalf, or revoked that grant (#874). Resource: `service_account`. Metadata: `delegation_id`, `principal_user_id`, `expires_at` (when set), `channel`. |
| `SERVICE_ACCOUNT_KEY_ISSUED` / `SERVICE_ACCOUNT_KEY_ROTATED` / `SERVICE_ACCOUNT_KEY_REVOKED` | Admin issues / rotates / revokes an API key on behalf of a service account (#871). Resource: `service_account`. Metadata: `api_key_id`, `name` (issue); `api_key_id`, `superseded_key_id`, `name`, `superseded_expires_at` (rotate — the old key's new expiry, i.e. the end of the grace window); `api_key_id` (revoke). The raw key is never logged. |
| `DECISION_HOOK_CREATED` / `DECISION_HOOK_UPDATED` / `DECISION_HOOK_DELETED` / `DECISION_HOOK_TESTED` | Admin creates / updates / deletes / sends a test request to an external decision hook via `/admin/decision-hooks` (#945). Resource: `decision_hook`. Metadata on create / update: `name`, `enabled`, `include_sql`, `datasource_id` (when bound), `endpoint_origin` (scheme, host and port — never the path or query), and on update `secret_rotated`; on test: `outcome` and `failure`. Never the secret or the endpoint URL. |
| `QUERY_DECISION_HOOK_EVALUATED` | The external decision hook was consulted for a query leaving `PENDING_AI` (#945) — one row per live consult, whatever it answered. System-attributed: `actor_id` is NULL. Resource: `query_request`. Metadata: `trigger: "decision_hook"`, `decision_hook_id`, `decision_hook_name`, `outcome`, `failure` (failures only), `requested_approvals`, `effective_min_approvals`, `reason`, `http_status`, `latency_ms`, `resulting_status`. A rejection or escalation additionally rides on the usual `QUERY_REJECTED` / `QUERY_REVIEW_REQUESTED` row with `source: "DECISION_HOOK"` and `decision_hook_id` in place of `routing_policy_id`. Simulations write none. |
| `SQL_REVIEW_BLOCKED` | A `BLOCK` SQL review finding suppressed an auto-approve path and forced the request to human review (#864). System-attributed: `actor_id` is NULL. Resource: `query_request` (written by `QueryReviewStateMachine` after the transition) or `request_group` (written by `GroupAiAnalysisListener`). Metadata: `trigger: "sql_review"`, `blocking_rule_ids` (distinct, sorted), `suppressed_paths` — one or more of `ROUTING_AUTO_APPROVE`, `GRANT_FAST_PATH`, `REVIEW_PLAN` for a query, `GROUP_REVIEW_PLAN` for a group — plus `matched_policy_id` when routing was the suppressed path and `blocking_item_ids` for a group. Written **only when the guard changed the outcome**: never for `WARN`, never on a routing `AUTO_REJECT` (the rejection stands), never on the AI-failed path or a plan that already required review (the findings are still on the detail), and never for break-glass, which records findings but is not gated. |
| `QUERY_BYTES_SCANNED_CAP_ENFORCED` | The bytes-scanned cap (#941) changed a query's outcome. System-attributed: `actor_id` is NULL. Resource: `query_request` — or `request_group` when a group member was refused at execution (metadata then carries `item_id`), or `datasource` when a table preview was refused (`stage: "sample"`, actor = the caller, metadata adds `table`). Metadata: `trigger: "bytes_scanned_cap"`, `stage` (`decision` — the query left `PENDING_AI` rejected, or an automatic approval was held for review; `execution` — refused just before running, the query is then `FAILED`), `limit`, `source` (`DATASOURCE` \| `GRANT`), `outcome`, and `estimated_bytes` when an estimate existed. Never written when the estimate was within the cap; a successful `QUERY_EXECUTED` row under a cap instead carries `bytes_scanned_cap`, `bytes_scanned_cap_source` and `bytes_scanned_estimate` |
| `QUERY_DATA_BUDGET_ENFORCED` | An exhausted data budget (#942) changed a query's outcome. System-attributed: `actor_id` is NULL. Resource: `query_request` — or `request_group` when a group member was refused at execution (metadata then carries `item_id`). Metadata: `trigger: "data_budget"`, `stage` (`decision` — the query left `PENDING_AI` rejected, or an automatic approval was held for review; `execution` — refused just before running, the query is then `FAILED`), `action` (`REJECT` \| `REQUIRE_REVIEW`), `data_budget_id`, `used_rows`, `used_bytes`, `window_minutes`, and `matched_policy_id` when a routing `AUTO_APPROVE` was suppressed. Never written when allowance remained; a successful `QUERY_EXECUTED` row under a budget instead carries `data_budget_rows_charged` and `data_budget_bytes_charged` |
| `MASKING_POLICY_CREATED` / `MASKING_POLICY_UPDATED` / `MASKING_POLICY_DELETED` | Admin creates / updates / deletes a masking policy via the `/datasources/{id}/masking-policies` CRUD endpoints. Resource: `masking_policy`. |
| `ROW_SECURITY_POLICY_CREATED` / `ROW_SECURITY_POLICY_UPDATED` / `ROW_SECURITY_POLICY_DELETED` | Admin creates / updates / deletes a row-security policy via the `/datasources/{id}/row-security-policies` CRUD endpoints (AF-380). Resource: `row_security_policy`. Applied row-security policy ids at execute time ride on `QUERY_EXECUTED` metadata (`applied_row_security_policy_ids`), not a separate action. |
| `ROW_LIMIT_POLICY_CREATED` / `ROW_LIMIT_POLICY_UPDATED` / `ROW_LIMIT_POLICY_DELETED` | Admin creates / updates / deletes a per-table row-limit policy via the `/datasources/{id}/row-limit-policies` CRUD endpoints (#934). Resource: `row_limit_policy`. Metadata carries `datasource_id`, `schema_name`, `table_name`, `max_rows`, `enabled`. The lowest-cap matching policies of a SELECT ride on `QUERY_EXECUTED` metadata (`applied_row_limit_policy_ids`) when their cap was the binding one. |
| `DATA_BUDGET_CREATED` / `DATA_BUDGET_UPDATED` / `DATA_BUDGET_DELETED` | Admin creates / updates / deletes a data budget via the `/datasources/{id}/data-budgets` CRUD endpoints (#942). Resource: `data_budget`. Metadata carries `datasource_id`, and on create/update `name`, `max_rows` / `max_bytes` (whichever is set), `window_minutes`, `breach_action`, `enabled`. |
| `DATA_CLASSIFICATION_TAG_ADDED` / `DATA_CLASSIFICATION_TAG_REMOVED` | Admin tags / untags a datasource table or column via the `/datasources/{id}/classification-tags` endpoints (AF-447). Resource: `data_classification_tag`. Metadata records the table, column, classification, and (on add) whether masking was auto-applied. |
| `RETENTION_POLICY_CREATED` / `RETENTION_POLICY_UPDATED` / `RETENTION_POLICY_DELETED` | Admin creates / updates / deletes a retention policy via the `/lifecycle/policies` endpoints (AF-499). Resource: `retention_policy`. Metadata on create and update: `name`, `datasourceId`, `action`, `enabled`; none on delete. |
| `RETENTION_POLICY_EXECUTED` | `RetentionPolicyExecutionJob` executed a staged retention run (AF-519) and it ended `COMPLETED`. System-attributed (`actor_id` NULL). Resource: `retention_policy`. Metadata: `affected_rows`, `table`, `method`, `action` (`HARD_DELETE` / `SOFT_DELETE` / `PSEUDONYMIZE`). A `PSEUDONYMIZE` run writes nothing to the database — pseudonymization is applied when rows are read — so its row has `affected_rows` 0 and `method` `PSEUDONYMIZE(read-time)`. `method` is the label of that action; in a row written before the run took its action from the stored policy it is the label the run was staged with, so it disagrees with `action` for a policy edited in between. A row written before the staged-run check existed can be a run executed for a policy that had been switched off — for a `SOFT_DELETE` policy a physical delete recorded as `SOFT_DELETE`; see [docs/05-backend.md → A staged retention run and its policy](05-backend.md#staged-retention-run). |
| `RETENTION_POLICY_FAILED` | A staged retention run ended `FAILED`. System-attributed (`actor_id` NULL). Resource: `retention_policy` — the policy the run was staged for, also when that policy has since been deleted. Metadata: `reason` — `policy_missing` (the policy was deleted after the run was staged), `policy_disabled` (it was switched off after the run was staged; in both cases the run sent nothing to the database) or `execution_failed` (the action was refused or failed; the row does not say whether a statement reached the database) — plus `run_id` (the `lifecycle_runs` row), `action` and, when the policy still exists and names a table, `table`. Never an error's text, which can quote row values, and no `affected_rows`. Until this action existed a failed run left no audit row — see [docs/05-backend.md → The audit row of a retention run](05-backend.md#retention-run-audit-row). |
| `DISCOVERY_SCAN_COMPLETED` | A sensitive-data discovery scan finished (AF-623) — scheduled (`actor_id` NULL) or on-demand (the triggering admin). Resource: `datasource`. Metadata: tables scanned/skipped/failed, findings created/refreshed/revived/aged/expired, `expiredAuditTruncated`, AI suggestions, duration, `partial` flag, and the error summary when the scan failed. |
| `DISCOVERY_FINDING_CONFIRMED` / `DISCOVERY_FINDING_DISMISSED` | Admin confirms (tag applied via the AF-447 service, masking derived) or dismisses (permanently suppressed) a discovery finding via `/datasources/{id}/discovery/findings/bulk-decision`. Resource: `discovery_finding`. Metadata: table, column, classification, detector, confidence, and `tagConflict` when the tag already existed. |
| `DISCOVERY_FINDING_EXPIRED` | A scan retired a `PENDING` finding as `STALE` after the configured number of consecutive scans sampled its table without re-proposing the column (AF-659). System-attributed (`actor_id` NULL). Resource: `discovery_finding`. Metadata: `datasourceId`, table, column, classification, detector, `missedScanCount`. Capped at 100 rows per scan — the scan row's `expiredAuditTruncated` flags a longer sweep. |
| `DATA_ERASURE_COMPLETED` | `ErasureExecutionJob` ran an approved right-to-erasure request (AF-499): at least one table was in scope and no delete failed. System-attributed (`actor_id` NULL). Resource: `deletion_request`. Metadata: `affected_rows`, `tables` (the tables whose delete ran), `method`, `subject_identifier`, and `change_ledger_entries` or `change_ledger_check_failed` when they apply (#1680: recorded table name → number of data change ledger entries that still hold values for it, which the run does not remove; or `true` when they could not be counted). On a soft-delete table rows are marked, not removed. A row with an empty `tables` predates `DATA_ERASURE_FAILED`: that run had no table to act on and deleted nothing — see [docs/05-backend.md](05-backend.md) → "The audit row of an erasure run". |
| `DATA_ERASURE_FAILED` | An approved right-to-erasure request ended `FAILED`. System-attributed (`actor_id` NULL). Resource: `deletion_request`. Metadata: `reason` — `delete_failed` (at least one delete failed) or `no_table_in_scope` (the request had no table to act on, so no statement was sent); `affected_rows` (rows of the erased tables only); `tables` (only the tables whose delete ran — empty when none did); `failed_tables` (with `delete_failed`: the tables whose delete failed, not confirmed erased); `method`; `subject_identifier`; `change_ledger_entries` / `change_ledger_check_failed` as above. A delete that ran is not undone. Until this action existed both kinds of run were written as `DATA_ERASURE_COMPLETED`; those rows stay as written — see [docs/05-backend.md](05-backend.md) → "The audit row of an erasure run". |
| `COMPLIANCE_REPORT_EXPORTED` | AUDITOR/ADMIN exported a signed compliance report via `GET /admin/compliance/reports/export` (AF-459). Resource: `compliance_report`, no resource id. Metadata captures `report_type`, `format`, `period_from`, `period_to`, optional `datasource_id`, `row_count`, `truncated`, and the export's `content_sha256` + `signature` + `signature_algorithm` — chaining the export's hash into the tamper-evident log. |
| `EXPORT_POLICY_CREATED` / `EXPORT_POLICY_UPDATED` / `EXPORT_POLICY_DELETED` | Admin creates / updates / deletes a result-export policy via the `/datasources/{id}/export-policies` CRUD endpoints (#626). Resource: `export_policy`. |
| `RESULT_EXPORTED` | A query's persisted result set left AccessFlow — via `GET /queries/{id}/results/export` (`metadata.trigger = "endpoint"`, actor = the exporter) or as the results-CSV attachment on a recurring-execution email (`metadata.trigger = "email_attachment"`, actor = the recipient). Resource: `query_request`. Metadata captures `format`, `row_count`, `truncated`, `watermarked`, `policy_ids`, `classifications_present`, and for endpoint exports the `content_sha256` + `signature_algorithm` chaining the signed bytes into the tamper-evident log. Written fail-hard on the endpoint path (no audit row ⇒ no download). |
| `QUERY_COMMENT_ADDED` / `QUERY_COMMENT_REPLIED` / `QUERY_COMMENT_RESOLVED` / `QUERY_COMMENT_REOPENED` | A collaborator opens / replies to / resolves / reopens an inline comment thread on a query in review (AF-441). Resource: `query_comment` (resource id = the comment id). Metadata: `query_id`, `comment_id`. |
| `REQUEST_GROUP_SUBMITTED` / `REQUEST_GROUP_APPROVED` / `REQUEST_GROUP_REJECTED` / `REQUEST_GROUP_EXECUTED` / `REQUEST_GROUP_PARTIALLY_EXECUTED` / `REQUEST_GROUP_FAILED` / `REQUEST_GROUP_TIMED_OUT` / `REQUEST_GROUP_CANCELLED` | A grouped request (AF-501) is submitted / approved / rejected / fully executed / stopped mid-sequence / failed / timed out / cancelled. Resource: `request_group` (resource id = the group id). Recorded alongside each member's own query/API audit row, so the group **and** each step are independently auditable. The row of a member whose connection to the target was lost before it answered carries `outcome_unknown=true`: its change may have been applied. |
| `AUDIT_SINK_CREATED` / `AUDIT_SINK_UPDATED` / `AUDIT_SINK_DELETED` | Admin creates / updates / deletes an external audit sink via the `/admin/audit-sinks` CRUD endpoints (#628). Resource: `audit_sink`. Written best-effort; metadata carries the sink name + type, never secrets. Deliveries themselves are deliberately **not** audited per batch — that would feed back into the stream being drained. |
| `DEPLOYMENT_BREAK_GLASS_EXECUTED` | A break-glass deployment is force-approved (`PENDING_AI → APPROVED`, #692). Resource: `deployment_request`. Metadata: `pipeline_id`, `environment`, `version`, and the bypassed freeze window (`bypassed_freeze_window_id`, `bypassed_freeze_behavior`) when one was active. |
| `DEPLOYMENT_EXECUTED` | The pipeline confirms it proceeded once the gate answered releasable (`APPROVED → EXECUTED`, #693). Resource: `deployment_request`. Metadata: `trigger: "pipeline"`, `pipeline_id`, `environment`, `version`; on a `change_ticket_required` environment also `change_ticket_required: true` and either `change_ticket_key` (the approved ticket's external key) or, for a break-glass request, `change_ticket_bypassed: "break_glass"` (#993); `linked_queries_executed` (count) when the confirmation ran its linked query requests (#1032). |
| `DEPLOYMENT_LINKED_QUERY_FAILED` | A confirm-execution with `execute_linked_queries` stopped at a linked query that did not execute, and the request moved `APPROVED → FAILED` (#1032). Resource: `deployment_request`. Null actor; metadata `trigger: "linked_query"`, `query_request_id`, `sequence_order`, `query_status` (absent when no status could be read), `pipeline_id`, `version`. Later links are untouched and nothing is rolled back. |
| `DEPLOYMENT_OUTCOME_REPORTED` | The pipeline reports the post-execution outcome (#693). Resource: `deployment_request`. Metadata: `outcome`, `trigger: "pipeline"`, and `rollback_review_opened: true` when a `ROLLED_BACK` outcome opened a follow-up review. |
| `DEPLOYMENT_ROLLBACK_REVIEWED` | A reviewer acknowledges a rollback follow-up review (#693). Resource: `deployment_rollback_review`. Metadata: `deployment_request_id`, `pipeline_id`, `submitted_by`. |
| `DEPLOYMENT_SUBMITTED` | A governed deployment is triggered (#695). Resource: `deployment_request`. Actor = the submitter, `ip_address` = the trigger's caller IP. Metadata: `pipeline_id`, `environment`, `version`. Written for every non-replay, non-break-glass submission — including ones a freeze window rejects a moment later. |
| `DEPLOYMENT_APPROVED` / `DEPLOYMENT_REJECTED` | A deployment decision lands (#695). Reviewer verdicts are written at the controller with the caller's IP + user-agent, one row per decision (before quorum, mirroring apigov). System decisions carry a **null actor** and a `trigger` naming the mechanism: `routing` (+ `policy_id`), `freeze` (+ `freeze_window_id`), `ticket` (+ `ticket_system`, `external_key`, `channel_id`, `actor` — a synced ServiceNow / Jira change ticket decided it, #992), or `environment_policy` (approved because the environment needs no review). Resource: `deployment_request`. |
| `DEPLOYMENT_TIMED_OUT` | The review timeout auto-rejected a deployment past its window (#695, via `DeploymentTimeoutJob`). Resource: `deployment_request`. Null actor; metadata `trigger: "timeout"`, `pipeline_id`, `version`. |
| `DEPLOYMENT_REVIEW_ESCALATED` / `DEPLOYMENT_REVIEW_NUDGED` | `DeploymentReviewEscalationJob` escalated a deployment review idle past its plan's `escalation_after_hours`, or re-nudged its undecided reviewers on `nudge_interval_hours` (#985). Resource: `deployment_request`. Null actor; metadata `trigger: "escalation"` / `"nudge"`, `pipeline_id`. Notify-only — written once per stamp of `escalated_at` / `last_nudged_at`. A nudge the submitter sent by hand (#1455) is the exception to the null actor: actor = the submitter, `trigger: "manual"`, with IP and user agent. |
| `DEPLOYMENT_VERIFICATION_FAILED` | A post-deployment verification breached and the request flipped `EXECUTED → FAILED` (#1026, via `DeploymentVerificationJob` → `DeploymentRequestStateService.markVerificationFailed`). Resource: `deployment_request`. Null actor; metadata `trigger: "verification"`, `pipeline_id`, `version`, `check` (absent when the verification config snapshot was unreadable), `detail`. A breach caused by a pipeline-pushed sample (#1331, `DefaultDeploymentVerificationSampleService`) writes the same action with `trigger: "pipeline_sample"`, `check: "pipeline"` and the **pushing caller as the actor** (with their IP). Nothing is rolled back. |
| `DEPLOYMENT_CANCELLED` | The submitter cancelled a pending or scheduled-approved deployment (#695). Resource: `deployment_request`. Written at the controller with IP + user-agent, only after the service accepted the cancel. |
| `HELP_AGENT_CONFIG_UPDATED` | An admin saved the in-app help agent's settings (#901). Resource: `help_agent_config`. Metadata carries only what changed: `enabled`, `ai_config_bound` (plus `ai_config_id` when it is bound — audit metadata rejects null values, so an unbind reads as the flag going false), `retrieval_enabled`, `retention_days`, `send_user_context`. |
| `SCHEMA_CHANGE_PROMOTION_SUBMITTED` | A schema change set was promoted to an environment (#880). Resource: `schema_change_promotion`. Actor = the promoter, with the request's IP + user-agent. Metadata: `change_set_id`, `environment_id`, `environment_name`, `datasource_id`, `request_group_id`, `statement_count`, `statements_checksum`. Written only after every gate check passed and the row was persisted. |
| `SCHEMA_CHANGE_PROMOTION_APPROVED` | The promotion's request group was approved (#882). Resource: `schema_change_promotion`. **Null actor** — the reviewers' own decisions are on the group's review trail; this row records that the environment's review was satisfied. Metadata as for `_APPLIED` below (`trigger: "request_group"`, `group_status: "APPROVED"`). |
| `SCHEMA_CHANGE_PROMOTION_APPLIED` / `_PARTIALLY_APPLIED` / `_FAILED` | The promotion's request group finished (#880). The intermediate `IN_REVIEW` projection writes no row — the group carries its own review trail. Resource: `schema_change_promotion`. **Null actor** — projected from the group by an event listener. Metadata: `trigger: "request_group"`, `request_group_id`, `group_status`, `change_set_id`, `environment_id`, plus `error_message` on the two failure outcomes. `_PARTIALLY_APPLIED` means earlier statements landed and a later one failed: there is no rollback. |
| `SCHEMA_CHANGE_PROMOTION_CANCELLED` | A promotion ended without applying (#880). Resource: `schema_change_promotion`. Written on **two** paths. (a) The cancel endpoint: actor = the caller, metadata `request_group_id` and `cancelled_on_behalf_of_submitter: true`, because the group's own cancel is submitter-only and is therefore invoked as the promoter. (b) The status projection, when the request group was **rejected or timed out** — those map onto the same `CANCELLED` promotion status: null actor, `trigger: "request_group"`, and `group_status` (`REJECTED` / `TIMED_OUT` / `CANCELLED`) naming which. A consumer that filters this action on a non-null actor silently drops every rejection and timeout. |
| `SCHEMA_DRIFT_SCAN_COMPLETED` | One drift scan of one environment finished, whatever its outcome (#881). Resource: `schema_drift_scan`. **Null actor** + `trigger: "schedule"` for `SchemaDriftJob`; the requesting user + `trigger: "manual"` for *Scan now*. Metadata: `environment_id`, `pipeline_id`, `datasource_id`, `baseline`, `applicable`, `partial`, `findings_count`, `new_findings_count` (#882 — the findings this scan opened, which is what `SCHEMA_DRIFT_DETECTED` notifies on), `duration_ms`, and `reason` when the scan recorded one (the same code as its `error_message`). |
| `SCHEMA_DRIFT_FINDING_ACKNOWLEDGED` | An admin accepted a drift finding (#881). Resource: `schema_drift_finding`. Actor = the caller. Metadata: `environment_id`, `object_path`, `finding_kind`, `previous_status` (`ACKNOWLEDGED` when the call was an idempotent repeat). A later scan that sees different values reopens the finding without writing a row of its own. |
| `SCHEMA_CHANGE_SET_CREATED` / `_UPDATED` / `_STATEMENTS_REPLACED` / `_DELETED` | Change-set authoring (#882). Resource: `schema_change_set`. Actor = the caller. Metadata: `pipeline_id`, `name`; `_CREATED` and `_STATEMENTS_REPLACED` add `statement_count` (and `statements_checksum` when the set has statements); `_UPDATED` adds `changed_fields` and the resulting `status`, and is written only when a field actually changed. `_DELETED` is written after the delete is flushed, so a refused delete leaves no row. |
| `SCHEMA_DRIFT_CONFIG_UPDATED` | A pipeline's drift configuration was created or replaced (#881). Resource: `schema_drift_config`. Actor = the caller. Metadata: `pipeline_id`, `enabled`, `baseline`, `scan_interval_hours`, plus `baseline_environment_id` when one is designated. |
| `NETWORK_ZONE_SETTINGS_UPDATED` | An organization's network-zone settings were replaced (#1423). Resource: `network_zone_settings` (resource id = the organization id). Actor = the caller. Metadata: `before` and `after`, each the whole configuration — `enabled`, `restrict_admins`, `trusted_proxies`, `zones` (`name`, `cidrs`, `environments`) and `unmatched_environments`. |
| `NETWORK_ZONE_SETTINGS_UPDATE_REVERTED` | A network-zone settings save was rolled back after its `NETWORK_ZONE_SETTINGS_UPDATED` row had been written (#1541). The audit log commits on its own connection, so this row answers the earlier one. After a connection lost during `COMMIT` the save may have taken effect all the same: see [07-security.md → Network zones](07-security.md#network-zones-1423). Resource: `network_zone_settings` (resource id = the organization id). Actor = the caller. Metadata: `attempted` — the configuration of the failed save, in the same shape as `after`. |
| `CHANGE_LEDGER_SETTINGS_UPDATED` | A datasource's data change ledger settings were replaced (#1656). Resource: `datasource`. Actor = the caller. Metadata: `before` and `after`, each `enabled`, `max_rows`, `retention_days` and `reject_unrecordable`. |
| `CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED` | A change ledger settings save was rolled back after its `CHANGE_LEDGER_SETTINGS_UPDATED` row had been written (#1679). The audit log commits on its own connection, so this row answers the earlier one. After a connection lost during `COMMIT` the save may have taken effect all the same: see [07-security.md → Data change ledger](07-security.md#data-change-ledger-1656). Resource: `datasource`. Actor = the caller. Metadata: `attempted` — the settings of the failed save, in the same shape as `after`. |
| `DATA_CHANGE_VALUES_PURGED` | Recorded row values were deleted before their retention ended (#1680). Resource: `datasource`. Actor = the caller. Metadata: `filter` (only what was given: `tables`, `from`, `to`, `query_request_id`; empty means the whole datasource), `tables` (the recorded names that lost values), `entries`, `rows` and `reason`; never the values. A purge that matches nothing writes no row. |
| `DATA_CHANGE_VALUES_PURGE_REVERTED` | A purge was rolled back after its `DATA_CHANGE_VALUES_PURGED` row had been written (#1680), so the values are normally still there. After a connection lost during `COMMIT` they may be gone all the same: see [07-security.md → Data change ledger](07-security.md#data-change-ledger-1656). Same resource, actor and metadata as the earlier row. |
| `DATA_CHANGE_VALUES_READ` | Someone other than its submitter read a page of the row values the data change ledger recorded for a query (#1656). Resource: `query_request`. Actor = the reader. Metadata: `entry_id`, `datasource_id`, `table`, `page` and `rows`; never the values. If the row cannot be written, the read fails and returns no values. |
| `DEPLOYMENT_BREAK_GLASS_REVIEWED` | An admin acknowledged a **deployment** break-glass retro-review on the shared AF-385 worklist (#695 — previously these landed as the generic `BREAK_GLASS_REVIEWED`). Resource: `break_glass_event`. Metadata: `deployment_request_id`, `pipeline_id`, `submitted_by`. The same change routes API-target acknowledgments to `API_BREAK_GLASS_REVIEWED` (their audit row was previously lost to a swallowed NPE). |

Automated routing decisions reuse the existing `QUERY_APPROVED` / `QUERY_REJECTED` actions rather than introducing new ones: a policy `AUTO_APPROVE` / `AUTO_REJECT` writes the matching action with metadata `{ auto_approved: true | auto_rejected: true, source: "ROUTING_POLICY", routing_policy_id, reason }`, so external audit consumers distinguish a routing-driven decision from a human one by the `source` field.

Bootstrap reuses the existing `*_CREATED` / `*_UPDATED` actions for `DATASOURCE`, `AI_CONFIG`, `REVIEW_PLAN`, `USER`, and `SYSTEM_SMTP_UPDATED` — `metadata.source = "BOOTSTRAP"` plus `metadata.change_kind` is what distinguishes a bootstrap-driven write from an admin-UI-driven one. See [docs/05-backend.md → "Bootstrap audit semantics"](05-backend.md#bootstrap-audit-semantics).

### Audit Resource Types

`resource_type` is the snake_case form of one of the values in `AuditResourceType`: `query_request`, `decision_hook`, `datasource`, `user`, `api_key`, `permission`, `review_plan`, `review_delegation`, `notification_channel`, `ai_config`, `knowledge_document`, `custom_jdbc_driver`, `system_smtp`, `user_invitation`, `organization`, `oauth2_config`, `saml_config`, `langfuse_config`, `help_agent_config`, `audit_log`, `user_group`, `role`, `datasource_reviewer`, `query_template`, `slack_app_config`, `access_grant_request`, `masking_policy`, `routing_policy`, `sql_review_ruleset`, `sql_review_rule`, `service_account`, `row_security_policy`, `row_limit_policy`, `data_budget`, `connector`, `query_comment`, `data_classification_tag`, `compliance_report`, `behavior_anomaly`, `break_glass_event`, `dashboard_summary`, `attestation_campaign`, `attestation_item`, `grant_usage_summary`, `api_connector`, `api_routing_policy`, `api_request`, `api_call_template`, `retention_policy`, `deletion_request`, `request_group`, `query_ticket`, `deployment_ticket`, `discovery_finding`, `scim_config`, `scim_token`, `export_policy`, `audit_sink`, `deployment_pipeline`, `deployment_request`, `deployment_rollback_review`, `schema_change_promotion`, `schema_drift_scan`, `schema_drift_finding`, `schema_drift_config`, `network_zone_settings`.

SCIM-driven mutations (#621) audit as `SCIM_USER_PROVISIONED` / `SCIM_USER_UPDATED` / `SCIM_USER_DEACTIVATED` / `SCIM_GROUP_SYNCED` / `SCIM_GROUP_DELETED` with `actor_id = NULL` (the actor is the IdP's provisioning engine) and `metadata.scim_token_id` / `metadata.scim_token_name` carrying the token identity; admin-side changes audit as `SCIM_CONFIG_UPDATED` / `SCIM_TOKEN_CREATED` / `SCIM_TOKEN_REVOKED` with the caller as actor.

---

## audit_sinks

Admin-configurable external audit sinks (#628, Flyway V147) — SIEM / WORM destinations the `audit` module streams `audit_log` rows to. Owned by the `audit` module; `organization_id` is a bare UUID with no SQL FK (the V14 audit-module convention): the drain job writes cursor/health from a background thread, and an FK's referential-integrity check on `organizations` could deadlock against operations holding an exclusive lock on that table. Orgs are disabled, not deleted, so orphan cleanup is not a real flow.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID — references `organizations(id)` semantically; no SQL FK (see above) |
| `name` | VARCHAR(255) — human label; `UNIQUE (organization_id, name)` (`uq_audit_sinks_org_name`) |
| `type` | ENUM `audit_sink_type`: `SPLUNK_HEC` \| `SYSLOG_CEF` \| `HTTPS_BATCH` \| `S3_OBJECT_LOCK` |
| `config` | JSONB NOT NULL DEFAULT `{}` — type-specific config; sensitive keys (`token`, `secret`, `secret_access_key`) AES-256-GCM encrypted before persistence and masked on read |
| `enabled` | BOOLEAN NOT NULL DEFAULT true |
| `cursor_created_at` | TIMESTAMPTZ NOT NULL DEFAULT `'epoch'` — keyset cursor half 1: `created_at` of the last delivered audit row |
| `cursor_id` | UUID NOT NULL DEFAULT `'00000000-0000-0000-0000-000000000000'` — keyset cursor half 2: id tie-breaker, because `created_at` is not unique (same rationale as [`grant_usage_watermark`](#grant_usage_watermark)) |
| `consecutive_failures` | INT NOT NULL DEFAULT 0 |
| `next_attempt_at` | TIMESTAMPTZ nullable — backoff gate; null = due now |
| `last_success_at` | TIMESTAMPTZ nullable |
| `last_error` | VARCHAR(500) nullable — last delivery error, truncated |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP |

Index on `(organization_id)` (`idx_audit_sinks_org`). The durable `(cursor_created_at, cursor_id)` keyset cursor advances only after a successful delivery (at-least-once — receivers dedupe on the immutable event `id`) and its range read rides the existing `idx_audit_log_org_created_id` (V26), which matters because `audit_log` has been owned by the dedicated audit role since V38 and no new index can be added by an application-role migration. V148 seeds the `AUDIT_SINK_MANAGE` permission for the `ADMIN` system role (same `VARCHAR`-catalog convention as V146).

---

## bootstrap_state

Per-resource fingerprint cache used by the env-driven `bootstrap` reconciler to detect "no change" between the new spec and the previously persisted state, so a restart with unchanged env vars writes zero new rows to `audit_log`. Added in V41 ([AF-196](https://github.com/bablsoft/accessflow/issues/196)).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID — references `organizations(id)` semantically; no SQL FK so the row survives org deletion (matches the audit-module convention from V14) |
| `resource_type` | VARCHAR(100) — one of the `BootstrapResourceType` enum names: `ORGANIZATION`, `ADMIN_USER`, `SERVICE_ACCOUNT`, `NOTIFICATION_CHANNEL`, `AI_CONFIG`, `REVIEW_PLAN`, `DATASOURCE`, `SAML_CONFIG`, `OAUTH2_CONFIG`, `SYSTEM_SMTP`. (`SERVICE_ACCOUNT` rows key on the service-account user UUID.) |
| `resource_id` | UUID — entity UUID for normal resources, the organization UUID for singleton-per-org configs (SAML, SystemSmtp), or a deterministic UUID derived via `UUID.nameUUIDFromBytes("OAUTH2:" + provider)` for OAuth2-per-provider rows |
| `spec_fingerprint` | VARCHAR(64) — lowercase hex SHA-256 of the canonical-sorted JSON of the spec |
| `updated_at` | TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP |

Unique constraint on `(organization_id, resource_type, resource_id)` (`uq_bootstrap_state_key`) so each resource is tracked once per org.

---

## notification_channels

Stores notification channel configurations (email, Slack, webhook, Discord, Telegram, Microsoft Teams, PagerDuty, ServiceNow, Jira).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `channel_type` | ENUM: `EMAIL` \| `SLACK` \| `WEBHOOK` \| `DISCORD` \| `TELEGRAM` \| `MS_TEAMS` \| `PAGERDUTY` \| `SERVICENOW` \| `JIRA` |
| `name` | VARCHAR(255) — human label |
| `config` | JSONB — channel-specific config (sensitive fields AES-encrypted) |
| `is_active` | BOOLEAN DEFAULT true |
| `created_at` | TIMESTAMPTZ |

Sensitive `config` fields encrypted with AES-256-GCM and masked on read:

- `EMAIL` → `smtp_password` → `smtp_password_encrypted`
- `WEBHOOK` → `secret` → `secret_encrypted`
- `TELEGRAM` → `bot_token` → `bot_token_encrypted`
- `PAGERDUTY` → `routing_key` → `routing_key_encrypted`
- `SERVICENOW` → `password` → `password_encrypted`; `webhook_secret` → `webhook_secret_encrypted`
- `JIRA` → `api_token` → `api_token_encrypted`; `webhook_secret` → `webhook_secret_encrypted`

---

## query_tickets

> See also [`deployment_tickets`](#deployment_tickets) — the deployment change-ticket sibling (#990), owned by `deploygov` rather than core, with one ticket per deployment per channel and a persisted `decision`.

Tickets auto-created in an external ticketing system (ServiceNow incident / Jira issue, AF-453) for workflow events on a query, plus the state last synced back by the signed inbound webhook. Owned by the core module so both notifications (writer) and workflow (query-detail reader) can reach it without a module cycle.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `query_request_id` | FK → `query_requests` ON DELETE CASCADE |
| `channel_id` | FK → `notification_channels` ON DELETE CASCADE |
| `ticket_system` | VARCHAR(20) — `SERVICENOW` \| `JIRA` (channel-type name, plain text — the enum lives in the notifications module) |
| `trigger_event` | VARCHAR(40) — the `NotificationEventType` that opened the ticket (`QUERY_REJECTED` \| `REVIEW_TIMEOUT` \| `QUERY_ESCALATED`) |
| `external_id` | VARCHAR(255) — ServiceNow sys_id / Jira issue id |
| `external_key` | VARCHAR(255) — human-readable key (`INC0010023` / `SEC-42`) |
| `url` | TEXT nullable — deep link into the ticketing system |
| `status` | VARCHAR(100) — external status label, updated by the inbound webhook |
| `resolution` | VARCHAR(100) nullable |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Constraints: `UNIQUE (channel_id, query_request_id, trigger_event)` (create-once dedupe) and `UNIQUE (channel_id, external_id)` (unambiguous inbound resolution); index on `query_request_id` for the detail page.

---

## slack_app_config

Per-organization Slack **app** configuration (AF-362). Distinct from a one-way `SLACK` row in `notification_channels`: when present and active, review-request messages are sent via the bot token (`chat.postMessage`) and carry interactive **Approve** / **Reject** buttons. One row per organization (UNIQUE on `organization_id`).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations`, UNIQUE — one Slack app per org |
| `app_id` | VARCHAR(64) NOT NULL, UNIQUE — Slack `api_app_id`; routes inbound callbacks back to this org |
| `bot_token_encrypted` | TEXT NOT NULL — AES-256-GCM via `CredentialEncryptionService`, `@JsonIgnore` |
| `signing_secret_encrypted` | TEXT NOT NULL — AES-256-GCM, `@JsonIgnore`; verifies the `X-Slack-Signature` HMAC |
| `default_channel_id` | VARCHAR(64) NOT NULL — channel for outbound messages when a `SLACK` channel has no override |
| `active` | BOOLEAN NOT NULL DEFAULT TRUE |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |

The admin API returns only `has_bot_token` / `has_signing_secret` booleans — never the secrets. On update, omitting a secret (or sending the `********` placeholder) keeps the existing ciphertext.

---

## user_slack_mapping

Maps an AccessFlow user to a Slack workspace user id (AF-362), populated by the `/accessflow link <code>` slash-command flow. Inbound Approve/Reject callbacks resolve the Slack user back to the AccessFlow user here, then run the decision through the same `ReviewService` guards as the REST API. A [personal Slack direct message](08-notifications.md#personal-direct-messages) (#1486) is sent to `slack_user_id`, so deleting the row stops those messages.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `user_id` | FK → `users`, UNIQUE — one Slack identity per user |
| `slack_user_id` | VARCHAR(64) NOT NULL — UNIQUE per `(organization_id, slack_user_id)` |
| `created_at` | TIMESTAMPTZ DEFAULT now() |

One-time link codes are not stored here — they live in Redis (`slack:link:<code>`, single-use, TTL `accessflow.notifications.slack.link-code-ttl`).

---

## system_smtp_config

Per-organization global SMTP configuration. Drives user-invitation emails and acts as the fallback EMAIL channel when an organization has no active EMAIL row in `notification_channels`. One row per organization (enforced by UNIQUE on `organization_id`).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE, UNIQUE |
| `host` | VARCHAR(255) NOT NULL |
| `port` | INTEGER NOT NULL |
| `username` | VARCHAR(255), nullable — for anonymous-bind SMTP servers |
| `password_encrypted` | TEXT, nullable — AES-256-GCM via `CredentialEncryptionService` |
| `tls` | BOOLEAN NOT NULL DEFAULT TRUE — STARTTLS toggle |
| `from_address` | VARCHAR(255) NOT NULL |
| `from_name` | VARCHAR(255), nullable — display name attached to the From header |
| `created_at` | TIMESTAMPTZ DEFAULT now() |
| `updated_at` | TIMESTAMPTZ DEFAULT now() |

`password_encrypted` is `@JsonIgnore`-equivalent on the response side: the admin API returns `"********"` as the `smtp_password` field when a password is set, and accepts the same masked placeholder on update (PUT) to mean "keep existing".

---

## user_invitations

Single-use email invitations. The token is delivered via the organization's system SMTP and exchanged for a new local-account user when the recipient sets a password.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `email` | VARCHAR(255) NOT NULL |
| `role` | `user_role_type` enum, **nullable since V114** — legacy system-role column; NULL for custom-role invitations (AF-522) |
| `role_id` | UUID, nullable (AF-522, V114) — FK → `roles`; the role the invited user receives on accept (wins over `role`) |
| `display_name` | VARCHAR(255), nullable |
| `token_hash` | VARCHAR(64) NOT NULL UNIQUE — SHA-256 hex of the plaintext token; the plaintext token is sent in the email only and never persisted |
| `status` | `user_invitation_status` enum: `PENDING` \| `ACCEPTED` \| `REVOKED` \| `EXPIRED`. Nothing writes `EXPIRED` (#1491): a `PENDING` row whose `expires_at` has passed is read, filtered and reported as `EXPIRED` |
| `expires_at` | TIMESTAMPTZ NOT NULL — controlled by `accessflow.security.invitation.ttl` (default `P7D`) |
| `accepted_at` | TIMESTAMPTZ, nullable — set on successful accept |
| `revoked_at` | TIMESTAMPTZ, nullable — set when the admin revokes |
| `invited_by_user_id` | FK → `users` |
| `group_ids` | UUID[] NOT NULL DEFAULT `'{}'` (#1491, V238) — the user groups the person joins on accept, as `MANUAL` memberships. Bare ids with no FK: a group deleted before the accept is skipped |
| `created_at` | TIMESTAMPTZ DEFAULT now() |

Indexes:

```sql
CREATE INDEX idx_user_invitations_org_status_created
    ON user_invitations(organization_id, status, created_at DESC);

CREATE UNIQUE INDEX uq_user_invitations_pending_email
    ON user_invitations(organization_id, LOWER(email))
    WHERE status = 'PENDING';
```

The partial UNIQUE index prevents two simultaneous pending invitations for the same email within an organization. Resending an invitation rotates the token (so old emailed links stop working) and refreshes `expires_at` without creating a duplicate row. Inviting an email whose `PENDING` row has expired does the same, and also replaces the row's role, groups and display name (#1491).

---

## password_reset_tokens

Single-use, short-lived tokens that let a user reset a forgotten password. Issued by the public `POST /api/v1/auth/password/forgot` endpoint; consumed by `POST /api/v1/auth/password/reset/{token}`. The flow is enumeration-safe — the request endpoint always returns 202 regardless of whether the email matches an active LOCAL account.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `user_id` | FK → `users` ON DELETE CASCADE |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `token_hash` | VARCHAR(64) NOT NULL UNIQUE — SHA-256 hex of the plaintext token; plaintext is sent in the email only and never persisted |
| `status` | `password_reset_status` enum: `PENDING` \| `USED` \| `REVOKED` \| `EXPIRED` |
| `expires_at` | TIMESTAMPTZ NOT NULL — controlled by `accessflow.security.password-reset.ttl` (default `PT1H`) |
| `used_at` | TIMESTAMPTZ, nullable — set when the token is consumed |
| `revoked_at` | TIMESTAMPTZ, nullable — set when a subsequent reset request supersedes a prior pending row |
| `created_at` | TIMESTAMPTZ DEFAULT now() |

Indexes:

```sql
CREATE INDEX idx_password_reset_tokens_user_status_created
    ON password_reset_tokens(user_id, status, created_at DESC);

CREATE UNIQUE INDEX uq_password_reset_tokens_pending_user
    ON password_reset_tokens(user_id) WHERE status = 'PENDING';
```

The partial UNIQUE index allows only one pending token per user; when a user requests a second reset the service marks the existing `PENDING` row as `REVOKED` before inserting the new one. Successful reset additionally revokes all active refresh tokens via `core.api.SessionRevocationService`, so any logged-in sessions on the account are kicked out.

The audit table records `USER_PASSWORD_RESET_REQUESTED` when the requester resolves to a real LOCAL account, and `USER_PASSWORD_RESET_COMPLETED` on a successful reset.

---

## user_notifications

In-app notification inbox rows, persisted per recipient. Each domain event that the
notifications module dispatches also writes one row per recipient here so the bell-icon
inbox can show history, unread counts, and act on individual entries. A recipient who turned
the bell off for the event's category gets no row, unless the notification is
[mandatory](08-notifications.md#personal-preferences) (#1484), so a missing row does not mean
that somebody was not a recipient. The
`event_type` mirrors the backend `NotificationEventType` enum — query, review, access,
anomaly, API-request (`API_REQUEST_*`, `API_CONNECTOR_OAUTH2_TOKEN_FAILED`, AF-500), API-connector
(`API_CONNECTOR_DRIFT`, `API_CONNECTOR_UNHEALTHY`, #895; `API_CONNECTOR_BUDGET_EXCEEDED`, #973;
`API_CONNECTOR_SECRET_STALE`, #1019),
deployment (`DEPLOYMENT_*`, #695) and
schema-change (`SCHEMA_CHANGE_PROMOTION_*`, `SCHEMA_DRIFT_DETECTED`, #882) and data-budget
(`DATA_BUDGET_THRESHOLD_REACHED`, `DATA_BUDGET_EXHAUSTED`, #942) events; `TEST`
events are skipped.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `user_id` | FK → `users` ON DELETE CASCADE — recipient |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `event_type` | VARCHAR(64) — one of the `NotificationEventType` values |
| `query_request_id` | FK → `query_requests` ON DELETE CASCADE, nullable |
| `api_request_id` | FK → `api_requests` ON DELETE CASCADE, nullable (V109, AF-529) |
| `deployment_request_id` | FK → `deployment_requests` ON DELETE CASCADE, nullable (V155, #695) |
| `schema_change_promotion_id` | FK → `schema_change_set_promotions` ON DELETE CASCADE, nullable (V182, #882). Set on the `SCHEMA_CHANGE_PROMOTION_*` rows; a `SCHEMA_DRIFT_DETECTED` row names no target |
| `payload` | JSONB — denormalised render context (datasource/pipeline name, submitter, risk_level, reviewer comment; deployment rows add `deployment_id`, `environment`, `version`, `outcome`; schema-change rows add `schema_change_promotion_id`, `change_set`, `environment`, `promotion_status`, and `new_finding_count` for drift; data-budget rows add `datasource_id`, `budget`, `used_percent` and name no target column; an attestation-campaign row adds `campaign` and `due_at`, and a weekly-digest row `total_queries`, `pending_approvals`, `open_anomalies`, `open_suggestions`) |
| `is_read` | BOOLEAN DEFAULT false |
| `created_at` | TIMESTAMPTZ DEFAULT now() |
| `read_at` | TIMESTAMPTZ, nullable |

A `CHECK (num_nonnulls(query_request_id, api_request_id, deployment_request_id,
schema_change_promotion_id) <= 1)` constraint (`chk_user_notifications_target`, widened by V182)
keeps each row referencing at most one target (most notifications — anomaly, digest,
attestation, connector, erasure, schema drift — reference none).

Indexes:

```sql
CREATE INDEX idx_user_notifications_user_created
    ON user_notifications(user_id, created_at DESC);
CREATE INDEX idx_user_notifications_user_unread
    ON user_notifications(user_id) WHERE is_read = FALSE;
```

---

## user_notification_preferences

A user's personal notification settings: quiet hours, their time zone and the daily-digest hour
(#1482, V236, epic #1481). Owned by the `notifications` module. **A user without a row gets the
default behaviour**: bell on, email immediately, web push on, no Slack direct message, no quiet hours
and no digest. Nothing is backfilled.

Users read and replace their own settings through
[`/me/notification-preferences`](04-api-spec.md#notification-preferences) (#1483), and
[delivery applies them](08-notifications.md#personal-preferences) (#1484, #1486). Emails held
for the daily digest or during quiet hours wait in
[`notification_digest_items`](#notification_digest_items).

A preference removes one user from a personal delivery path, holds their email, or adds a personal Slack
direct message. It never changes who may review a request, and it does not affect shared channels,
webhooks, PagerDuty or ticketing. The table is separate from [`user_preferences`](#user_preferences), whose opaque document no notification decision
may depend on, and from [`dashboard_digest_subscription`](#dashboard_digest_subscription), which is the
opt-in for the weekly dashboard digest.

| Column | Type / Notes |
|--------|-------------|
| `user_id` | UUID PK, FK → `users` ON DELETE CASCADE |
| `organization_id` | UUID NOT NULL, FK → `organizations` ON DELETE CASCADE |
| `timezone` | VARCHAR(64), nullable — an IANA zone id; NULL means UTC |
| `quiet_hours_start` / `quiet_hours_end` | TIME, nullable — local times in `timezone`. Both or neither (`chk_user_notification_preferences_quiet_hours`). The window may wrap midnight |
| `digest_hour` | SMALLINT NOT NULL DEFAULT 8 — the local hour the daily digest is sent, 0–23 (`chk_user_notification_preferences_digest_hour`) |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT `now()` |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock. The API reports this value plus one, so that its `0` always means that no row exists |

Index: `idx_user_notification_preferences_organization` on `(organization_id)`.

---

## user_notification_category_preferences

One row per category a user has changed (#1482, V236). A category without a row keeps the defaults
below, and the API stores no row for one that is set to them.

| Column | Type / Notes |
|--------|-------------|
| `user_id` | UUID NOT NULL, FK → `user_notification_preferences(user_id)` ON DELETE CASCADE |
| `category` | ENUM `notification_category`, NOT NULL |
| `in_app` | BOOLEAN NOT NULL DEFAULT TRUE — the bell |
| `email_mode` | ENUM `notification_email_mode`, NOT NULL DEFAULT `IMMEDIATE` |
| `push` | BOOLEAN NOT NULL DEFAULT TRUE — web push |
| `slack_dm` | BOOLEAN NOT NULL DEFAULT FALSE — a [personal Slack direct message](08-notifications.md#personal-direct-messages) (#1486) |

Primary key `(user_id, category)`. `CHECK (in_app OR email_mode <> 'OFF')`
(`chk_user_notification_category_preferences_reachable`): the bell and email cannot both be off. The
check looks at the settings only. Some notifications never send an email (access requests and grants,
API requests, approved erasures, and the escalations and reminders of a deployment review), so with the
bell off those reach the user by neither path. `slack_dm` can still deliver them, except the access
request and grant events (`ACCESS_*`), which are only ever written to the inbox.

**`notification_email_mode` values:** `IMMEDIATE`, `DAILY_DIGEST` (held for the daily digest) and
`OFF`.

**`notification_category` values.** Every `NotificationEventType` belongs to exactly one category,
except `WEEKLY_DIGEST` and `TEST`, which have none and are never filtered. The mapping is
`notifications.internal.NotificationCategories`, which also holds the two rules in the last column. The
database does not enforce them; the API does (#1483).

| Category | Event types | Daily digest allowed |
|---|---|---|
| `REVIEW_REQUESTS` | `QUERY_SUBMITTED`, `QUERY_ESCALATED`, `REVIEW_STAGE_ADVANCED`, `ACCESS_REQUEST_SUBMITTED`, `API_REQUEST_SUBMITTED`, `DEPLOYMENT_SUBMITTED`, `SCHEMA_CHANGE_PROMOTION_SUBMITTED`, `ATTESTATION_CAMPAIGN_OPENED` | no — someone is waiting |
| `REVIEW_REMINDERS` | `REVIEW_NUDGE`, `REVIEW_ESCALATED`, `REVIEW_TIMEOUT` | yes |
| `MY_REQUESTS` | `QUERY_APPROVED`, `QUERY_REJECTED`, `QUERY_EXECUTED`, `API_REQUEST_APPROVED`, `API_REQUEST_EXECUTED`, `API_REQUEST_FAILED`, `DEPLOYMENT_APPROVED`, `DEPLOYMENT_REJECTED`, `SCHEMA_CHANGE_PROMOTION_APPLIED`, `SCHEMA_CHANGE_PROMOTION_FAILED`, `ERASURE_APPROVED` | yes |
| `ACCESS_AND_LIMITS` | `ACCESS_REQUEST_APPROVED`, `ACCESS_REQUEST_REJECTED`, `ACCESS_GRANT_EXPIRED`, `ACCESS_GRANT_REVOKED`, `DATA_BUDGET_THRESHOLD_REACHED`, `DATA_BUDGET_EXHAUSTED` | yes |
| `OPERATIONAL_ALERTS` | `API_CONNECTOR_OAUTH2_TOKEN_FAILED`, `API_CONNECTOR_DRIFT`, `API_CONNECTOR_UNHEALTHY`, `API_CONNECTOR_BUDGET_EXCEEDED`, `API_CONNECTOR_SECRET_STALE`, `SCHEMA_DRIFT_DETECTED`, `GRANT_STALE`, `DEPLOYMENT_OUTCOME_FAILED`, `DEPLOYMENT_VERIFICATION_FAILED` | yes |
| `SECURITY_ALERTS` | `BREAK_GLASS_EXECUTED`, `DEPLOYMENT_BREAK_GLASS_EXECUTED`, `AI_HIGH_RISK`, `ANOMALY_DETECTED`, `SENSITIVE_RESULT_EXPORTED` | no — locked, cannot be muted |

The mandatory rule is decided per notification, not per event type
(`notifications.internal.MandatoryNotifications`). A break-glass API call notifies the admins as
`API_REQUEST_EXECUTED`, and that notification cannot be muted either, although the category of an
ordinary `API_REQUEST_EXECUTED` is `MY_REQUESTS`.

---

## notification_digest_items

Emails held back for one user, either for the daily digest or until quiet hours end (#1482, V236).
The notification dispatcher writes a row for each held email, and `NotificationDigestJob` (#1485) sends a
user's due rows as one email and deletes them. Rows that are still unsent
`accessflow.notifications.digest.max-age` after `deliver_after` are deleted unsent. See
[Personal preferences](08-notifications.md#personal-preferences).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `user_id` | UUID NOT NULL, FK → `users` ON DELETE CASCADE — recipient |
| `organization_id` | UUID NOT NULL — a bare id without a foreign key |
| `event_type` | VARCHAR(64) NOT NULL — one of the `NotificationEventType` values |
| `category` | ENUM `notification_category`, NOT NULL |
| `subject` | TEXT NOT NULL — the rendered subject line |
| `link_url` | TEXT, nullable — deep link to the subject of the notification |
| `deliver_after` | TIMESTAMPTZ NOT NULL — the earliest time the item may be sent |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT `now()` |

Indexes: `idx_notification_digest_items_deliver_after` on `(deliver_after)` and
`idx_notification_digest_items_user` on `(user_id)`.

---

## localization_config

Org-singleton localization settings: which UI languages users in the organization may pick from, the default language for new accounts, and the language the AI analyzer responds in for every query in the org. One row per organization.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` UNIQUE |
| `available_languages` | TEXT[] NOT NULL — non-empty array of BCP-47 codes (subset of `en`, `es`, `de`, `fr`, `zh-CN`, `ru`, `hy`, `ko`) |
| `default_language` | VARCHAR(20) NOT NULL — must be a member of `available_languages` (CHECK constraint) |
| `ai_review_language` | VARCHAR(20) NOT NULL — any supported BCP-47 code; independent of the user-facing allow-list |
| `version` | BIGINT — optimistic locking |
| `created_at` | TIMESTAMPTZ |
| `updated_at` | TIMESTAMPTZ |

When no row exists for an organization, `LocalizationConfigService.getOrDefault` returns a transient view with `available_languages = [en]`, `default_language = en`, `ai_review_language = en` so the system has sane defaults out of the box.

---

## saml_configurations

Stores SAML 2.0 Identity Provider configuration for an organization. Optional — rows only exist for orgs that have configured SSO.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` UNIQUE |
| `idp_entity_id` | VARCHAR(500) |
| `idp_sso_url` | VARCHAR(500) |
| `idp_certificate` | TEXT — X.509 certificate PEM |
| `sp_entity_id` | VARCHAR(500) — Service Provider entity ID |
| `attribute_mapping` | JSONB — maps SAML assertion attributes to user fields |
| `attr_groups` | VARCHAR(255) NULL — IdP attribute name carrying the user's group claim values (multi-valued). When unset, no group sync happens. |
| `group_mappings` | JSONB NOT NULL DEFAULT '{}' — maps IdP claim value to AccessFlow group UUID (`{"idp-group": "<uuid>"}`). Drives the per-login membership sync (only `source = 'IDP'` rows are touched). |
| `auto_provision_users` | BOOLEAN DEFAULT true — create users on first SSO login |
| `default_role` | ENUM: `ANALYST` \| `READONLY` — role assigned to auto-provisioned users |
| `created_at` | TIMESTAMPTZ |

---

## oauth2_config

Stores OAuth 2.0 / OIDC provider configuration for an organization. One row per `(organization_id, provider)` pair; rows only exist for providers the admin has configured. The dynamic `ClientRegistrationRepository` builds Spring Security `ClientRegistration`s on demand from these rows and evicts the cache on update / delete (no application restart).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` |
| `provider` | ENUM `oauth2_provider_type`: `GOOGLE` \| `GITHUB` \| `MICROSOFT` \| `GITLAB` \| `OIDC` \| `GITHUB_ENTERPRISE` \| `GITLAB_ENTERPRISE` |
| `client_id` | VARCHAR(512) NOT NULL |
| `client_secret_encrypted` | TEXT NOT NULL — AES-256-GCM ciphertext via `CredentialEncryptionService`. `@JsonIgnore`d on the entity; admin API exposes only `client_secret_configured: boolean`. |
| `scopes_override` | VARCHAR(1024) — space-separated. NULL means use the provider template default. |
| `tenant_id` | VARCHAR(255) — required for `MICROSOFT` (e.g. `common`, `organizations`, or a tenant GUID); NULL for the others. |
| `display_name` | VARCHAR(255) — required for `OIDC` (rendered as "Continue with {display_name}" on the login page); optional override for `GITHUB_ENTERPRISE` / `GITLAB_ENTERPRISE` (falls back to the built-in label); NULL/ignored for the four built-in cloud providers (their display name is hard-coded). |
| `authorization_uri` | VARCHAR(2048) — required for `OIDC` (IdP's authorization endpoint); NULL/ignored otherwise. |
| `token_uri` | VARCHAR(2048) — required for `OIDC` (IdP's token endpoint); NULL/ignored otherwise. |
| `user_info_uri` | VARCHAR(2048) — required for `OIDC` (IdP's UserInfo endpoint); NULL/ignored otherwise. |
| `jwk_set_uri` | VARCHAR(2048) — required for `OIDC` (IdP's JWK set URL); NULL/ignored otherwise. |
| `issuer_uri` | VARCHAR(2048) — required for `OIDC` (matches the `iss` claim in the ID token); NULL/ignored otherwise. |
| `user_name_attribute` | VARCHAR(255) — claim name read as the OAuth2 user-name. NULL falls back to the OIDC default `sub`. Ignored for the four built-in providers (their claim names live in `OAuth2ProviderTemplate`). |
| `email_attribute` | VARCHAR(255) — claim name read as the user's email. NULL falls back to `email`. Ignored for the four built-in providers. |
| `email_verified_attribute` | VARCHAR(255) — claim name read as the email-verified flag. NULL falls back to `email_verified`. Ignored for the four built-in providers. |
| `display_name_attribute` | VARCHAR(255) — claim name read as the user's display name. NULL falls back to `name`. Ignored for the four built-in providers. |
| `groups_attribute` | VARCHAR(255) — claim name read for group/organization membership (used by `allowed_organizations` enforcement). NULL = no groups extracted (the OIDC allowlist is then effectively empty; restrict via `allowed_email_domains` instead). Ignored for the four built-in providers (they each have hard-coded membership logic). |
| `base_url` | VARCHAR(2048) — required for `GITHUB_ENTERPRISE` and `GITLAB_ENTERPRISE` (origin of the self-hosted instance, e.g. `https://github.acme.corp`). Must be `https://` with no path, query, or fragment. AccessFlow appends the well-known sub-paths (`/login/oauth/authorize`, `/api/v3/*` for GitHub Enterprise; `/oauth/authorize`, `/oauth/userinfo`, `/oauth/discovery/keys` for GitLab) compiled into `OAuth2ProviderTemplate` — only the origin is operator-editable. NULL/ignored for all other providers. |
| `allowed_organizations` | TEXT[] — optional allowlist of provider-native organization identifiers. Login is rejected with `OAUTH2_ORG_NOT_ALLOWED` unless the user's membership intersects this list. NULL/empty = no restriction. Provider semantics: GitHub / GitHub Enterprise org logins (case-sensitive, requires the `read:org` scope), GitLab / GitLab self-managed full group paths from the OIDC `groups` claim, Microsoft AAD group object IDs from the `groups` claim, OIDC group identifiers from the claim named in `groups_attribute`. Ignored for `GOOGLE` (use `allowed_email_domains`). |
| `allowed_email_domains` | TEXT[] — optional allowlist of email domains; login is rejected with `OAUTH2_EMAIL_DOMAIN_NOT_ALLOWED` unless the user's email domain (case-insensitive) matches one entry. NULL/empty = no restriction. Doubles as the Google Workspace-domain check. |
| `group_mappings` | JSONB NOT NULL DEFAULT '{}' — maps IdP group/organization claim value to AccessFlow group UUID (`{"idp-group": "<uuid>"}`). The claim name is `groups_attribute` (OIDC) or the provider-native organization claim (built-in providers). Drives the per-login membership sync (only `source = 'IDP'` rows on `user_group_memberships` are touched). |
| `default_role` | ENUM `user_role_type` — role assigned to users JIT-provisioned by this provider. Defaults to `ANALYST`. |
| `active` | BOOLEAN NOT NULL DEFAULT FALSE — only active providers appear on the login page. Activating a `GITHUB` or `GITHUB_ENTERPRISE` row with a non-empty `allowed_organizations` is rejected unless `scopes_override` contains `read:org`. Activating an `OIDC` row requires `display_name`, `authorization_uri`, `token_uri`, `user_info_uri`, `jwk_set_uri`, and `issuer_uri` to be set. Activating a `GITHUB_ENTERPRISE` or `GITLAB_ENTERPRISE` row requires `base_url` to be a valid `https://` origin. |
| `version` | BIGINT — `@Version` optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Unique constraint: `(organization_id, provider)`. Partial index on `(organization_id)` where `active` for the public providers endpoint.

---

## langfuse_config

Per-organization [Langfuse](https://langfuse.com) integration settings — one row per organization (singleton, like `saml_config`). Drives both LLM-call **tracing** (the analyzer posts a trace per AI analysis to the Langfuse OTLP endpoint) and **prompt management** (analyzer prompts fetched at render time per `ai_config.langfuse_prompt_name`). The decrypted credentials are cached per org and evicted on update. See [docs/05-backend.md → "Langfuse integration"](05-backend.md#langfuse-integration).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations`, UNIQUE (one row per org) |
| `enabled` | BOOLEAN NOT NULL DEFAULT FALSE — master switch; when off, neither tracing nor prompt fetch runs |
| `host` | VARCHAR(500) nullable — Langfuse base URL; blank falls back to `accessflow.langfuse.default-host` (`https://cloud.langfuse.com`) |
| `public_key` | VARCHAR(255) nullable — project public key (`pk-lf-…`) |
| `secret_key_encrypted` | TEXT nullable — AES-256-GCM ciphertext via `CredentialEncryptionService`; `@JsonIgnore`d. The admin API exposes only `secret_key_configured: boolean` (masked `********`). |
| `tracing_enabled` | BOOLEAN NOT NULL DEFAULT TRUE — emit a trace per AI analysis |
| `prompt_management_enabled` | BOOLEAN NOT NULL DEFAULT FALSE — fetch analyzer prompts from Langfuse by name on AI configs |
| `version` | BIGINT — `@Version` optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Tracing and prompt fetch are **best-effort and non-blocking** — a Langfuse outage or misconfiguration never affects the analysis result (failures are logged and swallowed; prompt fetch falls back to the locally stored template).

---

## help_agent_config

Per-organization settings for the in-app documentation help chat agent (#901, epic #899, V159) — one row per
organization (singleton, like `langfuse_config`). Binds the agent to an `ai_config` and carries the
retrieval / conversation / retention tunables plus the corpus-ingestion state.

The binding is deliberately **weak**: `ai_config_id` is `ON DELETE SET NULL`, so deleting the bound
AI configuration disables help chat instead of blocking the admin — help never joins the
`AI_CONFIG_IN_USE` guard that datasource bindings do.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE, UNIQUE (one row per org) |
| `enabled` | BOOLEAN NOT NULL DEFAULT FALSE — master switch; validated on enable (see below) |
| `ai_config_id` | FK → `ai_config` **ON DELETE SET NULL**, nullable — the chat model the agent talks to. `NULL` ⇒ help chat is inert |
| `retrieval_enabled` | BOOLEAN NOT NULL DEFAULT TRUE — when FALSE the agent answers from the generated quick-reference block instead of retrieved corpus sections. A supported state: the feature is enable-able before RAG is configured, and it is the only mode available to an install whose embedding provider cannot embed |
| `top_k` | INTEGER NOT NULL DEFAULT 6 — retrieved chunks per turn; app-validated ∈ [1, 20] |
| `similarity_threshold` | DOUBLE PRECISION NOT NULL DEFAULT 0.4 — app-validated ∈ [0, 1] |
| `max_history_turns` | INTEGER NOT NULL DEFAULT 8 — prior turns replayed into the prompt; app-validated ∈ [1, 50] |
| `max_question_chars` | INTEGER NOT NULL DEFAULT 2000 — app-validated ∈ [100, 10000] |
| `send_user_context` | BOOLEAN NOT NULL DEFAULT TRUE — include the current route *label* and permission names in the prompt (never data) |
| `retention_days` | INTEGER NOT NULL DEFAULT 90 — how long chat transcripts are kept before `HelpChatRetentionJob` deletes them (see `help_chat_sessions`); app-validated ∈ [1, 3650] |
| `per_user_requests_per_minute` | INTEGER NOT NULL DEFAULT 6 — app-validated ∈ [1, 120] |
| `indexed_corpus_version` | VARCHAR(64) nullable — content-derived corpus version (`sha256(corpus.jsonl)[0..12]`) currently ingested for this org; `NULL` = never indexed |
| `indexed_at` | TIMESTAMPTZ nullable — when that ingestion completed |
| `index_error` | TEXT nullable — last ingestion failure, `NULL` when the last run succeeded |
| `version` | BIGINT — `@Version` optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

`indexed_corpus_version` / `indexed_at` / `index_error` are written by `HelpCorpusIndexer` only (AF-902)
— the admin API ignores them on write. The version is content-derived
(`sha256(help-corpus/corpus.jsonl)[0..12]`), so an automatic pass whose value already matches the
bundled corpus is skipped: that string compare is what makes re-ingestion idempotent across replicas and
restarts. A *forced* pass — the admin re-index button, or a changed embedding model or store — ignores
it and re-embeds regardless. A
failed pass writes `index_error` and leaves `indexed_corpus_version` alone, so the next pass re-embeds
the whole corpus rather than trusting a partial one, and `enabled` is never cleared by a failure.

Unique constraint: `(organization_id)`. Index on `(ai_config_id)` so the rows bound to an
`ai_config` are found without a scan when one is deleted or re-pointed.

**Enable-time validation.** Turning `enabled` on is refused unless the bound configuration can
actually answer: `ai_config_id` must be set and belong to the caller's organization, and — when
`retrieval_enabled` — the bound `ai_config` must have `rag_enabled`, a `rag_store_type`, an
`embedding_provider` other than `ANTHROPIC` (which has no embeddings API), and, for `PGVECTOR`, a
usable in-app store. The three pgvector failure states are reported distinctly: the extension is
absent, pgvector was disabled via `ACCESSFLOW_RAG_PGVECTOR_ENABLED=false` (so `vector_store` was
never created), or the embedding model's dimension does not match the `vector(N)` column.

---

## help_chat_sessions

One in-app help conversation (#904, epic #899, V160). A transcript is **private to the user who had
it**: every read and write is scoped to `(organization_id, user_id)`, and a session belonging to
someone else is reported as not found rather than refused — there is no cross-user read, not even
for an admin, because the help agent is a documentation reader and its transcripts are not an audit
surface.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `user_id` | FK → `users` ON DELETE CASCADE — the only person who can read the conversation |
| `title` | VARCHAR(255) nullable — derived from the first question asked, collapsed to one line and truncated; nothing asks a user to name a conversation |
| `message_count` | INTEGER NOT NULL DEFAULT 0 — two per completed turn; also the next message's `sequence_number` base |
| `last_message_at` | TIMESTAMPTZ nullable — `NULL` for a session that was never used |
| `version` | BIGINT NOT NULL DEFAULT 0 — `@Version` optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT `CURRENT_TIMESTAMP` |

Indexes: `(organization_id, created_at)` backs the retention sweep; `(user_id, last_message_at
DESC)` is there for the user's own session list, which the endpoints in #905 will read — nothing in
#904 lists sessions.

**Retention.** `HelpChatRetentionJob` deletes every session of an organization whose
`COALESCE(last_message_at, created_at)` is older than that organization's
`help_agent_config.retention_days` — the `created_at` fallback is what ages out an empty conversation
someone opened and abandoned. It is one bulk statement per organization: nothing is loaded, and the
messages go with the session through the FK cascade below. The work list is **every** configured
organization, enabled or not: retention is a promise about data already written, and disabling the
agent — the likeliest reaction to a privacy concern — must not be the one action that makes stored
transcripts immortal.

---

## help_chat_messages

One message of a help conversation (#904, epic #899, V160), immutable once written — no `@Version`
and no `updated_at`, because a transcript that could be edited afterwards would not be a transcript.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `session_id` | FK → `help_chat_sessions` ON DELETE CASCADE |
| `organization_id` | FK → `organizations` ON DELETE CASCADE — denormalised from the session so the monthly token sum needs no join |
| `sequence_number` | INTEGER NOT NULL — position in the conversation, from 1; UNIQUE per `(session_id, sequence_number)` |
| `role` | ENUM `help_chat_role` NOT NULL ∈ {`USER`, `ASSISTANT`} — there is no system role: the preamble is rendered server-side on every turn and is never stored or supplied by a caller |
| `content` | TEXT NOT NULL — the message text with `[n]` markers left in place; an assistant answer may carry Markdown, which a client renders through a safe subset that can produce no link or image (#919) |
| `citations` | JSONB NOT NULL DEFAULT `'[]'` — the sections the answer cited, **as the server resolved them** |
| `corpus_version` | VARCHAR(64) nullable — content-derived corpus version that produced an assistant answer; `NULL` on a user message |
| `model` | VARCHAR(100) nullable — provider model that produced the answer |
| `prompt_tokens` / `completion_tokens` | INTEGER nullable — what the provider reported; `NULL` on a user message, which costs nothing |
| `latency_ms` | INTEGER nullable — how long the turn took end to end |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT `CURRENT_TIMESTAMP` |

Index: UNIQUE `(session_id, sequence_number)` — the replay order. Deliberately **not**
`(session_id, created_at)`: both messages of a turn are inserted in one statement and share a
timestamp, so a `created_at` sort is free to return the answer before its question. Plus
`(organization_id, created_at)` for the monthly token sum.

`citations` is written from the chunks the server actually retrieved for that turn and is **never
re-derived from `content`** (epic #899 decision 6). Re-parsing the stored `[n]` markers later would
resolve them against whatever the corpus contains then — a different section, or none — and would put
a link on the page that nothing verified. Storing the resolved list is what lets a conversation
reloaded a year later render exactly the links it rendered live; `corpus_version` records the
documentation revision it rendered them from.

**Token accounting.** Help turns deliberately write **no** `ai_analyses` row — that table backs the
admin AI-analyses history page, and filling it with chat turns would wreck it (epic #899 decision
10). But the tokens come off the same provider key, so `DefaultAiRateLimiter.enforceMonthlyTokenBudget`
adds `AiAnalysisStatsLookupService.sumHelpChatTokensSince` — a sum over this table's
`prompt_tokens + completion_tokens` for the organization, month to date — to the `ai_analyses` sum
before comparing against `ACCESSFLOW_AI_RATE_LIMIT_TOKENS_PER_MONTH`. Without it a chatty help agent
would drain the budget invisibly and never trip it. `core` does not read this table directly: the sum
is `core.api.HelpChatTokenLookupService`, implemented in `ai.internal.help`, so the coupling is
type-level and `ApplicationModulesTest` can see it.

**The budget counts surviving rows, so retention bounds it.** The month-to-date sum reads
`help_chat_messages`, and `HelpChatRetentionJob` deletes from it. A `retention_days` below ~31 means
the budget only ever sees the retained window — at 7 days an organization can spend roughly four
times its declared monthly ceiling on help chat. The default of 90 days is comfortably clear of it;
keep `retention_days` at 31 or more if the monthly budget has to be binding.

---

## network_zone_settings

Per-organization network-zone settings (#1423, V220) — a singleton row per org, owned by the
`netzone` module. A request's client IP is classified into a zone (longest prefix wins), and each
zone lists the datasource `environment` values reachable from it. `X-Forwarded-For` is read only
when the direct peer is a trusted proxy, right to left; a hop's port and IPv6 zone id are dropped. A trusted proxy that names no
client (no header, or only trusted hops) reaches nothing. Off by default; the settings are compiled
and cached per organization for 30 seconds, so another replica picks a change up within that
window. A stored row that no longer compiles fails closed (enabled, nothing reachable).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare UUID, no FK (the cross-module convention); `uq_network_zone_settings_organization` UNIQUE (one row per org) |
| `enabled` | BOOLEAN NOT NULL DEFAULT FALSE — master switch |
| `restrict_admins` | BOOLEAN NOT NULL DEFAULT TRUE — whether the zones also bind `ADMIN` and platform admins |
| `trusted_proxies` | TEXT[] NOT NULL DEFAULT `'{}'` — IP literals or CIDR blocks whose `X-Forwarded-For` is believed (≤ 50); entries that together cover every IPv4 or every IPv6 address (`0.0.0.0/0`, or `0.0.0.0/1` + `128.0.0.0/1`) are refused (#1539); IPv4 blocks wider than `/8` and IPv6 wider than `/32` are accepted and reported as `TRUSTED_PROXY_BROAD` warnings in the API response |
| `zones` | JSONB NOT NULL DEFAULT `'[]'` — ordered list of `{name, cidrs, environments}`; names unique, 1–64 chars; ≤ 50 zones, ≤ 100 CIDRs each; environments ∈ `datasource_environment` values plus `UNSET` (a datasource with no environment) |
| `unmatched_environments` | TEXT[] NOT NULL DEFAULT `'{}'` — environments reachable from an address no zone covers (empty = nothing) |
| `updated_by` | UUID — the user who last saved (bare UUID, no FK) |
| `version` | BIGINT — `@Version` optimistic lock; the admin API requires it on every write (`409` when stale) |
| `created_at` / `updated_at` | TIMESTAMPTZ |

V221 seeds the `NETWORK_ZONE_MANAGE` permission (`SETTINGS` group) for the `ADMIN` system role,
like the other one-file permission seeds above.

## scim_config

Per-organization SCIM 2.0 provisioning settings (#621, V137) — a singleton row per org, owned by
the `scim` module. `attr_email` / `attr_display_name` name the SCIM attribute the corresponding
user field is read from (attribute mapping); `default_role` is the system role assigned to
SCIM-provisioned users, mirroring `saml_config.default_role`. Every `/scim/v2/**` request
re-checks `enabled` — flipping it off cuts the IdP over immediately.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE, UNIQUE (one row per org) |
| `enabled` | BOOLEAN NOT NULL DEFAULT FALSE — master switch, checked per SCIM request |
| `attr_email` | VARCHAR(255) NOT NULL DEFAULT `'userName'` — ∈ {`userName`, `emails.primary`} (app-enforced; HTTP 400 `SCIM_INVALID_MAPPING` otherwise) |
| `attr_display_name` | VARCHAR(255) NOT NULL DEFAULT `'displayName'` — ∈ {`displayName`, `name.formatted`, `userName`} |
| `default_role` | ENUM `user_role_type` NOT NULL DEFAULT `'ANALYST'` — role given to SCIM-provisioned users; SCIM can never change a role afterwards |
| `version` | BIGINT — `@Version` optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ |

## scim_tokens

Long-lived SCIM bearer tokens (#621, V138) — one or more named tokens per org so an operator can
rotate without downtime. Shape mirrors `api_keys`: only the SHA-256 hex hash and a 12-char
display prefix are stored; the raw `af_scim_…` value is shown exactly once at creation.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | FK → `organizations` ON DELETE CASCADE |
| `name` | VARCHAR(100) NOT NULL — UNIQUE per org (`scim_tokens_unique_name_per_org`); HTTP 409 `SCIM_TOKEN_NAME_CONFLICT` on duplicates |
| `token_prefix` | VARCHAR(16) NOT NULL — display prefix (`af_scim_XXXX`) |
| `token_hash` | VARCHAR(128) NOT NULL UNIQUE — SHA-256 hex; `@JsonIgnore`d, never serialized |
| `created_by` | FK → `users` ON DELETE SET NULL, nullable |
| `last_used_at` | TIMESTAMPTZ — best-effort bump on each successful authentication |
| `revoked_at` | TIMESTAMPTZ — set once, idempotent; revoked tokens never authenticate |
| `created_at` | TIMESTAMPTZ |

Indexes: `(organization_id)`; partial `idx_scim_tokens_active_hash ON (token_hash) WHERE
revoked_at IS NULL` — authentication is a hash lookup on every SCIM request.

---

## attestation_campaign

A recurring access-recertification campaign (AF-384, Flyway V99). Owned by the `attestation` module.
A campaign snapshots the organization's (or a single datasource's) standing
`datasource_user_permissions` grants — or, for the two connector scopes (#1328), the standing
`api_connector_user_permissions` grants of one or every active API connector — into `attestation_item`
rows at open time; reviewers certify or revoke each; at the due date `AttestationCampaignCloseJob`
applies `pending_default` to anything still `PENDING`. `organization_id` / `datasource_id` /
`connector_id` / `created_by` are bare UUIDs (no FK), like
`break_glass_events` / `query_snapshots`, so a campaign survives the deletion of its source rows.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL (bare) |
| `name` | TEXT NOT NULL |
| `description` | TEXT nullable |
| `scope` | ENUM `attestation_campaign_scope`: `ORGANIZATION` \| `DATASOURCE` \| `CONNECTOR` \| `ORGANIZATION_CONNECTORS` (the last two added by V213, #1328). `ORGANIZATION` stays datasource-only, so a campaign scheduled before V213 keeps its scope |
| `datasource_id` | UUID nullable (bare) — NOT NULL iff `scope=DATASOURCE` (app-enforced) |
| `connector_id` | UUID nullable (bare, V214, #1328) — NOT NULL iff `scope=CONNECTOR` (app-enforced) |
| `status` | ENUM `attestation_campaign_status`: `SCHEDULED` \| `OPEN` \| `CLOSED` \| `CANCELLED`; DEFAULT `SCHEDULED` |
| `pending_default` | ENUM `attestation_pending_default`: `KEEP` \| `REVOKE`; DEFAULT `KEEP` |
| `scheduled_open_at` | TIMESTAMPTZ NOT NULL |
| `due_at` | TIMESTAMPTZ NOT NULL |
| `opened_at` / `closed_at` | TIMESTAMPTZ nullable |
| `total_items` | INT NOT NULL DEFAULT 0 |
| `created_by` | UUID NOT NULL (bare) |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |

Indexes: `(organization_id, status, created_at DESC)`; partial `(scheduled_open_at) WHERE
status='SCHEDULED'` (open-job scan); partial `(due_at) WHERE status='OPEN'` (close-job scan).
State machine: `SCHEDULED → OPEN → CLOSED`; `SCHEDULED → CANCELLED`.

## attestation_item

One access grant under review — a frozen snapshot of a `datasource_user_permissions` row, or (#1328,
Flyway V214) of an `api_connector_user_permissions` row, at campaign open (AF-384, Flyway V99). The denormalized permission columns + `permission_snapshot` JSONB preserve
the exact grant shape for evidence even after the permission is revoked or deleted. `permission_id` is
a **bare** reference (no FK) used only as the revoke target.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `campaign_id` | UUID NOT NULL FK → `attestation_campaign(id)` ON DELETE CASCADE (the only real FK) |
| `organization_id` | UUID NOT NULL (bare) |
| `permission_id` | UUID NOT NULL (bare) — the snapshotted grant; tolerated as already-gone on revoke |
| `datasource_id` / `datasource_name` | UUID / TEXT nullable since V214 — denormalized; set on a datasource item |
| `connector_id` / `connector_name` | UUID / TEXT nullable (V214, #1328) — denormalized; set on an API connector item |
| `subject_user_id` / `subject_user_email` | UUID / TEXT NOT NULL — the grant holder |
| `subject_user_display_name` | TEXT nullable |
| `can_read` / `can_write` / `can_ddl` / `can_break_glass` | BOOLEAN NOT NULL DEFAULT false (`can_ddl` is always false on a connector item) |
| `can_override_variables` | BOOLEAN NOT NULL DEFAULT false (V214) — connector items only |
| `allowed_operations` | TEXT[] nullable (V214) — the connector grant's operation allow-list at open; empty = every operation; null on datasource items |
| `removed_operations` | TEXT[] nullable (V214) — the subset of `allowed_operations` missing from the connector's governed catalog at open; frozen with the snapshot; empty when nothing was removed or the catalog was empty; null on datasource items |
| `permission_expires_at` / `permission_created_at` | TIMESTAMPTZ nullable |
| `permission_snapshot` | JSONB NOT NULL — full serialized `DatasourcePermissionView`, or for a connector item the `ApiConnectorPermissionView` plus `removed_operations` |
| `usage_last_used_at` | TIMESTAMPTZ nullable (#625, Flyway V136) — last observed use at campaign open |
| `usage_count` | BIGINT nullable (#625) — observed uses within the grant's observation window |
| `usage_granted_target_count` | INT nullable (#625) — allow-listed tables; null also means *unrestricted* |
| `usage_used_target_count` | INT nullable (#625) — granted tables actually exercised |
| `usage_recommendation` | ENUM `grant_usage_recommendation` nullable (#625) — the verdict frozen at open |
| `row_limit_override` | INT nullable (#1084, Flyway V198) — the reviewed grant's own configured row cap; V198 backfilled it from the frozen `permission_snapshot` |
| `effective_row_limit` | INT nullable (#1084) — the row cap enforcement applied to the subject at open: smallest live override across direct + group grants, clamped by the datasource and global caps |
| `row_limit_source` | TEXT nullable (#1084) — what set `effective_row_limit`: `grant` \| `group:<name>` \| `datasource_cap` \| `global_ceiling`, or `no_live_grant` (effective limit null) when the subject had no unexpired grant |
| `decision` | ENUM `attestation_item_decision`: `PENDING` \| `CERTIFIED` \| `REVOKED`; DEFAULT `PENDING` |
| `close_reason` | ENUM `attestation_item_close_reason`: `REVIEWER` \| `AUTO_DEFAULT_KEEP` \| `AUTO_DEFAULT_REVOKE`; nullable |
| `decided_by` | UUID nullable (bare) — null for the end-of-campaign automatic default |
| `decided_at` | TIMESTAMPTZ nullable |
| `decision_comment` | TEXT nullable |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |

Constraints: `UNIQUE(campaign_id, permission_id)` (open-idempotency backstop);
`chk_attestation_item_target` — `num_nonnulls(datasource_id, connector_id) = 1` (V214), so every
item attests exactly one kind of grant; indexes
`(campaign_id, decision)` (worklist + close sweep), `(organization_id, subject_user_id)`, and
`(campaign_id, usage_last_used_at NULLS FIRST)` — the staleness-first reviewer worklist ordering
(#625). Item state machine: `PENDING → CERTIFIED` \| `PENDING → REVOKED` (terminal; idempotent
replay).

The five `usage_*` columns are the least-privilege evidence (#625) captured alongside the rest of the
snapshot, so a reviewer sees whether a grant is actually exercised instead of deciding blind. They are
**nullable together and never backfilled**: `attestation_item` is a frozen evidence record of what was
true at campaign open, and retro-stamping today's usage onto a campaign reviewed months ago would
falsify it. Null therefore means **"no data"**, *not* "never used" — a grant first summarised after its
campaign opened legitimately has none, and the two readings push a reviewer in opposite directions, so
the read models must render them differently (`AttestationItemResponse` carries
`@JsonInclude(ALWAYS)` precisely so an absent key cannot be confused with a null one).

The three `row_limit_*` columns (#1084) exist because a grant's own override is not what its holder
gets: a direct `5000` on a datasource capped at `1000`, or a direct `500` beside a group grant of
`100`, would otherwise have a reviewer certify a limit that does not apply. `permission_snapshot`
carries `effective_row_limit` and `row_limit_source` next to `row_limit_override`. Like the usage
columns, `effective_row_limit` and `row_limit_source` are frozen at open and never backfilled —
null on items snapshotted before V198. `row_limit_override` is the exception: it was already frozen
inside `permission_snapshot`, so V198 lifted it from there. All three are null on a connector item.

`removed_operations` (#1328) flags a connector grant that names an operation the upstream API no
longer has. After an admin accepts a schema revision, the governed catalog is the newest
`api_schemas` row's filtered `parsed_operations` (docs/17 §9), and submission rejects any operation
id outside a non-empty catalog — so a grant naming a removed id can never exercise it. The rule at
open: an empty `allowed_operations` (= every operation) never names a removed one, and an empty
catalog (no schema yet) is not checked at all, because submission does not validate operation ids
there either. Like the usage columns, it is frozen at open and never recomputed.

---

## grant_usage_summary

The materialised read model behind least-privilege intelligence (#625, Flyway V135): **one row per
live standing grant**, not one row per observed usage. That inversion is deliberate — a never-used
grant is the single most important row in this feature and it produces no audit events at all, so the
table has to be driven off the grant inventory and have usage folded into it. It also turns the
over-provisioned report into a plain paginated, filterable, sortable query instead of an in-memory
join. Covers both grant kinds: `datasource_user_permissions` (scope = allowed tables) and
`api_connector_user_permissions` (scope = allowed operations). Group-inherited grants (AF-530/531) are
not covered.

Rows are a **derived cache, not a record**. `GrantUsageAggregationJob` reconciles them against the live
grants every tick and deletes any whose grant is gone — a revoked grant must vanish from
"over-provisioned access", not linger as a permanently idle row. `organization_id` / `resource_id` /
`permission_id` / `user_id` are bare UUIDs (no FK), like `attestation_item`, so reconciliation owns the
lifecycle rather than a cascade.

Two new PG enums (`snake_case`, no `_enum` suffix): `grant_resource_kind` (`DATASOURCE` \|
`API_CONNECTOR`) and `grant_usage_recommendation` (`INSUFFICIENT_DATA` \| `NEVER_USED` \| `STALE` \|
`OVER_SCOPED` \| `ACTIVE`). `grant_usage_recommendation` is reused by `attestation_item`.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL (bare) |
| `resource_kind` | ENUM `grant_resource_kind`: `DATASOURCE` \| `API_CONNECTOR` |
| `resource_id` / `resource_name` | UUID NOT NULL (bare) / TEXT NOT NULL — denormalized |
| `permission_id` | UUID NOT NULL (bare) — the live `*_user_permissions` row this summarises |
| `user_id` / `user_email` | UUID NOT NULL (bare) / TEXT NOT NULL — the grant holder |
| `user_display_name` | TEXT nullable |
| `granted_at` | TIMESTAMPTZ NOT NULL |
| `expires_at` | TIMESTAMPTZ nullable |
| `granted_target_count` | INT nullable — **null means the grant is unrestricted** (empty allow-list = all tables/operations), which is not zero: only a scope-limited grant can be `OVER_SCOPED` |
| `used_targets` | JSONB NOT NULL DEFAULT `[]` — distinct tables/operations actually exercised, capped at `accessflow.access.usage.max-tracked-targets` (a cap hit is logged, never silently truncated) |
| `used_target_count` | INT NOT NULL DEFAULT 0 — *granted* entries exercised, so an out-of-scope query by a `QUERY_ADMIN` holder cannot inflate it past the grant's own scope |
| `usage_count` | BIGINT NOT NULL DEFAULT 0 |
| `first_used_at` / `last_used_at` | TIMESTAMPTZ nullable — null `last_used_at` = never used |
| `observed_since` | TIMESTAMPTZ NOT NULL — start of this row's observation window and the denominator for usage frequency, so a grant younger than the backfill window is not reported as low-frequency |
| `recommendation` | ENUM `grant_usage_recommendation`; DEFAULT `INSUFFICIENT_DATA` |
| `nudged_at` | TIMESTAMPTZ nullable — gates the `GRANT_STALE` nudge cooldown |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |

Constraints: `UNIQUE(organization_id, resource_kind, resource_id, user_id)` — grant identity, and the
upsert key reconciliation works against. Indexes: `(organization_id, recommendation, last_used_at NULLS
FIRST)` serves the over-provisioned report in its default worst-first ordering (`NULLS FIRST` puts a
never-used grant above one that merely has not been used lately), and `(organization_id, resource_kind,
resource_id)` serves the single-grant lookup the attestation snapshot performs one item at a time.

## grant_usage_watermark

The audit-fold cursor for grant-usage aggregation (#625, Flyway V135) — **one row per organization**,
not one per summary row.

| Column | Type / Notes |
|--------|-------------|
| `organization_id` | UUID PK (bare) |
| `aggregated_through` | TIMESTAMPTZ NOT NULL — exclusive upper bound of the audit window already folded |
| `version` | BIGINT — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ DEFAULT now() |

The per-organization granularity is forced by the read shape, not chosen for convenience: `audit_log`
is indexed on `(organization_id, created_at DESC)` and has **no index on `action`**, and since `V38`
the table is owned by the dedicated audit role while Flyway runs as the application role, so no index
can be added. The only read that stays off a sequential scan is therefore one org-scoped range query
per tick — which advances every summary row in the organization together. A row created after the
cursor moved forward is backfilled explicitly over `[observed_since, cursor)` at reconcile time;
keeping the cursor out of the summary row is what makes that gap visible rather than silent. When a
tick returns a **full page** (`max-rows-per-tick`), the cursor advances to the last event's timestamp
+1 ms rather than to the window end, so the undrained tail is picked up next tick instead of skipped.

---

## api_connectors (AF-500)

Governed outbound API targets, per organization. Enums (`snake_case`, no `_enum` suffix):
`api_protocol` (`REST`/`SOAP`/`GRAPHQL`/`GRPC`), `api_auth_method`
(`NONE`/`API_KEY`/`BEARER_TOKEN`/`BASIC`/`OAUTH2_CLIENT_CREDENTIALS`/`CUSTOM_HEADER`/`MTLS`),
plus the outbound-OAuth2 enums (#506) `oauth2_grant_type`
(`CLIENT_CREDENTIALS`/`REFRESH_TOKEN`/`PASSWORD`) and `oauth2_client_auth`
(`CLIENT_SECRET_BASIC`/`CLIENT_SECRET_POST`), and `api_connector_health_status`
(`UNKNOWN`/`HEALTHY`/`UNHEALTHY`, V205, #891).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID (no FK), org-scoped. |
| `name` | VARCHAR(255) | Unique per org (`uq_api_connectors_org_name`). |
| `protocol` | `api_protocol` | |
| `base_url` | TEXT | |
| `default_headers` | JSONB | Object merged into every outbound call. Default `{}`. |
| `trace_header_mapping` | JSONB | Admin-renamable header keys that carry the W3C trace context (#517, AF-517). Default `{"traceparent":"traceparent","tracestate":"tracestate"}`. |
| `timeout_ms` | INTEGER | Per-call timeout. Default 30000. |
| `tls_verify` | BOOLEAN | Default true. Honoured by `ApiConnectorSslContextProvider` (#1017): `false` makes execution, test connection and the health probe trust any server certificate and skip hostname verification, with one `WARN` per context build. |
| `auth_method` | `api_auth_method` | Default `NONE`. |
| `auth_credentials_encrypted` | TEXT | AES-256-GCM ciphertext of the auth secret map (API_KEY/BEARER/BASIC/CUSTOM_HEADER); each value inside may be a `vault:` / `aws:` / `azure:` secret reference resolved at use time (#1018). `@JsonIgnore`; never serialized. |
| `oauth2_token_uri` / `oauth2_client_id` / `oauth2_scopes` / `oauth2_audience` / `oauth2_username` | TEXT | Outbound OAuth2 non-secret config (#506), nullable, returnable in GET. |
| `oauth2_client_secret_encrypted` / `oauth2_refresh_token_encrypted` / `oauth2_password_encrypted` | TEXT | AES-256-GCM ciphertext of the outbound OAuth2 secrets, or a secret reference stored verbatim (#1018). `@JsonIgnore`; never serialized (read views expose `oauth2_*_configured` booleans). |
| `mtls_client_cert_pem` | TEXT | Nullable (#1017, Flyway V211). PEM client certificate — the leaf first, then any chain. Not secret, but never returned raw: the read view exposes `mtls_cert_subject`, `mtls_cert_fingerprint_sha256` and `mtls_cert_not_after`, derived at read time. |
| `mtls_client_key_encrypted` | TEXT | Nullable (#1017, Flyway V211). AES-256-GCM ciphertext of the PEM private key (PKCS#8 RSA/EC or PKCS#1 RSA) matching the certificate, or a secret reference stored verbatim (#1018). `@JsonIgnore`; never serialized (the read view exposes `mtls_configured`). Set and cleared together with `mtls_client_cert_pem`. |
| `oauth2_grant_type` | `oauth2_grant_type` | Default `CLIENT_CREDENTIALS`. |
| `oauth2_client_auth` | `oauth2_client_auth` | Default `CLIENT_SECRET_BASIC`. |
| `review_plan_id` / `ai_config_id` | UUID | Bare UUIDs into `core` / `ai`, with no foreign key. Each must belong to the connector's organization: the service refuses any other when it is set or changed (`404 REVIEW_PLAN_NOT_FOUND`, `422 ILLEGAL_AI_CONFIG_BINDING`). An `ai_config_id` sent back unchanged is not checked again, so the id of a configuration deleted since can stay. |
| `ai_analysis_enabled` / `text_to_api_enabled` | BOOLEAN | |
| `require_review_reads` / `require_review_writes` | BOOLEAN | Map safe vs mutating methods to review. |
| `max_response_bytes` | BIGINT | Per-connector response-size cap. Default 10 MiB (AF-521; raised from 1 MiB). Effective cap = min of this and the system-wide `ACCESSFLOW_APIGOV_MAX_RESPONSE_BYTES` ceiling. |
| `is_active` | BOOLEAN | Default true. |
| `health_check_interval_minutes` | INTEGER | Nullable (V205, #891). Scheduled connector-health opt-in: `NULL` = not monitored (the default for every existing row). Set through the connector create / update requests (`≥ 1`, cleared with `clearHealthCheck`, #894); read by `ApiConnectorHealthJob`. |
| `last_probe_status` | `api_connector_health_status` | `UNKNOWN` / `HEALTHY` / `UNHEALTHY` (V205, #891). Default `UNKNOWN`; existing rows read back `UNKNOWN`. Written only by the scheduled probe (#894) through a targeted `UPDATE` — the entity maps it `updatable = false`, so a connector edit never writes back a stale value. `clearHealthCheck` resets it to `UNKNOWN`. |
| `last_probe_at` | TIMESTAMPTZ | Nullable (V205, #891). When the last scheduled probe finished. Written only by the scheduled probe (#894). |
| `consecutive_probe_failures` | INTEGER | Default `0` (V205, #891). Run length of failed scheduled probes, reset to `0` on success or `clearHealthCheck` (#894). The connector flips to `UNHEALTHY` when it reaches `ACCESSFLOW_APIGOV_HEALTH_FAILURE_THRESHOLD`. |
| `calls_per_minute` / `calls_per_day` | INTEGER | Nullable (V206, #971). Connector-wide call-rate limits; `NULL` = unlimited (the default for every existing row). `CHECK > 0` when set. Set through the connector create / update requests, where `0` clears the limit. Enforced at execution by `ApiConnectorRateLimiter` (#972) — see `docs/17-api-governance.md` → Connector rate limits. |
| `per_user_share_percent` | INTEGER | Nullable (V206, #971). The share of each connector-wide limit one user may consume; `NULL` = no per-user cap. `CHECK BETWEEN 1 AND 100`. |
| `cost_per_call_micros` | BIGINT | Nullable (V206, #971). Accounting cost of one executed call, in **micros of one unlabelled unit** (no currency, no FX); `NULL` = calls cost nothing. `CHECK >= 0`. |
| `monthly_budget_micros` | BIGINT | Nullable (V206, #971). Month-to-date spend ceiling in the same unit; `NULL` = no budget. `CHECK > 0` when set. |
| `budget_exceeded_notified_month` | DATE | Nullable (V206, #971). First day of the UTC month in which the budget-exhausted notification was last sent — the one-shot-per-month guard (the `deployment_requests.release_notified_at` precedent). Never settable through the connector API; the entity maps it `updatable = false` and the accrual path (#973) writes it through a targeted `UPDATE`. |
| `credentials_rotated_at` | TIMESTAMPTZ | Nullable (V212, #1019). When the connector's secrets were last set: on create when any secret is supplied, on update when a non-blank secret is sent (clearing one does not restamp), on `POST /api-connectors/{id}/rotate-credentials`. The migration backfills `created_at` for every connector whose `auth_method <> 'NONE'`. Drives the read-time `credentials_stale` flag. The entity maps it `updatable = false`; changes go through a targeted `UPDATE` that also clears `secret_stale_notified_at`. |
| `secret_stale_notified_at` | TIMESTAMPTZ | Nullable (V212, #1019). When the `API_CONNECTOR_SECRET_STALE` warning was sent for the current episode — the once-per-episode guard (the `release_notified_at` precedent). Stamped by `ApiConnectorSecretAgeJob` through a conditional `UPDATE … WHERE secret_stale_notified_at IS NULL AND credentials_rotated_at = <the value it evaluated>` (so a rotation that commits mid-check is never marked as warned), cleared whenever `credentials_rotated_at` moves. `updatable = false`. |
| `pagination_defaults` | JSONB | Nullable (V222, #977). Fallback pagination config for operations with no `api_operation_pagination` row; same JSON shape as that table's `config`. `NULL` = no default strategy. Applies only to operations the catalog classes as reads; set through `PUT /api-connectors/{id}` (#980). |
| `created_at` | TIMESTAMPTZ | |

## api_schemas (AF-500)

Uploaded schema documents per connector; the normalized operation catalog is cached on the row.
Enum `api_schema_type` (`OPENAPI`/`WSDL`/`GRAPHQL_SDL`/`GRPC_PROTO`/`POSTMAN_COLLECTION` — the last
added by V122, #612).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. |
| `schema_type` | `api_schema_type` | |
| `raw_content` / `source_url` | TEXT | One of: uploaded body or fetched URL. For `POSTMAN_COLLECTION` the stored body is the parser's **redacted** copy — every `event` script block and every auth credential array removed (#612) — never the export as uploaded. |
| `parsed_operations` | JSONB | Cached `ApiOperation[]` (operationId, verb, path, summary, write, requestSchema, responseSchema, tags, deprecated — the last two OpenAPI-only, null elsewhere; the two schemas are populated by the gRPC-proto and Postman parsers, and are *inferred from examples* for Postman). Always the **complete** parsed catalog, even when an import filter is set. Default `[]`. |
| `operation_filter` | JSONB | Nullable (AF-614). Import-time operation filter — `include_paths`/`exclude_paths`, `include_verbs`/`exclude_verbs`, `include_operation_ids`/`exclude_operation_ids`, `include_tags`/`exclude_tags` (all string arrays), `exclude_deprecated` (bool) — the same snake_case keys as the API body. Applied on the read path by `listOperations`; re-editable without re-uploading. `NULL` = no filter = pre-AF-614 behaviour. |
| `operation_count` | INTEGER | **Post-filter** (kept) operation count. Equals the full catalog size when `operation_filter` is `NULL`. |
| `detected_auth_method` | `api_auth_method` | Nullable (V123, #612). The auth scheme the uploaded document itself declared — Postman collections carry one; `NULL` for every other schema type and for rows predating the column. A hint telling the admin what to configure on the connector; **no credential value from the document is ever stored**. |
| `refresh_interval_minutes` | INTEGER | Nullable (V205, #891). Scheduled schema-refresh opt-in for a `source_url` schema: `NULL` = never refreshed (the default for every existing row). Read by `ApiSchemaRefreshJob` (#893), written on upload and by `PUT …/refresh-policy`; only valid with a `source_url`. |
| `auto_accept_additions` | BOOLEAN | `NOT NULL DEFAULT FALSE` (V216, #1329). Opt-in: a refresh whose full, unfiltered diff is only added **read** operations accepts its revision with no admin. Written by `PUT …/refresh-policy`; only valid with a `source_url`. |
| `current_revision_id` | UUID | Nullable (V205, #891). Pointer to the `api_schema_revisions` row last accepted — no FK, stamped only by the accept chokepoint (#893): the accept endpoint, or a refresh of a schema with `auto_accept_additions` (#1329). The refresh job never rewrites `parsed_operations` any other way. |
| `last_refresh_at` | TIMESTAMPTZ | Nullable (V205, #891). When the last refresh (scheduled or manual) ran, successful or not. |
| `last_refresh_error` | TEXT | Nullable (V205, #891). Fetch/parse error of the last refresh (#893, truncated to 1,024 characters), `NULL` after a successful one. |
| `created_at` | TIMESTAMPTZ | |

## api_schema_revisions (#891)

Append-only, hash-deduplicated history of a schema's parsed catalog (V205, epic #890). A refresh
that fetches content already seen bumps `last_seen_at` on the existing row instead of inserting.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `schema_id` | UUID | FK → `api_schemas` `ON DELETE CASCADE`. |
| `connector_id` | UUID | Denormalized owning connector (no FK — the schema FK already cascades). |
| `content_hash` | CHAR(64) | SHA-256 hex over the canonical parsed-catalog JSON, computed only by `apigov.internal.schema.OperationCatalogDiff.contentHash` (#892). `UNIQUE (schema_id, content_hash)` (`uq_api_schema_revisions_hash`). |
| `raw_content` | TEXT | Nullable. The fetched document. |
| `parsed_operations` | JSONB | Complete `ApiOperation[]` catalog of this revision. Default `[]`. |
| `operation_count` | INTEGER | Full (pre-filter) catalog size. Default `0`. |
| `fetched_at` | TIMESTAMPTZ | First time this content was fetched. |
| `last_seen_at` | TIMESTAMPTZ | Most recent fetch that returned this content. |
| `accepted_at` / `accepted_by` | TIMESTAMPTZ / UUID | Nullable. Set when the revision is accepted; `accepted_by` is a bare UUID (no FK). An auto-accept (#1329) sets `accepted_at` and leaves `accepted_by` `NULL` — the API reports it as `auto_accepted`. |
| `version` | BIGINT | Optimistic lock (`@Version`), default `0` — a refresh bumping `last_seen_at` and an admin accept never overwrite each other. |

Index `idx_api_schema_revisions_schema (schema_id, fetched_at DESC)`.

## api_schema_drift_findings (#891)

One row per operation-level difference between a fetched revision and the accepted catalog (V205,
epic #890). Enums `api_schema_drift_kind` (`OPERATION_ADDED` / `OPERATION_REMOVED` /
`SHAPE_CHANGED` / `DEPRECATED` / `CLASSIFICATION_FLIPPED`) and `api_schema_drift_status` (`OPEN` /
`ACCEPTED` / `DISMISSED`).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID (no FK), org-scoped. |
| `connector_id` | UUID | Owning connector (no FK — cascades via the schema). |
| `schema_id` | UUID | FK → `api_schemas` `ON DELETE CASCADE`. |
| `revision_id` | UUID | FK → `api_schema_revisions` `ON DELETE CASCADE`. |
| `kind` | `api_schema_drift_kind` | |
| `operation_id` | VARCHAR(512) | The catalog operation the finding is about. |
| `detail` | JSONB | Before/after projection of the operation and the affected grant ids. Default `{}`. |
| `affected_grant_count` | INTEGER | User and group grants whose `allowed_operations` names the operation — computed for `OPERATION_REMOVED` only, `0` for every other kind. Default `0`. |
| `status` | `api_schema_drift_status` | Default `OPEN`. |
| `created_at` | TIMESTAMPTZ | |
| `resolved_at` / `resolved_by` | TIMESTAMPTZ / UUID | Nullable. `resolved_by` is a bare UUID (no FK). A `DISMISSED` row with no `resolved_by` was closed by the system when the upstream returned to the governed document; it does not stop the same drift being reported again, while an admin's dismissal does (#1309). |
| `version` | BIGINT | Optimistic lock (`@Version`), default `0` — a drift scan and an admin accept/dismiss both write `status`, so a stale save fails instead of overwriting. |

Index `idx_api_schema_drift_findings_connector (connector_id, status, created_at DESC)`.

## api_connector_health_checks (#891)

History of scheduled connector probes (V205, epic #890); the latest outcome is summarised on
`api_connectors.last_probe_*`. One row per scheduled probe (#894) — the admin *test connection*
action never writes here. Rows older than `ACCESSFLOW_APIGOV_HEALTH_HISTORY_RETENTION` (default
`P7D`) are deleted at the end of each `ApiConnectorHealthJob` tick.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. |
| `checked_at` | TIMESTAMPTZ | |
| `success` | BOOLEAN | |
| `message` | TEXT | Nullable. Failure reason or probe summary, truncated to 1 024 characters. |
| `duration_ms` | INTEGER | Default `0`. |

Index `idx_api_connector_health_checks_connector (connector_id, checked_at DESC)`.

## api_connector_user_permissions (AF-500)

Per-user, per-connector grants — how an admin shares governed connectivity with the team. Mirrors
`datasource_user_permissions`.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. Unique with `user_id`. |
| `user_id` | UUID | Bare UUID. |
| `can_read` / `can_write` / `can_break_glass` | BOOLEAN | |
| `can_override_variables` | BOOLEAN NOT NULL DEFAULT FALSE | AF-613. May supply per-request overrides for the connector's overridable dynamic variables. A capability distinct from submitting; never conferred by a JIT access grant. |
| `expires_at` | TIMESTAMPTZ | JIT expiry (nullable). An approved access request writes its own `expires_at` here. A row that lasts longer than the request that wrote it, or has no expiry, has been granted or extended by an admin since, and stays when that request expires or is revoked (see [docs/05-backend.md](05-backend.md) → "JIT time-bound access requests"). |
| `allowed_operations` | TEXT[] | Operation-id subset the user may call (null = all). |
| `restricted_response_fields` | TEXT[] | Dot-paths masked in responses for this user (legacy FULL masks; merged with `api_connector_masking_policy` since AF-518). A JIT approval that replaces a time-boxed row keeps them. |
| `created_by` | UUID | |
| `created_at` | TIMESTAMPTZ | |

## api_connector_group_permissions (AF-530, Flyway V111)

Per-**group**, per-connector grants; every member inherits the grant. Parallel table to
`api_connector_user_permissions`, keyed on `group_id`. A user's effective connector permission is the
most-permissive union of their direct grant and every unexpired group grant — resolved by
`EffectiveApiConnectorPermissionResolver` (flags OR-ed, `allowed_operations` unioned,
`restricted_response_fields` intersected), which every connector enforcement point (submit-time
permission check, response-field masking, text-to-API access, admin visibility) routes through.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | FK → `organizations` `ON DELETE CASCADE`. |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. Unique with `group_id`. |
| `group_id` | UUID | FK → `user_groups` `ON DELETE CASCADE`. |
| `can_read` / `can_write` / `can_break_glass` | BOOLEAN | |
| `can_override_variables` | BOOLEAN NOT NULL DEFAULT FALSE | AF-613. OR-merged with the direct grant like the other flags. |
| `expires_at` | TIMESTAMPTZ | JIT expiry (nullable), honoured per grant. |
| `allowed_operations` | TEXT[] | Operation-id subset (null = all). |
| `restricted_response_fields` | TEXT[] | Dot-paths masked in responses. |
| `created_by` | UUID | |
| `created_at` | TIMESTAMPTZ | |
| `version` | BIGINT NOT NULL DEFAULT 0 | Optimistic lock. |

Unique `(connector_id, group_id)`; index on `(connector_id)`.

## api_connector_masking_policy (AF-518)

Per-connector response-masking policies (migration V108), mirroring `masking_policy` (AF-381) adapted
to non-tabular API responses. A submitter in any reveal list sees the unmasked value.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID. |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. |
| `matcher_type` | ENUM `api_masking_matcher_type`: `SCHEMA_FIELD` \| `JSON_PATH` \| `XML_PATH` \| `REGEX` | How `field_ref` targets the field. |
| `operation_id` | TEXT | Required for `SCHEMA_FIELD` (validated in the service); null otherwise. |
| `field_ref` | TEXT | The schema field / JSON dot-path / XPath / regex. |
| `strategy` | ENUM `masking_strategy` | Reused from AF-381, including the configurable strategies of #944. |
| `strategy_params` | JSONB | Strategy tuning (e.g. `visible_suffix`), same keys and save-time validation as `masking_policy.strategy_params`. Default `{}`. |
| `reveal_to_roles` | TEXT[] | |
| `reveal_to_group_ids` | UUID[] | |
| `reveal_to_user_ids` | UUID[] | |
| `enabled` | BOOLEAN | Default `true`. |
| `version` | BIGINT | Optimistic lock. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

Index `idx_api_masking_policy_connector_enabled (organization_id, connector_id, enabled)` backs the
per-execution resolution scan.

**`api_masking_matcher_type` values:** `SCHEMA_FIELD` (operation + field via the parsed catalog,
resolved to a JSON dot-path), `JSON_PATH` (dot-path into a JSON body, descending arrays), `XML_PATH`
(XPath into an XML/SOAP body, XXE-hardened), `REGEX` (regex over a JSON/text body; first capture
group or whole match masked).

## api_connector_classification_tag (AF-518)

Per-connector data-classification tags (migration V108), mirroring `data_classification_tag`
(AF-447). One row per (object, classification).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID. |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. |
| `operation_id` | TEXT | Null = a connector-level tag (no derived masking). |
| `field_ref` | TEXT | The schema field / JSON path / XPath / regex. |
| `matcher_type` | ENUM `api_masking_matcher_type` | |
| `classification` | ENUM `data_classification` | Reused from AF-447. |
| `note` | TEXT | Optional. |
| `version` | BIGINT | Optimistic lock. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

Unique index `uq_api_classification_tag_object_class (organization_id, connector_id,
COALESCE(operation_id,''), field_ref, classification)` (COALESCE collapses NULL so duplicate
connector-level tags are rejected too). Tagging a field auto-derives a masking policy and raises the
apigov AI analyzer's risk for calls to the operation.

## api_connector_variables (AF-613)

Per-connector **dynamic variables** (migration V121): named expressions evaluated at execution time
and substituted into headers, path, query and body via `{{name}}` placeholders — request signing,
nonces, timestamps, idempotency keys. Resolved after connector auth, so an expression may sign the
finished `Authorization` header.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID. |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. |
| `name` | TEXT | The placeholder key, referenced as `{{name}}`. `^[A-Za-z][A-Za-z0-9_]{0,63}$` — dot-free, so it can never shadow the `request.` / `var.` namespaces. |
| `kind` | ENUM `api_variable_kind` | `CONSTANT`, `UUID`, `TIMESTAMP`, `EPOCH_MILLIS`, `RANDOM_HEX`, `HASH`, `HMAC`, `ENCODE`. |
| `expression` | TEXT | The input template, itself placeholder-expanded. Required, optional or forbidden per kind. |
| `algorithm` | ENUM `api_variable_algorithm` | `HMAC_SHA256`/`HMAC_SHA512` for `HMAC`; `SHA256`/`MD5` for `HASH`; null otherwise. |
| `encoding` | ENUM `api_variable_encoding` | `HEX` / `BASE64` / `BASE64URL` (unpadded, RFC 7515 shape). |
| `secret_encrypted` | TEXT | AES-256-GCM shared key for `HMAC`. `@JsonIgnore`; never returned in a GET, never logged. |
| `target` | TEXT | Optional auto-injection site: `header:<Name>` or `query:<name>`, applied after substitution. No whole-body form. |
| `overridable` | BOOLEAN NOT NULL DEFAULT false | Opts the variable into per-request overrides. Deny by default. |
| `description` | TEXT | Shown to submitters alongside the placeholder. |
| `sort_order` | INT NOT NULL DEFAULT 0 | Evaluation order tie-break. |
| `version` | BIGINT | Optimistic lock. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

Unique index `uq_api_connector_variable_name (organization_id, connector_id, name)` — mandatory, or
`{{name}}` would be ambiguous. Index on `(organization_id, connector_id, sort_order)` backs the
per-execution scan already in evaluation order. `CONSTRAINT ck_acv_override_no_secret CHECK (NOT
(overridable AND secret_encrypted IS NOT NULL))` — a secret-bearing variable must never be
overridable, and that rule must survive a manual data fix, so it is belt-and-braces with the
service-layer check.

Ordering deliberately deviates from the AF-518 child-table idiom (`ORDER BY created_at`). Masking
policies are order-insensitive — they all apply — whereas variable evaluation order is observable,
and `created_at` defaults to `CURRENT_TIMESTAMP`, which is transaction-constant in Postgres, so two
rows inserted in one transaction would tie exactly. `(sort_order, created_at, id)` is a total order.

## api_requests (AF-500)

Governed API calls (migration V101), mirroring `query_requests`. Reuses the shared `query_status` /
`submission_reason` enum types.

> **Replay and response diff (#886, #887) add no columns.** A replay is an ordinary new row; its
> provenance (`trigger=replay`, `original_api_request_id`, `dropped_variable_override_count`) lives in
> the `API_REQUEST_SUBMITTED` row's `audit_log.metadata`. The diff's "previous run" is a read-time
> lookup on `(connector_id, status = EXECUTED)` plus the operation key and `created_at` — nothing is
> stamped at execution. See [docs/17 §8](17-api-governance.md#8-replay--response-diff-epic-885).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `connector_id` / `organization_id` / `submitted_by` | UUID | Bare UUIDs. |
| `on_behalf_of_user_id` | UUID nullable | V176 (#874) — the human an API-key submitter acted for; a second submitter identity for the self-approval ban and the review-queue exclusion. No FK. NULL for a human submission. |
| `operation_id` | TEXT | Null for a free-form call. |
| `verb` | VARCHAR(16) | HTTP method / GraphQL op / gRPC method. |
| `request_path` | TEXT | |
| `request_headers` | JSONB | The headers the submitter typed, stored as sent. A value may be a credential, so only the submitter can read them back (#1456). |
| `variable_overrides` | JSONB NOT NULL DEFAULT `'{}'` | AF-613. Submitter-supplied values for connector variables marked `overridable`. Persisted rather than transient because a reviewer approves what is stored and submit → review → execute is asynchronous. Immutable after submit. |
| `request_body` | TEXT | Raw text, or the base64 of a binary/file body (#517). |
| `body_type` | `api_body_type` | How the body is composed (#517, AF-517): `NONE` / `RAW` / `FORM_DATA` / `FORM_URLENCODED` / `BINARY`. Default `RAW`. |
| `request_content_type` | TEXT | Content-Type for a `RAW` body (#517). |
| `query_params` | JSONB | Key/value query parameters appended to the URL (#517). Default `{}`. |
| `form_fields` | JSONB | `[{key,type(TEXT\|FILE),value,filename,contentType}]` for `FORM_DATA` / `FORM_URLENCODED` bodies; file parts carry base64 (#517). Default `[]`. |
| `binary_filename` | TEXT | Filename of a `BINARY` body (#517). |
| `is_write` | BOOLEAN | Read/write classification (drives review routing). |
| `status` | `query_status` | Lifecycle. |
| `submission_reason` | `submission_reason` | `EMERGENCY_ACCESS` = break-glass; `RECURRING` = an occurrence of a recurring series (#979). |
| `justification` / `ai_analysis_id` / `scheduled_for` / `required_approvals` | — | |
| `throttled_until` | TIMESTAMPTZ | Nullable (V206, #971). When an `APPROVED` request deferred by a connector rate limit may next be retried. A throttled request **stays `APPROVED`** — there is no `THROTTLED` status, and the shared `query_status` enum is untouched. Partial index `idx_api_requests_throttled ON (throttled_until) WHERE status = 'APPROVED' AND throttled_until IS NOT NULL` backs the retry scan (#972). |
| `execution_started_at` | TIMESTAMPTZ | Nullable (V224). The execution claim: stamped in its own committed transaction just before the first upstream call. On an `APPROVED` row it means "sent, or about to be sent, outcome not recorded", so no path sends the request again; a deferral by a rate limit does not set it. Kept after the run ends. `StrandedApiExecutionJob` records a claim whose run died as `FAILED`. Partial indexes `idx_api_requests_stranded_execution ON (execution_started_at) WHERE status = 'APPROVED' AND execution_started_at IS NOT NULL` and `idx_api_requests_unclaimed_occurrence` (approved occurrences that were never claimed) back its scan. |
| `throttle_count` | INTEGER NOT NULL DEFAULT 0 | V206, #971. How many times the request has been deferred by a rate limit. |
| `cost_micros` | BIGINT | Nullable (V206, #971). Snapshot of the connector's `cost_per_call_micros` charged when the request executed or failed, times `pages_fetched` for a paginated one (#980); `NULL` = unpriced (or not run). A later price change never rewrites it. Stamped by `ApiExecutionRecorder` (#973). |
| `recurrence_rule` | TEXT | Nullable (V222, #977). Cadence of a recurring series, on its **parent** row: a 6-field cron expression in UTC or an ISO-8601 duration, as on `query_requests`. Set at submission and immutable (#979). |
| `recurrence_until` | TIMESTAMPTZ | Nullable (V222, #977). When the series expires; required with a rule (service-enforced). |
| `recurrence_next_run_at` | TIMESTAMPTZ | Nullable (V222, #977). Scheduler cursor: when the next occurrence is due; `NULL` = not recurring, or a series that completed, was halted or was cancelled. Partial index `idx_api_requests_recurrence_due ON (recurrence_next_run_at) WHERE recurrence_next_run_at IS NOT NULL` backs the due scan. |
| `recurrence_halted_reason` | TEXT | Nullable (V222, #977). Set only when a series is halted fail-closed, to one of the codes `ORGANIZATION_DISABLED`, `SUBMITTER_INACTIVE`, `CONNECTOR_INACTIVE`, `PERMISSION_LOST`, `PERMISSION_EXPIRED`, `OPERATION_REMOVED`, `OPERATION_MISMATCH` (the stored call is no longer the operation it names), `BUDGET_EXHAUSTED`, `RULE_INVALID` (#979). The series keeps status `APPROVED`. |
| `recurring_parent_id` | UUID | Nullable FK → `api_requests(id)` (V222, #977). Set on **occurrence** rows: the series parent. Partial index `idx_api_requests_recurring_parent ON (recurring_parent_id, created_at DESC) WHERE recurring_parent_id IS NOT NULL` backs the occurrence history. |
| `resubmission_of_id` | UUID | Nullable FK → `api_requests(id)` `ON DELETE SET NULL` (V231, #1456). The submitter's own declined request that this one replaces; display data, never set by a replay. Partial index `idx_api_requests_resubmission_of ON (resubmission_of_id, created_at DESC) WHERE resubmission_of_id IS NOT NULL` backs `resubmitted_as_id`. |
| `trace_id` / `span_id` | TEXT | W3C trace context ids generated at submit, propagated as `traceparent` on execution, and filterable (#517, AF-517). Indexed `(organization_id, trace_id)` and `(organization_id, span_id)`. |
| `response_status_code` / `response_duration_ms` / `response_bytes` / `response_truncated` | — | Execution metadata. |
| `pages_fetched` | INTEGER | Nullable (V222, #977). How many upstream pages were merged into the snapshot; `NULL` = the request ran as a single call (#980). |
| `pagination_stop_reason` | TEXT | Nullable (V222, #977). Why the page loop stopped: `END` / `MAX_PAGES` / `BYTE_CAP` / `RATE_LIMIT` / `UPSTREAM_ERROR` / `TIME_LIMIT` (the last two since #980). Every value but `END` also sets `response_truncated`. `NULL` = single call. |
| `response_snapshot` | TEXT | Size-capped, field-masked response body (immutable). |
| `response_content_type` | TEXT | Upstream `Content-Type` of the captured response — lets the stored snapshot be downloaded in its correct format (#517). |
| `error_message` / `submitted_ip` / `submitted_user_agent` | — | |
| `version` | BIGINT | `@Version` optimistic lock. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

## api_operation_pagination (#977)

Per-operation pagination config of an API connector (V222, epic #976), overriding
`api_connectors.pagination_defaults`. It is its own table rather than part of
`api_schemas.parsed_operations` because a config stored there would be lost: an upload adds a new
`api_schemas` row that becomes the catalog, and accepting a revision overwrites the column. A row whose
operation has left the catalog is orphaned, not an error: it is kept, and still applies to a request that
names the operation. Written through `/api-connectors/{id}/operations/pagination` and read on every execution (#980).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE`. |
| `operation_id` | TEXT NOT NULL | Operation id in the governed catalog. No FK: the catalog is JSONB. |
| `config` | JSONB NOT NULL | The serialized `ApiPaginationConfig`: strategy (`CURSOR` / `OFFSET` / `LINK_HEADER`), cursor path and parameter, offset and limit parameters, page size, items path, max pages. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

`UNIQUE (connector_id, operation_id)` (`uq_api_operation_pagination_connector_operation`).

## api_call_templates (#977)

Saved API calls (V222, epic #976), the `query_templates` shape around the composition columns of
`api_requests`. A template stores the **composition only** — never variable overrides, a
justification, a schedule or a recurrence. The API is
[`/api-call-templates`](04-api-spec.md#api-call-templates-978) (#978). Enum
`api_call_template_visibility` (`PRIVATE` = only the owner can read it / `TEAM` = every user in the
organization can); only the owner may change or delete a template.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | FK → `organizations` `ON DELETE CASCADE`. |
| `owner_id` | UUID | FK → `users` `ON DELETE CASCADE`. |
| `connector_id` | UUID | Nullable FK → `api_connectors` `ON DELETE SET NULL` — the optional pinned connector; a template outlives it. |
| `name` | VARCHAR(128) NOT NULL | |
| `description` | VARCHAR(1000) | Nullable. |
| `tags` | TEXT[] NOT NULL DEFAULT `ARRAY[]::TEXT[]` | Free-form tags. |
| `visibility` | `api_call_template_visibility` NOT NULL | |
| `operation_id` / `verb` / `request_path` / `request_headers` / `query_params` / `body_type` / `request_content_type` / `request_body` / `form_fields` / `binary_filename` | — | Same types and defaults as on `api_requests`. |
| `version` | BIGINT | `@Version` optimistic lock. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

Unique index `(organization_id, owner_id, LOWER(name))`: one owner cannot have two templates with
the same case-insensitive name, but two owners can. Filter indexes on `(organization_id, owner_id)`,
`(organization_id, visibility)` and `(organization_id, connector_id) WHERE connector_id IS NOT NULL`;
GIN index on `tags`.

## api_call_template_versions (#977)

Immutable version history of `api_call_templates` (V222), the `query_template_versions` shape. Rows
are INSERT-only. Enum `api_call_template_change_type` (`CREATED` / `UPDATED` / `RESTORED`).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `template_id` | UUID | FK → `api_call_templates` `ON DELETE CASCADE` — deleting a template discards its history. |
| `organization_id` | UUID NOT NULL | Denormalised so version reads can filter by organization without a join. |
| `version_number` | INTEGER NOT NULL | Per-template sequence starting at 1. |
| `connector_id` | UUID | Nullable, no FK — the pinned connector at snapshot time. |
| `name` … `binary_filename` | — | Snapshot of the template's descriptive and composition columns. The snapshot's `visibility` is history, never an access-control input. |
| `change_type` | `api_call_template_change_type` NOT NULL | |
| `author_id` | UUID NOT NULL | Who saved or restored. No FK, so deleting a user never rewrites a snapshot. |
| `created_at` | TIMESTAMPTZ | |

Unique index `(template_id, version_number)`, the race safety-net for `max + 1` numbering. It also
serves the newest-first history read, so there is no separate index on `template_id`.

## api_connector_usage_daily (#971)

Daily per-user usage and spend rollup per connector, the read model behind connector budgets and the
usage endpoint (epic #970). One row per `(connector, user, UTC date)`; the day boundary is computed in
Java from the injected `Clock`, never with `date_trunc` (which buckets in the session time zone).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID (no FK), the `grant_usage_summary` convention for a derived rollup. |
| `connector_id` | UUID | FK → `api_connectors` `ON DELETE CASCADE` — a deleted connector takes its rollup with it. |
| `user_id` | UUID | Bare UUID (no FK). |
| `usage_date` | DATE | UTC calendar day. |
| `calls` / `failed_calls` / `throttled_calls` | BIGINT NOT NULL DEFAULT 0 | `calls` counts every attempted upstream call that day (executed **and** failed); `failed_calls` is the subset of `calls` that failed — no HTTP response at all (connection error, timeout, a failed OAuth2 token fetch or variable resolution, an unbuildable request, a gRPC call); an upstream `4xx` / `5xx` is an executed call; `throttled_calls` counts rate-limit **deferrals** — every refused pass through the limiter, so one request re-throttled on each retry counts several times — which never reach the upstream and are not in `calls`. |
| `spend_micros` | BIGINT NOT NULL DEFAULT 0 | Spend accrued that day — the connector's `cost_per_call_micros` × units for each executed or failed call (break-glass included); throttled calls add nothing. Written only by `DefaultApiConnectorUsageService.accrue` in the execution transaction (#973). |
| `updated_at` | TIMESTAMPTZ NOT NULL | |

`UNIQUE (connector_id, user_id, usage_date)` (`uq_api_connector_usage_daily_key`) is the upsert
target; `idx_api_connector_usage_daily_org_connector_date` indexes `(organization_id, connector_id,
usage_date)`. No `@Version`: rows are written only by one atomic `INSERT … ON CONFLICT
… DO UPDATE SET calls = calls + EXCLUDED.calls, …` that adds deltas, so concurrent writers never lose
an increment.

## api_review_decisions (AF-500)

Per-stage reviewer decisions on an API request (mirror of `review_decisions`). `decision` reuses the
shared `decision` enum; unique `(api_request_id, reviewer_id, stage)` backstops idempotency. FK
`api_request_id` → `api_requests` `ON DELETE CASCADE`. Nullable `reviewer_role_name` (V208, #1368)
records the role the reviewer held when deciding — see
[Reviewer role at decision time](#reviewer-role-at-decision-time).

## api_routing_policies (AF-500)

Attribute-based routing for API calls (enum `api_routing_action`:
`AUTO_APPROVE`/`AUTO_REJECT`/`REQUIRE_APPROVALS`/`ESCALATE`). `conditions` JSONB constrains
`write`/`verbs`/`operations`/`minRiskLevel`, and since #973 the connector's month-to-date budget —
`budgetExhausted` (boolean; `true` matches at ≥ 100 % of `monthly_budget_micros`, `false` matches
under it or when the connector has no budget or price) and `minBudgetUsedPercent` (integer; matches
only a budgeted, priced connector at or past it); lowest `priority` wins; `connector_id` null = all.
`priority` is **not** unique: equal priorities are evaluated by `created_at`, then `id`. V218 (#1330)
adds `updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP` and `version BIGINT NOT NULL DEFAULT 0` (JPA `@Version`, the
optimistic lock behind the admin API's `409 API_ROUTING_POLICY_CONCURRENT_UPDATE`). No FK ties a row
to its connector; `DefaultApiConnectorAdminService.delete` removes a connector's scoped policies.
Rows are written through `/admin/api-routing-policies`, which stores exactly these six keys.

**Extensions (V101).** `ai_analyses.query_request_id` becomes nullable and `api_request_id` is added
(CHECK exactly-one), keeping AI token-budget accounting unified. `break_glass_events` gains
`api_request_id` + `connector_id`, and `query_request_id` / `datasource_id` become nullable, so a
break-glass retro-review can target an API request.

---

## Deployment governance (`deploygov`, #684–#742 / epic #682)

Migrations **V149** (definitions) and **V150** (request pipeline) lay the persistence foundation of
the `deploygov` module: gate CI/CD deployments behind AccessFlow approval workflows. New pg enums
(`snake_case`, no `_enum` suffix): `pipeline_provider`
(`GITHUB_ACTIONS`/`GITLAB_CI`/`AZURE_PIPELINES`/`JENKINS`/`CIRCLECI`/`BITBUCKET_PIPELINES`/`GENERIC`),
`freeze_behavior` (`HOLD`/`REJECT`), `deployment_outcome` (`SUCCEEDED`/`FAILED`/`ROLLED_BACK`),
and — from **V154** (#693) — `deployment_rollback_review_status` (`PENDING_REVIEW`/`REVIEWED`).
The shared `query_status` / `submission_reason` / `decision` / `api_routing_action` types are reused
verbatim, exactly as the apigov tables do. Cross-module references (`organization_id`,
`review_plan_id`, `ai_config_id`, `submitted_by`, `user_id`, `created_by`, `query_request_id`) are
bare UUIDs (no FK);
the group-permission table keeps the real FKs of its V111 template. **V151** seeds the
`DEPLOYMENT_PIPELINE_MANAGE` (ADMIN) and `DEPLOYMENT_REVIEW` (ADMIN + REVIEWER) permissions.
**V156** (#741) adds free-form environment `tags` and the `deployment_environment_versions`
current-version projection. **V157** (#742) adds `deployment_requests.executed_at` — the drift
math's time axis. **V177** (#877, epic #870) adds `deployment_environments.datasource_id` and
makes `sort_order` a real, unique promotion ladder. **V207** (#1023, epic #1022) adds the
post-deployment verification storage: `deployment_environments.verification`, the
`deployment_requests.verification_*` columns, the `deployment_verifications` samples table and the
`verification_status` / `verification_check_kind` enums; **V215** (#1331) adds
`deployment_verifications.source` / `step_key` and the `verification_sample_source` enum for
pipeline-pushed samples. **V210** (#1030, epic #1029) adds the
`deployment_request_queries` link table.

The feature narrative — lifecycle, gate contract, freeze-window semantics, CI wrappers — is
[18-deployment-governance.md](18-deployment-governance.md).

### deployment_pipelines

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID. Unique with `name`. |
| `name` | VARCHAR(255) | |
| `provider` | `pipeline_provider` | CI/CD system the pipeline runs on. |
| `repository_url` / `project_ref` | TEXT | Provider-side repository URL and project identifier (owner/repo, GitLab project path, Azure org/project, Jenkins job path, …). |
| `review_plan_id` | UUID | Nullable — shared `review_plans` row governing approvals. |
| `ai_analysis_enabled` | BOOLEAN DEFAULT TRUE | |
| `ai_config_id` | UUID | Nullable per-pipeline AI config override. No foreign key; when it is set or changed it must be a configuration of the pipeline's organization, or the save answers `422 ILLEGAL_AI_CONFIG_BINDING`. An id sent back unchanged is not checked again, so the id of a configuration deleted since can stay. |
| `is_active` | BOOLEAN DEFAULT TRUE | |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

### deployment_environments

Promotion environments per pipeline (`pipeline_id` FK `ON DELETE CASCADE`, unique
`(pipeline_id, name)`, ordered by `sort_order`): `require_review` (default TRUE), nullable
`required_approvals` / `review_plan_id` per-environment overrides, `allow_break_glass`
(default FALSE), `created_at`, and — from **V156** (#741) — `tags TEXT[] NOT NULL DEFAULT
ARRAY[]::TEXT[]` with a GIN index (`idx_deployment_environments_tags_gin`). Tags are free-form
labels (customer, region, tier, …) capped in Java at 10 per environment / 32 chars each,
mirroring `query_templates.tags` (AF-364); a customer-specific target is simply its own
environment row tagged accordingly (e.g. `prod-acme` tagged `acme`) — there is no customer
entity and no fixed semantics on tag values.

**V177** (#877, epic #870) makes environments usable as schema-promotion targets:

- `datasource_id UUID` — nullable, **bare UUID with no FK** (the module's V149 convention, like
  `review_plan_id`), indexed by `idx_deployment_environments_datasource_id`. The datasource the
  environment's schema changes land on; `NULL` is a deploy-only environment, so every pre-#877
  behaviour is untouched. The admin service validates the binding at write time through the
  org-scoped datasource lookup (a cross-org id reads as `404 DATASOURCE_NOT_FOUND`); reads never
  re-validate, so a datasource deleted later leaves the id dangling and the UI shows the raw id.
- `CONSTRAINT uq_deployment_environments_pipeline_sort_order UNIQUE (pipeline_id, sort_order)`.
  V149 declared `sort_order INTEGER NOT NULL DEFAULT 0` with no uniqueness and the service defaulted
  it to `0`, so every environment sat at `0` unless an admin typed a number — a "lower-ordered
  environments must be applied" gate would have evaluated the empty set and failed **open**. V177
  first **backfills** each pipeline's rows to distinct, contiguous values from `0` in their current
  `(sort_order, name)` order (a hand-typed `10/20/30` becomes `0/1/2`), then adds the constraint.
  From here on the service appends an omitted `sort_order` at `max + 1` and rejects an explicit
  duplicate with `409 DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT` (pre-checked, and the raced unique
  violation is translated to the same code).

**V202** (#990, epic #989) adds `change_ticket_required BOOLEAN NOT NULL DEFAULT FALSE` — same
shape as `allow_break_glass`. It marks an environment whose deployments must carry an approved
external change ticket (see `deployment_tickets` below). Since #991 the flag makes a ServiceNow /
Jira channel carrying the `DEPLOYMENT_SUBMITTED` trigger open a change ticket for the deployment;
since #992 the inbound decision sync stamps `deployment_tickets.decision`, and since #993 the
deployment gate refuses to release a flagged environment's request until one linked ticket is
`APPROVED` and none is `REJECTED` (break-glass exempt, audited).

**V207** (#1023, epic #1022) adds `verification JSONB` — nullable, no default. `NULL` means
post-deployment verification is off for the environment. When set it holds one
`DeploymentVerificationConfig`, encoded by `DeploymentVerificationConfigCodec`:

```json
{
  "window": "PT15M",
  "sampleInterval": "PT1M",
  "failureThreshold": 3,
  "pipelineFailureThreshold": 1,
  "checks": [
    { "kind": "HTTP_HEALTH", "name": "health", "url": "https://svc.example.com/healthz",
      "expectedStatus": 200, "bodyContains": "ok" },
    { "kind": "PROMQL_THRESHOLD", "name": "error-rate", "prometheusUrl": "https://prom.example.com",
      "query": "sum(rate(http_errors_total[5m]))", "comparator": "LT", "threshold": 0.05,
      "noDataIsFailure": true }
  ]
}
```

Durations are ISO-8601 strings; `kind` is the discriminator (`HTTP_HEALTH` / `PROMQL_THRESHOLD`,
the `verification_check_kind` values) and an unknown kind is a parse error. The stored keys are
camelCase (unlike the snake_case API body) and are frozen — renaming one breaks stored rows.
`pipelineFailureThreshold` (#1331) is optional and absent from every blob stored before it; absent
means pipeline-pushed samples use `failureThreshold`. A check may carry an optional `credential`
(#1333), absent from every check stored before it:
`{ "type": "BEARER" | "HEADER", "headerName": "X-Api-Key", "secretEncrypted": "<AES-256-GCM>" }`
(`headerName` only for `HEADER`). The secret is encrypted by `CredentialEncryptionService` before
it reaches the codec — the blob never holds the plaintext, and the admin API never returns
`secretEncrypted`. A
stored config that cannot be parsed is served by the admin API as if verification were off (the
listing must not break on one bad row); the verification runtime decodes the blob itself and treats
a parse failure as a failed verification. The config is copied
onto `deployment_requests.verification_config` when a verification starts, so a later edit never
changes a running verification — the copy carries each credential's ciphertext only, decrypted in
memory just before each fetch, so a running window keeps the credential it started with. The SUCCEEDED outcome report takes the snapshot and
`DeploymentVerificationJob` evaluates it (#1025).

### deployment_freeze_windows

Freeze windows scoped by nullable `pipeline_id` / `environment_id` (FK CASCADE; both null =
org-wide, `organization_id` always set). Either a **one-off** window (`starts_at` + `ends_at`
TIMESTAMPTZ) or a **recurring** weekly one (`days_of_week SMALLINT[]` in ISO-8601 numbering +
wall-clock `start_time`/`end_time` TIME + `timezone`) — `chk_deployment_freeze_window_shape`
enforces exactly one shape. `behavior freeze_behavior` (`HOLD` keeps an approved request
not-releasable; `REJECT` auto-rejects at submission), `reason`, `enabled` (default TRUE).

### deployment_pipeline_user_permissions / deployment_pipeline_group_permissions

Per-user and group-inherited trigger grants, mirroring the `api_connector_*_permissions` pair
(AF-530): `can_trigger`, `can_break_glass`, nullable `expires_at`, `created_by`, unique
`(pipeline_id, user_id)` / `(pipeline_id, group_id)`. The group table adds `organization_id` and a
`version BIGINT` optimistic lock, with real FKs to `organizations` / `user_groups` / `users`.

### deployment_requests

Governed deployment requests (V150), mirroring `api_requests`. `version` is the semantic artifact
version being deployed; the `@Version` optimistic-lock column is `version_lock` to avoid the
collision.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `pipeline_id` / `environment_id` / `organization_id` / `submitted_by` | UUID | Bare UUIDs. |
| `on_behalf_of_user_id` | UUID nullable | V176 (#874) — the human a CI job / agent triggered the deployment for; a second submitter identity for the self-approval ban and the review-queue exclusion. No FK. NULL for a human trigger. |
| `version` | VARCHAR(255) | Artifact version being deployed ("2.4.1"). |
| `commit_sha` | VARCHAR(64) | |
| `artifact_ref` / `run_url` / `external_run_id` | TEXT | CI-side artifact and run identity. |
| `metadata` | JSONB DEFAULT `'{}'` | Changelog, commit list, diff summary — the AI analysis input. |
| `status` | `query_status` | Lifecycle, reused verbatim. `EXECUTED` = the gate opened and the pipeline confirmed it proceeded. |
| `submission_reason` | `submission_reason` | `EMERGENCY_ACCESS` = break-glass. |
| `justification` / `ai_analysis_id` / `required_approvals` / `scheduled_for` | — | As on `api_requests`. `ai_analysis_id` is populated by the #691 analysis listener; the reverse link is `ai_analyses.deployment_request_id` (V152). |
| `outcome` | `deployment_outcome` | Nullable — what the pipeline reported after the gate opened. A `FAILED` outcome also flips `status` `EXECUTED → FAILED` (#693). Set once, except that `ROLLED_BACK` may replace `SUCCEEDED` after a failed post-deployment verification (#1025). |
| `outcome_reported_at` / `outcome_detail` | — | |
| `executed_at` | TIMESTAMPTZ | Nullable (V157, #742) — stamped by the state service on the `APPROVED → EXECUTED` transition, same transaction and `Clock` as the version tracker's `deployed_at`; the drift math's time axis. Pre-existing executed rows — including those a `FAILED` outcome later flipped to `FAILED` — were backfilled with `COALESCE(outcome_reported_at, updated_at)`, a deterministic upper bound of execution time. |
| `review_started_at` | TIMESTAMPTZ | Nullable (V203, #984) — stamped by the state service on entry to `PENDING_REVIEW` (only reachable from `PENDING_AI`), off the same `Clock` as `executed_at`; a redelivered transition never restamps. The approval-latency and timeout-rate axis of the deployment metrics. **No backfill**: the instant is unknown for older rows, which the metrics treat as described in `docs/04-api-spec.md` → "Deployment metrics". |
| `escalated_at` / `last_nudged_at` | TIMESTAMPTZ | Nullable (V204, #985) — the idle-reviewer cursors of `DeploymentReviewEscalationJob`, mirroring `query_requests` / `api_requests` (V144, #622). `escalated_at` is stamped once when the request has sat in `PENDING_REVIEW` past its resolved plan's `escalation_after_hours`; `last_nudged_at` on every `nudge_interval_hours` reminder and on every nudge the submitter sends (#1455). Both clocks run from `created_at`, the same baseline as the timeout. Notify-only — nothing on the eligibility or decision path reads them. |
| `verification_status` | `verification_status` NOT NULL DEFAULT `'PENDING'` | V207 (#1023, epic #1022) — post-deployment verification state: `PENDING` → `RUNNING` → `PASSED` / `FAILED`, or `SKIPPED`. Rows that had already reported an `outcome` were backfilled to `SKIPPED` (they can never be verified); every other row — including requests that were never executed — stays `PENDING`. Set to `RUNNING` or `SKIPPED` by the first outcome report and to `PASSED` / `FAILED` by `DeploymentVerificationJob` (#1025). |
| `verification_config` | JSONB | Nullable (V207) — snapshot of the environment's `verification` taken when a verification starts. A check credential (#1333) is copied as ciphertext only. |
| `verification_started_at` / `verification_finished_at` / `last_verified_at` | TIMESTAMPTZ | Nullable (V207) — verification window bounds and the cursor of the sampling scan. |
| `verification_detail` | TEXT | Nullable (V207) — human-readable summary of the verdict. |
| `release_notified_at` | TIMESTAMPTZ | Nullable (V154, #693) — stamped when `ScheduledDeploymentReleaseJob` announced the request releasable; makes the announcement one-shot. |
| `submitted_ip` | VARCHAR(45) | |
| `version_lock` | BIGINT | `@Version` optimistic lock. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |

Indexes: `(pipeline_id, version, environment_id)` (the gate lookup), `(status)`,
`(organization_id, status, created_at DESC)`, a partial `(scheduled_for) WHERE status = 'APPROVED'
AND scheduled_for IS NOT NULL` backing the deferred-run scan, a partial
`idx_deployment_requests_release_scan` on `(scheduled_for) WHERE status = 'APPROVED' AND
release_notified_at IS NULL` (V154) backing the release-announcement scan, a partial
`idx_deployment_requests_executed_versions` on `(pipeline_id, version) WHERE executed_at IS NOT
NULL` (V157) backing the #742 grouped drift projection, the partials
`idx_deployment_requests_escalation_scan` on `(created_at) WHERE status = 'PENDING_REVIEW' AND
escalated_at IS NULL` and `idx_deployment_requests_nudge_scan` on `(created_at) WHERE status =
'PENDING_REVIEW'` (V204) backing the #985 escalation and nudge scans, the partial
`idx_deployment_requests_verification_scan` on `(last_verified_at) WHERE status = 'EXECUTED' AND
verification_status = 'RUNNING'` (V207) backing the verification sampling scan, and the **partial
unique** `uq_deployment_requests_trigger_idem` on `(pipeline_id, environment_id, version,
external_run_id) WHERE external_run_id IS NOT NULL` — a CI job retrying the same run never creates
a second request.

### deployment_request_queries

The governed query requests a deployment request ships (V210, #1030, epic #1029): one row per
linked query, in the order the trigger listed them. Written once at trigger time and never updated,
so there is no optimistic-lock column. The trigger writes it (#1031) after validating every id
against the caller, the organization, the environment's bound datasource, the query type and its
status, in the same transaction as the request row. Single-request reads look each linked query up
live.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `deployment_request_id` | UUID NOT NULL, FK → `deployment_requests` `ON DELETE CASCADE` | |
| `query_request_id` | UUID NOT NULL | The linked [`query_requests`](#query_requests) row. Bare UUID, no FK (the V149 cross-module convention) — the link survives the deletion of the query it names. |
| `organization_id` | UUID NOT NULL | Bare UUID. |
| `sequence_order` | INTEGER NOT NULL | 0-based position in the trigger's `queryRequestIds`. |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT `CURRENT_TIMESTAMP` | |

Constraints: `uq_deployment_request_queries_pair` `UNIQUE (deployment_request_id,
query_request_id)` — a query is linked to a deployment request at most once — and
`uq_deployment_request_queries_seq` `UNIQUE (deployment_request_id, sequence_order)`. Index
`idx_deployment_request_queries_query` on `(query_request_id)` backs the "ships in" lookup from the
query side; the pair constraint already indexes the deployment side.

**The query's status is never stored here**, and neither is its SQL: readers resolve both live
through `core.api.QueryRequestLookupService`. A denormalised status would go stale the moment the
query moved on, and a gate reading it would lie. The gate (#1032) reads them exactly that way: it
releases only when every linked query is `APPROVED` or `EXECUTED` at the moment it is asked. The lifecycle is
[18-deployment-governance.md → §8b](18-deployment-governance.md#8b-linked-database-changes-epic-1029).

### deployment_verifications

Post-deployment verification samples (V207, #1023, epic #1022): one row per check per sample,
plus one row per sample the pipeline pushes itself (V215, #1331).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `deployment_request_id` | UUID NOT NULL, FK → `deployment_requests` `ON DELETE CASCADE` | |
| `organization_id` | UUID NOT NULL | Bare UUID (the V149 convention). |
| `check_name` | VARCHAR(64) NOT NULL | The check's `name` in the config; on a pushed sample the pipeline's label (default `pipeline`). |
| `check_kind` | `verification_check_kind` | `HTTP_HEALTH` / `PROMQL_THRESHOLD`. `NULL` on a pushed sample (nullable since V215). |
| `source` | `verification_sample_source` NOT NULL DEFAULT `JOB` | `JOB` — the scheduled job sampled a configured check; `PIPELINE` — the pipeline pushed it (#1331). |
| `step_key` | VARCHAR(128) | The pipeline's idempotency key; set on a `PIPELINE` row only. |
| `sampled_at` | TIMESTAMPTZ NOT NULL | |
| `passed` | BOOLEAN NOT NULL | |
| `observed_value` | TEXT | Nullable — HTTP status or PromQL value seen. |
| `detail` | TEXT | Nullable — why the sample failed. |

Index `idx_deployment_verifications_request_sampled` on `(deployment_request_id, sampled_at)`.
Partial unique index `uq_deployment_verifications_step_key` on `(deployment_request_id, step_key)
WHERE step_key IS NOT NULL` — one pushed sample per step per request. CHECK
`chk_deployment_verifications_source`: a `JOB` row has a `check_kind` and no `step_key`; a
`PIPELINE` row has a `step_key`.

**Failed samples are counted per source.** A scheduled check breaches on its own `JOB` rows
(`check_name` match); every failed `PIPELINE` row of the request counts toward one aggregate
`pipeline` pseudo-check, whatever its `check_name`. The two never mix, so a pipeline cannot fail a
scheduled check by pushing samples under its name.

### deployment_review_decisions

Per-stage reviewer decisions (mirror of `api_review_decisions`): `decision` reuses the shared
`decision` enum, `stage` defaults to 1, unique `(deployment_request_id, reviewer_id, stage)`, FK
`deployment_request_id` → `deployment_requests` `ON DELETE CASCADE`. Populated by the review flow
(#692): the unique key backstops the idempotent per-reviewer decision, and — unlike
`api_review_decisions` — there are no delegation columns, so review delegation (#622) does not
apply to deployments. Nullable `reviewer_role_name` (V208, #1368) records the role the reviewer
held when deciding — see [Reviewer role at decision time](#reviewer-role-at-decision-time).
**V153** (#692) widens `break_glass_events` with `deployment_request_id` +
`pipeline_id` for the deployment break-glass retro-review — see
[break_glass_events](#break_glass_events).

### deployment_rollback_reviews

Rollback follow-up reviews (V154, #693) — the deployment-side mirror of the break-glass
retro-review, opened when a `ROLLED_BACK` outcome lands on an environment with
`require_review = true`, so approvers must acknowledge the rollback. Deliberately **not** another
`break_glass_events` target: that table's `deployment_request_id` is UNIQUE and already claimed by
break-glass deploys (V153), and a break-glass deployment that later rolls back must still get its
follow-up review. Status enum `deployment_rollback_review_status` = `PENDING_REVIEW` | `REVIEWED`.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `deployment_request_id` | UUID NOT NULL UNIQUE, FK → `deployment_requests` `ON DELETE CASCADE` | One review per request — the idempotency backstop for a repeated `ROLLED_BACK` report. |
| `organization_id` / `pipeline_id` / `environment_id` / `submitted_by` | UUID | Bare UUIDs (no FK), denormalized from the request; `submitted_by` backs the self-acknowledge guard. |
| `on_behalf_of_user_id` | UUID nullable | V176 (#874) — copied from the request like `submitted_by`; the human the deployment was triggered for cannot acknowledge its rollback either. |
| `outcome_detail` | TEXT | Copied from the outcome report. |
| `status` | `deployment_rollback_review_status` | Default `PENDING_REVIEW`. |
| `reviewed_by` / `review_comment` / `reviewed_at` | — | Set on acknowledgment. |
| `version_lock` | BIGINT | `@Version` optimistic lock. |
| `created_at` | TIMESTAMPTZ | |

Index: `(organization_id, status, created_at DESC)` — the reviewer worklist.

### deployment_environment_versions

Per-environment deployed-version projection (V156, #741) — one row per environment answering
"what is deployed here right now", maintained by the module-private
`DeploymentVersionTrackerService` inside the same transactions as the `APPROVED → EXECUTED`
transition and the outcome report. A **read model only**: it never feeds back into gate,
approval, or routing decisions, and deployment *history* stays fully derived from
`deployment_requests` — this table holds only the current/previous projection. On execution,
current shifts to previous and the request becomes current; a `FAILED`/`ROLLED_BACK` outcome
for the current request reverts current to previous and nulls the previous fields (single-level
undo — a second consecutive rollback honestly leaves `current_version` NULL, "unknown, see
history"); an outcome for a non-current request changes nothing.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` / `pipeline_id` | UUID | Bare UUIDs (no FK), denormalized for org-wide listing; indexed together. |
| `environment_id` | UUID NOT NULL UNIQUE, FK → `deployment_environments` `ON DELETE CASCADE` | One row per environment; goes with it. |
| `current_version` / `current_request_id` / `deployed_at` | VARCHAR(255) / UUID / TIMESTAMPTZ | The current deploy; all nullable (NULL current = unknown after a double rollback). |
| `previous_version` / `previous_request_id` / `previous_deployed_at` | — | The one-deep undo slot; nulled once spent. |
| `last_outcome` | `deployment_outcome` | Nullable; after a revert it records the outcome of the *reverted* request while `current_*` points at the older deploy. |
| `updated_at` | TIMESTAMPTZ NOT NULL | |
| `version_lock` | BIGINT | `@Version` optimistic lock — concurrent writers on one environment resolve here. |

Index: `(organization_id, pipeline_id)`. Listing goes through a Specification with optional
pipeline and tag filters — the tag filter is a correlated `EXISTS` over
`deployment_environments.tags` via `array_position(...) > 0` (Hibernate renders
`array_position` null-safely as `coalesce(…, 0)`, so the `IS NOT NULL` shape would match
everything; `> 0` is correct under both renderings). #742 ships the read API over this table —
the version-inventory endpoints and the read-time drift computation
([04-api-spec.md](04-api-spec.md) → "Version inventory & drift"); the UI follows in #743.

### deployment_routing_policies

Attribute-based routing for deployments (mirror of `api_routing_policies`, reusing the
`api_routing_action` enum): `conditions` JSONB, nullable `pipeline_id` (null = all pipelines),
nullable `required_approvals`, `priority` (lowest wins, default 100), `enabled`.

`priority` is **unique per organization** — `uq_deployment_routing_policies_org_priority` (V152,
#691) — so "first enabled match by ascending priority" is deterministic; the service returns
`409 DEPLOYMENT_ROUTING_POLICY_PRIORITY_CONFLICT` ahead of it and the index is the concurrency
backstop: a raced insert surfaces from Hibernate's translator as the plain
`DataIntegrityViolationException` (never `DuplicateKeyException` — no `SQLExceptionTranslator` is
installed), which the service catches and maps to the same `409` when the index name is on the
most specific cause; any other constraint keeps its own identity.

`conditions` is a flat object; every present key is AND-ed and an absent/empty key is
unconstrained (`{}` matches everything):

| Key | Type | Meaning |
|---|---|---|
| `environments` | string[] | Environment names, case-insensitive, any-of. |
| `providers` | string[] | `pipeline_provider` names, case-insensitive, any-of. |
| `minRiskLevel` | `risk_level` | Inclusive floor. Never matches when no analysis produced a risk. |
| `versionGlobs` | string[] | Globs over the artifact `version` (`*` = any run of characters), any-of. |
| `daysOfWeek` | int[] | ISO day numbers 1 (Monday) – 7 (Sunday). |
| `startTime` / `endTime` | `HH:mm[:ss]` | Local window `[start, end)`; `end < start` spans midnight. |
| `timezone` | IANA zone id | Zone the window is evaluated in; default `UTC`. |

See [docs/05-backend.md → Deployment governance](05-backend.md) for evaluation order and the
skip-on-malformed rule.

### deployment_tickets

Change tickets opened in an external ticketing system (ServiceNow / Jira) for a deployment request,
plus the state last synced back by the signed inbound webhook — the deployment sibling of
[`query_tickets`](#query_tickets), created by **V202** (#990, epic #989). A separate table owned by
`deploygov` (never a widened `query_tickets`, which would put a deploygov FK in a core table);
read and written only through `deploygov.api.DeploymentTicketService`. Rows are written by the
ticketing channels when they open a change ticket (#991, see
[docs/08-notifications.md → Deployment change tickets](08-notifications.md#deployment-change-tickets-991));
the inbound status sync stamps `decision` (#992) and the deployment gate reads it (#993) — see below.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID — bare id, no FK (the module's V149 convention) |
| `deployment_request_id` | FK → `deployment_requests` ON DELETE CASCADE |
| `channel_id` | UUID — bare id, **no FK**, so deleting the notification channel never takes the change evidence with it |
| `ticket_system` | VARCHAR(20) — `SERVICENOW` \| `JIRA` (channel-type name, plain text — the enum lives in notifications) |
| `trigger_event` | VARCHAR(40) — the notification event that opened the ticket (plain text) |
| `external_id` | VARCHAR(255) — ServiceNow sys_id / Jira issue id |
| `external_key` | VARCHAR(255) — human-readable key (`CHG0030012` / `OPS-42`) |
| `url` | TEXT nullable — deep link into the ticketing system |
| `status` | VARCHAR(100) — external status label, updated by the inbound webhook |
| `resolution` | VARCHAR(100) nullable |
| `decision` | VARCHAR(20) nullable — `APPROVED` \| `REJECTED` \| `NULL` (undecided). Plain text, deliberately not a pg enum; `chk_deployment_tickets_decision` rejects any other value |
| `decided_at` | TIMESTAMPTZ nullable — when `decision` last changed to a non-null value |
| `created_at` / `updated_at` | TIMESTAMPTZ |

Constraints: `uq_deployment_tickets_channel_request UNIQUE (channel_id, deployment_request_id)` —
one change ticket per deployment per channel, with **no trigger dimension** (unlike
`query_tickets`) — and `uq_deployment_tickets_channel_external UNIQUE (channel_id, external_id)`
for unambiguous inbound resolution; `idx_deployment_tickets_request` on `deployment_request_id`.

**Decision stamping.** "Approved ticket" is a persisted fact on the row, not a live evaluation of
channel config: every status update writes `decision` as mapped by the caller from the channel's
approve/reject status lists (a status in neither list maps to `NULL`). **An `APPROVED` stamp is
sticky** (#993): a later status that maps to `NULL` leaves it — and `decided_at` — in place, because
a change keeps moving after approval (*Scheduled* → *Implement* → *Closed*) and the gate must not
close behind it; only a `REJECTED` mapping overrides an approval. `decided_at` is set to the update
time when `decision` changes to a non-null value, kept when the same decision is re-sent, and
cleared when a `NULL` mapping clears a `REJECTED` stamp — a reopened rejected ticket no longer counts
as decided.

---

## SQL review (`sqlreview`, #861 / epic #860)

Deterministic, named SQL review rules with per-environment severity. #861 lands the storage and
type foundation (migration `V170` + the `V171` permission seed); #862 the rule engine and the
fourteen built-in rules — eighteen since #1079 (see [docs/05-backend.md → Deterministic SQL review rules](05-backend.md#deterministic-sql-review-rules-sqlreview-862));
#863 the ruleset administration, rule catalog and read-only evaluation endpoints (see
[docs/04-api-spec.md → SQL Review Rulesets](04-api-spec.md#sql-review-rulesets-adminsql-review-rulesets-sql_review_manage-863));
#864 the submission enforcement — findings are written at submission (single queries **and**
request-group members, migration `V172`), a `BLOCK` suppresses every auto-approve path, and the
findings surface on the query detail, the reviewer queue, the break-glass retro-review and the
request-group detail (see the "Submission enforcement (#864)" paragraph of [docs/05-backend.md → Deterministic SQL review rules](05-backend.md#deterministic-sql-review-rules-sqlreview-862));
the editor lint (#865) and the feature chapter [docs/19-sql-review.md](19-sql-review.md) complete the epic. Two PG enums, created in `V170`:

- `datasource_environment` — `DEVELOPMENT` | `TEST` | `STAGING` | `PRODUCTION` (also the type of
  the new nullable [`datasources.environment`](#datasources) column).
- `sql_review_severity` — `OFF` (not evaluated) | `WARN` (recorded and surfaced, no workflow
  effect) | `BLOCK` (recorded **and** the query can never auto-approve — it is forced to human
  review; `BLOCK` never rejects).

Cross-module references are bare UUIDs in JPA (the `discovery` / `query_snapshots` convention —
no `@ManyToOne` into `core.internal`) with the real foreign key in DDL.

### sql_review_rulesets

One ruleset per environment per organization, plus at most one organization-wide default.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL, FK → `organizations` ON DELETE CASCADE |
| `name` | VARCHAR(255) NOT NULL |
| `description` | TEXT NULL |
| `environment` | `datasource_environment` NULL — the environment this ruleset is bound to; **NULL = the organization-wide default** that datasources with no environment (and environments with no ruleset of their own) resolve to |
| `enabled` | BOOLEAN NOT NULL DEFAULT true |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

> **Constraints:** two partial unique indexes — `uq_sql_review_rulesets_org_env` on
> `(organization_id, environment) WHERE environment IS NOT NULL` and
> `uq_sql_review_rulesets_org_default` on `(organization_id) WHERE environment IS NULL`. Two
> indexes because NULLs never collide in a plain `UNIQUE`.

### sql_review_rule_configs

The severity (and parameters) a ruleset assigns to one rule. Built-in rule ids are code-defined
(the catalog in `sqlreview/internal/rules/SqlRuleCatalog`, #862) and custom rule ids live in
[`sql_review_custom_rules`](#sql_review_custom_rules) (#1009), so `rule_id` is `VARCHAR`, not a PG
enum. A catalog rule with **no** row in the resolved ruleset is still evaluated, at its built-in
default severity; a row is only needed to change the severity (or turn the rule `OFF`) or to set
params. A row naming a rule id the catalog does not know is ignored at evaluation time (logged)
and rejected at write time by `SqlRuleParamsValidator` — a 422 `SQL_REVIEW_RULESET_INVALID` from the
`/admin/sql-review-rulesets` endpoints, which also refuse a rule id listed twice (#863). No row is
ever written through any other path.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `ruleset_id` | UUID NOT NULL, FK → `sql_review_rulesets` ON DELETE CASCADE |
| `rule_id` | VARCHAR(100) NOT NULL — e.g. `missing_where_on_delete` |
| `severity` | `sql_review_severity` NOT NULL |
| `params` | JSONB NULL — rule-specific parameters as a JSON object of **string arrays**, keyed by the rule's declared param key: `{"names": ["pg_sleep", "sleep"]}` for `disallowed_function`, `{"globs": ["payroll.*", "*.audit_log"]}` for `protected_table`; NULL for the sixteen parameterless rules. Encoded/decoded only through `sqlreview/internal/SqlRuleParamsCodec` (a scalar is read as a one-element list; anything else is a malformed ruleset) |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |

> **Constraint:** `UNIQUE (ruleset_id, rule_id)`. Index on `ruleset_id`.
>
> A row may also name an organization's custom rule (`custom_<slug>`, #1009) — there is no FK, the
> column is shared with built-in ids. A row naming a custom rule that is disabled or deleted is
> ignored at evaluation time like any unknown id. A **disabled** custom rule stays configurable —
> `SqlRuleParamsValidator` accepts its id (with no params), so a ruleset naming it can be re-saved as
> is; deleting a rule deletes its config rows (#1010).

### sql_review_custom_rules

An organization-defined SQL review rule (#1009, migration `V201`, epic #1008): a condition tree
over facts derived from one parsed statement, evaluated by `sqlreview/internal/rules/condition/CustomSqlRule`
exactly like a built-in — it is configured per ruleset through `sql_review_rule_configs`, runs at
`default_severity` when unconfigured, and a `BLOCK` finding suppresses auto-approval through the
unchanged #864 path. Read by `sqlreview/internal/SqlRuleSource`, which merges an organization's
enabled rows after the built-in catalog and caches them per organization. PG enum
`sql_rule_category` — `STATEMENT_SAFETY` | `PERFORMANCE` | `SCHEMA_CHANGE` | `DATA_PROTECTION`
(mirrors `sqlreview.api.SqlRuleCategory`).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL, FK → `organizations` ON DELETE CASCADE |
| `rule_id` | VARCHAR(100) NOT NULL — `custom_<slug>`; `chk_sql_review_custom_rules_rule_id` enforces `^custom_[a-z][a-z0-9_]{2,60}$`, so a custom id can never collide with a built-in and is recognisable without a lookup |
| `name` | VARCHAR(255) NOT NULL — shown as written, never localized |
| `description` | TEXT NULL |
| `message` | VARCHAR(500) NOT NULL — the finding text; `{tables}`, `{functions}` and `{statement_type}` are substituted at evaluation and the result — cut to 1000 characters with `…` — is **snapshotted** into the finding's `args.message`, so history keeps rendering after the rule is edited or deleted |
| `category` | `sql_rule_category` NOT NULL — descriptive only |
| `default_severity` | `sql_review_severity` NOT NULL |
| `condition` | JSONB NOT NULL — the `sqlreview.api.SqlRuleCondition` tree, `type`-discriminated, written and read only through `SqlRuleConditionCodec`: `and` / `or` (`children`), `not` (`child`), `query_type` (`any_of`), `referenced_table` / `referenced_column` (`globs`), `function_called` (`names`), `has_where` / `has_limit` / `has_order_by` / `where_always_true` / `join_without_condition` / `like_leading_wildcard` / `transactional` (`expected`), `sql_matches` (`pattern`, `ignore_case`). A row whose condition no longer decodes or validates is logged and skipped, never evaluated |
| `enabled` | BOOLEAN NOT NULL DEFAULT true — a disabled rule is absent from evaluation and the catalog |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

> **Constraint:** `uq_sql_review_custom_rules_org_rule` — `UNIQUE (organization_id, rule_id)`.
> Written only through `DefaultSqlReviewCustomRuleService` behind `/admin/sql-review-rules` (#1010):
> at most 50 rows per organization, `rule_id` immutable after create, and a delete also removes every
> `sql_review_rule_configs` row naming the rule in the organization's rulesets (there is no FK — the
> column is shared with built-in ids). Recorded findings keep the id and their snapshotted message.

### query_sql_review_findings

One row per rule violation on one statement of a submitted query, or of a query member of a
request group (#864, migration `V172` — the same widening `ai_analyses` got in `V106`). Rows are
written once, at submission — by `DefaultQuerySubmissionService.submit()`,
`DefaultBreakGlassService.breakGlassExecute()` and `DefaultRequestGroupService.submit()`, all
through `sqlreview.api.SqlReviewFindingService.recordForQuery` / `recordForGroupItem`, which
replaces the owner's rows wholesale — and never store a human-readable message — `rule_id` +
`args` are rendered per reader through `MessageSource` in the reader's locale. A not-applicable
engine or a clean evaluation leaves no rows behind.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `query_request_id` | UUID NULL (was NOT NULL before `V172`), FK → `query_requests` ON DELETE CASCADE |
| `request_group_item_id` | UUID NULL, FK → `request_group_items` ON DELETE CASCADE (#864, `V172`). `chk_query_sql_review_findings_target` enforces `num_nonnulls(query_request_id, request_group_item_id) = 1` |
| `rule_id` | VARCHAR(100) NOT NULL |
| `severity` | `sql_review_severity` NOT NULL — the severity the resolved ruleset assigned at evaluation time |
| `statement_index` | INTEGER NOT NULL DEFAULT 0 — zero-based index of the statement inside the submitted SQL |
| `line_number` | INTEGER NULL — one-based line of the offending construct; NULL for every member of a `BEGIN…COMMIT` envelope (`SqlStatementParser` re-parses deparsed slices there) and for constructs JSqlParser gives no position for |
| `args` | JSONB NULL — message arguments keyed by placeholder name (`table`, `predicate`, `pattern`, `function`, `glob`, `object_type`, `name`, `statement_type`); the rule's `messageArgKeys()` fixes the order in which they bind to `{0}`, `{1}`… of `sqlreview.rule.<rule_id>.message`. A custom rule's finding (#1009) carries the one key `message` — its already-rendered text, returned verbatim to every reader |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

> Indexes `idx_query_sql_review_findings_request` on `query_request_id` and
> `idx_query_sql_review_findings_group_item` on `request_group_item_id`; reads order by
> `(statement_index, line_number)`. The reviewer queue's `sql_review_blocking_count` is one
> `GROUP BY query_request_id` over the page's ids with `severity = 'BLOCK'` bound as a parameter.

---

## Schema change governance (`schemachange`, #878 / epic #870)

Governed DDL change sets: a set of statements authored once, reviewed once, and promoted along a
`deploygov` pipeline's environment ladder as an ordered `requestgroups` request group, with a
scheduled drift job that compares each environment's live schema against a baseline. #878 landed
the storage and type foundation (migration `V178` + the `V179` permission seed): five
tables, the JPA entities and repositories and the `schemachange.api` contracts; #879 the authoring
half, #880 promotion, and #881 the drift half plus its own `schema_drift_configs` table (`V180`) and an
optimistic-lock `version` on findings (`V181`) —
see [20-schema-change-governance.md](20-schema-change-governance.md). Five PG
enums, created in `V178`:

- `schema_change_set_status` — `DRAFT` | `ACTIVE` | `ARCHIVED`.
- `schema_change_promotion_status` — `PENDING` | `IN_REVIEW` | `APPROVED` (the three
  **non-terminal** states) | `APPLIED` | `FAILED` | `PARTIALLY_APPLIED` | `CANCELLED` (terminal).
  A promotion is one attempt to land a change set on one environment: it is created `PENDING`,
  mirrors its request group through `IN_REVIEW` → `APPROVED`, and ends in one of four outcomes —
  `APPLIED` (every statement ran), `PARTIALLY_APPLIED` (the first statements ran and a later one
  failed, so the environment is half-migrated — there is **no rollback at all**, each statement
  runs autocommit), `FAILED` (the first statement failed; nothing landed) or `CANCELLED` (the
  group was rejected, timed out or was cancelled before anything ran). Only `APPLIED` counts
  toward the ladder gate. `SchemaChangePromotionStatus.isTerminal()` is the one code-side
  definition of the terminal set and mirrors the partial unique index below.
- `schema_drift_baseline` — `PREVIOUS_ENVIRONMENT` (the adjacent lower environment in the ladder)
  | `BASELINE_ENVIRONMENT` (an admin-designated reference environment) | `PROMOTION_SNAPSHOT`
  (the schema introspected right after the last `APPLIED` promotion to this environment — the
  mode that catches out-of-band changes).
- `schema_drift_finding_kind` — `MISSING_IN_TARGET` | `UNEXPECTED_IN_TARGET` | `TYPE_MISMATCH` |
  `NULLABILITY_MISMATCH` | `PRIMARY_KEY_MISMATCH` | `FOREIGN_KEY_MISMATCH`.
- `schema_drift_finding_status` — `OPEN` | `ACKNOWLEDGED` | `RESOLVED`.

Cross-module references (`organization_id`, `pipeline_id`, `environment_id`, `datasource_id`,
`request_group_id`, `created_by`, `promoted_by`) are **bare UUID columns with no foreign key** —
the `deploygov` convention (`V149`) — so a change-set row and its promotion history survive
deletion of the pipeline, environment, datasource or user they name. Only the intra-module
parent → child links carry a real `ON DELETE CASCADE`.

### schema_change_sets

One authored change set per pipeline. The statement list — and the row's existence — is mutable
only while **every** promotion of the set is absent, `FAILED` or `CANCELLED`; any `PENDING` /
`IN_REVIEW` / `APPROVED` / `APPLIED` / `PARTIALLY_APPLIED` promotion freezes it (#879's freeze
gate, `409 SCHEMA_CHANGE_SET_FROZEN`; archive the set instead). `statements_checksum` is the
SHA-256 hex over the ordered statements — each trimmed with one trailing `;` removed, joined by a
newline — and NULL for a set without statements: #879 writes it here at every statement change,
and #880 copies the value onto each promotion row at submission as evidence of what was sent.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare id, no FK |
| `pipeline_id` | UUID NOT NULL — bare id → `deployment_pipelines`, no FK |
| `name` | VARCHAR(255) NOT NULL |
| `description` | TEXT NULL |
| `status` | `schema_change_set_status` NOT NULL DEFAULT `'DRAFT'` |
| `statements_checksum` | CHAR(64) NULL — SHA-256 hex of the ordered, normalised statements, maintained by the authoring service (#879); NULL for a set without statements |
| `created_by` | UUID NULL — bare user id, no FK |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

> **Constraints:** `uq_schema_change_sets_org_pipeline_name` UNIQUE `(organization_id,
> pipeline_id, name)` — its btree also serves the per-pipeline listing, so there is no separate
> `(organization_id, pipeline_id)` index.

### schema_change_set_statements

The ordered statements of a change set. Replacement is delete-then-reinsert (the
`request_group_items` precedent) through a bulk JPQL delete that runs immediately — a derived
entity delete would be flushed *after* the new inserts and trip the unique constraint on the
reused positions.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `change_set_id` | UUID NOT NULL, FK → `schema_change_sets` ON DELETE CASCADE |
| `sequence_order` | INTEGER NOT NULL — zero-based position |
| `sql_text` | TEXT NOT NULL — one statement in its normalised form (trimmed, trailing `;` stripped), already parsed and classified by the authoring gate (#879) |
| `query_type` | `query_type` NOT NULL — the existing PG enum (`V6`). The authoring gate admits `DDL` and `OTHER` and refuses `SELECT` / `INSERT` / `UPDATE` / `DELETE` (#879, gate rule "not DML") |
| `created_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

> **Constraints:** `uq_schema_change_set_statements_order` UNIQUE `(change_set_id,
> sequence_order)`.

### schema_change_set_promotions

One row per attempt to promote a change set to one environment. The promotion is executed as a
`requestgroups` group (`request_group_id`) whose status is projected back onto `status` by
`SchemaChangePromotionStatusListener` — `PENDING_REVIEW → IN_REVIEW`, `APPROVED → APPROVED`,
`EXECUTED → APPLIED`, `PARTIALLY_EXECUTED → PARTIALLY_APPLIED`, `FAILED → FAILED`,
`REJECTED`/`TIMED_OUT`/`CANCELLED → CANCELLED` — and only ever forwards, because those events arrive asynchronously and can reorder.
`statements_checksum` is recomputed from the statement rows at submission as evidence of exactly
what was sent; `schema_snapshot` is the post-apply introspection that the `PROMOTION_SNAPSHOT`
drift baseline reads, written just after the `APPLIED` transition commits by a second listener (a
failed or still-running introspection leaves it null and never delays the transition). Only `APPLIED` counts toward the ladder gate (#880).

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare id, no FK |
| `change_set_id` | UUID NOT NULL, FK → `schema_change_sets` ON DELETE CASCADE |
| `environment_id` | UUID NOT NULL — bare id → `deployment_environments`, no FK |
| `datasource_id` | UUID NOT NULL — the environment's bound datasource at submission time; bare id, no FK |
| `request_group_id` | UUID NULL — bare id → `request_groups`, no FK; NULL until the group is created |
| `status` | `schema_change_promotion_status` NOT NULL DEFAULT `'PENDING'` |
| `statements_checksum` | CHAR(64) NOT NULL — the change set's checksum at submission |
| `promoted_by` | UUID NULL — bare user id, no FK |
| `submitted_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |
| `applied_at` | TIMESTAMPTZ NULL — set on the transition to `APPLIED` |
| `error_message` | TEXT NULL — the failing statement's error on `FAILED` / `PARTIALLY_APPLIED` |
| `schema_snapshot` | JSONB NULL — the engine-neutral `DatabaseSchemaView` introspected after apply |
| `snapshot_taken_at` | TIMESTAMPTZ NULL |
| `version` | BIGINT NOT NULL DEFAULT 0 — optimistic lock |

> **Constraints:** partial unique index `uq_schema_change_set_promotions_open` on
> `(change_set_id, environment_id) WHERE status IN ('PENDING', 'IN_REVIEW', 'APPROVED')` — at most
> one non-terminal promotion per change set per environment; a new attempt is only possible once
> the previous one reached a terminal state. Indexes `idx_schema_change_set_promotions_set_env`
> on `(change_set_id, environment_id)` and `idx_schema_change_set_promotions_group` on
> `(request_group_id)`.

### schema_drift_scans

One row per drift scan of one environment (#881 writes them). `applicable = false` records that
the engine **samples** rather than reads a catalog and was therefore never contacted at all;
`partial = true` that the table cap, the findings cap or the time budget cut the scan short.
`V181` adds a `version` column to `schema_drift_findings` (below).

> **Which engines sample — this table is the authority.** `V178`'s own inline comment and earlier
> drafts of this section named only Redis and MongoDB. That is wrong: reading every plugin
> introspector, **five** engines sample and therefore cannot be diffed —
>
> | Sampling (not applicable) | Why |
> |---|---|
> | `MONGODB` | 50 documents per collection; the first document's BSON type wins; every column is reported nullable |
> | `REDIS` | at most 1000 keys scanned, **one** sample key per prefix, at most 50 hash fields |
> | `COUCHBASE` | `LIMIT 50` per collection, and a collection with no index degrades to its key column alone |
> | `DYNAMODB` | the key schema is deterministic but non-key attributes come from a 50-row `Scan` |
> | `NEO4J` | `db.schema.nodeTypeProperties()` samples a live graph server-side |
>
> Two consecutive introspections of an unchanged database can legitimately differ on any of these,
> so diffing them would flap forever. `V178` is immutable and its comment cannot be corrected in
> place. The code does not read either: `SchemaDriftScanService.DETERMINISTIC_ENGINES` is an
> **allow-list of catalog-backed engines** (PostgreSQL, MySQL, MariaDB, Oracle, SQL Server,
> `CUSTOM`, Cassandra, ScyllaDB, Elasticsearch, OpenSearch, Snowflake, BigQuery, Databricks), so a
> `DbType` added later is not applicable until somebody verifies its introspector — the safe
> direction to be wrong in, and the `DefaultSqlReviewService.RELATIONAL_DIALECTS` precedent. Note
> that engine-managed does **not** mean sampling: Cassandra, Elasticsearch, Snowflake, BigQuery and
> Databricks are plugins that read real catalogs.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare id, no FK |
| `pipeline_id` | UUID NOT NULL — bare id, no FK |
| `environment_id` | UUID NOT NULL — bare id, no FK |
| `datasource_id` | UUID NOT NULL — bare id, no FK |
| `baseline` | `schema_drift_baseline` NOT NULL — the mode this scan diffed against |
| `started_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |
| `finished_at` | TIMESTAMPTZ NULL |
| `applicable` | BOOLEAN NOT NULL DEFAULT true |
| `findings_count` | INTEGER NOT NULL DEFAULT 0 — every finding the scan observed (new, reopened, still present), counted from the rows when it finished. Fixed from then on: once a later scan re-observes a finding it moves to that scan, so an older scan's drill-down shrinks while its count does not |
| `partial` | BOOLEAN NOT NULL DEFAULT false |
| `error_message` | TEXT NULL — a stable reason code, not prose: why nothing was compared (`ENGINE_NOT_APPLICABLE`, a `BASELINE_*` code), what was left out (`FK_COMPARISON_SUPPRESSED`), why it failed (`TARGET_INTROSPECTION_FAILED` / `SCAN_FAILED`, with the cause after a colon) or that it never ran (`SCAN_SUPERSEDED`). The full list is in [04-api-spec.md](04-api-spec.md#schema-drift-881) |

> Index `idx_schema_drift_scans_org_env_started` on `(organization_id, environment_id,
> started_at DESC)`.

### schema_drift_findings

One row per drifted object path, owned by the scan that last observed it. Drift **never writes**
to the customer database — findings are recorded, acknowledged or resolved, never corrected.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare id, no FK |
| `scan_id` | UUID NOT NULL, FK → `schema_drift_scans` ON DELETE CASCADE |
| `environment_id` | UUID NOT NULL — bare id, no FK (denormalised for the worklist filter) |
| `object_path` | VARCHAR(1024) NOT NULL — `schema`, `schema.table` or `schema.table.column`. A display string, never split: names may contain dots (nested Elasticsearch and BigQuery fields, dated index names) |
| `finding_kind` | `schema_drift_finding_kind` NOT NULL |
| `expected_value` | TEXT NULL — the baseline's value |
| `actual_value` | TEXT NULL — the target's value |
| `status` | `schema_drift_finding_status` NOT NULL DEFAULT `'OPEN'` |
| `first_detected_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |
| `last_seen_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |
| `resolved_at` | TIMESTAMPTZ NULL |
| `version` | BIGINT NOT NULL DEFAULT 0 — `@Version` (`V181`). A scan reconciles row by row while an admin can acknowledge at any moment; without it the scan's stale copy would be written back over the acknowledgement. The loser is refused: the scan skips the row, the acknowledge call answers `409 SCHEMA_DRIFT_CONCURRENT_UPDATE` |

> Indexes `idx_schema_drift_findings_org_status_seen` on `(organization_id, status, last_seen_at
> DESC)` — the open-findings worklist — and `idx_schema_drift_findings_scan` on `(scan_id)`, which
> the cascade and the per-scan read both walk (Postgres does not index FK columns).

The natural key is `(organization_id, environment_id, object_path, finding_kind)` and there is
deliberately **no unique constraint on it**: the per-environment cluster lock is what guarantees a
single writer, and a constraint would forbid the reopen-in-place lifecycle. A finding a later scan
no longer observes becomes `RESOLVED` — but only if that scan could have re-observed it: under a
table it actually compared (found by the longest known table key prefixing the path, never by
splitting it), and of a kind it compared, so a scan that suppressed foreign keys leaves
`FOREIGN_KEY_MISMATCH` findings alone. A run cut short by the table cap or the time budget resolves
nothing it never reached. A
`RESOLVED` finding that reappears is reopened in the same row, keeping its original
`first_detected_at`, so an object that flaps stays visible rather than presenting as new each time.
On a resolve, `scan_id` and `last_seen_at` are deliberately **not** moved: both describe
observation, not bookkeeping.

### schema_drift_configs

One opt-in row per `deploygov` pipeline (`V180`, #881), keyed `UNIQUE (pipeline_id)`. **Absence of
a row means the same thing as `enabled = false`**: drift is off. The scheduled job drains this
table rather than enumerating pipelines, because `deploygov` exposes no cross-organization pipeline
or environment listing — the `discovery_scan_config` precedent (`V129`). `enabled` defaults to
`FALSE` because drift opens connections to customer databases on a timer, which an upgrade must
never start doing on its own.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `organization_id` | UUID NOT NULL — bare id, no FK |
| `pipeline_id` | UUID NOT NULL UNIQUE — bare id, no FK |
| `enabled` | BOOLEAN NOT NULL DEFAULT `false` |
| `baseline` | `schema_drift_baseline` NOT NULL DEFAULT `'PREVIOUS_ENVIRONMENT'` — reuses the `V178` enum, so `V180` creates no type and needs no `.sql.conf` sidecar |
| `baseline_environment_id` | UUID NULL — read only when `baseline = 'BASELINE_ENVIRONMENT'`. Validated on write and re-checked at scan time, since an environment can be rebound afterwards |
| `scan_interval_hours` | INTEGER NOT NULL DEFAULT `24` — per-pipeline cadence, 1–720. The job only looks for due pipelines once per poll (`ACCESSFLOW_SCHEMACHANGE_DRIFT_POLL_INTERVAL`, six hours by default), so a shorter interval behaves like the poll |
| `last_scan_at` | TIMESTAMPTZ NULL — stamped **once per scheduled pipeline run**, after every environment has been visited; never by *Scan now* and never by one environment alone. A run in which another replica held one of the environments is not stamped, so the pipeline stays due |
| `last_scan_error` | TEXT NULL — that run's failures, one `environment: reason` per failed environment (see [04-api-spec.md](04-api-spec.md#schema-drift-881)). Configuration states such as an inapplicable engine or a missing baseline are not failures and appear only on the scan rows |
| `version` | BIGINT NOT NULL DEFAULT 0 — `@Version` |
| `created_at` / `updated_at` | TIMESTAMPTZ NOT NULL DEFAULT now() |

> Partial index `idx_schema_drift_configs_enabled` on `(enabled) WHERE enabled` — the job's drain
> query reads only the enabled minority.

Because the designation is **pipeline-wide**, `BASELINE_ENVIRONMENT` necessarily means the job
eventually scans the designated environment itself. That self-comparison would be vacuously clean,
so it is refused with the `BASELINE_ENVIRONMENT_IS_TARGET` reason rather than recorded as "no
drift".

---

## Scheduled job executions (`scheduling`, #923)

Execution history of every `@Scheduled` job, written transparently by the `scheduling` module (an
AOP advisor plus a ShedLock listener — no job class records itself). **Platform-scoped**: there is
deliberately no `organization_id`, because jobs run per process and several sweep every
organization in one pass. No FKs — the table references nothing. Pruned by
`JobExecutionRetentionJob` on two axes: age (`ACCESSFLOW_SCHEDULING_EXECUTIONS_RETENTION`, default
`P14D`) and a per-job cap (`ACCESSFLOW_SCHEDULING_EXECUTIONS_MAX_PER_JOB`, default 500).

**Enum `job_execution_status`** (`V183`): `RUNNING`, `SUCCESS`, `FAILED`.

### job_executions

A row opens as `RUNNING` once the job's ShedLock lock is acquired and is closed when the method
returns. **Lock-skipped ticks are never written.** A `RUNNING` row older than the job's
`lockAtMostFor` is reported as *abandoned* by the API; that flag is derived, never stored.

| Column | Type / Notes |
|--------|-------------|
| `id` | UUID PK |
| `job_name` | TEXT NOT NULL — the job's class simple name (e.g. `QueryTimeoutJob`) |
| `lock_name` | TEXT NULL — the `@SchedulerLock` name |
| `instance_id` | TEXT NULL — the replica that ran it (`HOSTNAME`, falling back to the host name) |
| `started_at` | TIMESTAMPTZ NOT NULL |
| `finished_at` | TIMESTAMPTZ NULL — null while `RUNNING` |
| `duration_ms` | BIGINT NULL |
| `status` | `job_execution_status` NOT NULL |
| `error_class` | TEXT NULL — exception class of a `FAILED` run |
| `error_message` | TEXT NULL — truncated to 2,000 characters on write |

> Indexes: `idx_job_executions_job_started` on `(job_name, started_at DESC)` (per-job history),
> `idx_job_executions_started` on `(started_at)` (age pruning), and the partial
> `idx_job_executions_failed` on `(job_name, started_at DESC) WHERE status = 'FAILED'` (failure
> rollup).

---

## Data Lifecycle Manager (AF-499)

The `lifecycle` module (migration **V103**) adds retention + right-to-erasure governance. New enums
(`snake_case`, no `_enum` suffix): `lifecycle_action` (`HARD_DELETE`/`SOFT_DELETE`/`PSEUDONYMIZE`),
`lifecycle_transform` (`SHA256_SALTED`/`FORMAT_PRESERVING`/`TOKENIZATION`), `lifecycle_subject_type`
(`USER_ID`/`EMAIL`/`CUSTOM`), `erasure_status`
(`PENDING_SCOPE_AI`/`PENDING_REVIEW`/`APPROVED`/`EXECUTED`/`REJECTED`/`FAILED`/`CANCELLED`),
`erasure_decision` (`APPROVED`/`REJECTED`), `lifecycle_run_kind`
(`RETENTION_POLICY`/`ERASURE_REQUEST`), `lifecycle_run_status`
(`STAGED`/`EXECUTING`/`COMPLETED`/`FAILED`).

### retention_policies

Per-datasource, admin-defined retention/erasure rule. Targets a `target_table` and/or
`classification_tag` (at least one required, app-enforced) plus an optional `target_columns text[]`; a
`retention_window` (ISO-8601 period/duration) measured against `timestamp_column`; an `action` (with
`transform_type` required only for `PSEUDONYMIZE`, and an optional `soft_delete_column`); `enabled`.
`SOFT_DELETE` is app-enforced to relational datasources (no engine plugin rewrites a `DELETE`).
UUID PK, `@Version`, `organization_id`/`datasource_id`/`created_by` are bare UUIDs (no FK). Indexed by
org, by enabled+org+datasource (scan job), and by datasource (proxy directive resolution).

**AF-519 additive columns** (migration **V110**, all nullable): `conditions` JSONB (a structured
AND-combined predicate list `{ "conditions": [{column, operator, values, negate}] }`), `raw_where`
TEXT (a JSqlParser-validated raw WHERE escape hatch), `cron_schedule` TEXT (an optional Spring cron
decoupled from the global scan interval), and `last_run_at`/`next_run_at` TIMESTAMPTZ cron bookkeeping.
A partial index `idx_retention_policies_cron ON (next_run_at) WHERE cron_schedule IS NOT NULL AND
enabled` backs the cron due-scan. Conditions/raw WHERE are SQL-only (rejected for NoSQL datasources).

### deletion_requests

A right-to-erasure request flowing the `erasure_status` state machine. Since AF-519 it may be driven
by the legacy subject shape (`subject_type`/`subject_identifier`, now **nullable**) and/or a richer
config: `target_table` TEXT, `target_columns text[]`, `conditions` JSONB, `raw_where` TEXT (V110, all
additive). Holds the nullable `ai_scope_analysis_id`, an immutable `scope_snapshot` JSONB,
`estimated_rows`/`affected_rows`, `executed_at`, `failure_reason`. Indexed by org+status and a partial
`PENDING_REVIEW` index for the review queue (also used by the review-timeout job).

### deletion_request_decisions

Approval-chain rows (mirrors `access_grant_decision`): `request_id` FK (cascade), `reviewer_id`,
`stage`, `decision` (`erasure_decision`), `comment`, with `UNIQUE(request_id, reviewer_id, stage)`.

### lifecycle_runs

Execution ledger backing the activity view + compliance report: `kind`, one of
`policy_id`/`deletion_request_id`, `status` (`lifecycle_run_status`), `action`, `matched_tables`
JSONB, `affected_rows`, `method`, `failure_reason`, `started_at`/`finished_at`. Indexed by
org+created and a partial `STAGED` index for the scan job. A staged retention run whose policy was
deleted or switched off before the run was picked up ends `FAILED` without acting
(`failure_reason` `policy no longer exists` / `policy is disabled`) — see
[docs/05-backend.md → A staged retention run and its policy](05-backend.md#staged-retention-run).
`action` and `method` hold what the run was staged with until it is picked up, and from then the
stored policy's action and its label — what was executed. A run whose policy is gone keeps the
staged values. No endpoint returns `failure_reason`.

### lifecycle_salt

Per-org pseudonymization salt: `organization_id` PK, `salt_encrypted` (AES-256-GCM via
`CredentialEncryptionService`, never serialized), `version` + `rotated_at` for rotation.

---

## Request chaining & grouping (AF-501)

The `requestgroups` module (migration **V106**) lets a user bundle several **query** members (across
possibly different datasources) and **API-call** members (AF-500 connectors) into one **grouped
request** that is reviewed, approved, and executed as a single element. Group items are
**self-contained** — they carry their own inline SQL / inline API call and do **not** create
`query_requests` / `api_requests` rows; the **group** is the unit of AI + review + approval. New enums
(`snake_case`, no `_enum` suffix): `request_group_status`
(`DRAFT`/`PENDING_AI`/`PENDING_REVIEW`/`APPROVED`/`EXECUTING`/`EXECUTED`/`REJECTED`/`TIMED_OUT`/`PARTIALLY_EXECUTED`/`FAILED`/`CANCELLED`),
`request_group_target_kind` (`QUERY`/`API_CALL`), `request_group_item_status`
(`PENDING`/`EXECUTED`/`FAILED`/`SKIPPED`/`CANCELLED`).

### request_groups

Per-org grouped request. Cross-aggregate references are bare UUIDs (no JPA relationship across the
module boundary).

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `organization_id` | UUID | Bare UUID, org-scoped. |
| `on_behalf_of_user_id` | UUID nullable | V176 (#874) — the human an API-key submitter acted for, set at draft creation or taken at submit; a draft already naming a different principal cannot be submitted for another (`409 REQUEST_GROUP_ON_BEHALF_OF_CONFLICT`). A second submitter identity for the self-approval ban and the queue exclusion. No FK. |
| `name` | VARCHAR(255) | Group title. |
| `description` | TEXT | Submitter's justification (nullable). |
| `status` | `request_group_status` | Group lifecycle (see state machine below). Default `DRAFT`. |
| `submission_reason` | `submission_reason` | Reuses the shared enum; `EMERGENCY_ACCESS` = break-glass group. Default `USER_SUBMITTED`. |
| `continue_on_error` | BOOLEAN | NOT NULL DEFAULT FALSE. When false, the ordered run stops on the first member failure (remaining members `SKIPPED`); when true, all members run and per-member outcomes are reported. |
| `scheduled_for` | TIMESTAMPTZ | Nullable — when set, the group defers: once `APPROVED`, `ScheduledGroupRunJob` runs it at `scheduled_for ≤ now()`. |
| `submitted_by` | UUID | FK → `users`. |
| `ai_risk_level` | `risk_level` | Nullable — aggregate group risk = **max** of member risk levels, recomputed as analyses complete. |
| `ai_risk_score` | INTEGER | Nullable — aggregate group risk score (max of members). |
| `required_approvals` | INTEGER | Aggregated across member plans. |
| `current_review_stage` | INTEGER | Current stage of the aggregated approval chain. |
| `submitted_ip` | VARCHAR(45) | Source IP captured at submission. |
| `submitted_user_agent` | TEXT | Submission `User-Agent`. |
| `execution_started_at` | TIMESTAMPTZ | Nullable. |
| `execution_completed_at` | TIMESTAMPTZ | Nullable. |
| `error_message` | TEXT | Nullable — group-level run failure reason. |
| `created_at` / `updated_at` | TIMESTAMPTZ | |
| `version` | BIGINT | `@Version` optimistic lock. |

Indexed `(organization_id, status)` and a partial `(status, scheduled_for)` for the scheduled-run scan.

### request_group_items

Ordered members of a group. `target_kind` selects which column family is populated; the unused family
is null.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `group_id` | UUID | FK → `request_groups` `ON DELETE CASCADE`. |
| `sequence_order` | INTEGER | 0-based execution order. Unique `(group_id, sequence_order)`. |
| `target_kind` | `request_group_target_kind` | `QUERY` or `API_CALL`. |
| `datasource_id` | UUID | **QUERY** — bare id of the `datasources` row, no FK (nullable). |
| `sql_text` | TEXT | **QUERY** — inline SQL/NoSQL (nullable). |
| `query_type` | `query_type` | **QUERY** — parsed/classified type (nullable). |
| `transactional` | BOOLEAN | **QUERY** — reuses the single-member `BEGIN…COMMIT` envelope rules. Default FALSE. |
| `api_connector_id` | UUID | **API_CALL** — bare id of the `api_connectors` row, no FK (nullable). Connectors are hard-deleted, so it may name one that no longer exists. |
| `operation_id` | TEXT | **API_CALL** — null for a free-form call. |
| `verb` | VARCHAR(16) | **API_CALL** — HTTP method / GraphQL op / gRPC method. |
| `request_path` | TEXT | **API_CALL**. |
| `request_headers` | JSONB | **API_CALL** — the headers as typed. |
| `query_params` | JSONB | **API_CALL** — URL query parameters. |
| `body_type` | `api_body_type` | **API_CALL** — `NONE`/`RAW`/`FORM_DATA`/`FORM_URLENCODED`/`BINARY` (nullable). |
| `request_content_type` | TEXT | **API_CALL** — Content-Type for a `RAW` body. |
| `request_body` | TEXT | **API_CALL** — raw text or base64 of a binary/file body. |
| `form_fields` | JSONB | **API_CALL** — `[{key,type,value,filename,contentType}]` for form bodies. |
| `binary_filename` | TEXT | **API_CALL** — filename of a `BINARY` body. |
| `ai_analysis_id` | UUID | FK → `ai_analyses` (nullable) — per-item AI analysis. |
| `ai_risk_level` | `risk_level` | Per-item risk (nullable). |
| `ai_risk_score` | INTEGER | Per-item risk score (nullable). |
| `status` | `request_group_item_status` | `PENDING`/`EXECUTED`/`FAILED`/`SKIPPED`/`CANCELLED`. Default `PENDING`. |
| `result_snapshot` | TEXT | **API_CALL** — size-capped, field-masked response body (immutable). **QUERY** — the row count only (`rows=N`). |
| `response_status_code` | INTEGER | API_CALL execution metadata (nullable). |
| `response_truncated` | BOOLEAN | **API_CALL** — the stored response is incomplete: cut at the response size cap, or a paginated fetch that stopped early (V225). Default FALSE; always FALSE for a `QUERY` member. Rows that ran before V225 read FALSE because it was not recorded. |
| `pages_fetched` | INTEGER | **API_CALL** — how many upstream pages were merged into the snapshot (V225); `NULL` = the member ran as a single call. |
| `pagination_stop_reason` | TEXT | **API_CALL** — why the page loop stopped (V225), with the values of `api_requests.pagination_stop_reason`; `NULL` = single call. |
| `rows_affected` | BIGINT | QUERY execution metadata (nullable). |
| `error_message` | TEXT | Nullable — per-member failure reason. |
| `duration_ms` | INTEGER | Per-member execution duration (nullable). |
| `executed_at` | TIMESTAMPTZ | Nullable. |
| `created_at` | TIMESTAMPTZ | |

Indexed `(group_id, sequence_order)`.

### group_review_decisions

One decision per reviewer/stage covering the whole group (mirror of `review_decisions`). `decision`
reuses the shared `decision` enum; unique `(request_group_id, reviewer_id, stage)` backstops
idempotency.

| Column | Type | Notes |
|--------|------|-------|
| `id` | UUID PK | |
| `request_group_id` | UUID | FK → `request_groups` `ON DELETE CASCADE`. |
| `reviewer_id` | UUID | FK → `users`. |
| `decision` | `decision` | `APPROVED` \| `REJECTED` \| `REQUESTED_CHANGES`. |
| `stage` | INTEGER | Which stage of the aggregated approval chain. |
| `comment` | TEXT | Nullable. |
| `reviewer_role_name` | VARCHAR(100) | Nullable. The reviewer's role name when deciding (V208, #1368) — see [Reviewer role at decision time](#reviewer-role-at-decision-time). |
| `decided_at` | TIMESTAMPTZ | |

**Extension (V106).** `ai_analyses.request_group_item_id` (nullable UUID) is added, mirroring the
`api_request_id` column from AF-500, and the `chk_ai_analyses_target` CHECK now enforces **exactly one**
of (`query_request_id`, `api_request_id`, `request_group_item_id`) — keeping AI token-budget accounting
unified across queries, API calls, and group items.

---

## Database Indexes (Key)

```sql
-- Query requests: common filter patterns
CREATE INDEX idx_query_requests_status ON query_requests(status);
CREATE INDEX idx_query_requests_datasource ON query_requests(datasource_id);
-- Per-submitter evidence for the privileged-access report and the self-scoped dashboard (V168, #968)
CREATE INDEX idx_query_requests_submitter ON query_requests(submitted_by, created_at DESC);
CREATE INDEX idx_query_requests_created ON query_requests(created_at DESC);
-- Datasource health dashboard: per-datasource time-window aggregate (V52, AF-365)
CREATE INDEX idx_query_requests_datasource_created_at ON query_requests(datasource_id, created_at);
-- Stranded-analysis scan of StrandedQueryAnalysisJob (V226, #580; api_requests has the same one)
CREATE INDEX idx_query_requests_pending_ai ON query_requests (created_at) WHERE status = 'PENDING_AI';

-- Audit log: time-range queries
CREATE INDEX idx_audit_log_created ON audit_log(organization_id, created_at DESC);
CREATE INDEX idx_audit_log_actor ON audit_log(actor_id, created_at DESC);
CREATE INDEX idx_audit_log_resource ON audit_log(resource_type, resource_id);

-- Permissions: lookup by user+datasource
CREATE UNIQUE INDEX idx_permissions_user_ds ON datasource_user_permissions(user_id, datasource_id);
```
