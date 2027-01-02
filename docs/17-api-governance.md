# 17 — API Access Governance (AF-500)

AccessFlow governs **database** access at query time. **API Access Governance** extends the same
review → approval → audit model to **outbound API calls** — REST, SOAP, GraphQL, and gRPC — so a
team can register an API target, share controlled access with users, force calls through review, and
get a full audit of which APIs are called and by whom.

It lives in the `apigov` Spring Modulith module (`com.bablsoft.accessflow.apigov`) and deliberately
**reuses existing primitives** (review state machine, AI analyzer + rate limiter, `ColumnMasker`,
routing policy, audit log, credential encryption, JIT/break-glass permission model) rather than
reinventing them.

> **Delivery status.** Both halves are now implemented: the **foundation** (connector management,
> schema ingestion + operation catalog, per-user permissions) and the governed-call **pipeline**
> (submit → AI risk → routing → human review → guarded execution with response masking + snapshot,
> text-to-API, break-glass, scheduled and recurring execution, per-connector rate limits and call budgets). The gRPC connector accepts registration, schema
> upload, and review, but **call execution** for gRPC is not yet wired (REST / SOAP / GraphQL execute
> over the JDK HTTP client); a gRPC execution attempt returns a clear error, and mTLS is not presented
> on the gRPC probe.

---

## Module layout

```
com.bablsoft.accessflow.apigov/
├── api/         # ApiProtocol, ApiAuthMethod, ApiSchemaType, ApiOperation, views, commands,
│                # ApiConnectorAdminService, ApiSchemaService, ApiSchemaRevisionService,
│                # ApiConnectorHealthService, ApiConnectorUsageService + usage views, ApiUsageOutcome,
│                # ApiConnectorLimitKind, exceptions incl. ApiConnectorQuotaExceededException and
│                # IllegalApiUsageRangeException (§10) (JDK + project types only)
├── events/      # request lifecycle events and the connector events — ApiConnectorTokenFailureEvent,
│                # ApiConnectorBudgetExceededEvent, ApiSchemaDriftDetectedEvent, ApiConnectorUnhealthyEvent (§9)
└── internal/
    ├── DefaultApiConnectorAdminService, DefaultApiSchemaService
    ├── DefaultApiSchemaRevisionService  # schema refresh, revisions, drift findings, accept (§9)
    ├── DefaultApiConnectorHealthService # scheduled probe outcome + health read (§9)
    ├── ApiConnectorRateLimiter          # Redis token bucket + UTC day counter, fails open (§10)
    ├── DefaultApiConnectorUsageService  # cost accrual, usage read, budget percentage + notice (§10)
    ├── ApiSchemaCatalogCodec            # parsed-operation / filter JSON codec for schemas and revisions
    ├── DefaultApiRequestReplayService   # replay a terminal request as a new submission (§8)
    ├── DefaultApiCallTemplateService,   # saved call templates and their versions (§4)
    │   DefaultApiCallTemplateVersioningService
    ├── DefaultApiOperationPaginationAdminService, ApiPaginationConfigValidator,
    │   ApiPaginationConfigCodec         # pagination config per operation + connector default (§4)
    ├── ApiRequestCompositionRules       # body-size + catalog checks shared by submission and templates
    ├── ApiRequestAccessGuard            # permission + write classification, shared by submit and recheck
    ├── ApiRecurringOccurrenceService    # recheck, run or halt one slot of a recurring series (§4)
    ├── DefaultApiResponseDiffService,   # structural diff of two stored response snapshots (§8)
    │   ApiResponseStructuralDiffer      #   pure JSON / XML differ
    ├── SecureXmlParsers                 # the one hardened XML parser — masking and the diff
    ├── persistence/{entity,repo}/   # ApiConnectorEntity, ApiSchemaEntity,
    │                                 # ApiConnectorUserPermissionEntity, ApiSchemaRevisionEntity,
    │                                 # ApiSchemaDriftFindingEntity, ApiConnectorHealthCheckEntity,
    │                                 # ApiConnectorUsageDailyEntity (§10) + repos
    ├── schema/      # ApiSchemaParser SPI + OpenApi/GraphQl/Proto/Wsdl/Postman parsers + SchemaParserRegistry,
    │                # OperationCatalogDiff (pure catalog diff + content hash), SchemaSourceFetcher (URL fetch)
    ├── client/      # ApiCallExecutor (REST/SOAP/GraphQL over the JDK HTTP client; gRPC not yet wired),
    │                # ApiConnectorAuthApplier, ApiConnectorProber (test connection + scheduled health),
    │                # ApiPaginationFollower + LinkHeaderParser (paginated fetch, §4)
    ├── scheduled/   # ApiSchemaRefreshJob, ApiConnectorHealthJob (§9); ApiRequestRunJob (scheduled
    │                # runs + throttled retries, §10), RecurringApiRequestRunJob (§4),
    │                # StrandedApiExecutionJob (runs that died part-way, §4),
    │                # StrandedApiAnalysisJob (analyses lost in a crash, §4),
    │                # ApiRequestTimeoutJob, ApiReviewEscalationJob
    └── web/         # ApiConnectorController, ApiSchemaController, ApiCallTemplateController,
                     # ApiOperationPaginationController,
                     # DTOs, exception handler, audit writer
```

Cross-module references (`organization_id`, `review_plan_id`, `ai_config_id`, `created_by`,
`user_id`) are **bare UUID columns**, not JPA relationships — matching the `access` module — so an
apigov row survives after the referenced aggregate is deleted. The `apigov.api` package imports only
JDK + project types (enforced by `ApiPackageDependencyTest`).

---

## 1. Connectors + authentication

An admin registers an **API connector**: `name` (unique per org), `protocol`
(`REST`/`SOAP`/`GRAPHQL`/`GRPC`), `base_url`, optional `default_headers`, per-call `timeout_ms`,
`tls_verify`, and an `auth_method`
(`NONE`/`API_KEY`/`BEARER_TOKEN`/`BASIC`/`OAUTH2_CLIENT_CREDENTIALS`/`CUSTOM_HEADER`/`MTLS`).

**Default headers are not for credentials.** They are stored unencrypted, and the request editor
shows them, values included, to everyone who can use the connector. A header that carries a
credential by definition or wide convention (`Authorization`, `Cookie`, `X-API-Key`, … — the list is
in [docs/04 → Connectors](04-api-spec.md#connectors)) is refused on create and
update (`422 API_CONNECTOR_HEADER_NOT_ALLOWED`). The list is a guard against the obvious mistake,
not a classification: a credential under a name of your own is still accepted, so keep every secret
in the auth settings below or in a secret [variable](#6-dynamic-variables-af-613). A connector saved
before the check keeps the header until an admin removes it; meanwhile its value is shown only to
`API_CONNECTOR_MANAGE` holders.

Where the auth material lives depends on the method:

**Static credentials.** The four header-based methods take a `credentials` map, serialized and
**AES-256-GCM encrypted** via `core.api.CredentialEncryptionService` as one blob in
`auth_credentials_encrypted`, `@JsonIgnore`, and **never returned** — read views expose only
`auth_method` + a `has_credentials` flag. The keys `ApiConnectorAuthApplier` reads are:

| `auth_method` | `credentials` keys | Header sent |
|---|---|---|
| `API_KEY` | `header-name` (default `X-API-Key`), `api-key` | `<header-name>: <api-key>` |
| `BEARER_TOKEN` | `token` | `Authorization: Bearer <token>` |
| `BASIC` | `username`, `password` | `Authorization: Basic <base64(username:password)>` |
| `CUSTOM_HEADER` | `header-name` (default `X-Auth`), `header-value` | `<header-name>: <header-value>` |

**OAuth2 secrets.** `OAUTH2_CLIENT_CREDENTIALS` does not use the `credentials` map. Its client
secret, refresh token and resource-owner password each have their own encrypted column, and read
views expose only `oauth2_*_configured` booleans — see
[OAuth2 token sourcing](#oauth2-token-sourcing-af-500--506) below.

**mTLS material (#1017).** `MTLS` connectors carry a PEM client certificate (leaf then chain) and a
PEM private key (PKCS#8 RSA/EC or PKCS#1 RSA) in two dedicated columns — the certificate as given, the key
AES-256-GCM encrypted and never returned. The read view exposes `mtls_configured`,
`mtls_cert_subject`, `mtls_cert_fingerprint_sha256` and `mtls_cert_not_after`.
`ApiConnectorSslContextProvider` builds one `SSLContext` per connector, cached per JVM and validated
by a SHA-256 over the certificate, the stored key and `tls_verify` (bounded by
`ACCESSFLOW_APIGOV_MTLS_CONTEXT_TTL`), and both the executor and the prober (test connection and the
scheduled health probe) present it whatever CAs the server advertises, as long as the key type fits
(#1405) — so upload the leaf with its intermediates, or a server that cannot build the chain refuses
it. Neither follows a redirect, so a redirect never carries the certificate, or a
`tls_verify = false` handshake, to another host (#1404). An `MTLS` connector
without material fails closed. Fetching a schema from a URL — upload, the filter preview and
the scheduled refresh (§9) — goes through the same context (#1406), but only when the schema URL
has the connector `base_url`'s scheme, host and port: a spec served from another origin is fetched
with the platform's default trust store and no client certificate, so the certificate and a `tls_verify = false` handshake never reach an
unrelated host. A same-origin fetch on an `MTLS` connector without material fails closed with
`422 API_SCHEMA_FETCH_ERROR`. The OAuth2 token endpoint and the gRPC TCP probe stay
certificate-less. `tls_verify = false` is honoured for every HTTP connector.
The certificate's expiry is display data only: the read view returns `mtls_cert_not_after` and the
settings screen warns within 30 days, but nothing notifies on it.

Any of these secrets may instead be a [secret-store reference](#secret-store-references-1018), and
their age is tracked — see [Credential age and rotation](#credential-age-and-rotation-1019).

Connector secrets are also kept out of log lines (#1407). Every record that carries one — the
connector create / update / rotate-credentials requests and commands, the connector-variable
create / update requests and commands, and the records that hold live material at execution time
(`ResolvedApiVariables`, `ApiVariableRequestContext`, the outbound `ApiCallRequest` and the OAuth2
token response) — overrides `toString()` through `apigov.api.SecretRedaction`. Maps (`credentials`,
`ResolvedApiVariables.values`, the outbound headers and query parameters) print their keys with every
value masked; `oauth2_client_secret`, `oauth2_refresh_token`, `oauth2_password`, `mtls_client_key`,
the variable `secret`, each injected variable value, the outbound body and form fields and the
access token print as `<redacted>` (`null` when absent). Other fields, such as `default_headers` on
the admin records, print as given. A new secret component goes into the override **and** into the
secret set its record passes to `assertRedacts` in `ApiConnectorSecretRecordsToStringTest` /
`ApiConnectorSecretRequestsToStringTest`; the test only checks the components it is told are secret.

Governance config per connector: `review_plan_id`, `ai_analysis_enabled` + `ai_config_id` (both ids
must belong to the connector's organization; setting or changing `ai_config_id` to any other is
`422 ILLEGAL_AI_CONFIG_BINDING`),
`text_to_api_enabled`, `require_review_reads` / `require_review_writes` (map safe vs mutating methods
to review), and `max_response_bytes` (per-connector response-size cap, default 10 MiB; the effective
cap is the min of this and the system-wide `ACCESSFLOW_APIGOV_MAX_RESPONSE_BYTES` ceiling).

**Test connection** (`POST /api-connectors/{id}/test`) probes reachability without invoking an
operation: an HTTP GET to the base URL for REST/SOAP/GraphQL (any HTTP response = reachable), a TCP
connect for gRPC. The static `credentials` are never sent on the probe, but the test exercises the
rest of the connector's auth so a misconfiguration surfaces at setup time:

- `OAUTH2_CLIENT_CREDENTIALS` — a live token fetch first; a failure is the test result.
- A `credentials` value that is a secret reference is resolved; the first one that does not resolve
  fails the test, naming the provider, and nothing is probed.
- `MTLS` (and `tls_verify = false`) — the HTTP probe uses the connector's `SSLContext`, so the
  client certificate is presented. An `MTLS` connector without usable material fails the test rather
  than probing without it. The gRPC TCP connect carries no TLS, so no certificate.

CRUD is admin-gated and org-scoped; every mutation writes an audit row
(`API_CONNECTOR_CREATED`/`_UPDATED`/`_DELETED`, and `API_CONNECTOR_CREDENTIALS_ROTATED` for the
rotate endpoint). Resolving a secret reference is audited too — see below.

**Scheduled health (#894).** A connector can also be probed on a timer — set
`health_check_interval_minutes` — and is marked `UNHEALTHY` after enough consecutive failures, which
alerts org admins once per outage. The manual test above never counts toward that. See
[§9](#9-schema-drift--connector-health-epic-890).

### OAuth2 token sourcing (AF-500 / #506)

When `auth_method = OAUTH2_CLIENT_CREDENTIALS`, AccessFlow obtains the outbound access token itself
rather than relying on a hand-pasted bearer token. The connector row carries the (returnable)
non-secret config — `oauth2_token_uri`, `oauth2_client_id`, `oauth2_scopes`, `oauth2_audience`,
`oauth2_username`, plus the `oauth2_grant_type` and `oauth2_client_auth` enums — and the AES-256-GCM
encrypted, `@JsonIgnore`, never-returned secrets `oauth2_client_secret_encrypted`,
`oauth2_refresh_token_encrypted`, and `oauth2_password_encrypted` (read views expose only
`oauth2_*_configured` booleans).

- **Grant types** (`oauth2_grant_type`): `CLIENT_CREDENTIALS` (M2M, default), `REFRESH_TOKEN`
  (exchange a stored long-lived refresh token), and `PASSWORD` (resource-owner — needs
  `oauth2_username` + `oauth2_password`).
- **Client authentication** (`oauth2_client_auth`): `CLIENT_SECRET_BASIC` (HTTP Basic header with
  URL-encoded `client_id:client_secret`, the RFC 6749 §2.3.1 default) or `CLIENT_SECRET_POST`
  (credentials in the form body). An optional `oauth2_audience` (Auth0-style) is added when set.
- **Caching & refresh.** `ConnectorOAuth2TokenService` posts the configured grant to
  `oauth2_token_uri` via a dedicated `apigovOAuth2RestClient`, parses `access_token` / `expires_in` /
  `token_type`, and caches the token (AES-GCM encrypted) in Redis under
  `apigov:oauth2:token:<connectorId>` with TTL = `expires_in − skew` (floored at ≥ `PT10S`; a
  fallback TTL is used when `expires_in` is absent). The token is reused across calls and refreshed
  on expiry or on a single upstream `401` (evict → re-fetch → retry once).
- **Fail-safe.** Any token-fetch failure (missing config, non-2xx, transport error, missing
  `access_token`) raises an execution error → the governed request goes `FAILED` with a clear message;
  the token, client secret, refresh token, and password are never logged, audited, or returned. A
  real network fetch writes one `API_CONNECTOR_OAUTH2_TOKEN_REFRESHED` audit row (never on a cache
  hit). Repeated consecutive failures crossing
  `accessflow.apigov.oauth2-token-failure-alert-threshold` publish an
  `API_CONNECTOR_OAUTH2_TOKEN_FAILED` notification fanned out to org admins (the connector is
  effectively down).

### Secret-store references (#1018)

Every write-only connector secret — each value of the `credentials` map, `oauth2_client_secret`,
`oauth2_refresh_token`, `oauth2_password` and `mtls_client_key` — may be an external secret
reference instead of a literal: `vault:<mount>/<path>#<field>`, `aws:<name-or-arn>[#jsonField]` or
`azure:<secret-name>`, with exactly the grammar and validation datasources got in AF-448 (see
[docs/07-security.md → External secret stores](07-security.md#external-secret-stores-af-448)). `GET /api-connectors/secret-providers`
lists the providers enabled in the deployment.

- **Storage.** A reference is validated on create/update (`400 INVALID_SECRET_REFERENCE` /
  `400 SECRET_PROVIDER_DISABLED`) and stored as given; anything else is AES-256-GCM ciphertext.
  The credential map stays one encrypted blob whose values may each be references.
- **Resolution.** References are fetched through
  `SecretResolutionService.resolveForApiConnector`: `credentials` values on every execution and on
  test connection, the OAuth2 secrets on every token fetch (including test connection), and the mTLS
  key on every `SSLContext` build (execution, test connection, health probe, a same-origin schema
  fetch or refresh). The health probe never
  reads the `credentials` map or fetches a token, so only test connection catches a bad reference
  there before a real call does. `apigov` caches no resolved secret; the OAuth2 access token
  (the product of the secret) stays in Redis, and the mTLS `SSLContext` is reused for its TTL, which
  is what picks up a rotation behind an unchanged reference.
- **Failure.** A store failure marks the request `FAILED` — never with the value — and fails test
  connection. A `credentials` or OAuth2 failure names the provider; an mTLS key failure reports
  unusable mTLS material and also fails the scheduled health probe.
- **Scope.** The connector-variable `secret` (an HMAC signing key) is still local ciphertext only; a
  reference typed there is used as the literal key.
- **Audit.** Each resolve writes `API_CONNECTOR_SECRET_RESOLVED` or
  `API_CONNECTOR_SECRET_RESOLUTION_FAILED` against the connector. A success carries the provider and
  the reference (a store path) as metadata. A failure carries the provider, the reference as
  `<provider>:<redacted>` and the kind of failure — never the path, because the text after the
  prefix may be a password that was read as a reference
  ([docs/07](07-security.md#external-secret-stores-af-448)).
  Because nothing is cached, a connector whose credential is a reference writes one row per
  referenced value per call (and per OAuth2 token fetch / mTLS context build) — a deliberate cost
  of the audit trail. OAuth2 and mTLS secrets are resolved far less often, because the token and
  the TLS context they produce are reused.
- **mTLS.** For a referenced key only the certificate is parsed at write time; the key/certificate
  match is checked when the key is first resolved and fails closed like any other unusable material.

### Credential age and rotation (#1019)

AccessFlow tracks how old a connector's secrets are, warns once when they pass a maximum age, and
offers one audited call to replace them.

- **The stamp.** `credentials_rotated_at` is when the connector's secrets were last set: on create
  when any secret is supplied, on update when a secret is sent (a `credentials` map on a connector
  with an auth method, or a non-blank OAuth2 secret or mTLS key), and on rotate. Clearing a
  secret does not restamp, so the remaining ones never look fresher than they are. It is a stamp,
  not a history.
- **Stale.** The read view's `credentials_stale` is computed at read time and is `true` only when
  all three hold: `auth_method` is not `NONE`, `credentials_rotated_at` is older than
  `ACCESSFLOW_APIGOV_SECRET_MAX_AGE` (default `P90D`), and the connector holds at least one secret
  AccessFlow itself stores. A connector whose secrets are all secret references is never stale —
  the secret store owns their rotation.
- **The warning.** `ApiConnectorSecretAgeJob` ticks every
  `ACCESSFLOW_APIGOV_SECRET_AGE_CHECK_INTERVAL` (default `PT24H`) and publishes one
  `API_CONNECTOR_SECRET_STALE` notification per stale episode to every active org admin; the next
  secret change re-arms it. It is a warning: no PagerDuty trigger, no ticket, and no request path
  reads the flag — a stale connector keeps working.
- **Rotate.** `POST /api-connectors/{id}/rotate-credentials` (`API_CONNECTOR_MANAGE`) replaces
  secrets and nothing else: any of `credentials`, the OAuth2 secrets, and the mTLS certificate and
  key. Blank fields are ignored (clearing a secret stays on `PUT`); a request that names no secret
  is `422 API_CONNECTOR_ROTATION_EMPTY`. The create/update storage rules apply — encryption or a
  validated secret reference, the mTLS pair check — and the cached OAuth2 token and mTLS
  `SSLContext` are evicted, so the next call uses the new material.
- **Audit.** `API_CONNECTOR_CREDENTIALS_ROTATED`, carrying the names of the rotated fields only —
  never a value.

Certificate expiry is separate from secret age and has no notification of its own. Request and
response shapes are in [docs/04-api-spec.md](04-api-spec.md); the stamp's write path and the job's
once-per-episode guard are in [docs/05-backend.md](05-backend.md).

### A stored secret stays with its host

Connector secrets are write-only: whoever edits a connector cannot read them. They must not be read
for that person by moving the URL they are sent to. So an update that changes the **origin** —
scheme, host or port — of a URL is refused with `422 API_CONNECTOR_SECRET_REQUIRED` (`field` names
the URL) unless the same request replaces or clears every stored secret that would be sent there:

| URL that moved | Stored secrets that must be replaced or cleared |
|---|---|
| `base_url` | `credentials`, and `oauth2_client_secret` / `oauth2_refresh_token` / `oauth2_password` — the token they buy is sent to the base URL |
| `oauth2_token_uri` | `oauth2_client_secret`, `oauth2_refresh_token`, `oauth2_password` |

A new path on the same origin (`/v1` → `/v2`) needs nothing. A URL that does not parse counts as
moved. The check reads what is stored, not the auth method in force: a secret left behind with auth
switched to `NONE` would be sent again once auth is switched back, so it counts too — clear it with
an empty `credentials` map or an empty OAuth2 secret. The mTLS key is not covered, because a TLS
handshake proves possession of a key without disclosing it. Connector variables
([§6](#6-dynamic-variables-af-613)) are not covered either: a secret-bearing variable is still
substituted into calls to the new host, so review them when a connector is moved. The rule is the
one deployment verification credentials follow
([docs/07](07-security.md#deployment-governance-security-epic-af-682)).

## 2. Schema ingestion & operation catalog

An admin uploads a schema document (`POST /api-connectors/{id}/schemas`) with a `schema_type`
(`OPENAPI`/`WSDL`/`GRAPHQL_SDL`/`GRPC_PROTO`/`POSTMAN_COLLECTION`) and `raw_content`. It is parsed **immediately** into a
normalized `ApiOperation` catalog — `operationId`, `verb`, `path`, `summary`, and a **read/write
classification** (`write`) so the same review plans and permissions apply uniformly:

- **read** = `GET`/`HEAD`/`OPTIONS`, GraphQL `query`, name-heuristic reads (get/list/describe/…)
- **write** = `POST`/`PUT`/`PATCH`/`DELETE`, GraphQL `mutation`, gRPC unary writes, SOAP mutating ops

Parsers live behind the `ApiSchemaParser` SPI, dispatched by `SchemaParserRegistry`:

| Type | Parser | Implementation |
|------|--------|----------------|
| `OPENAPI` | `OpenApiSchemaParser` | swagger-parser (`io.swagger.parser.v3:swagger-parser`), JSON or YAML, OpenAPI 2/3 |
| `GRAPHQL_SDL` | `GraphQlSchemaParser` | lightweight SDL extractor (root `Query`/`Mutation` fields) |
| `GRPC_PROTO` | `ProtoSchemaParser` | lightweight `.proto` extractor (`service`/`rpc` → `service.method`) |
| `WSDL` | `WsdlSchemaParser` | JDK DOM (XXE-hardened); `portType` `<operation>` elements |
| `POSTMAN_COLLECTION` | `PostmanCollectionParser` | Collection v2.x JSON tree (#612); folders flattened, examples inferred, credentials + scripts stripped |

> The GraphQL/proto/WSDL/Postman parsers are dependency-free (no graphql-java / wire / wsdl4j) to keep
> the build offline-reproducible; they cover the common document shapes. Replacing them with the full
> grammar libraries is a drop-in change behind the SPI if richer request/response schema extraction
> is needed.

A parser returns `apigov.api.ParsedApiSchema` — the operation list plus two optional extras a format
may carry: `detectedAuthMethod` (the auth scheme the document declares) and `sanitizedContent` (a
redacted document to persist in place of the upload). Only the Postman parser populates them today;
the other four return `null` for both.

**Postman collections (#612).** A Collection v2.x export is a first-class schema source for teams
with no OpenAPI document. Folders flatten into a slugified deterministic `operationId`
(`billing/invoices/create-invoice`); collection `variable[]` values are substituted and every
remaining `{{var}}` — plus Postman's `:id` form — becomes a `{var}` path template, leaving `base_url`
to the admin. Because Postman stores **examples, not schemas**, `requestSchema`/`responseSchema` are
*inferred* from the saved example bodies (`JsonShapeInferrer`) and are correspondingly less precise
— the upload UI says so. Two hard security rules: the collection's declared auth **type** is read
(surfaced as `api_schemas.detected_auth_method`) but **no credential value is ever persisted**, and
`event` blocks — arbitrary pre-request/test JavaScript — are dropped entirely. Since `raw_content`
stores the document verbatim, the parser returns a redacted copy (credential arrays and `event`
blocks removed) as `sanitizedContent`, and that is what gets stored. A v1 export is rejected `422`
with a pointer to Postman's v2.1 export; documents over 5 MiB or 2000 requests are rejected too.

The catalog is cached on `api_schemas.parsed_operations` and parsed on upload. A schema loaded from
a URL can also be re-fetched on a schedule, but a refresh never replaces the catalog by
itself: it records a revision, reports the differences as drift findings, and waits for an admin to
accept it ([§9](#9-schema-drift--connector-health-epic-890)). Invalid documents are rejected
`422 API_SCHEMA_PARSE_ERROR`. The editor reads the catalog via `GET /api-connectors/{id}/operations`.

## 3. Sharing connectivity with the team

`api_connector_user_permissions` grants a user access to a connector: `can_read` (safe methods),
`can_write` (mutating), `can_break_glass`, `expires_at` (JIT), `allowed_operations` (an operation-id
subset), and `restricted_response_fields` (dot-paths masked in that user's responses). Admins manage
grants under `/api-connectors/{id}/permissions`; non-admins only see connectors they're granted. An
existing grant is editable in place via `PUT /api-connectors/{id}/permissions/{permissionId}` (same
fields, minus `user_id`) — capabilities, expiry, allowed operations, and masked fields can be changed
without revoking and re-creating, preserving the grant's `created_by`/`created_at` provenance.
When the grant came from an access request, its expiry decides what happens to it when the request
ends (see below).

**Self-service JIT grants (AF-567).** Besides admin grants, a user can *request* time-boxed
connector access through the shared access-request flow (`POST /access-requests` with
`connector_id` — see [docs/04-api-spec.md → Access Request Endpoints](04-api-spec.md) and
[docs/05-backend.md → JIT time-bound access requests](05-backend.md)). Reviewer eligibility resolves
through the connector's `review_plan_id`; on final approval the request materialises as an
`api_connector_user_permissions` row (`expires_at = now + requested_duration`, `can_read`/`can_write`
and the requested `allowed_operations` only — never break-glass; a request cannot set or change
response-field restrictions), visible on the connector's permissions tab alongside admin-granted
rows and revoked automatically by
`AccessGrantExpiryJob` (or early via `POST /admin/access-requests/{id}/revoke`). A standing
(non-expiring) direct grant is never clobbered — approval fails 409; an existing time-boxed direct
grant is replaced in place by the `(connector_id, user_id)` upsert, and its
`restricted_response_fields` carry over, as a replaced datasource grant's masks and denials do.
Group grants are never considered or touched. `EffectiveApiConnectorPermissionResolver` treats JIT
rows exactly like admin-granted expiring rows (excluded once past `expires_at`).

There is one row per user and connector, so an admin `POST` or `PUT` during an active request
changes the request's row. If the admin gives it no expiry, or a later one than the request's, it
becomes an admin grant: it stays when the request expires or is revoked early, and ending the access
takes `DELETE /api-connectors/{id}/permissions/{permissionId}` (or an access review). A request
approved later still replaces an admin grant that has an expiry, never one without. With the same
expiry or an earlier one it is still the request's, and an early revoke removes it together with the
admin's changes. See [docs/05-backend.md → JIT time-bound access requests](05-backend.md).

**Recertification (#1328).** Standing user grants are attestable: a `CONNECTOR` (one connector) or
`ORGANIZATION_CONNECTORS` (every active connector) attestation campaign snapshots them into items
reviewed by the connector review plan's approvers (org admins when there is no plan or the plan names no approvers), and a `REVOKE`
decision deletes the grant through `revokePermission`. Group grants are not attested — the same rule
as datasource attestation. See [docs/05-backend.md → Access recertification
campaigns](05-backend.md#access-recertification-campaigns-af-384) and §9 *Grant impact*.

## 4. Governed-call pipeline

`api_requests` mirrors `query_requests` and reuses the `query_status` lifecycle
(`PENDING_AI → PENDING_REVIEW → APPROVED → EXECUTED` + reject/timeout/fail/cancel). Submit
(`POST /api/v1/api-requests`, 202):

1. **Permission + classification.** Non-admins need an active connector permission with the right
   capability (read vs write); a call is classified write from its schema operation, else from the
   verb. On REST only `GET`, `HEAD` and `OPTIONS` are reads: any other verb (`MERGE`, `PURGE`, a
   vendor verb) is a write, and `TRACE` and `CONNECT` are refused. SOAP/GraphQL/gRPC default to write
   = fail-safe to review. `allowed_operations` scopes which operations a user may call; under a
   non-empty list a call that names no operation is refused (`403`), since it names nothing the list
   could admit, and so is an operation the list names but the connector's schema does not hold —
   with nothing to compare the call with, the name proves nothing.
2. **Schema validation.** When the connector has a schema and an `operation_id` is supplied, it must
   exist in the catalog (else `422 API_REQUEST_VALIDATION_ERROR`). Free-form calls (no `operation_id`)
   are accepted and classified from the verb as above. **On a connector that has a schema, a
   free-form call always goes to review** (step 4): it was compared with nothing, so neither the
   connector's `require_review_reads` / `require_review_writes = false`, nor a review plan that waives
   human approval, nor an `AUTO_APPROVE` routing policy approves it. A connector with no schema is
   unaffected: there every call is free-form, and its review settings decide.
   **The request must be the operation it names** (else the same `422`). The operation id decides
   read/write, the allow-list and the `write` / `verbs` / `operations` routing conditions, so
   `ApiOperationMatcher` compares it with what would be sent:
   - **REST** — the verb is the operation's verb, and the path matches its template below the base
     URL: literal segments equal, one non-empty segment per `{parameter}` (no `..`, also not as
     `..;x`; no encoded `/`). When another operation of the same verb matches the same path more
     specifically (`/customers/export` beside `/customers/{id}`), the path is that operation's, as a
     router would decide.
   - **GraphQL** — the verb is the operation's type; the call goes to the base URL itself (an empty
     path, `/`, or the base URL written out); the content type, if set, is `application/json` in
     UTF-8; and the body is a JSON object with no keys other than `query`, `variables` and
     `operationName`, whose `query` holds exactly one operation of that type selecting only that root
     field. Aliases and fragment definitions are fine; a fragment spread at the root, a `query`
     parameter in the URL, a duplicate JSON key or a persisted query is not.
   - **SOAP** — the call goes to the base URL itself; the content type, if set, is `text/xml` or
     `application/soap+xml` in UTF-8; the `Body` holds exactly one element, named as the operation;
     and an action the submitter sets — the `SOAPAction` header, the content type's `action`
     parameter or a WS-Addressing `Action` header in the envelope — is empty or ends in that name. A
     document/literal service whose body element is not the operation name cannot name the operation.
   - **Every protocol** — no `X-HTTP-Method-Override` (or `_method` parameter), `X-Original-URL`,
     `X-Rewrite-URL`, `Content-Encoding` or `Transfer-Encoding` header from the submitter: each makes
     a server run, serve or decode something other than what was compared.
   - gRPC is not checked: such calls are not executed.

   Anything AccessFlow cannot read with certainty is refused, never guessed — the upstream server is
   what finally reads the request. To send something else, submit without an `operation_id`. The same
   comparison runs again on the call as it goes out, after connector variables are substituted, for
   every way a request runs (manual, scheduled, recurring, request-group member): a call that is no
   longer its operation is not sent and the request ends `FAILED`. That includes a request approved
   before this rule existed.
   **Origin check.** Separately from the schema, and for free-form calls too, the path stays on the
   connector (#1523): `request_path` is relative to `base_url`, and an absolute one (starting
   `http://` or `https://`) must keep the base URL's scheme, host and port, else
   `422 API_REQUEST_PATH_NOT_ALLOWED` — the auth headers, an OAuth2 token, the mTLS client
   certificate and a `tls_verify = false` handshake all go wherever the call goes. An absolute path
   whose authority does not parse, or carries a `{{…}}` placeholder that would pick the host at
   execution, is refused too. The rule is the **origin**, not a path prefix: on a base URL of
   `https://gateway.example/tenant-a`, a path to `/tenant-b/…` on the same host is allowed, and the
   reviewer sees it. The rule lives once in `client/ApiRequestOrigin`; request-group drafts reach it
   through `api.ApiRequestPathPolicy`.
   **Request-group members.** An API member of a [request group](04-api-spec.md#request-chaining--grouping-af-501)
   is held to steps 1 and 2 as well, through `api.ApiCallAccessPolicy`: when the draft is saved and
   again when the group is submitted, so a call cannot be bundled that could not be submitted on its
   own. The group's review requirement reads the connector's settings too
   (`ApiCallAccessPolicy.reviewNeed`): on a connector with no review plan, a member whose kind of
   call has `require_review_reads` / `require_review_writes` on makes the group require one approval,
   and a member that names no catalog operation always does, even under a plan that waives approval.
   Routing policies (step 4) are not evaluated for group members.
3. **AI risk.** `ApiRequestSubmittedEvent` → `ApiAnalysisListener` → `ai.api.ApiCallAnalyzer`
   (rate-limited, async), persisting into `ai_analyses` (keyed `api_request_id`) and publishing
   completed/failed/skipped. Failure escalates to human review — never blocks. The analysis is skipped
   when the connector has AI off **or no `ai_config_id` bound**; a bound configuration that was deleted is
   a failure, and so is one that belongs to another organization, which is never used
   ([details](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization)). A request whose analysis was lost in a crash is moved on by `StrandedApiAnalysisJob`
   after `ACCESSFLOW_APIGOV_STRANDED_ANALYSIS_AFTER` (default one hour), without calling a model
   ([details](05-backend.md#running-without-ai-580)).
4. **Routing + review.** `ApiReviewStateMachine` applies the first matching `api_routing_policies`
   entry (`AUTO_APPROVE`/`AUTO_REJECT`/`REQUIRE_APPROVALS`/`ESCALATE`), else the connector's
   require-review flags + review plan. A call that names no operation of the connector's catalog —
   a free-form call, or one whose operation has since left the catalog — is the exception: an
   `AUTO_APPROVE` match is not applied to it (the other three actions are), and it goes to review
   whatever the flags and the plan say, needing the plan's approval count, or one. The rule is in
   `ApiDecisionEvaluator`, so the decision trace ([§7](#7-decision-trace-af-967)) shows it. A
   break-glass call skips this step as before. Policies can also match the connector's month-to-date budget
   (`budgetExhausted`, `minBudgetUsedPercent` — [§10](#10-rate-limits-quotas--call-budgets-epic-970)).
   Admins manage the policies on the connector's **Routing policies** settings tab or through
   `/api/v1/admin/api-routing-policies` (#1330, below).
   `ApiReviewService` records per-stage decisions;
   **the submitter can never self-approve**; decisions are idempotent.
   The submitter can remind the reviewers of a waiting request with
   `POST /api-requests/{id}/nudge`, once per cooldown (#1455 —
   [details](05-backend.md#review-escalation-and-nudges-622)).
   The request detail names each decision's reviewer (name, email, the role held when deciding —
   stored with the decision since #1368, the current role for an older one — and the delegator
   for a delegated decision) and, while `PENDING_REVIEW`, carries `review_progress` (#1360):
   approvals granted against `api_requests.required_approvals`, plus the plan's stage-1 approver
   rules still awaited — a named user, or a role that is never expanded into its members.
   `ApiReviewProgressService` builds it; it is the apigov counterpart of `workflow`'s
   `ReviewProgressService`, rebuilt here because `apigov` must not depend on `workflow`. Review is
   single-stage, so there is always one stage. A connector with no plan still reports the counts
   with nobody named (any `API_REQUEST_REVIEW` holder may decide) — as does a plan whose rules all
   sit at stage 2 or later, where only `REVIEW_OVERRIDE` holders can decide. The block is advisory — the
   review service alone decides who may act — and the detail page does not refresh on its own
   (there are no apigov realtime events).
5. **Execution.** `ApiExecutionService` runs an APPROVED call (submitter-triggered
   `POST /{id}/execute`, or the scheduled-run job at `scheduled_for`). A connector rate-limit
   pre-check runs first ([§10](#10-rate-limits-quotas--call-budgets-epic-970)): a call over the
   connector's per-minute or per-day limit is not sent — the request stays `APPROVED`, gains
   `throttled_until` and is retried automatically. Otherwise the request is
   [claimed](#one-run-per-request), so no second run can send it. `ApiCallExecutor` then re-checks the origin on the
   final URL, after variable substitution: a stored row from before #1523, or a path that a
   connector variable or a per-request override turns absolute (`{{v}}/x`), is never sent and ends
   `FAILED`. A call that passes injects connector auth +
   default headers, caps the response at min(`max_response_bytes`, system `max-response-bytes` ceiling)
   with a UTF-8-safe cut, masks the caller's `restricted_response_fields` recursively by dot-path via
   `ColumnMasker`, stores the full masked response snapshot for download, and records EXECUTED /
   FAILED. Every outcome, a throttled attempt included, accrues into the connector's daily usage
   rollup. An operation with a pagination config is fetched page by page into one response first
   ([below](#paginated-fetch-980)). The detail view returns a bounded inline preview (`response_preview_bytes`); the full body
   is fetched via `GET /api-requests/{id}/response`.

**Break-glass** (`submission_reason=EMERGENCY_ACCESS`, gated by `can_break_glass`) force-approves and
executes immediately, opens a mandatory retro-review in `break_glass_events` (apigov publishes a
synchronous `ApiBreakGlassExecutedEvent`; the workflow module's `ApiBreakGlassReviewListener` calls
`workflow.api.BreakGlassService.openApiBreakGlassReview` in the transaction that records the request,
which commits before the call goes out, so even a run that dies leaves its review — event-based so
apigov never depends on workflow, which would close an access → apigov → workflow module cycle,
AF-567), writes a prominent
`API_REQUEST_BREAK_GLASS_EXECUTED` audit row, and fans out to org admins. **Scheduled execution**:
`ApiRequestRunJob` fires APPROVED requests at `scheduled_for`, and on the same tick retries throttled
ones whose `throttled_until` has passed (§10); `ApiRequestTimeoutJob` auto-rejects
(TIMED_OUT) requests that sit in PENDING_REVIEW past `accessflow.apigov.review-timeout`. Both are
`@SchedulerLock`-guarded.

**Rate limits, cost and budget** (epic #970) act at step 5 — a throttled request stays `APPROVED`
and is retried by `ApiRequestRunJob`, and every outcome accrues into a daily usage rollup — and feed
step 4 through the budget conditions. Break-glass skips the limiter; a throttled request-group member
fails. See [§10](#10-rate-limits-quotas--call-budgets-epic-970).

**Replay and response diff** work on a finished request: the submitter can re-submit a terminal
request as a new governed call, and an executed request's stored response can be compared with the
previous run of the same call. Both are described in [§8](#8-replay--response-diff-epic-885).

**Text-to-API** (`POST /api/v1/api-requests/generate`) turns plain English into a concrete call
draft via `ApiCallAnalyzer.generateApiCall`, enabled only for connectors with a parsed schema and
`text_to_api_enabled`. A debounced risk preview is at `POST /api/v1/api-requests/analyze`.

### One run per request

An approved request gets **at most one run**, whoever starts it: the submitter, a job, or both at the same
moment. Within that run a call is repeated only after an OAuth2 `401`, with a fresh token.

- **The claim.** Just before the first upstream call, `ApiExecutionRecorder.claim` locks the request row,
  checks that it is `APPROVED` and unclaimed, takes the rate-limit slot, stamps `execution_started_at` and
  commits. An approved request can wait for days (a schedule, a throttle), so the claim first checks two
  things that were true at approval: the connector is still active, and the submitter's account is. If
  either is not, nothing is claimed, sent or charged, no rate-limit slot is spent, and the request ends
  `FAILED` saying which — for a manual execute, the scheduled run and a throttle retry alike (the
  recurring recheck applies the same two rules before each occurrence). An API member of a request
  group fails the same way when its connector is inactive. A second execute gets `409 API_REQUEST_EXECUTION_IN_PROGRESS`: it spends no rate-limit slot and
  sends nothing. A claimed request can no longer be cancelled either (the same `409`), and
  `ApiRequestRunJob` skips it. A request deferred by a rate limit is *not* claimed, so its retry works as
  before.
- **The call holds no lock and no database connection.** The claim, the outcome and the usage accrual are
  short transactions of their own.
- **A run that fails unexpectedly ends the request `FAILED`** rather than leaving it to be sent again. It is
  charged like any other failed attempt. If the API had already answered and only the processing or saving of
  its response failed, the message says so.
- **A run that dies** (the process is killed, or the database is down when the outcome is saved) leaves the
  request `APPROVED` with its claim. `StrandedApiExecutionJob` (every minute,
  `ACCESSFLOW_APIGOV_STRANDED_EXECUTION_POLL_INTERVAL`) records it `FAILED` once the claim is older than
  `ACCESSFLOW_APIGOV_STRANDED_EXECUTION_AFTER` (default 15 minutes, never less than the pagination time
  budget plus 5 minutes) plus twice the connector's `timeout_ms`. It never sends the request: the call may
  or may not have reached the API, and the message asks the submitter to check there before submitting it
  again. The audit row has no actor and carries `outcome_unknown=true` and `trigger=stranded_execution`; for
  a break-glass request it also carries `submission_reason=EMERGENCY_ACCESS`, because a run that died never
  wrote its `API_REQUEST_BREAK_GLASS_EXECUTED` row.
  Nothing is charged, because nobody knows whether a call was made. The job also ends an occurrence of a
  recurring series whose process died before it could claim it.
- **A run that outlives that limit** still charges its usage when it ends, but does not rewrite the
  recorded outcome; its response is discarded.

The claim is a database column, not a Redis lock like the one queries use on top of theirs. The connector
rate limiter lets calls through when Redis is down, and a Redis lock here would undo that. The price is
that a dead run is recognised by its age, not at once. API members of a request group have no
`api_requests` row and are not covered; the group's own run is what stops them running twice.

### Routing policies (#1330)

A routing policy is one ordered rule: *when these conditions all hold, do this*. Step 4 evaluates
the organization's enabled policies that apply to the connector — its own plus the organization-wide
ones (`connector_id` null) — by ascending `priority`, then `created_at`, then `id`, and the first
match decides. Priorities are not unique; the tie-break exists so that two policies sharing a
priority are not ordered by whatever the database returns.

| Action | Effect |
|---|---|
| `AUTO_APPROVE` | The call is approved without review. Not applied to a call that names no operation of a connector's catalog: that call goes to review. |
| `AUTO_REJECT` | The call is rejected. |
| `REQUIRE_APPROVALS` | The call goes to review needing `required_approvals` approvals, replacing the plan's count. |
| `ESCALATE` | The call goes to review needing the plan's minimum **plus** `required_approvals`. |

Six conditions exist, AND-ed, each optional: call type (read or write), verbs, schema operation
ids, a minimum AI risk level, whether the monthly budget is used up, and a minimum budget-used
percentage. A policy with none matches every call. Routing is skipped entirely when AI analysis
failed — the call goes to review — so a policy can never auto-approve a call nobody could score.

**Managing them.** The connector's **Routing policies** settings tab (`?tab=routing`) lists the
policies that apply to that connector, the organization-wide ones tagged *Global*, and edits them in
a modal; the *Scope* switch decides between this connector and every connector. The same operations
are `GET`/`POST`/`PUT`/`DELETE /api/v1/admin/api-routing-policies`
([docs/04](04-api-spec.md#api-routing-policies-1330)), under `API_CONNECTOR_MANAGE` — the permission
that already gates the settings page and the decision trace. An `AUTO_APPROVE` policy removes human
review of outbound calls, so treat that permission accordingly ([docs/07](07-security.md)).

**Why writes are validated.** `ApiRoutingPolicyEngine` reads the stored `conditions` JSON leniently:
a key it does not know is ignored, and a stored value that is not a JSON object at all (`[]`, `null`)
has no keys to read — either way the policy matches every call. That is not acceptable for a rule that can approve or reject on its own, so the
API is strict where the engine is not:

- conditions are typed fields, and an unrecognized field anywhere in the body is `400` rather than
  ignored. The application's JSON mapper drops unknown properties by default; the request records
  collect them and fail validation;
- an approval count is required exactly for `REQUIRE_APPROVALS` and `ESCALATE`
  (`422 ILLEGAL_API_ROUTING_POLICY`);
- `verbs` is the one condition that is *not* checked against a list. The verb a call carries depends
  on the protocol — an HTTP verb for REST, `query` / `mutation` for GraphQL, a method or operation
  name for gRPC and SOAP — so any verb is accepted (HTTP ones are stored upper-case; matching is
  case-insensitive). A mistyped verb therefore saves, and the policy never matches: the safe
  direction, unlike a mistyped key, and visible on the *Simulate* tab;
- a connector-scoped policy must name a connector of the caller's organization; anything else is
  `404`, never `403`;
- `PUT` carries the `version` last read, and a stale one is `409` instead of a silent overwrite.

A row written before this API existed, or directly in the database, is still listed. The keys the
typed fields cannot carry come back as `unknown_condition_keys`, the tab flags the policy and warns
in the modal, and saving rewrites `conditions` from the typed fields. Until it is saved the row
routes as the engine reads it, which for an unknown key means *as if that condition were absent*. Deleting a connector deletes its
scoped policies.

Check a policy before relying on it: the **Simulate** tab ([§7](#7-decision-trace-af-967)) walks a
hypothetical call through every policy in order and marks the one that decides.

### Recurring requests (#979)

A request submitted with `recurrence_rule` and `recurrence_until` is a **series**: a reviewer approves
the call, its cadence and its end once, and AccessFlow then makes the call on every slot. It is the API
counterpart of recurring queries (#627) and shares their rule parser, `core.api.RecurrenceRuleService`.
Fields and validation are in
[docs/04 → "Recurring API requests"](04-api-spec.md#recurring-api-requests-979).

**Approving the series approves every occurrence.** Routing policies, AI analysis and human review run
once, on the series. A routing policy added later does not affect a series already approved; to stop one,
cancel it.

`RecurringApiRequestRunJob` (`ACCESSFLOW_APIGOV_RECURRING_RUN_POLL_INTERVAL`, default one minute) picks
up due series. For each, `ApiRecurringOccurrenceService`:

1. **Rechecks, and fails closed.** `ApiRequestAccessGuard` applies the same permission rules as
   submission, against current state. The first check that fails halts the series:

   | Halt reason | Cause |
   |---|---|
   | `ORGANIZATION_DISABLED` | A platform administrator disabled the organization. |
   | `SUBMITTER_INACTIVE` | The submitter's account is inactive or gone. |
   | `CONNECTOR_INACTIVE` | The connector is inactive or gone. |
   | `OPERATION_REMOVED` | The connector has a catalog and the operation is no longer in it. |
   | `OPERATION_MISMATCH` | The stored call is no longer the operation it names (step 2 of the [pipeline](#4-governed-call-pipeline)) — a schema revision changed the operation's verb or path, or the series was approved before that rule existed. Without the halt every occurrence would be refused at execution and end `FAILED`. |
   | `PERMISSION_EXPIRED` | The submitter's grants on the connector have all expired. |
   | `PERMISSION_LOST` | There is no grant, or it no longer covers the call: read or write, the operation, or variable overrides. |
   | `BUDGET_EXHAUSTED` | The connector's monthly budget is used up. |
   | `RULE_INVALID` | The stored rule can no longer be evaluated. |

   Admin status is read from the submitter's current role, so a demoted admin needs a grant. A call
   approved as a write is still checked as one even if the catalog now calls it a read, and the reverse
   change needs write access too. The operation match is made on the call as stored. A call that
   stops matching only once connector variables are substituted is still refused at execution, and
   that occurrence ends `FAILED` without halting the series.
2. **Records the occurrence, then calls.** In one short transaction that locks the series, it adds the
   occurrence (`APPROVED`, `submission_reason = RECURRING`) and moves `recurrence_next_run_at` on. Only
   then is the upstream called. If two replicas race, one wins the slot. From here the slot is used up
   and the run is never repeated. An unexpected error, such as credentials that cannot be decrypted or
   an outcome that cannot be saved, ends the occurrence `FAILED`, although the call may have reached the
   upstream. If the process dies at this point, `StrandedApiExecutionJob` ends the occurrence `FAILED`
   later, without sending it ([One run per request](#one-run-per-request)).
3. **Counts the next slot from now.** After downtime one overdue slot runs on the first tick; the others
   are not made up.

Any other error before the occurrence is recorded, such as a database outage during the recheck, halts
nothing: the slot stays due and the next tick tries again.

**How a series ends.** After its last slot before `recurrence_until` it completes: still `APPROVED`, no
next run, no reason. The end is checked when the job runs, not when the slot was due, so a slot within
one poll interval of `recurrence_until` can be skipped, and a series approved after its end never runs.
Set the end comfortably after the last run you want. A halt also leaves it `APPROVED`, with
`recurrence_halted_reason` set, and is **final** — nothing resumes it when the cause is fixed, so submit
the request again. Its submitter or any `API_REQUEST_REVIEW` holder can cancel an approved series at any
time.

**Rate limits.** An occurrence over the connector's limit waits like any other throttled request
([§10](#throttled-requests)), with one difference: it is rechecked before the retry, because the wait can
last until the next UTC day. If the series was cancelled or halted in the meantime, or the recheck fails,
the occurrence is `CANCELLED` and never sent. That does not halt the series; its own next slot decides
that. While an occurrence waits, the slots that come due are **skipped**, not queued behind it: otherwise a
five-minute series that used up a daily limit at noon would send well over a hundred calls at midnight. An
occurrence deferred before the series ended is still sent, even if `recurrence_until` has passed by then.

A series and its occurrences cannot be executed by hand (`409`). Occurrences are left out of the request
list, unless it is filtered by `trace_id` or `span_id`, and of the dashboard's recent API requests;
`GET /api-requests/{id}/occurrences` returns them. The review queue row carries `recurrence_rule` and
`recurrence_until`, so approving it can be recognised as approving a series.

In the web app (#981) the API editor sets the rule and the end time. The review queue marks a recurring
request, and approving one says that it approves every run. The request page shows the state of the
series, its occurrences, why it halted, and *Cancel series* for those who may cancel it.

### Saved call templates (#978)

A template is a saved call: the operation, verb, path, headers, query parameters and body, under a
name and optional tags. It saves re-entering a call that someone runs every week. Loading one submits
nothing. The call still goes through submission, AI analysis, routing and review like any other.
In the web app they live on the *Call templates* page, and the API editor's *Save as template* creates
one (#981). The page can load, compare, restore and delete templates. Changing a saved one, its visibility
included, is a `PUT` through the API; that is what adds a version to compare or restore.

- **Who sees it.** Only the owner can see a `PRIVATE` template; everyone else gets `404`. A `TEAM`
  template can be read by every user in the organization, but only the owner can change, restore or
  delete it (`403` for others). An administrator gets no exception.
- **What it leaves out.** Variable overrides, a justification, a schedule and a recurrence belong to
  one submission, so a template never stores them. A request that sends one is refused with `400`
  rather than silently losing it.
- **The connector pin is optional.** A pinned connector must belong to the organization, and a named
  operation must be in its catalog if it has one. The template is *not* checked against the caller's
  grant: that happens when the call is submitted. Deleting the connector keeps the template and
  clears the pin.
- **Every edit is a version.** Saving identical content adds none. Restoring an old version adds a
  new one, so history is never rewritten. A restore does not check the operation against today's
  catalog; submission does.

Two things to know before sharing a template:

- **Headers and bodies are stored as typed**, and everyone in the organization can read those of a
  `TEAM` template, including in its older versions. Never put a token or password in one. Configure
  credentials on the connector ([§1](#1-connectors--authentication)), or compute a signature with a
  [dynamic variable](#6-dynamic-variables-af-613). Editing a secret out does not remove it from the
  older versions, so rotate the credential, and delete the template (or make it `PRIVATE` through the API).
- **Restoring brings back the old visibility too.** Restoring a version that was `TEAM` shares a
  template that has since been made `PRIVATE`.

The endpoints, limits and error codes are in [docs/04](04-api-spec.md#api-call-templates-978).

### Paginated fetch (#980)

Many APIs return a long list in pages. Without this, someone who needs the whole list submits every page
separately. An operation with a **pagination config** is instead fetched page by page when its approved
request runs, and the pages become **one** response snapshot: capped, masked and audited as one. An
admin sets it on the connector's *Operations* tab, or as *Default pagination* on its *Configuration*
tab (#981).

**Which config applies.** The operation's own (`api_operation_pagination`), else the connector's default
(`pagination_defaults`), else none, and the request runs as a single call. The default applies only on a
REST connector, to an operation the catalog classes as a read, and only when the request really sends a
`GET`: a write is never repeated because of a default. An operation's own config applies whatever the call
sends. A free-form call names no operation and is never paginated. The fields and rules are in
[docs/04](04-api-spec.md#paginated-fetch-980).

| Strategy | Next page | Ends when |
|---|---|---|
| `CURSOR` | The value at `cursor_path` in the body is sent as the query parameter `cursor_param` | The value is missing, empty, not a string or number, or was already used |
| `OFFSET` | `offset_param` grows by `page_size`; `limit_param` is always `page_size` | A page holds fewer than `page_size` items |
| `LINK_HEADER` | The `rel="next"` target of the `Link` response header | There is no such link, or it leads back to a fetched page |

`OFFSET` also sets both parameters on page one: with the vendor's own default size, a full first page
would look like a short last one. An offset the submitter supplied is where the fetch starts. It has to
count items, so for an API that wraps its list in an object `items_path` must be set too.

**One result.** With `items_path`, the arrays found there are joined into one array. Without it, pages
that are arrays are joined, and object pages become an array of whole page bodies. A run of a single page
is an array too, so the shape does not depend on how much data there was. A first page that cannot be
merged — an HTTP error status, a body that is not JSON, no array at `items_path` — is stored as received.

**Why it stopped** is stored as `pagination_stop_reason`, with the number of merged pages in
`pages_fetched`. Both are empty for a single call.

| Reason | Meaning |
|---|---|
| `END` | Nothing pointed to a further page. The only reason that can mean a complete result; check the status code too, because a first page that is an HTTP error ends this way. |
| `MAX_PAGES` | The config's `max_pages`, or `ACCESSFLOW_APIGOV_PAGINATION_MAX_PAGES` (50) if lower, was reached. |
| `BYTE_CAP` | The next page would not fit in the response size cap. That page is dropped whole, so the snapshot stays valid JSON. If page one alone is over the cap it is stored cut off, as for a single call, and a JSON mask then redacts it whole. |
| `RATE_LIMIT` | The connector's [rate limit](#10-rate-limits-quotas--call-budgets-epic-970) refused the next page. |
| `UPSTREAM_ERROR` | A later page failed or was not usable, the next page could not be determined or followed, or page one could not be merged although there was more. |
| `TIME_LIMIT` | `ACCESSFLOW_APIGOV_PAGINATION_MAX_DURATION` (5 minutes) had passed. A call already in flight is not cut short. |

After any reason but `END` the merged pages are kept, the request is still `EXECUTED`, and
`response_truncated` is `true`: a partial list must not read as a complete one. It is not continued
later. If page one gets no HTTP response at all, the request is `FAILED`, as for any single call.

An API call inside a [request group](04-api-spec.md#request-chaining--grouping-af-501) is paginated the
same way, and its member stores the same three values. The group's page marks a step whose response is
incomplete, and shows the page count and stop reason when the step is opened. Steps that ran before
these values were added (V225) are not marked, whether or not their response was complete.

**Each page is an upstream call.** It takes its own rate-limit slot (break-glass still skips the
limiter), and every merged page is counted and priced ([§10](#cost-and-the-usage-rollup-973)). A page
that failed or was dropped used a slot but is neither counted nor priced, and a page the limiter refused
does not count as a throttled call.

**A next link never leaves the connector.** The connector's credentials go with every page, so a `Link`
target must keep the base URL's scheme, host and port and stay below its path (or repeat the path of the
page it came from). This is stricter than the rule for a submitted path, because the upstream picks the
target after the approval. Any other target is not called, and the run stops with `UPSTREAM_ERROR`.

**Masking follows the items.** A policy on `data.email` describes one page; once the items are lifted
out of `data`, that path no longer exists. For a result joined at `items_path`, each JSON-path and
schema-field policy therefore also applies relative to the items, and a policy on `data` itself masks
every item. A `REGEX` policy sees the merged text only: one that relies on text around the items, such
as `"data":\[…`, no longer matches, so write it against the items themselves.

Limits to know before configuring an operation:

- **Keep `page_size` at or below the API's own maximum.** An API that silently returns 100 items when asked
  for 500 looks as if it had reached its last page: the run stops with `END`, and the result is not marked
  incomplete.
- Variables are resolved once, for page one. A [dynamic variable](#6-dynamic-variables-af-613) that signs
  the query string is therefore wrong from page two on.
- The cursor is sent as a query parameter only, so a GraphQL API that expects it in the request body
  cannot be paginated this way.
- A synchronous execute answers after the last page. A reverse proxy with a short timeout may cut the
  response while the run still completes. Reload the request: until the run ends it still reads `APPROVED`,
  and executing it again answers `409 API_REQUEST_EXECUTION_IN_PROGRESS`.

## 5. Masking & classification (AF-518)

Connector-level governance of API responses, mirroring datasource dynamic masking (AF-381) and
data-classification tagging (AF-447), adapted to non-tabular bodies. Because a response field isn't a
column, a mask/tag targets it four ways via the `api_masking_matcher_type` enum:

- `SCHEMA_FIELD` — a field of a parsed schema operation (`operation_id` + `field_ref`); resolved to a
  JSON dot-path (the field reference is treated as the response path).
- `JSON_PATH` — a dot-path into the JSON body (e.g. `user.email`), descending through arrays; a path
  landing on a sub-tree masks every leaf beneath it.
- `XML_PATH` — an XPath into an XML/SOAP body, evaluated with an XXE-hardened parser (same
  `DocumentBuilderFactory` setup as `WsdlSchemaParser`). **A step matches by local name, whatever
  the namespace prefix**: `//ssn` masks `<ssn>` and `<ns2:ssn>` alike, and `//user/@card` masks
  `a:card`. A policy cannot name a prefix (see below), and prefixes are the sender's choice, so the
  masker evaluates each XPath twice — on the body as parsed, and on a copy in which every element
  and attribute carries its local name only (`XmlLocalNameView`) — and masks what either selects.
  The body is parsed without namespace awareness on purpose: with it, an unprefixed step would stop
  matching an element in a default namespace. Two prefixed attributes of one element with the same
  local name (`a:id` beside `b:id`) cannot be told apart this way, and such a body is redacted whole.
- `REGEX` — a regular expression over a JSON or text body; the first capturing group (or the whole
  match when there is none) is masked.

**Masking policies** (`api_connector_masking_policy`, admin CRUD under
`/api-connectors/{id}/masking-policies`) carry a `MaskingStrategy` + `strategy_params` (every strategy
of the SQL path, including the configurable `REGEX_REPLACE` / `CONSTANT` / `NULLIFY` / `KEEP_FIRST` /
`NUMERIC_BUCKET` / `DATE_GENERALIZE` of #944, validated at save time by the same
`MaskingStrategyParamsValidator`; `NULLIFY` renders a JSON leaf as `null`, empties an XML node, and
removes the matched text of a `REGEX` matcher) and
`reveal_to_roles`/`reveal_to_group_ids`/`reveal_to_user_ids`. `ApiConnectorMaskingResolutionService`
resolves the policies that *apply* to a submitter (a requester in any reveal list sees the unmasked
value — same precedence as the SQL path, resolved via `core.api.UserQueryService` +
`UserGroupService`). `ApiExecutionService` resolves them on `execute()`/`executeInline()`, **merges**
the result with the legacy per-permission `restricted_response_fields` (FULL masks, back-compat), and
`ApiResponseMasker.mask(body, contentType, masks)` applies them — JSON-tree masks to JSON bodies,
XPath masks to XML bodies, regex over whatever remains — reusing `core.api.ColumnMasker.apply`. The
body is masked **once**, before the snapshot is stored, so a value masked for the submitter is stored
masked. The snapshot is not encrypted, and nothing deletes it. The ids
of the policies that changed the body are recorded on the `API_REQUEST_EXECUTED` audit metadata; a
policy that resolved for the caller but matched nothing in this response is not listed, so the row
never claims a mask that did not happen (a whole-body redaction lists every policy).

**GraphQL aliases.** A dot-path mask finds its field by the keys of the response, and a GraphQL
caller chooses those keys: `{ user { s: ssn } }` returns `ssn` under `s`, where a mask on
`data.user.ssn` does not look, and `{ u: user { ssn } }` moves the path the same way. So on a
GraphQL connector, when a `JSON_PATH` / `SCHEMA_FIELD` mask or a legacy `restricted_response_fields`
entry applies to the caller, `GraphQlAliasGuard` reads the document before the call goes out
(`ApiExecutionService`, every way a call runs, break-glass and request-group members included). A
call that gives an alias to a field named anywhere in a mask path is not sent, and the request ends
`FAILED` with a message naming the field; an alias on any other field is fine. A document that
cannot be read with certainty — sent in a `query` URL parameter, as a persisted query or a batch,
or not valid GraphQL — is refused the same way while such a mask applies. Callers no dot-path mask
applies to are not affected. A `REGEX` mask reads the text and is not checked: one that keys on a
field name (`"ssn":"([^"]+)"`) can still be sidestepped with an alias, so on GraphQL prefer a
dot-path mask or a regex over the value's shape.

**Masking fails closed (#1108).** Policies are evaluated one at a time, and no error path returns
the raw body. If a policy that applies cannot be evaluated (an invalid XPath or regex, or an XPath
that does not select nodes, e.g. `count(//ssn)`), or the body cannot be parsed in the format its
masks target — malformed XML with `XML_PATH` masks, or malformed JSON with `JSON_PATH`/`SCHEMA_FIELD`
masks (a JSON response cut at the response-size cap is malformed by construction) — the masker
replaces the **whole** response snapshot with `***` and logs a WARN naming the policy id. A body
"looks like" JSON when its content type contains `json` or it starts with `{`/`[`, and like XML when
its content type contains `xml` or it starts with `<`. The same holds when the body arrives in the
format **none** of the structural masks can read: an XML body on a connector whose only structural
masks are `JSON_PATH` / `SCHEMA_FIELD` (or legacy `restricted_response_fields`), or a JSON body where
they are all `XML_PATH`. The submitter picks the format wherever the API negotiates it — an `Accept`
header, a `format` parameter — so passing such a body through would hand back the very fields the
masks name. A connector with masks for both formats applies the ones that fit. A body that is
**neither** a JSON document nor XML — CSV, YAML, form-encoded or plain text, where the API offers
it — is redacted whole as well while a structural mask (`JSON_PATH`, `SCHEMA_FIELD`, `XML_PATH`,
legacy `restricted_response_fields`) applies to the caller: it carries the same fields and no
structural mask can find them. A `REGEX` mask beside it does not change that. With `REGEX` masks
only, such a body is theirs to mask, and with no mask in force it is stored as received. A
structural policy can be scoped to one operation, so an operation that legitimately answers in
text does not have to be covered by a connector-wide one. The request is not failed — the upstream call
has already executed — so it stays `EXECUTED` with the redacted snapshot; fix the policy and resubmit
the call to get a masked body. An `XML_PATH` or `REGEX` policy that cannot be evaluated is rejected
when it is saved (see below). Policies saved before that check existed, and policies derived from
classification tags, are not checked and can still reach this path.

**Partial content is redacted whole.** A `206` answer, or a `multipart/byteranges` body, is a slice
of the document the masks were written for, cut where the submitter's `Range` header says. No mask
can find its field in a slice, so while any mask applies to the caller the whole snapshot becomes
`***` (`ApiExecutionService`, for requests and request-group members). Without a mask in force the
slice is stored as received. Content negotiation is the case described above: an XML body under
dot-path masks only, or a JSON body under `XML_PATH` masks only, is redacted whole, and so is a body
that is neither JSON nor XML — CSV from an API that honours the submitter's `Accept` header —
while a structural mask applies.

**Field references are validated on write (#1110).** Create and update reject, with `422
ILLEGAL_API_MASKING_POLICY`, an `XML_PATH` or `REGEX` field reference the masker could not evaluate,
so a typo is caught when the policy is saved rather than showing up as redacted responses.
`ApiMaskingFieldRefValidator` evaluates an `XML_PATH` with `XPathFactory` (secure processing on) to a
node-set against an empty document. That is the same evaluation the masker runs, so it also rejects
expressions that compile but do not select nodes, such as `count(//ssn)`. It also rejects namespace
prefixes (`//ns:ssn`), because response bodies are parsed without namespace awareness and a prefixed
step never matches — write the local name (`//ssn`), which matches under any prefix — and `$variables`, because the masker binds none and evaluation would throw. A
`REGEX` must compile with `java.util.regex.Pattern`. A `SCHEMA_FIELD` or `JSON_PATH` reference must
be a dot-path of field names (`customer.ssn`): the masker splits it on dots, compares each part with
a key as written and descends through arrays by itself, so a JSONPath root (`$.customer.ssn`), an
index or wildcard (`users[0].ssn`, `users.*.ssn`), an empty part or a part padded with whitespace
would save and then match nothing, leaving the field unmasked. A key may contain spaces inside
(`Account Number`). A policy stored before this check keeps its reference until it is next saved.
The admin form runs the `XML_PATH` and `REGEX` checks in the browser as well: the browser's XPath
engine for `XML_PATH`, and a JavaScript `RegExp` for `REGEX`, after rewriting Java-only syntax such as
`(?i)` and possessive quantifiers. The server's check is the authoritative one. Classification tags that derive
a masking policy do not run this check yet.

**Classification tags** (`api_connector_classification_tag`, admin CRUD under
`/api-connectors/{id}/classification-tags`) tag a field (`operation_id` + `field_ref` + matcher) with
PII/PCI/PHI/GDPR/FINANCIAL/SENSITIVE. Tagging auto-derives a masking policy from
`ApiConnectorClassificationDefaults` (PII/GDPR/FINANCIAL→PARTIAL(visible_suffix=4), PCI/PHI→FULL,
SENSITIVE→HASH; idempotent), and `ApiConnectorClassificationRiskBooster` raises the apigov AI
analyzer's risk for calls to a classified operation (PCI/PHI +30, FINANCIAL +20, PII/GDPR +15,
SENSITIVE +10 — strongest weight, clamped, never lowers the LLM verdict; fully fail-safe).
`GET /api-connectors/{id}/classification-tags/derivation-preview` previews the aggregated review
posture + masking suggestions (suggested, never auto-applied).

---

## 6. Dynamic variables (AF-613)

A connector may declare named variables — rows in `api_connector_variables` — evaluated per request
and substituted into header values, the path, query values and the body via `{{name}}` placeholders.
This is what makes vendor contracts requiring a computed value per call governable: request signing
(HMAC), nonces, timestamps, correlation ids, idempotency keys, digests. A submitter cannot
hand-compute a signature for a request a reviewer will approve hours later, and a timestamp would be
stale by execution time.

**Kinds.** `CONSTANT`, `UUID`, `TIMESTAMP` (ISO-8601 or a `DateTimeFormatter` pattern at UTC),
`EPOCH_MILLIS`, `RANDOM_HEX` (1–256 secure-random bytes), `HASH` (SHA-256 / MD5), `HMAC`
(HMAC-SHA256 / HMAC-SHA512 keyed with an encrypted shared secret), `ENCODE`. Encodings: `HEX`
(lowercase), `BASE64`, `BASE64URL` (unpadded, the RFC 7515 shape vendors specify).

**Evaluation context.** Inside an expression: `{{request.method}}`, `{{request.path}}`,
`{{request.query}}` (canonical — keys sorted and percent-encoded, so a signature over it
reproduces), `{{request.body}}`, `{{request.headers.<Name>}}` (case-insensitive), and `{{var.x}}` for
another variable. **Every `request.*` value describes the request before substitution** — the
motivating vendor scheme signs a body that still contains its own `{{signature}}` placeholder, and
resolving post-substitution would compute a digest the vendor rejects.

**Pipeline order.** Auth headers resolved (including a freshly minted OAuth2 token) → variables
evaluated in dependency order → substitution → send. The seam sits in
`ApiExecutionService.executeCall`, after `buildHeaders`, so an expression can sign the finished
`Authorization` value. The OAuth2 401 retry re-resolves from scratch: a nonce must not be replayed
and a signature over the stale token would only fail again.

**Ordering and cycles.** References form a DAG; `ApiVariableGraph` topologically sorts it with the
repository's `(sort_order, created_at, id)` order as a total tie-break, so independent variables
evaluate in a stable, operator-controlled sequence. Cycles and dangling `{{var.x}}` references are
**configuration errors caught at save time** (422), not runtime failures — the resolver re-runs the
sort defensively but should never trip it.

**The motivating example, in the model.** The submitter's body carries `"HMAC": "{{signature}}"`;
`signature` is `kind=HMAC`, `algorithm=HMAC_SHA256`, `encoding=HEX`, with the shared key stored
encrypted and `expression={{request.headers.Authorization}}{{request.body}}`. At resolution time
`{{request.body}}` still contains the literal placeholder, exactly as the vendor's step 2 requires;
the executor substitutes the digest back into the body and sends.

**Targets.** A variable may instead carry `target: header:<Name>` or `query:<name>`, applied after
substitution, for vendors that want the value in a fixed header. There is deliberately no whole-body
target — replacing an entire body with one value is never what an operator means, and partial-body
injection needs a JSON pointer.

**Per-request overrides.** A variable marked `overridable` may be given a value per request. This
needs `can_override_variables` on the connector grant; a secret-bearing variable can never be
overridable (service check plus a database CHECK constraint); an override is an opaque literal that
is never itself expanded as a template, so it cannot become a path into another variable's value.
Dependents still recompute over the overridden value. Overrides are persisted and shown to reviewers,
so an approval covers exactly what will execute. Grouped requests (AF-501) do not accept overrides.

**Not a scripting engine.** Evaluation is template substitution plus this fixed function set only —
no expression language, no `eval`, no user-supplied code — mirroring the engine plugins' rejection of
server-side scripting. See [docs/07-security.md](07-security.md) for the full secret-handling,
redaction and CRLF rules.


---

## 7. Decision trace (AF-967)

An admin debugging *why was this call escalated?* used to read several admin pages and re-run the
routing logic in their head. `POST /api/v1/admin/api-call-simulations`
(`API_CONNECTOR_MANAGE`, returns **200** — nothing is created) answers it directly, by driving the
same evaluator the live listener drives.

**The split.** `ApiReviewStateMachine` used to decide and apply in one method. Since AF-967 the
deciding half lives in `apigov.internal.ApiDecisionEvaluator` — pure, returning an `ApiDecision`
that carries the resulting status, the matched policy, the effective approval count and a
`core.api.DecisionTrace`. The state machine only *applies* it: the transition, the approval count,
the event. A simulator with its own copy of these rules would disagree with enforcement the first
time either side changed, which would make it worse than useless.

`DefaultApiCallSimulationService` delegates routing and the review requirement to that evaluator and
reconstructs the other seven stages, because production evaluates them in the synchronous submission
gate, at execution time, or in a separate submission mode. One trace covers the whole journey:

| Stage | What it reports |
|---|---|
| `CONNECTOR_GATES` | the connector exists in the org and is `active` |
| `CALL_CLASSIFICATION` | read vs write, and whether the schema operation, the REST verb or the protocol default decided it |
| `SCHEMA_VALIDATION` | the operation is in the catalog; a free-form call is `SKIP`, not a denial |
| `OPERATION_PERMISSION` | the effective connector permission (direct ∪ group), capability, `allowed_operations`, and the `QUERY_ADMIN` short-circuit |
| `ROUTING_POLICIES` | **every** enabled policy in priority order with its `matched` flag — a policy that nearly matched is usually the most useful line in a trace |
| `REVIEW_REQUIREMENT` | the connector's require-review flags folded with its review plan; a call that names no operation of the connector's catalog is sent to review here whatever they say |
| `ELIGIBLE_REVIEWERS` | the plan's approver rules, else the `API_REQUEST_REVIEW` holders, minus the submitter |
| `RESPONSE_MASKING` | which masking rules resolve — see below |
| `BREAK_GLASS` | whether the submitter could bypass everything above. Informational |

**There is no connector-health stage**, because enforcement has none: submission gates on the
connector being `active`, and execution on the request being `APPROVED` and the connector's rate
limits (#972). The scheduled health status ([§9](#9-schema-drift--connector-health-epic-890)) is
advisory: it alerts admins, but no request path reads it, so a call to an `UNHEALTHY` connector is
still submitted, reviewed and attempted. A health stage here would report something the pipeline
never checks.

**Masking is reported per rule, not per field.** The live masker walks the real response body by
dot-path, which does not exist until the call has run, so the step lists the masking policies,
classification-derived masks and legacy `restricted_response_fields` entries that *resolve* for this
connector and caller — and says so, with the mandatory `RESPONSE_SHAPE_ABSENT` caveat. "Rule" rather
than "policy" because the list mixes the three, and a legacy restricted-field entry carries no policy
id.

**Read-only, structurally.** No `api_requests` row, no event, no notification, no AI call, and — the
one specific to this module — **no request to the governed API**. That is enforced by construction:
the service is wired only to lookup interfaces and pure evaluators, and
`DefaultApiCallSimulationServiceTest` asserts it against the service's declared field types, so a
future change that wires in a repository or an HTTP client fails the build rather than quietly
breaking the guarantee. Every call writes one `ACCESS_SIMULATION_RUN` audit row against the
connector, carrying the simulated user, the AI outcome, the risk level and the step count — and
deliberately no request path, headers or body.

Full request/response contract: [docs/04-api-spec.md](04-api-spec.md#decision-traces-for-api-calls-and-deployments-af-967).
The deployment sibling is [§11 of docs/18](18-deployment-governance.md#11-decision-trace-af-967);
the query one is the [AF-859 access explainer](05-backend.md#access-explainer-af-859).

---

## 8. Replay & response diff (epic #885)

Three things a requester wants once a call has finished: run it again, correct and resubmit it, and
see what changed in the answer. All three are deliberately narrow. A replay is a **new submission**
that goes back through review; it never re-executes the old row. The diff compares the **stored,
masked** snapshots; it never calls the upstream API.

### Replay (#886)

`POST /api/v1/api-requests/{id}/replay` (empty body, `202`), implemented by
`DefaultApiRequestReplayService`:

1. **Source.** The request must exist in the caller's organization **and the caller must be its
   submitter** — anyone else, a `QUERY_VIEW_ALL` holder included, gets `404 API_REQUEST_NOT_FOUND`.
   Nobody but the submitter can read the stored headers, body or form files (see
   [Resubmission](#resubmission-and-composition-read-1456)), so letting another user replay would
   resend input they never saw (a typed API key, say) under their name. The source must be
   terminal (`EXECUTED`, `FAILED`, `REJECTED`, `TIMED_OUT`, `CANCELLED`), else
   `409 API_REQUEST_INVALID_STATE`.
2. **Operation.** When the source names an operation and the connector has a parsed schema, the
   operation must still be in the connector's **current, filtered** catalog (the AF-614 import
   filter applies), else `422 API_REPLAY_OPERATION_UNAVAILABLE`. A free-form call skips this.
3. **Overrides.** Stored variable overrides (AF-613) are carried only when the caller's effective
   grant still has `can_override_variables`, the name is still overridable on the connector, and the
   value still passes the length (`ACCESSFLOW_APIGOV_MAX_VARIABLE_VALUE_BYTES`) and control-character
   checks. Anything else is **dropped, never a failure**; the response reports
   `dropped_variable_override_count` and the UI shows it in a toast.
4. **Submit.** Connector, operation, verb, path, headers, query params and the body composition are
   handed to the ordinary `submit` path, so the caller's connector permission (read / write /
   `allowed_operations`) and the connector being active are re-checked exactly as `submit` checks
   them (a `QUERY_ADMIN` holder skips the permission check there, as on any submission), and the new request
   runs AI → routing → review like any other. The caller is the submitter (the self-approval ban
   applies), `scheduled_for` is null, `submission_reason` is `USER_SUBMITTED` even for a break-glass
   source, and the justification is a server-set, localized "Replay of API request {id}".
   Because the path goes through `submit` as well, a source stored before #1523 with an absolute
   path off the connector's origin cannot be replayed (`422 API_REQUEST_PATH_NOT_ALLOWED`).

What is **never** copied: connector credentials and resolved dynamic variables. The command has no
field for them; they are decrypted and resolved at execution time of the new request, against the
connector as it is then. The source row is never modified.

**Provenance** is not a column. The replay writes exactly one audit row — the new request's
`API_REQUEST_SUBMITTED` — whose metadata carries `trigger=replay`, `original_api_request_id` and
`dropped_variable_override_count`. There is no separate audit action.

### Resubmission and composition read (#1456)

A **resubmission** is not a replay. A replay sends the stored call again; a resubmission is an
edited new call that replaces one that did not go through. It goes through the ordinary `POST
/api-requests`, with `resubmission_of` naming the original, and inherits nothing from it: no
approval, AI result or routing decision. `DefaultApiRequestService` accepts only the submitter's own
request in `REJECTED`, `TIMED_OUT`, `FAILED` or `CANCELLED` (`core.api.ResubmissionPolicy`, the one
rule shared with queries), and refuses a recurring occurrence and any break-glass call. The id is
stored in `api_requests.resubmission_of_id`. It is display data: no decision, routing or execution
path reads it.

`GET /api/v1/api-requests/{id}/composition` returns what the submitter sent, so that an editor can
be prefilled. It is the **one** read of the headers, query parameters, body and form files stored on
an API request, and the values are exact. (An API call inside a request group is stored on the
group, and everyone who can read the group sees its headers and body.) A typed header may be a
credential, so only the submitter gets it. A reviewer, a `QUERY_VIEW_ALL` holder and an admin all
get `404 API_REQUEST_NOT_FOUND`. An API key is refused with `403
API_REQUEST_COMPOSITION_SESSION_REQUIRED`, even the submitter's own, because an admin can issue a
key for a service account. Never add these fields to another view, and never add a permission that
widens this one. Connector credentials and resolved dynamic variables are not part of the answer.

### Response diff (#887)

`GET /api/v1/api-requests/{id}/diff?against=previous|<uuid>`, implemented by
`DefaultApiResponseDiffService` over the pure `ApiResponseStructuralDiffer`.

**Which run is "previous".** Derived at read time, never stamped at execution: the newest
`EXECUTED` request in the organization with the same `connector_id` and the same operation key
(`operation_id`, or — for a free-form call — `operation_id IS NULL` with the same `verb` and
`request_path`), created before this one, with a stored snapshot. A caller without
`QUERY_VIEW_ALL` only ever gets one of their **own** earlier runs; REVIEWER and ADMIN match across
the organization. `against=<uuid>` names a run explicitly: it must be visible to the caller and be
an earlier `EXECUTED` run of the same connector + operation key with a snapshot, else
`422 API_RESPONSE_DIFF_INCOMPATIBLE`. Both sides follow the detail endpoint's visibility rule and
read as `404 API_REQUEST_NOT_FOUND`, never `403`. When there is nothing to compare — this request
has no stored snapshot, or no previous run exists (a first run, say) — the answer is
`404 API_RESPONSE_DIFF_NOT_AVAILABLE`, which the UI shows as the card's empty state.

**The algorithm.** The format comes from the current side's `response_content_type` (contains
`json` / `xml`), falling back to the body's shape; anything else, or a side that does not parse, is
`422 API_RESPONSE_DIFF_UNSUPPORTED`. XML is parsed by `SecureXmlParsers` — the same hardened parser
masking uses (no DOCTYPE, no external entities). Each difference is one entry `ADDED` / `REMOVED` /
`CHANGED`:

- **JSON paths** — object keys joined with `.`, array elements as `name[i]` (arrays compare by
  index), a root array as `[i]`, and `$` when the root itself changed.
- **XML paths** — one `name[i]` segment per element (the index counts same-named siblings), `@attr`
  for attributes, `#text` for an element's own text: `order[0].total[0].#text`.
- An added or removed subtree is **one** entry at its root; a JSON type change (`1` → `"1"`) is
  `CHANGED`. `before` / `after` are clipped to 1024 characters.
- At most `ACCESSFLOW_APIGOV_MAX_DIFF_ENTRIES` entries (default `500`) are returned; beyond it the
  response sets `truncated`, and the counts describe the returned entries.

```json
{
  "current_id": "uuid", "previous_id": "uuid", "format": "JSON",
  "status_code_current": 200, "status_code_previous": 200,
  "duration_ms_delta": -35, "bytes_delta": 12,
  "added_count": 1, "removed_count": 0, "changed_count": 2,
  "truncated": false, "either_response_truncated": false,
  "entries": [
    { "path": "data.items[2]", "kind": "ADDED", "before": null, "after": "{\"id\":7}" },
    { "path": "data.total", "kind": "CHANGED", "before": "2", "after": "3" },
    { "path": "data.status", "kind": "CHANGED", "before": "\"open\"", "after": "\"closed\"" }
  ]
}
```

**The masking caveat.** The snapshots are stored already masked, and the diff never re-masks or
unmasks. A masking-policy change between the two runs therefore shows up as `CHANGED` entries on the
masked paths — a value on one side, its masked form on the other — and a body that masking replaced
entirely (fail-closed redaction) is not JSON or XML, so it is `422`. A diff path is not a masking
field ref: `JSON_PATH` policies have no `[i]` segments. The diff writes no audit row.

### UI (#888)

The API request detail page shows **Replay** to the submitter of a terminal request (confirm modal,
then navigation to the new request) and, on an executed request with a snapshot, a **Compare to
previous run** card: the status-code pair, duration and size deltas, the added / removed / changed
entries, the two bounded previews side by side, and an input to compare against a specific request
id. The card says it compares masked snapshots; there is no reveal affordance.

### Out of scope

Replaying against a different connector, replaying grouped requests (`requestgroups` members are
not `api_requests` rows), order-insensitive array diffing (arrays compare by index, so a reordered
list reads as changes), and diffs of text, CSV or other non-JSON / non-XML bodies.

Full request/response contract: [docs/04-api-spec.md](04-api-spec.md#post-api-requestsidreplay--response-202)
and [the diff endpoint](04-api-spec.md#get-api-requestsiddiff--response-200).

---

## 9. Schema drift & connector health (epic #890)

Before this epic, AccessFlow re-read an API's contract only when an admin loaded its schema, and
checked that the API answered only when an admin pressed *Test connection* (the OAuth2 token-failure
alert of §1 covers one auth method's token endpoint, not the API). Between those clicks an upstream
team could remove an operation (leaving every grant that names it as dead weight), turn a `GET` into
a `POST` (still classified as a read), or take the base URL down (first noticed as a failed call in
someone's review queue). Two opt-in loops close that gap: a **scheduled schema refresh** that reports drift for a human
to accept, and a **scheduled health probe** with status and history. Neither changes what a request
may do on its own — the one exception is a second opt-in, per schema, that auto-accepts revisions
which only add read operations (#1329, below). Internals — transactions, row locks, race handling — are in
[docs/05-backend.md](05-backend.md#api-access-governance-apigov-module-af-500) (*Schema refresh &
drift*, *Scheduled connector health*); endpoints in
[docs/04-api-spec.md](04-api-spec.md#schema-refresh--drift-893).

### Revisions and the accept flow (#893)

**Only URL-sourced schemas refresh.** A pasted or uploaded document has no source of truth to
re-read, so `refresh_interval_minutes` is accepted only on a schema with a `source_url` (otherwise
`422 API_SCHEMA_NOT_REFRESHABLE`), at upload or later through
`PUT …/schemas/{schemaId}/refresh-policy`. `NULL` means never; the value is per schema, while the
deployment-wide `ACCESSFLOW_APIGOV_SCHEMA_REFRESH_POLL_INTERVAL` (default `PT15M`) sets how often
`ApiSchemaRefreshJob` looks for schemas that are due — so an interval shorter than that tick is
refreshed once per tick. The job skips inactive connectors. Each schema row refreshes on its own:
when a connector has several schemas, only the newest is the catalog `GET /operations` serves (§2),
but an older row with an interval still refreshes and can still report drift. *Refresh now* (`POST …/schemas/{schemaId}/refresh`) runs the same refresh immediately, whatever the
interval.

A refresh fetches the document through `SchemaSourceFetcher` — the same http(s)-only, 15 s, 5 MiB
code path upload uses, presenting the connector's mTLS certificate and honouring `tls_verify` on a
same-origin URL (§1, #1406; missing mTLS material is a failed fetch, never drift) — parses it, and takes `OperationCatalogDiff.contentHash` of the **full**
parsed catalog. Every attempt stamps the schema's `last_refresh_at`; a successful fetch clears
`last_refresh_error`, a failed one sets it. Then exactly one of four things happens:

| Outcome | What is stored |
|---|---|
| Hash equals the current catalog | No revision and no finding. Every finding still `OPEN` on the schema is closed as `DISMISSED` with no `resolved_by`: the upstream is back on the governed document. |
| Hash seen before | The existing `api_schema_revisions` row is reused (`UNIQUE (schema_id, content_hash)`) and its `last_seen_at` bumped. While the revision still has an `OPEN` finding, nothing else happens. Otherwise it is diffed again and each finding is written as a new `OPEN` row, except one an admin dismissed since the last accept (same kind, same operation, this revision). |
| New hash | A new revision row: the full catalog, its hash, the document. Then the diff, one `api_schema_drift_findings` row per finding. |
| Fetch or parse failed | Only `last_refresh_error` (truncated to 1 024 characters). No revision, no finding: a `502` from the upstream is not drift. |

The seen-before rule keeps a steady drifted upstream quiet, because its findings are still open. An
upstream that **flaps** between the governed document and a drifted one is reported each time it
drifts (#1309). When it returns to the governed document, the system closes its open findings as
`DISMISSED` with no `resolved_by`. When it serves the drifted document again, that revision has no
open finding, so it is diffed again: new `OPEN` findings, and another `API_CONNECTOR_DRIFT`
notification. A system dismissal never holds back a report, but an admin's *Dismiss* does. The
same kind of finding on the same operation of that revision is not raised again until an accept
changes the catalog, so dismissing a flapping upstream's findings is how an admin quiets it. After
an accept, the same document is checked again against the new catalog, and any differences are
reported.

Revisions are hash-deduplicated, so hourly polling of a stable document creates no rows; only
`last_seen_at` and the accept stamps change on an existing one. Uploading a schema creates no
revision; `current_revision_id` stays `NULL` until the first accept.

**The governed catalog changes only on accept** — by an admin, or by the per-schema auto-accept of
additions-only revisions, which runs the same code (see *Auto-accepting additions* below).
`POST …/schemas/{schemaId}/revisions/{revisionId}/accept` overwrites `parsed_operations`,
`raw_content` and `operation_count` on the **existing** `api_schemas` row, keeps its
`operation_filter`, stamps `current_revision_id`, and marks every `OPEN` finding of the schema
`ACCEPTED`. `409 API_SCHEMA_REVISION_ALREADY_ACCEPTED` means the revision already is the governed
one; an older revision can be accepted again, which is how an admin rolls back. The uploaded
document itself is never a revision, so once a revision has been accepted the original catalog
comes back only by uploading it again — or if the upstream serves it again, which records it as a
new revision. Accept is the only write to the catalog — the *Operations* tab, the editor,
text-to-API and every grant keep the current catalog until then.

Why in place, rather than inserting a new `api_schemas` row for the accepted revision:
`GET /operations` (`DefaultApiSchemaService.listOperations`) reads the connector's **newest** schema
row by `created_at`. A new row would make the swap silent — the newest row simply wins — and would
change the schema id every client holds. In place, the schema id, its filter and its refresh policy
stay valid.

### Auto-accepting additions (#1329)

An upstream that only grows its API should not leave the governed catalog behind it, or need an
admin's click every time. A schema can opt in with `auto_accept_additions` — set through
`PUT …/schemas/{schemaId}/refresh-policy` next to `refresh_interval_minutes`, off by default, and
refused with `422 API_SCHEMA_NOT_REFRESHABLE` on a schema with no `source_url`. It applies to the
scheduled refresh and to *Refresh now* alike.

**The risk.** An added operation is not harmless for existing grants. A grant with an empty
`allowed_operations` covers **every** operation of the connector, so an auto-accepted operation is
callable at once by every such user and group grant, with no human having looked at it. That is why
the toggle is per schema, off by default, and limited to reads.

A refresh auto-accepts its revision only when all of these hold:

- every operation of the current catalog is in the fetched one **unchanged** (the whole operation:
  verb, path, classification, shapes, tags, deprecation), and the fetched one adds at least one.
  This is judged on the full, **unfiltered** catalog and on the whole operation, not on the drift
  findings: accept rewrites the full catalog, and a change the import filter hides — or a tag or
  deprecation change the diff does not report — could otherwise bring a hidden write into the
  catalog unreviewed;
- no added operation is a write (`write = true`). An added write always waits for an admin — that is
  where the silent widening does the most damage;
- an admin has not dismissed, since the last accept, any finding of that revision, nor the addition
  of any of these operations on any other revision. A human "no" survives the upstream changing
  again;
- the revision has never been accepted before. A revision that was accepted and then superseded is
  one an admin rolled back from, and a rollback is never undone automatically.

The revision then goes through the same in-place, row-locked accept code as the endpoint, with no
actor: `current_revision_id` moves, the revision gets an `accepted_at` and no `accepted_by` (the API
reports `auto_accepted: true`), and the findings this refresh wrote move `OPEN → ACCEPTED` with no
`resolved_by`. Open findings of older revisions are closed as `DISMISSED` with no `resolved_by` —
the upstream has moved past them, and nothing marks drift `ACCEPTED` that no one accepted. Once the
change commits, the audit log gets a system `API_SCHEMA_REVISION_ACCEPTED` row (null actor,
`trigger=auto_accept`, `added_operation_ids`). `API_CONNECTOR_DRIFT` still fires so admins learn the
catalog grew, with `auto_accepted: true`; its wording says the operations are already callable
rather than asking for a review. Additions the import filter hides are accepted and audited, with no
notification. Anything else — a removal, a shape change, a deprecation, a flip, an added write —
leaves the revision for an admin exactly as before. Turning the toggle on does not accept drift that
is already on screen: a revision with an open finding is accepted by hand once.

### What counts as drift (#892)

`internal/schema/OperationCatalogDiff` compares two `ApiOperation` lists and returns a sorted list of
`OperationDiffFinding` records — `(kind, operationId, before, after)`, where `before` is `null` for
an added operation and `after` is `null` for a removed one. It holds no mutable state and touches no
repository, clock or I/O.

- Operations are keyed by `operationId`. On a duplicate id the first occurrence wins; an operation
  with no id is ignored.
- An id on one side only is `OPERATION_ADDED` or `OPERATION_REMOVED`, and nothing else is reported
  for it.
- For an id on both sides, each of these is checked independently:
  - `CLASSIFICATION_FLIPPED` — `write` changed.
  - `SHAPE_CHANGED` (at most one) — `verb` or `path` changed, or a request or response shape that
    is known on **both** sides differs. Shapes are compared as JSON trees, so key order and
    whitespace do not count; if either side is not JSON they are compared as trimmed strings.
  - `DEPRECATED` — `deprecated` became `true`.
- Un-deprecation and `summary` / `tags` edits produce nothing.
- Output is sorted by `operationId`, then by the `ApiSchemaDriftKind` declaration order
  (`OPERATION_ADDED`, `OPERATION_REMOVED`, `SHAPE_CHANGED`, `DEPRECATED`,
  `CLASSIFICATION_FLIPPED`).

**A `null` shape means unknown, never changed.** Only the gRPC-proto and Postman parsers fill
`requestSchema` / `responseSchema`; OpenAPI, GraphQL and WSDL leave both `null`. For those three
formats `SHAPE_CHANGED` therefore fires only on a `verb` or `path` change — a changed request or
response body in an OpenAPI document is not detected. Treating `null` as a value would instead flag
every operation of every schema the first time a parser learned to emit shapes.

**What each format can report.** Additions and removals are reported for every format, and for every
format a renamed operation reads as one removal plus one addition. A field the parser derives from
the operation id can never change on a matched operation, so the other kinds depend on the format:

| Format | `SHAPE_CHANGED` from | `CLASSIFICATION_FLIPPED` | `DEPRECATED` |
|---|---|---|---|
| OpenAPI | `verb`, `path` — only when the document sets `operationId`; without one the id is `VERB path`, so either change is a removal plus an addition | yes (follows the verb) | yes |
| Postman | `verb`, `path`, request / response shape | yes (follows the verb) | no |
| GraphQL SDL | `verb` only — a field moving between `Query` and `Mutation` (`path` is the field name, the id) | yes (with the verb) | no |
| gRPC `.proto` | request / response shape (`verb` and `path` come from the id) | never — derived from the method name, part of the id | no |
| WSDL | never — `verb` and `path` are both the operation name, the id | never — derived from the operation name | no |

**Findings are computed over the governed catalog.** The diff never filters; the refresh applies the
schema's import filter (AF-614) to **both** sides first. An operation the filter excludes is
unreachable from the editor, text-to-API and the grant picker, so a change to it is noise: a refresh
whose differences all fall outside the filter stores a revision with no findings and notifies no
one. The revision still keeps the **full** catalog, so widening the filter later loses nothing.

**Catalog content hash.** `OperationCatalogDiff.contentHash` computes the value stored in
`api_schema_revisions.content_hash`, so the hash and the diff agree on what "the same catalog"
means. It applies the diff's keying rules (first occurrence per id, id-less operations dropped),
sorts by `operationId`, builds a JSON array with each operation's fields in record order and nulls
written out, and takes the SHA-256 of it in lower-case hex. Because the tree is built explicitly,
the hash does not depend on the `ObjectMapper`'s inclusion settings.

Findings move `OPEN → ACCEPTED` (accept) or `OPEN → DISMISSED` (an admin's *Dismiss*, or the system
when the upstream returns to the current catalog); nothing reopens a finding. Drift that is
reported again is written as new rows, so the *Drift* tab keeps each episode. One notification,
`API_CONNECTOR_DRIFT`, goes to org admins for each refresh that recorded at least one finding — a new
revision, or a seen-before one reported again — and never pages.

### Grant impact

An `OPERATION_REMOVED` finding lists the grants that still name the operation in
`allowed_operations` — user grants (`api_connector_user_permissions`) and group grants
(`api_connector_group_permissions`) — as `affected_grant_count` plus the grant ids. It is advisory:
grants are never modified, the drift UI links to the *Permissions* tab, and the admin decides. Every
other finding kind carries `0`.

Pending JIT access requests that name the operation (`access_grant_request.allowed_operations`, see
§3) are **not** scanned: a request is not a grant yet. Its operations are checked against the
catalog when it is submitted, not when it is approved, so a request approved after an accept removed
the operation still materialises a grant that names it — the next refresh does not report it,
because the removal was already accepted.

After the accept, a standing user grant that still names the operation is surfaced by access
recertification (#1328): a `CONNECTOR` or `ORGANIZATION_CONNECTORS` attestation campaign freezes, on
each connector item, the `allowed_operations` ids missing from the governed catalog at campaign open,
and shows them as a *removed operations* badge on the reviewer worklist and as a column in the
evidence CSV. A reviewer revokes the grant or leaves it; nothing prunes the ids automatically. See
[docs/05-backend.md → Access recertification campaigns](05-backend.md#access-recertification-campaigns-af-384).

### Scheduled health (#894)

A connector opts in with `health_check_interval_minutes` (≥ 1; `NULL` = not monitored, the
default). `ApiConnectorHealthJob` ticks every `ACCESSFLOW_APIGOV_HEALTH_POLL_INTERVAL` (default
`PT1M`) and probes each active, opted-in connector whose interval has elapsed. It calls
`ApiConnectorProber` exactly as the test action does: an HTTP `GET` of the base URL for
REST / SOAP / GraphQL, a TCP connect for gRPC. That confirms DNS + TCP + TLS, not endpoint
correctness — **any** HTTP response, `5xx` included, is a success — and it never uses the
connector's auth.

| From | Probe | To | Recorded |
|---|---|---|---|
| `UNKNOWN` or `HEALTHY` | success | `HEALTHY` | streak reset to `0`; nothing audited |
| `UNHEALTHY` | success | `HEALTHY` | streak reset; `API_CONNECTOR_RECOVERED` audited, **not** notified |
| `UNKNOWN` or `HEALTHY` | failure, streak below the threshold | unchanged | streak + 1 |
| `UNKNOWN` or `HEALTHY` | failure, streak reaches `ACCESSFLOW_APIGOV_HEALTH_FAILURE_THRESHOLD` (default `3`) | `UNHEALTHY` | `API_CONNECTOR_UNHEALTHY` audited; one `API_CONNECTOR_UNHEALTHY` notification to org admins |
| `UNHEALTHY` | failure | `UNHEALTHY` | streak + 1; nothing else |

Because the flip is gated on the previous status, an outage notifies once however long it lasts.
`API_CONNECTOR_UNHEALTHY` is the only one of the connector events that can page, and only through the
PagerDuty `CONNECTOR_DOWN` trigger a channel opts into; a changed spec is not an incident. Both
audit rows are system rows (no actor, `trigger=health`). Clearing the interval
(`clear_health_check: true`) resets the status to `UNKNOWN` silently — the connector was
unmonitored, not recovered — and deactivating a connector stops its probes.

Every scheduled probe writes an `api_connector_health_checks` row. Rows older than
`ACCESSFLOW_APIGOV_HEALTH_HISTORY_RETENTION` (default `P7D`) are deleted at the end of every tick —
at a one-minute interval a connector writes 1 440 rows a day. `GET /api-connectors/{id}/health`
(admin-only) returns the status, the streak, the interval and the **20** newest probes.

**The manual test is not the job.**

| | `POST /api-connectors/{id}/test` | `ApiConnectorHealthJob` |
|---|---|---|
| Triggered by | an admin's click | the connector's own interval |
| Live OAuth2 token fetch (`OAUTH2_CLIENT_CREDENTIALS`) | yes — surfaces a bad token endpoint at setup | **no** — a fetch per tick would hammer the token endpoint, and token failures have their own counter and `API_CONNECTOR_OAUTH2_TOKEN_FAILED` alert (§1) |
| History row, failure streak, status | never | always |
| Can alert or page | no | on the flip to `UNHEALTHY` |

A manual success never resets the streak, so it cannot mask a real outage.

### Drift and health in the UI (#896)

The connector settings page header carries a health badge (`ApiConnectorHealthBadge`): the status,
the last probe time and, on click, a drawer listing the recent checks. A connector without an
interval reads **Not monitored** — never a red state. The *Configuration* tab has the health
interval field; emptying it sends `clear_health_check: true`. The connector list shows a *Health*
column (`—` while unmonitored or not yet probed).

A schema loaded from a URL takes a refresh interval at upload and shows "Every N min · last
refreshed …" in the schema list, with the last refresh error when there is one and an
*Auto-refresh* modal for the refresh policy, where the *Auto-accept added read operations* checkbox
(#1329) shows the grant-widening warning once ticked; a schema that has it reads "· auto-accepts
additions" in the list, and its auto-accepted revisions carry an *Auto-accepted* tag. The **Drift** tab (`ApiConnectorDriftTab`,
`?tab=drift`) lists findings filtered by status (`OPEN` by default) with *Dismiss* and the
grant-impact link, then one card per URL-sourced schema with *Refresh now* and its revisions.
*Accept revision* sits behind a confirm that names the operation delta and is offered on every
revision except the current one. The in-app drift notification opens this tab.

### Outbound fetches

The refresh job re-reads URLs an admin already stored, and the health job connects to base URLs an
admin already stored — on a timer. Both widen **cadence**, not **reach**. The fetcher, the prober
and the governed call itself all refuse a target that is, or resolves to, a loopback, unspecified or
link-local address or a cloud metadata endpoint (#1332); private ranges stay allowed, and none of
the three follows a redirect. The fetcher uses the connector's TLS context (mTLS certificate,
`tls_verify`) only on the connector's own origin (#1406). The governed call also never leaves the connector's base URL origin through an
absolute `request_path` (#1523, [§4](#4-governed-call-pipeline)). See
[docs/07-security.md](07-security.md#outbound-address-policy-1332) → *Outbound address policy*.

### Not in this epic

Auto-accepting anything other than added read operations (shipped separately in #1329, above); per-connector
alert thresholds and notification routing; probing through the connector's auth; diffs below the
`ApiOperation` record (parameter-level changes need shapes the OpenAPI, GraphQL and WSDL parsers do
not emit); and flagging API request templates (none exist). Removed operations on attestation
worklists shipped separately in #1328.

---

## 10. Rate limits, quotas & call budgets (epic #970)

Before this epic an API connector had one cost control, `max_response_bytes`. Nothing bounded how
often the estate could call an upstream, how much of a shared allowance one person could use, or what
a month of governed calls was worth — the first sign of an overrun was the upstream's own `429`, or
the invoice. Three controls close that gap: a **rate limit** (per minute and per day, with an
optional per-user share), **cost attribution** into a daily usage rollup, and a **monthly call
budget**. Two of their properties are deliberate and easy to misread, so they come first:

- **The rate limiter fails open.** If Redis is unreachable, governed calls run unmetered. A rate
  limit protects the upstream from load; it is not an authorization control.
- **The budget never blocks a request someone decided on.** Reaching it notifies admins and becomes a
  routing fact; only a routing policy an admin writes on that fact can reject new submissions. The one
  exception is a [recurring series](#recurring-requests-979): nobody decides on its individual
  occurrences, so a used-up budget halts it (#979).

Internals are in [docs/05-backend.md](05-backend.md#api-access-governance-apigov-module-af-500),
endpoints in [docs/04-api-spec.md](04-api-spec.md#connectors), columns in
[docs/03-data-model.md](03-data-model.md#api_connectors-af-500) and
[`api_connector_usage_daily`](03-data-model.md#api_connector_usage_daily-971).

### The five settings (#971)

| Column and JSON field | Meaning | `NULL` means |
|---|---|---|
| `calls_per_minute` | Burst size and refill rate of the connector-wide per-minute bucket | no per-minute limit |
| `calls_per_day` | Calls per UTC day, connector-wide | no daily limit |
| `per_user_share_percent` (1–100) | Each submitter's slice of both limits | no per-user split |
| `cost_per_call_micros` | Price of one call, in micros (millionths) of one unlabelled accounting unit | unpriced |
| `monthly_budget_micros` | Spend per UTC calendar month at which admins are told | no budget |

The JSON fields on the connector create / update / read bodies are spelled like the columns
(snake_case, as every request and response body is). Every column is nullable and `NULL` means
unlimited. On create, an omitted field or `0` stores
`NULL`; on update, an omitted field is unchanged and `0` clears it — there is no `clear*` flag. That
includes the price: `0` is stored as `NULL`, so a connector can be unpriced but never priced at zero.
A share of `100` is the same as no share. Cost has no currency column, no FX and no decimals at rest:
the unit is whatever the organization decides it is (dollars, credits, vendor units), and integer
micros keep the rollup sums free of rounding drift. The system-owned `budget_exceeded_notified_month`
is never on the wire.

### Enforcement at execution (#972)

`ApiConnectorRateLimiter` runs inside `ApiExecutionService`, before any upstream call, on every
execution path — the submitter's `POST /api-requests/{id}/execute`, `ApiRequestRunJob`, and the
inline path request groups use. Not at submission, because a request may wait days in review and a
token taken then would mean nothing by the time the call runs; not in the controller, because the run
job and request groups are not HTTP callers.

- **Per minute** — a token bucket: it holds up to `calls_per_minute` tokens (the burst) and refills at
  `calls_per_minute / 60` tokens per second.
- **Per day** — a fixed-window counter per UTC day, reset at 00:00 UTC.
- **Per user** — with a share below 100 %, each submitter also gets their own bucket and daily
  counter, sized `ceil(limit × share / 100)` (at least 1). A call must pass the connector-wide limits
  *and* the submitter's slice.

All the keys of one call (`accessflow:apigov:ratelimit:{<connectorId>}:…`) are checked and consumed
by **one atomic Lua script**: tokens are taken only when every limit allows, so a call refused by the
daily counter never burns a minute token. A connector with no rate limit set never touches Redis.

### The limiter fails open

On a Redis error (`DataAccessException`) the limiter **allows the call** and logs a `WARN`, throttled
to one a minute. This is the decision the service-account limiter made in epic #867
([docs/22 §6](22-service-accounts.md#6-rate-limits)): failing closed on a Redis blip would halt every
governed call in the estate at once, which is worse than a briefly unenforced vendor rate. A call that
runs unmetered is still permission-checked, reviewed and audited. The class javadoc says the same, so
that nobody "fixes" it.

The AI analyzer's guardrails look similar and are not:

| | `DefaultAiRateLimiter` (AF-55) | Connector controls (this section) |
|---|---|---|
| Scope | per organization | per connector, plus an optional per-user slice |
| Counts | AI requests per minute; provider tokens per month | upstream calls per minute and per day; an admin-declared price per call |
| Over the limit | blocks — `429 AI_RATE_LIMIT_EXCEEDED` / `AI_BUDGET_EXCEEDED`, or a sentinel `CRITICAL` analysis | rate limit: the call is deferred; budget: nothing is blocked |
| Redis unavailable | refuses the AI call — fails closed | allows the call — fails open |

### Throttled requests

A throttled request is **not a new status** — the `query_status` enum, shared with queries, request
groups and deployments, is untouched. The request stays `APPROVED`, `throttled_until` is set to when
the refused limit next allows a call, and `throttle_count` goes up by one. Then:

- The synchronous execute answers **`429 API_CONNECTOR_QUOTA_EXCEEDED`** with `limitKind` (`MINUTE`,
  `DAY`, `USER_MINUTE`, `USER_DAY`), `retryAfterSeconds`, `throttledUntil` and `queuedForRetry: true`.
  There is deliberately no `Retry-After` header: the request is already queued, so the client should
  not call execute again (once the job has run it, another execute answers `409`). This is not
  `409 QUOTA_EXCEEDED`, the organization quotas of AF-456 (datasources, users, queries per day),
  checked when something is created or submitted.
- `ApiRequestRunJob` — the existing job, on its existing cadence
  (`ACCESSFLOW_APIGOV_SCHEDULED_RUN_POLL_INTERVAL`, default one minute) — runs the due scheduled
  requests and then every request whose `throttled_until` has passed, with trigger `quota_retry`. There
  is no new job and no new knob; the partial index `idx_api_requests_throttled`
  (`WHERE status = 'APPROVED' AND throttled_until IS NOT NULL`) keeps the scan cheap. A retry that is
  throttled again just moves `throttled_until` forward.
- When a run gets through, `throttled_until` is cleared as the request is claimed; `throttle_count` stays as history.
- The submitter can cancel a throttled request exactly like a scheduled one.
- A throttled occurrence of a recurring series is rechecked before its retry, and cancelled if it no
  longer passes ([§4](#recurring-requests-979)).
- Only the **first** deferral of a request writes an `API_QUOTA_EXCEEDED` audit row (resource
  `API_REQUEST`, metadata `connector_id`, `limit_kind`, `retry_at`, `trigger`; the actor is the
  submitter on a manual execute and empty whenever a job ran it — a scheduled run, a retry or a recurring occurrence).
  Later deferrals are `DEBUG` logs — otherwise
  a request queued behind a long throttle would write an audit row every minute. A run by the job
  writes its own `API_REQUEST_EXECUTED` / `_FAILED` row ([Audit & notifications](#audit--notifications)).

### Break-glass and request groups

- **Break-glass** (`EMERGENCY_ACCESS`) skips the limiter entirely — an emergency that waits in a
  throttle queue is not an emergency — and so do the API members of a break-glass request group. The
  call and its cost still count toward the rollup and the budget.
- **Request groups** (AF-501) have no retry loop: a throttled API member of an ordinary group is a
  **member failure, not a deferral**. It is recorded `FAILED` with a message naming the limit and the
  wait, the attempt counts as throttled in the rollup, and with `continue_on_error=false` the remaining
  members are skipped. When sizing a connector's limits, leave headroom for the groups that call it, or
  they fail rather than wait.

### Cost and the usage rollup (#973)

Every attempt that gets past the limiter — executed or failed, break-glass and request-group members
included — is priced at the connector's `cost_per_call_micros` when its outcome is recorded (times the merged pages of a
[paginated fetch](#paginated-fetch-980)), and the price is
snapshotted on the request as `cost_micros`, so a later price change never rewrites history. A
throttled attempt is counted but never priced. *Executed* means the upstream answered, with any
status — an upstream `4xx` or `5xx` is an executed, priced call. *Failed* means AccessFlow got no
HTTP response — a transport, auth or configuration failure: a connection error or timeout, an OAuth2
token fetch or a dynamic-variable resolution that failed, a request it could not build (an invalid
base64 body), or a gRPC call, which is not executed yet. So a priced gRPC connector, or one with
broken OAuth2 settings, is charged for every attempt and can reach its budget without a single
upstream call. `DefaultApiConnectorUsageService` accrues the numbers
into `api_connector_usage_daily`, one row per connector × user × UTC day, upserted atomically
(`INSERT … ON CONFLICT DO UPDATE` adding deltas):

| Counter | Counts |
|---|---|
| `calls` | every attempt past the limiter, executed or failed; a paginated one counts its merged pages |
| `failed_calls` | the attempts that got no HTTP response — a subset of `calls`; an upstream error status is not one |
| `throttled_calls` | every refused attempt — a request throttled three times counts three |
| `spend_micros` | `cost_per_call_micros` × units, for executed and failed calls |

Day and month boundaries are computed in Java from the injected `Clock` in UTC — never with SQL
`date_trunc`, which buckets in the database session's zone. The accrual entry point takes a `units`
argument: `1` for a single call, and the number of merged pages for a
[paginated fetch](#paginated-fetch-980). `calls`, `spend_micros` and the request's `cost_micros` all count
every merged page.

Accrual shares the transaction that records the outcome, after the call: a database error while accruing
rolls the outcome back with it. The request is then recorded `FAILED` with a message that the API answered,
and charged; if that cannot be saved either, `StrandedApiExecutionJob` ends it later, uncharged. It is
never sent again ([§4](#one-run-per-request)). Request-group members run outside a transaction and
have no `api_requests` row, so they stamp no `cost_micros`, and a failed accrual is logged at `WARN`
while the member keeps its result.

### Reading usage

`GET /api/v1/api-connectors/{id}/usage` returns the rollup for an inclusive UTC date range — `from` /
`to`, default the current month up to today, at most 92 days (else `422 API_USAGE_RANGE_INVALID`,
with `maxDays`) — plus month-to-date spend, the budget, the price and the percentage of the budget
used. Every date in the range is returned, zeros included. Who sees what:

- a `QUERY_ADMIN` holder sees every user's rows;
- a user with a read or write grant on the connector sees **only their own** daily rows — but the
  month-to-date spend and budget percentage are connector-wide, because they describe the connector,
  not the person;
- anyone else gets `404 API_CONNECTOR_NOT_FOUND`, never `403`, so the endpoint cannot be used to
  probe which connectors exist.

The *Limits & budget* tab's usage panel reads the same endpoint, so it shows every user's calls only to
a `QUERY_ADMIN` holder (the system `ADMIN` role, or a custom role carrying it); a custom role with
`API_CONNECTOR_MANAGE` but not `QUERY_ADMIN` sees only what a granted user would.

### Monthly budget

A budget is an accounting signal, not a safety control, and **it does not block a call** — refusing
reviewed, approved work at month end over a number an admin typed would do more harm than the
overrun — except that it halts a [recurring series](#recurring-requests-979) at its next slot, with
`BUDGET_EXHAUSTED`. Reaching it does two more things.

1. **One notification a month.** When month-to-date spend first reaches `monthly_budget_micros`,
   `API_CONNECTOR_BUDGET_EXCEEDED` goes to every active org admin on every active channel — never a
   page, never a ticket ([docs/08](08-notifications.md)). It fires at most once per connector per UTC
   calendar month: one conditional `UPDATE` of `budget_exceeded_notified_month` decides which call
   sends it, and raising the budget afterwards does not re-arm it until next month. Two calls that
   cross the budget at the same instant can each miss the other's uncommitted spend, which leaves the
   notification to the next priced call. Crossing the budget writes no audit row.
2. **A routing fact.** When a request is routed, `ApiReviewStateMachine` reads the connector's
   month-to-date percentage (`budgetUsedPercent`, rounded down; absent when the connector has no
   budget or no price), and routing policies can match on it:

   | Condition | Matches |
   |---|---|
   | `budgetExhausted: true` | spend ≥ 100 % of the budget |
   | `budgetExhausted: false` | under 100 %, **or** no budget or no price |
   | `minBudgetUsedPercent: 80` | spend ≥ 80 % — never a connector with no budget or no price |

An admin who wants a hard stop writes an `AUTO_REJECT` policy on `budgetExhausted: true` (or a softer
`REQUIRE_APPROVALS` / `ESCALATE` on `minBudgetUsedPercent`). Know what that does and does not do:

- it rejects **new submissions** only. The percentage is read when a request is routed, so requests
  approved earlier (scheduled, or waiting out a throttle), break-glass calls and request-group API
  members still run and still accrue — it is not a spend cap. Recurring series are halted by the used-up
  budget itself, with or without a policy;
- the policy is created on the connector's **Routing policies** tab (*Monthly budget: Used up*,
  action *Auto-reject*) or with `POST /admin/api-routing-policies` (#1330). There is no Terraform
  resource for it yet;
- the decision trace ([§7](#7-decision-trace-af-967)) evaluates the same fact, so the policy can be
  checked against a hypothetical call before anyone submits one.

### In the UI (#974)

The five numbers are set on the connector's **Limits & budget** settings tab (`?tab=limits`). An
empty field means no limit, price or budget, and the tab always submits all five, an empty field as
`0`; prices are entered in units, not micros (up to six decimals). The same tab charts daily calls, failed calls and throttled
calls for this month or the last 7, 30 or 90 days, and shows month-to-date spend against the budget.
The connector list's *Limits* column summarises the rate limits. On a request page a throttled
request reads *Queued — retries at …* while its status stays *Approved*, and a 429 from *Execute* is
a warning, not a failure. Request-group members are not retried, so the UI never shows them as
queued. Limits are set after a connector is created: the create command accepts them, the create
form does not.

### Not in this epic

A `THROTTLED` request status; blocking on budget; failing closed on Redis loss; currencies, FX, tiered
or per-operation pricing (one flat price per connector); org-wide or per-user budgets across
connectors, and budgets on database datasources; honouring an upstream's own `Retry-After` (the
limiter enforces AccessFlow's configured rate — an upstream `429` is still just a failed call);
and per-byte accrual. Per-page accrual came with #980. The REST API and UI
for routing policies, also left out of the epic, shipped afterwards in #1330.

---

## Audit & notifications

Every connector/schema/permission/request action writes a tamper-evident `audit_log` row via
`audit.api.AuditLogService`: `API_CONNECTOR_CREATED`/`_UPDATED`/`_DELETED`, `API_SCHEMA_UPLOADED`/
`_DELETED`, `API_PERMISSION_GRANTED`/`_REVOKED`, `API_CONNECTOR_VARIABLE_CREATED`/`_UPDATED`/
`_DELETED`/`API_CONNECTOR_VARIABLES_REORDERED` (AF-613; metadata carries the variable name, kind and
flags — never the expression or the secret),
`API_CONNECTOR_MASKING_POLICY_CREATED`/`_UPDATED`/`_DELETED`,
`API_CONNECTOR_PAGINATION_UPDATED`/`_DELETED` (#980; metadata `operation_id` and, on an update,
`strategy` and any `items_path` and `max_pages`; a changed connector default is an
`API_CONNECTOR_UPDATED` row whose `pagination_defaults` holds the strategy or `cleared`),
`API_ROUTING_POLICY_CREATED`/`_UPDATED`/`_DELETED` (#1330; resource `api_routing_policy`, not
`API_CONNECTOR`, because an organization-wide policy belongs to no connector; metadata `name`,
`action`, `priority`, `enabled` and, when set, `connector_id` and `required_approvals`),
`API_CALL_TEMPLATE_CREATED`/`_UPDATED`/`_DELETED`/`_RESTORED` (#978; resource `api_call_template`;
metadata `visibility`, `version_number`, `connector_id` when pinned, and `restored_version_id` on a
restore — never the headers or the body),
`API_CONNECTOR_CLASSIFICATION_TAG_ADDED`/`_REMOVED`, `API_SCHEMA_REVISION_ACCEPTED` (#893; metadata
`schema_id`, `revision_id`, `content_hash`, `operation_count`, `total_operation_count`),
`API_SCHEMA_DRIFT_DISMISSED` (#893; `finding_id`, written only when the finding was still `OPEN`),
the system-attributed scheduled-health rows `API_CONNECTOR_UNHEALTHY`/`_RECOVERED` (#894; no actor,
metadata `trigger=health`, `consecutive_failures` and the probe `message`) (resource
`API_CONNECTOR`; a refresh-policy change is recorded as `API_SCHEMA_UPLOADED` with
`action=refresh_policy_updated`, and a refresh itself — scheduled or *Refresh now* — writes no audit
row), and
`API_REQUEST_SUBMITTED`/`_APPROVED`/`_REJECTED`/`_EXECUTED`/`_FAILED`/`_CANCELLED`/`_REVIEW_NUDGED`/`_BREAK_GLASS_EXECUTED`
and `API_QUOTA_EXCEEDED` (#972; first deferral only, metadata includes `connector_id`/`limit_kind`/`retry_at`/`trigger`; no actor when the job ran the request — §10)
and `RECURRING_API_SERIES_HALTED` (#979; on the series, no actor, metadata `reason`, `connector_id`,
`recurrence_rule`, `recurrence_until`)
(resource `API_REQUEST`; a run by `ApiRequestRunJob` or `RecurringApiRequestRunJob` writes its
`_EXECUTED`/`_FAILED` row itself, attributed to the submitter so grant-usage intelligence still counts it,
with `trigger=scheduled|quota_retry|recurring`, the `operation_id` and, for an occurrence,
`recurring_parent_id`; every `_EXECUTED` row of a paginated run, break-glass included, carries `pages_fetched` and
`pagination_stop_reason`; an occurrence cancelled instead of retried writes `API_REQUEST_CANCELLED` with no
actor, `trigger=quota_retry` and the `reason`; a run that died part-way writes `API_REQUEST_FAILED` with no
actor, `trigger=stranded_execution`, `outcome_unknown=true` and, if it had been claimed, `execution_started_at`; a break-glass row
carries `outcome_unknown=true` when its outcome could not be saved; a synchronous execute always writes `API_REQUEST_EXECUTED` attributed to the caller, with the outcome — `EXECUTED` or `FAILED` — in `metadata.status`, so filter on that field rather than on `API_REQUEST_FAILED` alone) — delivering the full audit of which APIs are called, how, and by whom.

Notifications add `API_REQUEST_SUBMITTED`/`_APPROVED`/`_EXECUTED`/`_FAILED` event types. The
notifications module's `ApiNotificationListener` consumes `ApiRequestReadyForReviewEvent` (alert
reviewers + admins) and `ApiRequestDecidedEvent` (alert the submitter; break-glass executions alert
admins). They reach the inbox and, for a user who asked for one, a
[personal Slack direct message](08-notifications.md#personal-direct-messages) (#1486). They reach no chat
channel, because a connector's review plan binds none, and send no email.
Four connector-scoped events go to every active org admin on every active org channel, email
included: `API_CONNECTOR_OAUTH2_TOKEN_FAILED`, `API_CONNECTOR_DRIFT` (a refresh recorded drift
findings — a new revision, or a seen-before one reported again; #895), `API_CONNECTOR_UNHEALTHY` (the
health probes crossed the failure threshold, #895) and `API_CONNECTOR_BUDGET_EXCEEDED` (#973 — once
per connector per UTC month; crossing a budget writes no audit row, see
[§10](#10-rate-limits-quotas--call-budgets-epic-970)). The
in-app rows link to the connector's settings page (the drift row opens its *Drift* tab,
`?tab=drift` — #896). Only `API_CONNECTOR_UNHEALTHY` can page, through the PagerDuty
`CONNECTOR_DOWN` trigger; none opens a ticket.

---

## Domain visibility (#926)

An organization declares whether it governs outbound API calls at all —
`organizations.governs_apis`, first answered in the first-run wizard (AF-898) and changeable later
by an org admin at `/admin/governance-domains`. With the flag off, the SPA stops **offering** this
module's surfaces: the **API** sub-sections under Workflow and Connections, the **API requests**
review-hub tab, and the *My recent API requests* / *API request trends* / *Pending API approvals*
dashboard widgets.

That is a discovery filter, not an access control. Every route stays registered, every
`AuthGuard` permission check is untouched, no endpoint's authorization reads the flag, and a deep
link into `/api-requests`, `/api-connectors` or `/reviews?tab=api` keeps working for anyone who
holds the permission. Turning the domain back on restores the navigation with nothing else to do.
