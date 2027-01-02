# 04 — REST API Specification

## General

- **Base path:** `/api/v1`
- **Authentication:** `Authorization: Bearer <JWT>` on all endpoints except `/auth/*`. Programmatic / IaC clients (the Terraform/OpenTofu provider and the reusable CI Actions — see [docs/16-iac.md](16-iac.md)) instead authenticate with an **API key**: `Authorization: ApiKey <af_…>` (or `X-API-Key: <af_…>`). The key inherits its owning user's permissions. For automation use a **service account** ([docs/22-service-accounts.md](22-service-accounts.md)) whose key an admin issues at `POST /api/v1/admin/service-accounts/{id}/api-keys` or declares through bootstrap; a person's own key is minted at `POST /api/v1/me/api-keys`. The provider drives the existing datasource / review-plan / routing-policy / AI-config / notification-channel CRUD endpoints below — IaC added **no** new endpoints.
- **Rate limits (#873):** every **API-key-authenticated** request — `/api/v1/**` and `/mcp/**` alike — is counted against the calling identity in a Redis fixed window: a `service_accounts` row's `rate_limit_per_minute` / `rate_limit_per_day` when set, otherwise the deployment defaults (`ACCESSFLOW_SERVICEACCOUNTS_RATE_LIMIT_REQUESTS_PER_MINUTE`, default `120`; `…_PER_DAY`, default `0` = unlimited). A human's personal key gets the defaults. Over the cap the response is `429 SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` — an RFC 9457 `ProblemDetail` with `limit` and `retryAfterSeconds` properties **and** a real `Retry-After` header (seconds until the window resets). JWT browser sessions are never rate-limited. The limiter is a resource guardrail, not an authorization check, so it **fails open**: when Redis is unreachable the request is served unmetered and a throttled `WARN` is logged.
- **On-behalf-of attribution (#874):** an **API-key** request may carry `X-AccessFlow-On-Behalf-Of: <user uuid | email>` to record that the agent / CI job acted **for** a specific human. The named human must be an active `HUMAN` member of the caller's organization holding a live delegated-principal grant for that service account (see [`/admin/service-accounts/{id}/delegated-principals`](#service-accounts-adminservice-accounts-service_account_manage-871) and [`/me/service-account-delegations`](#me-service-account-delegations-874)). It is **attribution only**: the effective permission set is always and only the key owner's — the principal never touches `JwtClaims`. The submission it accompanies is stamped with `on_behalf_of_user_id`, every audit row written during the request carries `metadata.on_behalf_of_user_id` (plus `api_key_id` and `service_account`, which every API-key request contributes), and the named human joins the submitter under the self-approval ban. Failure is loud, never silent: `403 ON_BEHALF_OF_NOT_PERMITTED` with a deliberately opaque `reason` — `not_api_key` (a JWT session sent it) or `not_permitted` (unknown, another organization, inactive, not a human, or no live grant — one code, so the header cannot probe which emails exist). On any review / decision surface the header is refused outright with `403 ON_BEHALF_OF_REVIEW_FORBIDDEN`: an agent may act *for* a human when it submits; it may never cast a vote *as* one.
- **Content-Type:** `application/json`
- **CSV responses:** every CSV export AccessFlow writes — all the `text/csv` responses in this document except `GET /api-requests/{id}/response`, which passes on a stored upstream body — is RFC 4180 with CRLF record ends, and a cell that holds a `;` or a tab is quoted as well. In a text cell — a name, an email address, a comment, statement text, a result cell or column name — a **single quote** is put in front of the cell, and of whatever follows a `;`, a tab or a line end inside it, when that begins with `=`, `+`, `-` or `@`, so that a spreadsheet does not read it as a formula. A text cell that is only a plain decimal number (`-12.50`) is left alone, and numbers, timestamps, ids and enum names are never changed. A client that parses these files should expect those quotes. The full rule and its limits are in [docs/07-security.md](07-security.md#csv-exports-opened-in-a-spreadsheet).
- **Unconvertible path / query values (#875):** a value Spring cannot bind — an unknown enum literal such as `?principal_type=ROBOT`, a malformed UUID in a path or query — is a client error and answers `400 VALIDATION_ERROR` from the global handler, the same shape as a Bean Validation failure, on every endpoint. (Before #875 only endpoints with a local handler did; the rest fell into the `500` catch-all.)
- **Text filter (`q`, #1476):** five list endpoints take an optional `q` that keeps only the rows whose searched field contains it: `GET /datasources`, `GET /api-connectors`, `GET /deployment-pipelines` and `GET /admin/groups` match `name`; `GET /admin/users` matches `email` or `display_name`. The value is trimmed, and a blank or absent `q` filters nothing. The match is a case-insensitive substring match in which `%`, `_` and `\` stand for themselves. On a database created with the `C` locale, PostgreSQL ignores the case of ASCII letters only. A value longer than 100 characters, counted before trimming, answers `400 VALIDATION_ERROR`. `GET /query-templates` and `GET /api-call-templates` match `name` or `description` under the same rule, but set no length limit. `GET /admin/users/invitations` (#1491) matches `email` under the same rule, with a limit of 255 characters. [`GET /queries`](#get-queries--query-parameters) (#1477) searches the SQL text of the listed queries the caller could open, under the same rule and the same 100-character limit, and also matches the start of the query id. `q` only narrows: it never returns a row the caller would not see without it, `total_elements` counts the filtered rows, and the order is unchanged.
- **Sorting (`sort`) on lists that hold more than they show:** some lists accept `sort` only for the properties named in their section, because ordering by a column the caller cannot read would tell them what is in it. This applies to `GET /queries`, `GET /reviews/pending`, `GET /datasources`, `GET /admin/datasource-health`, `GET /admin/users`, `GET /admin/users/invitations` and `GET /admin/groups`. The syntax is `property,asc` or `property,desc` with the camelCase property name (`createdAt`, not `created_at`). Any other property, a nested path such as `submittedBy.email` included, is ignored rather than refused. Without a usable `sort` the order is `createdAt,desc` (newest first), and `id,asc` always breaks ties.
- **A request the HTTP firewall refuses:** Spring Security's firewall refuses a method or URL it does not allow when the request arrives, and, when something reads it, a header's value holding a control character other than a tab, or a header's name or a parameter's name holding any control character; a code point Unicode has not assigned is refused in all three. Tomcat reads headers as ISO-8859-1, so every byte from 0x80 to 0x9F counts, which includes some UTF-8 text (an en dash). The answer is `400 REQUEST_REJECTED` (`error.request_rejected`) with nothing of what the request asked for done, because whatever is read is read before a controller acts: `Accept`, `Range`, `If-Range`, `If-Match`, `If-None-Match`, `If-Modified-Since` and `If-Unmodified-Since` when the request arrives, `Authorization`, `X-API-Key`, `Origin` and `X-AccessFlow-On-Behalf-Of` in a filter, and the `User-Agent` and `X-Forwarded-For` of the audit row, like any header a controller binds itself, before the controller runs. (A request that presented an API key has by then used it: the key's `last_used_at` is stamped and a slot of its rate limit taken.) A header nothing reads is not checked and does not refuse the request. On `/scim/v2/**` the `400` is in the SCIM error envelope when a SCIM controller did the reading, and this ProblemDetail when the firewall or a filter refused the request first. The refusal never quotes a header's value or a parameter, and names at most the header: not in the answer, which names nothing, not where it is logged at `DEBUG`, not in the error marked on the request's trace span (see [07-security.md → Requests the HTTP firewall refuses](07-security.md#requests-the-http-firewall-refuses)). Two headers are read leniently instead: a refused `User-Agent` does not fail an OAuth2 or SAML sign-in (see [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity)), and a refused `X-AccessFlow-Application` is dropped like any other unusable value of that header — except on `/mcp` and on the `/ws` handshake, which read every header of a request, so that any header the firewall refuses there refuses the request.
- **A request the framework cannot take as it came:** a body that is no JSON or holds a value of the wrong kind, and a multipart body that cannot be parsed, answer `400 VALIDATION_ERROR` (`error.request_body_unreadable`) on every endpoint; the controllers with a handler of their own keep their wording. A missing required parameter or header answers `400 VALIDATION_ERROR`, a method the endpoint does not have `405 METHOD_NOT_ALLOWED` with an `Allow` header, a `Content-Type` it does not take `415 UNSUPPORTED_MEDIA_TYPE`, an upload or form body over the size limit `413 CONTENT_TOO_LARGE`, and an `Accept` it cannot answer in `406 NOT_ACCEPTABLE`. A query string or form body that cannot be read as parameters (`?a=%zz`, more than 1,000 parameters) answers `400 REQUEST_REJECTED`, like a request the HTTP firewall refuses (above), where something reads the parameters; where nothing does, the request is served. Neither the answer nor, at the default log level, the log quotes what was sent; the parsers' own messages do, line breaks included, and `DEBUG` on `org.springframework.web` prints them. Two limits: on the OAuth2 and SAML paths a Spring Security filter reads the parameters before Spring MVC does, so an oversized form body there, or an undecodable query on the OAuth2 authorize endpoint, is answered through the error page (`401`), not as above. And **the `406` is the one answer here that comes after the request was carried out:** Spring MVC learns that it cannot write the answer in an accepted form only once the controller has returned, so a `POST` sent with `Accept: text/plain` has happened by the time it is refused. Send `Accept: application/json`, `*/*`, or no `Accept` at all.
- **Error format:** Every error response follows RFC 9457 `ProblemDetail` and includes a `traceId` that correlates the response with backend logs. Frontends should surface the `traceId` next to the error message so users can include it in support requests.
```json
{
  "status": 403,
  "title": "Forbidden",
  "detail": "Access denied",
  "error": "FORBIDDEN",
  "timestamp": "2025-01-15T10:30:00Z",
  "traceId": "3f2f56db1a031cca19c8f877857e17a1"
}
```
  The `traceId` is the 32-character hex W3C-trace-context trace id generated by Micrometer Tracing on the request boundary. It is also embedded in every log line emitted while processing the request (see `docs/05-backend.md` → *Observability and tracing*).

---

## Authentication Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/auth/login` | Authenticate with email + password, returns JWT access token + HttpOnly refresh token cookie |
| `POST` | `/auth/refresh` | Exchange refresh token for new access token |
| `POST` | `/auth/logout` | Revoke current refresh token |
| `POST` | `/auth/step-up` | Re-verify a credential (password, or TOTP when 2FA is enrolled) and mint a single-use step-up token for the one-tap push decision flow (AF-444) |
| `GET` | `/auth/setup-status` | Public — `{ "setup_required": boolean }` for the first-run wizard |
| `GET` | `/auth/localization-config` | Public — `{ "available_languages": string[], "default_language": string }` so the login-page language selector can offer only the languages an admin has allowed (union across all orgs; per-tenant identity is not disclosed) |
| `POST` | `/auth/setup` | Public — first-run create org + admin; returns a `LoginResponse` and sets the refresh cookie so the SPA can chain into the optional governance-preset and SMTP steps |
| `GET` | `/auth/invitations/{token}` | Public — preview a pending invitation (email, role, organization, expiry) |
| `POST` | `/auth/invitations/{token}/accept` | Public — set a password and activate the invited account |
| `POST` | `/auth/password/forgot` | Public — request a password-reset email. Always returns 202 (enumeration-safe). |
| `GET` | `/auth/password/reset/{token}` | Public — preview a reset token (email, expiry). |
| `POST` | `/auth/password/reset/{token}` | Public — set a new password using a valid reset token. Revokes all sessions on success. |
| `GET` | `/auth/saml/init/{registrationId}` | Builds the IdP-bound `AuthnRequest` and 302s the browser there. `registrationId=default` matches the single registration AccessFlow exposes today. |
| `GET` | `/auth/saml/metadata/{registrationId}` | Returns SP SAML metadata XML for the named registration |
| `POST` | `/auth/saml/acs` | SAML Assertion Consumer Service endpoint. After validation the success handler redirects to `${ACCESSFLOW_SAML_FRONTEND_CALLBACK_URL}?code=<one-time-code>` |
| `POST` | `/auth/saml/exchange` | Trade the one-time code emitted by the success handler for a JWT pair + refresh cookie |
| `GET` | `/auth/saml/enabled` | Public — `{ "enabled": boolean }` so the login page can hide the SAML button until an admin activates it |
| `GET` | `/auth/oauth2/providers` | Public — list enabled OAuth2 providers for the deployment |
| `GET` | `/auth/oauth2/authorize/{provider}` | Redirects the browser to the provider's authorization endpoint (handled by Spring Security) |
| `GET` | `/auth/oauth2/callback/{provider}` | Provider redirect target; runs the success handler and redirects to the frontend callback URL |
| `POST` | `/auth/oauth2/exchange` | Trade the one-time code emitted by the success handler for a JWT pair + refresh cookie |

### POST /auth/login

**Request:**
```json
{
  "email": "alice@company.com",
  "password": "secret",
  "totp_code": "123456"
}
```

`totp_code` is optional. Omit it on the first attempt; supply it (the 6-digit TOTP from the user's authenticator app, or one of the single-use backup codes returned during enrolment) on the second attempt when the server responds with `TOTP_REQUIRED`.

**Response 200:**
```json
{
  "access_token": "eyJ...",
  "token_type": "Bearer",
  "expires_in": 900,
  "user": {
    "id": "uuid",
    "email": "alice@company.com",
    "display_name": "Alice",
    "role": "ANALYST",
    "role_id": "uuid",
    "permissions": ["QUERY_SUBMIT_DML", "QUERY_SUBMIT_SELECT"],
    "auth_provider": "LOCAL",
    "totp_enabled": false,
    "platform_admin": false,
    "preferred_language": "es",
    "governs_apis": true,
    "governs_deployments": false,
    "offers_access_requests": true,
    "offers_erasure_requests": true
  }
}
```

`role` is the user's effective role **name** — a system role or a custom role's name — and
`permissions` is the resolved functional-permission set of that role (AF-522); the SPA gates
navigation and routes on `permissions`, never on the role string. The same fields appear on
`GET /api/v1/me`. `preferred_language` is the BCP-47 code the user has chosen via `PUT /me/localization`, or `null` when they have never set one (the SPA falls back to the org's `default_language` from `GET /me/localization`). `auth_provider` and `totp_enabled` let the SPA decide whether to expose the password and 2FA sections on `/profile`. `platform_admin` (AF-456) is a boolean — `true` for super-admins who additionally hold the `PLATFORM_ADMIN` authority and may reach the cross-org `/api/v1/platform/organizations` management plane; the SPA uses it to show the "Platform" navigation group. The same user object (including `platform_admin`) is returned by `GET /api/v1/me`, except for the two `governs_*` and two `offers_*` flags below, which ride the authentication payloads only.

`governs_apis` / `governs_deployments` (#926) echo the organization's governance-domain flags
(`organizations.governs_apis` / `.governs_deployments`, AF-898). They are the SPA's single source
of truth for which **discovery** surfaces it offers — the API and Deployments sidebar sub-sections,
the API/Deployments/Rollbacks review-hub tabs, and the API and deployment dashboard widgets. They
are **visibility, never entitlement**: no route stops being registered, no `AuthGuard` permission
check changes, no endpoint's authorization reads them, and every deep link keeps working. The SPA
fails open when a flag is absent — a session issued before #926 renders both domains — so only an
explicit `false` hides anything. They ride the same payload from `POST /auth/login`,
`POST /auth/refresh`, `POST /auth/saml/exchange` and `POST /auth/oauth2/exchange`, and refresh with
the session; an admin who changes them through `PUT /admin/governance-domains` sees the navigation
react immediately because the SPA patches its cached user.

`offers_access_requests` / `offers_erasure_requests` echo the organization's **self-service
surface** flags (`organizations.offers_access_requests` / `.offers_erasure_requests`, default
`true`): whether the SPA offers the just-in-time **Request access** entry (`/access-requests`) and
the **Request erasure** entry (`/lifecycle/erasure`) — navigation, plus the access-request dashboard
widget and request shortcuts (erasure has neither). Same
contract as the `governs_*` pair — visibility only, carried by the same four payloads, changed
through the same `PUT /admin/governance-domains`, and the SPA fails open when one is absent.

The response also sets a `refresh_token` cookie scoped to `Path=/api/v1/auth` with `HttpOnly; Secure; SameSite=Strict` and a 7-day max-age.

**Response 401 codes:**
- `UNAUTHORIZED` — invalid credentials, disabled account, or unknown email.
- `TOTP_REQUIRED` — credentials are valid and the account has 2FA enabled; the client must re-submit with `totp_code`.
- `TOTP_INVALID` — credentials are valid but the supplied `totp_code` (or backup code) did not verify.
- `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` — the email belongs to a service account (`principal_type = SERVICE_ACCOUNT`, #869). Service accounts authenticate with an API key only and can never obtain an interactive session; the check runs before the password is verified, so it fires regardless of the credentials supplied.

### POST /auth/refresh

Exchanges the `refresh_token` cookie for a new access token. Reads the refresh token from the `refresh_token` HttpOnly cookie sent automatically by the browser; no request body.

**Response 200:** Same shape as `POST /auth/login`. A rotated `refresh_token` cookie is set on the response.

**Response 401:** Cookie missing, expired, malformed, or revoked (`UNAUTHORIZED`); or the user has since become a service account (`SERVICE_ACCOUNT_SIGN_IN_BLOCKED`, #869 — a person adopted as a service account by bootstrap loses the session on the next rotation).

### POST /auth/logout

Revokes the current refresh token and clears the cookie. Reads the refresh token from the `refresh_token` cookie; no request body.

**Response 204:** No content. The response sets `refresh_token=` with `Max-Age=0` to clear the cookie. Returns 204 even when no cookie is present, so logout is idempotent.

### POST /auth/step-up

Re-verifies the authenticated caller's credential and mints a **single-use, short-lived** step-up token (AF-444). Used by the one-tap push approve/reject flow so a single notification tap can never commit a decision. Requires a valid access token.

**Request body** — supply exactly one credential. For a local-password user send `password`; for a user with 2FA enrolled send `totp_code` (a current TOTP). SSO-only users without a password and without 2FA cannot step up here — they complete the decision in the standard authenticated review screen.

```json
{ "password": "current-password" }
```
```json
{ "totp_code": "123456" }
```

**Response 200:**

```json
{ "step_up_token": "<opaque-single-use-token>", "expires_at": "2026-06-22T12:05:00Z" }
```

The token is consumed by `POST /reviews/{queryId}/decide`. TTL is `ACCESSFLOW_SECURITY_STEP_UP_TTL` (default `PT5M`).

**Response 401** (`error: STEP_UP_FAILED`): the supplied credential did not verify.

### GET /auth/localization-config

Public endpoint consumed by the login-page language selector so a logged-out user can pick a UI language before signing in. The body is the **union** of every persisted org's `available_languages`, plus the `default_language` from the most-recently-updated row — never per-org details, so a multi-tenant deployment is not forced to disclose which tenants exist. Returns `{ "available_languages": ["en"], "default_language": "en" }` when no admin has saved a `localization_config` row yet (fresh deployment).

**Response 200:**
```json
{
  "available_languages": ["en", "es"],
  "default_language": "en"
}
```

The list is rendered by the `LanguageSwitcher` component in `mode="public"`; selection only changes `i18n.changeLanguage` and the `preferencesStore` (localStorage) — the per-user `users.preferred_language` row is only written after sign-in via `PUT /api/v1/me/localization`.

---

## Datasource Endpoints

| Method | Path | Auth Required | Description |
|--------|------|---------------|-------------|
| `GET` | `/datasources/types` | Any | List supported database types with display metadata for the create wizard |
| `GET` | `/datasources/secret-providers` | ADMIN | List external secret-store providers enabled in this deployment (AF-448) |
| `GET` | `/datasources` | Any | List datasources the current user has access to |
| `POST` | `/datasources` | ADMIN | Create new datasource |
| `GET` | `/datasources/{id}` | Any | Get datasource details |
| `PUT` | `/datasources/{id}` | ADMIN | Update datasource configuration |
| `DELETE` | `/datasources/{id}` | ADMIN | Soft-delete datasource |
| `POST` | `/datasources/{id}/test` | ADMIN | Test connection to customer database |
| `POST` | `/datasources/{id}/test-replica` | ADMIN | Test a read-replica connection using live form values |
| `GET` | `/datasources/{id}/schema` | Any (with access) | Introspect tables and columns from customer DB — non-admins see only what their grant allows (#936) |
| `GET` | `/datasources/{id}/permissions` | ADMIN | List all user permissions for a datasource |
| `POST` | `/datasources/{id}/permissions` | ADMIN | Grant a user permission on a datasource |
| `DELETE` | `/datasources/{id}/permissions/{permId}` | ADMIN | Revoke a permission |
| `GET` | `/datasources/{id}/permissions/groups` | ADMIN | List group-based access grants for a datasource (AF-530) |
| `POST` | `/datasources/{id}/permissions/groups` | ADMIN | Grant a user group access to a datasource |
| `DELETE` | `/datasources/{id}/permissions/groups/{permId}` | ADMIN | Revoke a group grant |
| `GET` | `/datasources/{id}/masking-policies` | ADMIN | List dynamic data masking policies for a datasource |
| `POST` | `/datasources/{id}/masking-policies` | ADMIN | Create a masking policy on a datasource column |
| `PUT` | `/datasources/{id}/masking-policies/{policyId}` | ADMIN | Update a masking policy |
| `DELETE` | `/datasources/{id}/masking-policies/{policyId}` | ADMIN | Delete a masking policy |
| `POST` | `/datasources/{id}/masking-policies/simulate` | ADMIN | Dry-run a draft masking policy against historical traffic (AF-630) |
| `GET` | `/datasources/{id}/row-security-policies` | ADMIN | List row-level security policies for a datasource (AF-380) |
| `POST` | `/datasources/{id}/row-security-policies` | ADMIN | Create a row-security policy on a datasource table |
| `PUT` | `/datasources/{id}/row-security-policies/{policyId}` | ADMIN | Update a row-security policy |
| `DELETE` | `/datasources/{id}/row-security-policies/{policyId}` | ADMIN | Delete a row-security policy |
| `POST` | `/datasources/{id}/row-security-policies/simulate` | ADMIN | Dry-run a draft row-security policy against historical traffic (AF-630) |
| `GET` | `/datasources/{id}/export-policies` | ADMIN | List result-export policies for a datasource (#626) |
| `POST` | `/datasources/{id}/export-policies` | ADMIN | Create a result-export policy |
| `PUT` | `/datasources/{id}/export-policies/{policyId}` | ADMIN | Update a result-export policy |
| `DELETE` | `/datasources/{id}/export-policies/{policyId}` | ADMIN | Delete a result-export policy |
| `GET` | `/datasources/{id}/classification-tags` | ADMIN | List data-classification tags for a datasource (AF-447) |
| `POST` | `/datasources/{id}/classification-tags` | ADMIN | Tag a table/column with one or more data classifications |
| `DELETE` | `/datasources/{id}/classification-tags/{tagId}` | ADMIN | Remove a classification tag (keeps the derived masking policy) |
| `GET` | `/datasources/{id}/classification-tags/derivation-preview` | ADMIN | Preview the masking + review handling implied by a datasource's tags |
| `GET` | `/admin/data-classifications` | ADMIN | List every classification tag in the organization (compliance reporting) |
| `GET` | `/datasources/{id}/discovery/config` | ADMIN | Get the datasource's sensitive-data discovery settings (AF-623) |
| `PUT` | `/datasources/{id}/discovery/config` | ADMIN | Create or update the discovery settings |
| `GET` | `/datasources/{id}/discovery/findings` | ADMIN | Page the discovery-findings worklist (`status` incl. `STALE`, `page`, `size`) |
| `POST` | `/datasources/{id}/discovery/findings/bulk-decision` | ADMIN | Confirm or dismiss a batch of findings (partial success) |
| `POST` | `/datasources/{id}/discovery/scan` | ADMIN | Trigger an immediate discovery scan (202) |
| `GET` | `/datasources/{id}/change-ledger` | `RETENTION_POLICY_MANAGE` | Get the datasource's data change ledger settings (#1656) |
| `PUT` | `/datasources/{id}/change-ledger` | `RETENTION_POLICY_MANAGE` | Replace the change ledger settings; stale `version` → `409` |
| `GET` | `/datasources/{id}/change-ledger/recorded-values` | `RETENTION_POLICY_MANAGE` | Count what the ledger still holds, per table; never the values (#1680) |
| `POST` | `/datasources/{id}/change-ledger/recorded-values/purge` | `RETENTION_POLICY_MANAGE` | Delete recorded values before their retention ends (#1680) |
| `POST` | `/datasources/drivers` | ADMIN | Upload a custom JDBC driver JAR (multipart) |
| `GET` | `/datasources/drivers` | ADMIN | List the organization's uploaded JDBC drivers |
| `GET` | `/datasources/drivers/{id}` | ADMIN | Get details of one uploaded driver |
| `DELETE` | `/datasources/drivers/{id}` | ADMIN | Delete an uploaded driver |
| `GET` | `/datasources/connectors` | ADMIN | List the connector catalog with install status |
| `POST` | `/datasources/connectors/{id}/install` | ADMIN | Download + verify + cache a connector's JDBC driver |

### GET /datasources/types — Response 200

```json
{
  "types": [
    {
      "code": "POSTGRESQL",
      "category": "RELATIONAL",
      "display_name": "PostgreSQL",
      "icon_url": "/db-icons/postgresql.svg",
      "default_port": 5432,
      "default_ssl_mode": "VERIFY_FULL",
      "jdbc_url_template": "jdbc:postgresql://{host}:{port}/{database_name}",
      "driver_status": "READY",
      "bundled": true,
      "source": "bundled",
      "custom_driver_id": null,
      "vendor_name": null,
      "driver_class": null
    },
    {
      "code": "MONGODB",
      "category": "DOCUMENT",
      "display_name": "MongoDB",
      "icon_url": "/db-icons/mongodb.svg",
      "default_port": 27017,
      "default_ssl_mode": "REQUIRE",
      "jdbc_url_template": null,
      "driver_status": "READY",
      "bundled": true,
      "source": "bundled",
      "custom_driver_id": null,
      "vendor_name": "MongoDB, Inc.",
      "driver_class": null
    },
    {
      "code": "ORACLE",
      "display_name": "Oracle Database (uploaded: Acme)",
      "icon_url": "/db-icons/oracle.svg",
      "default_port": 1521,
      "default_ssl_mode": "REQUIRE",
      "jdbc_url_template": "jdbc:oracle:thin:@//{host}:{port}/{database_name}",
      "driver_status": "READY",
      "bundled": false,
      "source": "uploaded",
      "custom_driver_id": "uuid",
      "vendor_name": "Acme",
      "driver_class": "oracle.jdbc.OracleDriver"
    },
    {
      "code": "CUSTOM",
      "display_name": "Acme (custom snowflake.jar)",
      "icon_url": "/db-icons/custom.svg",
      "default_port": 0,
      "default_ssl_mode": "DISABLE",
      "jdbc_url_template": "",
      "driver_status": "READY",
      "bundled": false,
      "source": "uploaded",
      "custom_driver_id": "uuid",
      "vendor_name": "Acme",
      "driver_class": "com.acme.JdbcDriver"
    }
  ]
}
```

`category` is `RELATIONAL` for the SQL family, or one of the NoSQL umbrella values `DOCUMENT`
(MongoDB), `KEY_VALUE`, `WIDE_COLUMN`, `SEARCH`, `GRAPH` (AF-418); the connector marketplace and
the create wizard group types into SQL (`RELATIONAL`) and NoSQL (everything else) sections by it.
For non-`RELATIONAL` types, `jdbc_url_template` is `null` (the engine is native, not JDBC) and
`bundled` is `true` (no driver to install). The same `category` field is present on the
`GET /datasources/connectors` response.

`source` values:

| Value | Meaning |
|-------|---------|
| `bundled` | Entry from the connector catalog mapping to a first-class `DbType` (the five SQL dialects + the native `MONGODB` engine, whose plugin is resolved on demand — AF-414). `custom_driver_id` is `null`. |
| `uploaded` | Admin-uploaded driver for the caller's organization. `custom_driver_id` is the `custom_jdbc_driver.id`; `code` mirrors `target_db_type` (or `CUSTOM` for free-form datasources). |

`driver_status` values:

| Value | Meaning |
|-------|---------|
| `READY` | Driver is cached locally (or already uploaded); first connection has no resolution cost. |
| `AVAILABLE` | Driver is in the registry but not yet cached; will be downloaded on first use. |
| `UNAVAILABLE` | Registry entry exists but the cache directory is unwritable or the resolver is offline without a cache hit. Admin attention needed. |

Bundled supported types: `POSTGRESQL`, `MYSQL`, `MARIADB`, `ORACLE`, `MSSQL`. The pseudo-type `CUSTOM` only surfaces when at least one uploaded driver targets it. See `docs/05-backend.md` → Dynamic JDBC Driver Loading for the resolution mechanism.

### GET /datasources/secret-providers — Response 200

External secret-store providers enabled in this deployment (AF-448), stable order `vault`,
`aws`, `azure`; empty array when none is configured. Requires `PERM_DATASOURCE_MANAGE`. The
datasource forms use it to decide which secret-reference syntax hints to show on the credential
fields.

```json
{
  "providers": ["vault", "aws"]
}
```

When a provider is enabled, the datasource credential fields (`password`,
each `read_replicas[].password`, `api_key`, `private_key_passphrase`) accept an external secret
**reference** instead of a raw value — `vault:<mount>/<path>#<field>`, `aws:<name-or-arn>[#jsonField]`, or
`azure:<secret-name>`. References are stored verbatim (not encrypted) and resolved through the
store at credential-use time. Error responses on the create/update endpoints:
`400 INVALID_SECRET_REFERENCE` (malformed reference; the detail names the provider prefix only,
never the submitted text), `400 SECRET_PROVIDER_DISABLED` (reference
for a provider that is not enabled). Test-connection / schema / execution paths surface
`502 SECRET_RESOLUTION_FAILED` when the external store cannot be reached or the secret/field is
missing.

### GET /datasources — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 100) |
| `sort` | string | `name`, `dbType`, `createdAt` or `id`, e.g. `name,asc` (camelCase property names, not column names); any other property is ignored (see **Sorting** under [General](#general)). When omitted, every caller gets `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. |
| `q` | string | Optional — keeps the datasources whose `name` contains the text (max 100 characters; see **Text filter** under [General](#general), #1476). |

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "organization_id": "uuid",
      "name": "Production PostgreSQL",
      "db_type": "POSTGRESQL",
      "host": "db.company.com",
      "port": 5432,
      "database_name": "app_prod",
      "username": "accessflow_svc",
      "ssl_mode": "VERIFY_FULL",
      "local_datacenter": null,
      "connection_pool_size": 10,
      "max_rows_per_query": 1000,
      "require_review_reads": false,
      "require_review_writes": true,
      "review_plan_id": "uuid",
      "ai_analysis_enabled": true,
      "ai_config_id": "uuid",
      "environment": "PRODUCTION",
      "active": true,
      "created_at": "2026-05-04T10:15:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

Results are scoped to the caller's organization. ADMINs see all datasources in the organization. Non-ADMINs see only datasources they have a row in `datasource_user_permissions` for. The encrypted password is never serialized.

**Connection URLs (#1520).** `jdbc_url_override` and `read_replicas` are returned only to callers holding `DATASOURCE_MANAGE`. Any other caller — a grantee, or a `QUERY_ADMIN` without `DATASOURCE_MANAGE` — gets no `jdbc_url_override` field and an empty `read_replicas` list, on the list and on the single read. For managers, a credential embedded in either URL (a `user:password@` userinfo, Oracle's `user/password@`, or a credential-named parameter such as `password=`, `pwd=`, `secret=`, `token=`, `api_key=`, `private_key_file_pwd=` — see docs/07 for the exact rule) is masked as `<redacted>`; the rest of the URL is returned as stored. See [07-security.md → Credentials in connection URLs](07-security.md#credentials-in-connection-urls-1520).

### POST /datasources — Request Body

```json
{
  "name": "Production PostgreSQL",
  "db_type": "POSTGRESQL",
  "host": "db.company.com",
  "port": 5432,
  "database_name": "app_prod",
  "username": "accessflow_svc",
  "password": "service_account_password",
  "ssl_mode": "VERIFY_FULL",
  "local_datacenter": null,
  "api_key": null,
  "private_key_passphrase": null,
  "connection_pool_size": 10,
  "max_rows_per_query": 1000,
  "review_plan_id": "uuid",
  "ai_analysis_enabled": true,
  "ai_config_id": "uuid",
  "custom_driver_id": null,
  "jdbc_url_override": null,
  "read_replicas": [],
  "result_cache_enabled": false,
  "result_cache_ttl_seconds": null,
  "environment": "PRODUCTION",
  "max_bytes_scanned_per_query": null,
  "bytes_cap_missing_estimate": "REQUIRE_REVIEW"
}
```

`max_bytes_scanned_per_query` (#941) is the optional **bytes-scanned cap** in raw bytes (`@Min(1)`,
`validation.bytes_cap.min`): a query whose pre-flight scan estimate is larger is refused. It is
accepted only for `BIGQUERY`, `SNOWFLAKE` and `DATABRICKS` — the engines whose dry-run reports a
bytes estimate — and any other `db_type` answers **422** `BYTES_SCANNED_CAP_NOT_SUPPORTED` (with
`dbType`). `bytes_cap_missing_estimate` (`REQUIRE_REVIEW` default, or `REJECT`) decides what the
cap does with a query that has no bytes estimate: hold every automatic approval for a person, or
refuse the query. It is stored on every datasource but only matters while a cap applies — see
[05-backend.md → Bytes-scanned cost caps](05-backend.md#bytes-scanned-cost-caps-941). Both are
returned on the datasource object; an unset cap is omitted.

`ai_config_id` binds the AI configuration that analyses this datasource's queries and generates
its text-to-SQL drafts. It is required while `ai_analysis_enabled` or `text_to_sql_enabled` is
true — otherwise **422** `AI_CONFIG_REQUIRED` — and it must name a configuration of the caller's
organization: anything else is **422** `ILLEGAL_AI_CONFIG_BINDING`. That answer is the same for an
id that does not exist and for a configuration of another organization, so it never confirms that
an id exists elsewhere. On `PUT`, omitted or `null` leaves the binding unchanged (and is not
checked), `"clear_ai_config": true` removes it, and a non-null `ai_config_id` wins when both are
sent. A `PUT` that names the configuration already bound is checked like any other. See
[05-backend.md → An AI configuration is used only by its own organization](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization).

`review_plan_id` names the review plan that governs this datasource's queries. It must be a review
plan of the caller's organization: any other id is **404** `REVIEW_PLAN_NOT_FOUND`, on `POST` and
on `PUT` — the answer an API connector and a deployment pipeline give for theirs. It is the same
for an id that does not exist and for a plan of another organization, so it never confirms that an
id exists elsewhere. On `PUT`, omitted or `null` leaves the plan unchanged (and is not checked),
and a `PUT` that names the plan already bound is checked like any other. This endpoint can replace
a datasource's plan but has no field that removes it.

`require_review_reads` and `require_review_writes` are **deprecated and have no effect**: no query
decision reads them. `POST` and `PUT` still accept both and every datasource object still returns the
stored values (defaults `false` and `true`), so older API clients and Terraform providers keep
working; a later release removes them. To make queries wait for a reviewer, use the review plan
(`requires_human_approval`, `auto_approve_reads`) or a routing policy — see
[Requests on a datasource with no review plan](05-backend.md#requests-on-a-datasource-with-no-review-plan-1517)
for a datasource without a plan. API connectors have fields of the same name that **do** apply.

`environment` (#861, epic #860) is optional: one of `DEVELOPMENT` / `TEST` / `STAGING` /
`PRODUCTION`, or omitted. It selects which SQL review ruleset the datasource's queries are
evaluated against — the ruleset bound to that environment, else the organization-wide default. An
unset environment is a legitimate state (it resolves straight to the default) and, like every other
null field, is **omitted** from responses rather than serialised as `null`.

`local_datacenter` is the Cassandra/ScyllaDB driver's load-balancing datacenter (the `withLocalDatacenter(...)` value). It is **required when `db_type` is `CASSANDRA` or `SCYLLADB`** and is null/unused for every other dialect.

`api_key` (≤ 4096, AES-256-GCM encrypted, never returned) is the search-engine alternative to basic auth: for `db_type` `ELASTICSEARCH` / `OPENSEARCH` the request must carry **either** `username` + `password` **or** `api_key` (sent to the cluster as `Authorization: ApiKey`); supplying it is rejected for every other dialect. For these search datasources `database_name` is optional (it only scopes introspection — the index is named in the query). On update, sending a blank `api_key` clears it (reverting to basic auth). Null/unused for every non-search dialect.

`private_key_passphrase` (#632, ≤ 1024, AES-256-GCM encrypted, never returned) is the passphrase for a **passphrase-protected** PKCS#8 private key supplied in `password` (a PEM starting `-----BEGIN ENCRYPTED PRIVATE KEY-----`). It is accepted only when `db_type` is `SNOWFLAKE` and rejected for every other dialect; leave it null for a password credential or an unencrypted PEM. On update, sending a blank value clears it. Snowflake's own documentation generates an encrypted key (`openssl pkcs8 -topk8 -v2 des3 ...`), so this is the common case for a first-time key-pair setup.

`read_replicas` (AF-457, ≤ 5 items) lists the datasource's read-replica endpoints as `{ "id": "uuid|null", "jdbc_url": "...", "username": "...", "password": "..." }` objects. SELECT queries load-balance round-robin across the healthy endpoints while INSERT/UPDATE/DELETE/DDL always hit the primary; each replica reuses the primary's JDBC driver class — it must be the same engine. `username` / `password` are optional per endpoint; when omitted, the primary's credentials are reused. Passwords are AES-256-GCM encrypted with the same `ENCRYPTION_KEY` as the primary password and never returned (responses carry only `id`, `jdbc_url`, `username` per endpoint).

`result_cache_enabled` / `result_cache_ttl_seconds` (AF-457) opt this datasource into SELECT result caching; the TTL must be 1–86400 seconds and `null` falls back to the deployment default. See [05-backend.md → SELECT result caching](./05-backend.md#select-result-caching).

> **Breaking change (2.2.0, AF-457):** the flat `read_replica_jdbc_url` / `read_replica_username` / `read_replica_password` fields were removed from datasource create/update payloads and responses in favour of the `read_replicas` array. Migration `V115` auto-converts any existing single-replica configuration.

For datasources backed by an uploaded driver, set `custom_driver_id` to the
`custom_jdbc_driver.id`. For fully dynamic datasources, set `db_type=CUSTOM`,
`custom_driver_id`, and `jdbc_url_override` (and omit `host` / `port` / `database_name`):

```json
{
  "name": "Snowflake Prod",
  "db_type": "CUSTOM",
  "username": "ACCESSFLOW_SVC",
  "password": "service_account_password",
  "ssl_mode": "DISABLE",
  "custom_driver_id": "uuid",
  "jdbc_url_override": "jdbc:snowflake://acme.snowflakecomputing.com/?db=PROD&schema=PUBLIC"
}
```

Validation rules enforced by the service layer:
- `db_type=CUSTOM` requires non-null `custom_driver_id` and non-blank `jdbc_url_override`, and forbids `host`/`port`/`database_name`.
- Bundled `db_type`s require `host`/`port`/`database_name` and reject `jdbc_url_override`.
- A referenced `custom_driver_id` must belong to the caller's organization, and its `target_db_type` must be either `CUSTOM` or match the datasource's `db_type`.

The password is AES-256-GCM encrypted server-side using the `ENCRYPTION_KEY` env var before persistence.

**Response 201:** Single datasource object (same shape as a `content[]` element above, plus `custom_driver_id` and `jdbc_url_override` fields). The `Location` header points to `/api/v1/datasources/{id}`.

**Response 400:** Validation error (missing required field, port out of range, malformed JDBC URL, etc.). `error: VALIDATION_ERROR`.
**Response 403:** Caller is not an ADMIN. `error: FORBIDDEN`.
**Response 404:** `custom_driver_id` is not a custom driver of the caller's organization. `error: CUSTOM_DRIVER_NOT_FOUND`.
**Response 404:** `review_plan_id` is not a review plan of the caller's organization — unknown, or another organization's; the response does not say which. `error: REVIEW_PLAN_NOT_FOUND`. `PUT /datasources/{id}` answers the same.
**Response 409:** A datasource with this name already exists in the caller's organization. `error: DATASOURCE_NAME_ALREADY_EXISTS`.
**Response 422:** JDBC driver for `db_type` could not be resolved (download failure, checksum mismatch, or offline-mode cache miss). The `detail` field contains the resolver error. `error: DATASOURCE_DRIVER_UNAVAILABLE`.
**Response 422:** `ai_analysis_enabled` or `text_to_sql_enabled` is true and no `ai_config_id` is bound. `error: AI_CONFIG_REQUIRED`.
**Response 422:** `ai_config_id` is not an AI configuration of the caller's organization — unknown, or another organization's; the response does not say which. `error: ILLEGAL_AI_CONFIG_BINDING`. `PUT /datasources/{id}` answers the same two.
**Response 422:** `jdbc_url_override` or a `read_replicas[].jdbc_url` carries a credential (#1520). `error: DATASOURCE_URL_CONTAINS_CREDENTIALS`, with `field` naming the offending field (`jdbc_url_override`, `read_replicas[1].jdbc_url`) — the value is never echoed. Put the password in `password` (or the replica's `password`) instead. `PUT /datasources/{id}` answers the same, except that sending back the masked value a read returned (`…password=<redacted>`, matched to the stored URL — for a replica, by its `id`) keeps the stored URL unchanged, so a settings form or API client that echoes a read does not fail on a row written before the release that added this check.

### GET /datasources/{id} — Response 200

Single datasource object — same shape as a `content[]` element above. Returns `404 DATASOURCE_NOT_FOUND` if the datasource does not exist, belongs to a different organization, or — for non-ADMIN callers — if the caller has no permission row for it.

### PUT /datasources/{id} — Request Body

All fields optional. Omitted fields are left unchanged. Providing `password` triggers re-encryption with a fresh IV.

```json
{
  "name": "Production PostgreSQL (renamed)",
  "host": "new-db.company.com",
  "port": 5432,
  "password": "new-service-account-password",
  "local_datacenter": null,
  "connection_pool_size": 25,
  "read_replicas": [
    { "id": "existing-endpoint-uuid", "jdbc_url": "jdbc:postgresql://replica-a.company.com:5432/app_prod", "username": "ro_svc" },
    { "jdbc_url": "jdbc:postgresql://replica-b.company.com:5432/app_prod", "username": "ro_svc", "password": "replica-secret" }
  ],
  "result_cache_enabled": true,
  "result_cache_ttl_seconds": 120,
  "environment": "STAGING",
  "clear_environment": false,
  "max_bytes_scanned_per_query": 1000000000000,
  "clear_max_bytes_scanned_per_query": false,
  "bytes_cap_missing_estimate": "REJECT",
  "active": true
}
```

`max_bytes_scanned_per_query` (#941) follows the same shape: omitted or `null` leaves the cap
unchanged, `"clear_max_bytes_scanned_per_query": true` removes it, and a value wins when both are
sent. Setting a cap on an engine without a bytes estimate is **422** `BYTES_SCANNED_CAP_NOT_SUPPORTED`.

`environment` follows the `clear_ai_config` shape (#861): omitted or `null` leaves it unchanged,
`"clear_environment": true` unsets it, and a non-null `environment` wins when both are sent.

`read_replicas` is a **full-list replacement merged by endpoint id**: omitting the field keeps the current endpoints, an empty array deletes them all, and a non-empty array replaces the list — items whose `id` matches a stored endpoint update it (a `null`/omitted `password` keeps the stored secret while the endpoint's `jdbc_url` is unchanged, an empty string clears it back to the primary-credential fallback, a non-blank value re-encrypts with a fresh IV), items without an `id` create new endpoints, and stored endpoints absent from the array are removed.

**Response 200:** Updated datasource object.
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 404:** `review_plan_id` names a review plan the caller's organization does not have. `error: REVIEW_PLAN_NOT_FOUND`.
**Response 409:** Renaming would conflict with another datasource in the same organization. `error: DATASOURCE_NAME_ALREADY_EXISTS`.
**Response 422:** A bytes-scanned cap on an engine without a bytes estimate. `error: BYTES_SCANNED_CAP_NOT_SUPPORTED`, with `dbType`.
**Response 422:** The update would leave AI analysis or text-to-SQL on without a bound `ai_config_id` (`error: AI_CONFIG_REQUIRED`), or names an `ai_config_id` the caller's organization does not have (`error: ILLEGAL_AI_CONFIG_BINDING`).
**Response 422:** The update would send a stored secret somewhere it has not been sent before, without that secret in the same request. `error: DATASOURCE_SECRET_REQUIRED`, with `field` naming what to supply — never a value:
- `password` — `host`, `port`, `database_name` or `jdbc_url_override` changed. Send `password` again.
- `api_key` — the same change on a datasource that stores an API key. Send `api_key` again, or an empty string to clear it.
- `read_replicas[n].password` — endpoint `n` (zero-based, in the submitted list) changed its `jdbc_url` and has a stored password of its own: send that password. Or the endpoint has no password of its own and would use the datasource password at a URL that has not used it before (a new endpoint, a moved one, or one whose own password is being cleared): send the datasource `password`, or give the endpoint its own.

A value sent back unchanged is not a change. See [07-security.md](07-security.md) → "The same rule for other write-only secrets".

### DELETE /datasources/{id}

Soft-deactivates the datasource (`is_active=false`). The row is retained for audit log foreign-key integrity. Restore by `PUT` with `{"active": true}`.

**Response 204:** No content.
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.

### POST /datasources/{id}/test

Opens a transient JDBC connection to the customer database (no Hikari pool), executes `SELECT 1`, and closes the connection. Login timeout is 5 seconds.

> The first call against a newly added `db_type` may take longer because the JDBC driver is resolved on demand (see `docs/05-backend.md` → Dynamic JDBC Driver Loading). The 5-second login timeout does **not** include driver download time. Driver-resolution failures surface as HTTP 422 `DATASOURCE_DRIVER_UNAVAILABLE`.

**Response 200:**
```json
{ "ok": true, "latency_ms": 42, "message": "ok" }
```

**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** Connection failed. `error: DATASOURCE_CONNECTION_TEST_FAILED`, plus a `reason` naming the classified cause:

| `reason` | Meaning |
|---|---|
| `SSL` | The TLS handshake failed, or the server and the configured `ssl_mode` disagree |
| `AUTHENTICATION` | The server refused the credentials |
| `HOST_NOT_FOUND` | The host name did not resolve |
| `HOST_UNREACHABLE` | The host name resolved as far as AccessFlow can tell, but no usable connection could be opened to it |
| `TIMEOUT` | The server did not answer within the login timeout |
| `DATABASE_NOT_FOUND` | The server answered but has no database of that name |
| `UNKNOWN` | None of the above could be established |

An engine plugin hands over only its driver's message, so AccessFlow works the reason out from the wording. Many drivers report a mistyped host name as a refused connection, a timeout or an unexplained error, so in those three cases AccessFlow also looks the configured host up once in DNS. It does not do so for Couchbase, Oracle, an uploaded driver with its own URL format, or a URL that names a host list or an SRV record. For Elasticsearch and OpenSearch a closed port and a TLS failure both stay `UNKNOWN`: the plugin reports them with the same text.

`detail` is a localized sentence for that reason. For `UNKNOWN` it says that the cause could not be determined and points to the server log and the trace id. The driver's own error text is **never** returned — it names hosts, users and server versions — and is written to the server log at `WARN` instead.

```json
{ "status": 422, "error": "DATASOURCE_CONNECTION_TEST_FAILED", "reason": "SSL",
  "detail": "The server rejected the SSL settings. Try a different SSL mode, or check the server's certificate." }
```

### POST /datasources/{id}/test-replica

Opens a transient JDBC connection to a candidate read-replica using the values supplied in the request body — useful for iterating on replica configuration before saving. The datasource id resolves the driver class (same engine as the primary). The connection is one-shot and never persisted. Login timeout matches `/test` (5 seconds).

**Request Body:**

```json
{
  "jdbc_url": "jdbc:postgresql://replica.company.com:5432/app_prod",
  "username": "ro_svc",
  "password": "replica-secret",
  "replica_id": "existing-endpoint-uuid"
}
```

`password` is optional — when omitted, the test reuses the persisted password of the endpoint named by the optional `replica_id` (lets an admin retest a saved endpoint, or try another username, without re-typing the secret). The persisted password is sent **only to that endpoint's stored URL**: when `jdbc_url` is anything else (after the masked-form substitution below; surrounding whitespace aside, the whole URL is compared, since a parameter can redirect a connection as well as the host can), the call returns 422 `DATASOURCE_REPLICA_PASSWORD_REQUIRED` and no connection is attempted — send `password` to test a changed URL. If the body has no password and `replica_id` names no endpoint with a stored password, the call returns 422 `DATASOURCE_CONNECTION_TEST_FAILED` with `reason: UNKNOWN`; no connection is attempted.

Because reads return a saved replica URL with any embedded credential masked (#1520), a `jdbc_url` equal to that masked form of the endpoint named by `replica_id` is replaced by the stored URL before connecting — the settings page sends what it displays, so a row written before the credential check can still be tested. Any other `jdbc_url` is used as sent; this endpoint persists nothing, so it does not refuse a URL that carries a credential (saving one is refused by `POST` / `PUT /datasources`).

**Response 200:**
```json
{ "ok": true, "latency_ms": 38, "message": "ok" }
```

**Response 400:** Request body validation failed (blank `jdbc_url`, malformed URL, missing username/password fallback). `error: VALIDATION_ERROR` or `DATASOURCE_CONNECTION_TEST_FAILED`.
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** Replica connection failed. `error: DATASOURCE_CONNECTION_TEST_FAILED` with the same `reason` and `detail` contract as `POST /datasources/{id}/test`. Or `error: DATASOURCE_REPLICA_PASSWORD_REQUIRED` — the URL is not the endpoint's stored one and no password was sent.

### GET /datasources/{id}/schema — Response

Introspects tables and columns from the customer database via JDBC `DatabaseMetaData`. System schemas (`pg_catalog`, `information_schema`, `pg_toast`, `mysql`, `performance_schema`, `sys`) are filtered out. ADMINs may introspect any datasource in their organization and see every table. Non-ADMINs require an effective permission (direct or group grant; none → `404 DATASOURCE_NOT_FOUND`), and the response is scoped to it (#936): only tables their `allowed_schemas` / `allowed_tables` cover are returned (a table is shown when its `schema.table` name — or a catalog-qualified `catalog.schema.table` ending in it — is listed, when its schema is listed, or when its bare name is listed **and no other schema has a table of that name**; the qualified rules are the query gate's own matcher, and the ambiguous bare case fails closed because the view cannot know which table the database resolves an unqualified name to — qualify the entry. Both lists empty means no restriction), tables and schemas on the grant's `denied_tables` / `denied_schemas` (#939) are hidden whatever the allow-list says (a denied schema is never listed, even when allow-listed), schemas left with no visible table are dropped unless the schema itself is allow-listed, columns on the grant's `denied_columns` are omitted, and a foreign key is omitted when it starts from a denied column, points at a denied column, or references a table the caller cannot see (foreign-key targets are reported by bare name, so one whose name is shared with a hidden table is omitted too). The same scoping applies wherever this user-facing introspection feeds another surface — editor autocomplete, the table preview, the AI analyze-preview and text-to-SQL schema context, and the MCP `get_datasource_schema` / `validate_sql` tools. System paths (async AI analysis at submission, discovery scans, schema drift and promotion snapshots, query snapshots, query-replay compatibility) introspect unfiltered, and the JIT request form keeps its own name-only, unfiltered endpoint (`GET /access-requests/datasources/{id}/schema`). The matcher follows relational qualification; for engine plugins with their own naming (Couchbase `bucket.scope.collection` grants, Elasticsearch index patterns) the view can hide objects the engine's gate allows — admins see everything, and the query gate is unchanged.

```json
{
  "schemas": [
    {
      "name": "public",
      "tables": [
        {
          "name": "users",
          "columns": [
            { "name": "id", "type": "uuid", "nullable": false, "primary_key": true },
            { "name": "email", "type": "varchar", "nullable": false, "primary_key": false }
          ],
          "foreign_keys": []
        },
        {
          "name": "orders",
          "columns": [
            { "name": "id", "type": "uuid", "nullable": false, "primary_key": true },
            { "name": "user_id", "type": "uuid", "nullable": false, "primary_key": false }
          ],
          "foreign_keys": [
            { "from_column": "user_id", "to_table": "users", "to_column": "id" }
          ]
        }
      ]
    }
  ]
}
```

The `foreign_keys` array is always present on each table (possibly empty). Each entry describes one referencing column pair — multi-column FKs are represented as one entry per column. References to tables in system schemas (`pg_catalog`, `information_schema`, `mysql`, …) are filtered out. Custom JDBC drivers that don't implement `DatabaseMetaData.getImportedKeys` return `[]` (logged at WARN).

**Response 404:** Datasource does not exist in the caller's organization, or — for non-ADMIN callers — caller has no permission row. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** Schema introspection failed (e.g. customer database unreachable). `error: DATASOURCE_CONNECTION_TEST_FAILED`, with the same `reason` and `detail` contract as `POST /datasources/{id}/test`.

### GET /datasources/{id}/sample-rows — Response 200

Returns a bounded sample of rows for a single table/collection (AF-443), executed through the **same governance path** as a normal query: row-level-security predicates are injected and the post-fetch `ColumnMasker` is applied, so masked columns carry the masked value (e.g. `"***"`) and **never** a raw one. The row cap and statement timeout reuse the proxy execution knobs (`ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS` / `ACCESSFLOW_PROXY_EXECUTION_STATEMENT_TIMEOUT`). No `query_request` is created. Works for every engine — relational datasources run a generated `SELECT * FROM <table>`; engine-managed (NoSQL) datasources run the engine's native "read all" through its `sampleTable` SPI method.

**Query parameters:**

| Param | Required | Description |
|-------|----------|-------------|
| `table` | yes | Table / collection / index / node-label / key-prefix name, validated against introspection (an allow-list). |
| `schema` | no | Schema / namespace qualifier. Omit for engines without a schema concept. |
| `limit` | no | Requested row count, `1`–`200` (default `50`); further clamped by the caller's effective `row_limit_override` (#933), the datasource cap, and the configured proxy row cap. |

```
GET /api/v1/datasources/{id}/sample-rows?schema=public&table=users&limit=50
```

```json
{
  "columns": [
    { "name": "id", "type": "uuid", "restricted": false },
    { "name": "email", "type": "varchar", "restricted": true }
  ],
  "rows": [
    ["7c9e…", "***"],
    ["a1b2…", "***"]
  ],
  "row_count": 2,
  "truncated": false,
  "truncated_reason": null,
  "duration_ms": 14
}
```

`restricted: true` flags a column the backend masked (via a masking policy or `restricted_columns`); its cell values are the masked output only. `truncated` is `true` when the sample hit the row cap or the result byte cap (#49); `truncated_reason` says which (`"ROW_LIMIT"` | `"BYTE_LIMIT"` | `"DATA_BUDGET"` — the caller's remaining data-budget allowance, #942 — `null` when not truncated). A preview spends the caller's data budget like a query: it is capped to the remaining rows and bytes and recorded as usage.

ADMINs may sample any datasource in their organization; non-ADMINs need a permission row with `can_read` and the target within their `allowed_schemas` / `allowed_tables` and outside their `denied_schemas` / `denied_tables` (#939).

**Response 400:** `limit` is out of the `1`–`200` range. `error: VALIDATION_ERROR`.
**Response 404:** Datasource not accessible, or the table is absent from the introspected schema / outside the caller's allow-list / on their table or schema deny-list. `error: DATASOURCE_NOT_FOUND` or `TABLE_NOT_FOUND`.
**Response 409:** A data budget that applies to the caller on this datasource is used up (#942), whatever its breach action — a preview has no review to fall back on. `error: DATA_BUDGET_EXHAUSTED`, with `budgetId`, `maxRows`, `maxBytes` (a limit the budget does not set is `null`) and `windowMinutes`; `detail` names the budget.
**Response 422:** Sampling failed (e.g. customer database unreachable). `error: DATASOURCE_CONNECTION_TEST_FAILED`. When reading the schema failed, `reason` and `detail` follow `POST /datasources/{id}/test`.

### GET /datasources/{id}/permissions — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "user_id": "uuid",
      "user_email": "alice@company.com",
      "user_display_name": "Alice",
      "can_read": true,
      "can_write": false,
      "can_ddl": false,
      "row_limit_override": null,
      "bytes_scanned_limit_override": null,
      "allowed_schemas": ["public"],
      "allowed_tables": null,
      "restricted_columns": ["public.users.ssn"],
      "denied_columns": ["public.users.password_hash"],
      "denied_schemas": null,
      "denied_tables": ["public.salary"],
      "denied_shapes": ["JOIN", "SUBQUERY"],
      "expires_at": null,
      "created_by": "uuid",
      "created_at": "2026-05-04T10:15:00Z"
    }
  ]
}
```

`restricted_columns` is a list of fully-qualified `schema.table.column` strings (case-insensitive). Values for these columns are masked with `"***"` in SELECT result rows, and the AI analyzer is told that the SQL touches restricted columns (informational — never auto-rejects). Null or empty means no column restrictions.

`denied_columns` (#935) is a list of `table.column` or `schema.table.column` strings, returned normalised (unquoted, lowercase). A query that references one — in the select list, `WHERE`, `JOIN`, `GROUP BY`, `HAVING`, `ORDER BY`, a subquery, an `UPDATE … SET` target or an `INSERT` column list, or through `*` / `t.*` / a column-list-less `INSERT` on the entry's table — is rejected **before** it is persisted. `POST /queries` (403 [`DATASOURCE_ACCESS_DENIED`](#permission-refusal-403-datasource_access_denied)), `POST /queries/dry-run` and `GET /datasources/{id}/sample-rows` (both 403 `FORBIDDEN`) answer with a localized `detail` naming the denied entries. Break-glass answers `error: "BREAK_GLASS_NOT_PERMITTED"`, and a request-group submit answers `error: "REQUEST_GROUP_PERMISSION_DENIED"`. The table preview is refused whenever its table has a denied column, since it reads every column. A request-group `QUERY` member whose statement is neither a data query nor DDL (`MERGE`, `CALL`, …) has no analysed column references, so it is refused whenever `denied_columns` is non-empty. Deny beats mask for a column in both lists. Null or empty means nothing is denied.

`denied_schemas` and `denied_tables` (#939) are table/schema deny-lists, returned normalised (unquoted, lowercase), `null` when unset. A denial **always beats** the allow-list and is evaluated after it, so `allowed_schemas: ["crm"]` + `denied_tables: ["crm.salary"]` permits `crm.customer` (and any `crm` table created later) while refusing `crm.salary`. Denials also apply with no allow-list at all. Matching fails closed, because the gate cannot know where the database resolves a name: a `denied_tables` entry matches when either name is a dot-aligned suffix of the other (bare `salary` denies `salary` in every schema; `crm.salary` denies `crm.salary`, `db.crm.salary` and an unqualified `salary`), and a `denied_schemas` entry matches any reference carrying it as a non-final segment **and every unqualified reference** — while any schema is denied, the grantee must schema-qualify table names. A `schema.*` entry in `denied_tables` denies the whole schema. Names are compared segment by segment from the right; an empty segment (SQL Server `db..salary`) matches anything, an Oracle `@dblink` suffix is ignored, and a pattern reference (`*` / `?`, e.g. an Elasticsearch index pattern `sal*`) is denied by any entry. Deny-lists apply to every engine; on engines whose names carry no schema (MongoDB, DynamoDB, Redis) any `denied_schemas` entry refuses every query, so use `denied_tables` there. A JIT approval that replaces the user's expiring direct row carries that row's denials onto the new grant. A query that reaches a denied table is rejected **before** it is persisted: `POST /queries` answers 403 [`DATASOURCE_ACCESS_DENIED`](#permission-refusal-403-datasource_access_denied) and `POST /queries/dry-run` 403 `FORBIDDEN`, both with `error.permission.table_denied` ("Query references one or more tables the user is denied on this datasource: …"), break-glass answers `BREAK_GLASS_NOT_PERMITTED`, and a request-group submit answers `REQUEST_GROUP_PERMISSION_DENIED`. A denied table is hidden from `GET /datasources/{id}/schema` (a denied schema disappears entirely) and answers 404 from `GET /datasources/{id}/sample-rows`, exactly like one outside the allow-list.

`denied_shapes` (#940) is a query-shape deny-list — `QueryShape` names returned in declaration order, `null` when unset: `JOIN`, `UNION` (every set operation — `UNION`, `INTERSECT`, `EXCEPT`, `MINUS`), `SUBQUERY`, `CTE`, `GROUP_BY`, `HAVING`, `AGGREGATE` and `WINDOW_FUNCTION`. The shape is read from the JSqlParser AST **anywhere** in the statement — a join inside a subquery or a CTE body counts, and a `BEGIN … COMMIT` batch carries the union of its statements' shapes. `AGGREGATE` is the built-in aggregate set of the in-process engines, matched by name (`COUNT`, `COUNT_BIG`, `SUM`, `AVG`, `MIN`, `MAX`, `STRING_AGG`, `ARRAY_AGG`, `GROUP_CONCAT`, `LISTAGG`, `XMLAGG`, `COLLECT`, `JSON_AGG` / `JSONB_AGG` / `JSON_OBJECT_AGG`, `JSON_ARRAYAGG` / `JSON_OBJECTAGG`, the `STDDEV*` / `STD` / `STDEV*` / `VAR*` family, `CORR`, `COVAR_*`, `REGR_*`, `BOOL_AND` / `BOOL_OR` / `EVERY`, `BIT_*`, `CHECKSUM_AGG`, `APPROX_COUNT_DISTINCT`, `ANY_VALUE`, `MEDIAN`, `MODE`, `PERCENTILE_*`), plus any ordered-set (`WITHIN GROUP`) or `FILTER`ed call; a user-defined aggregate is not detected, and the list is best-effort — an engine's rarer built-in can be missing. A parenthesised select that is the statement's own query — a set-operation branch, a CTE body, the rows of `INSERT … SELECT` / `CREATE TABLE … AS SELECT` — is not a `SUBQUERY`; any other select is, including one passed as a function argument (`ARRAY(SELECT …)`). A parenthesised join (`FROM (a JOIN b ON …)`) and every `MERGE` count as `JOIN`, and `OTHER`-type statements (a request-group member may be one) are checked like the rest. The check **fails closed**: a statement whose shape could not be analysed has every denied shape. A query with a denied shape is rejected **before** it is persisted: `POST /queries` answers 403 [`DATASOURCE_ACCESS_DENIED`](#permission-refusal-403-datasource_access_denied) and `POST /queries/dry-run` 403 `FORBIDDEN`, both with `error.permission.shape_denied` ("Query has one or more shapes the user is denied on this datasource: …"), break-glass answers `BREAK_GLASS_NOT_PERMITTED`, and a request-group submit answers `REQUEST_GROUP_PERMISSION_DENIED`. No `denied_shapes` means behaviour is unchanged. To escalate a shape rather than refuse it, use the `query_shape` routing condition instead.

### POST /datasources/{id}/permissions — Request Body

```json
{
  "user_id": "uuid",
  "can_read": true,
  "can_write": false,
  "can_ddl": false,
  "can_break_glass": false,
  "row_limit_override": 1000,
  "bytes_scanned_limit_override": null,
  "allowed_schemas": ["public"],
  "allowed_tables": ["users", "orders"],
  "restricted_columns": ["public.users.ssn", "public.users.email"],
  "denied_columns": ["public.users.password_hash"],
  "denied_schemas": ["audit"],
  "denied_tables": ["public.salary"],
  "denied_shapes": ["JOIN"],
  "expires_at": "2026-12-31T23:59:59Z"
}
```

`restricted_columns` is optional. Each entry must be non-blank. `denied_columns` (#935) is optional,
at most 200 entries, each `table.column` or `schema.table.column` with no blank part (400 otherwise).
It is supported only on the in-process relational engines (PostgreSQL, MySQL, MariaDB, Oracle,
SQL Server, `CUSTOM`). `denied_schemas` (#939) is optional, at most 50 non-blank entries,
each a single schema name with no dots and no `*` / `?` (`analytics.hr` is refused).
`denied_tables` is optional, at most 200 non-blank entries, each `table`, `schema.table` (any depth)
or `schema.*` (the whole schema), with no empty segment and no other wildcard. A violation is
400 `VALIDATION_ERROR` (`validation.denied_schemas.item_invalid` / `validation.denied_tables.item_invalid`,
or the blank / too-many keys); the service re-checks the entry shape and raises
`IllegalDatasourcePermissionException` (422 `ILLEGAL_DATASOURCE_PERMISSION`) for callers that bypass
the web layer. Both are stored normalised with duplicates dropped, and both are
recorded in the `PERMISSION_GRANTED` / `PERMISSION_GROUP_GRANTED` audit metadata when non-empty.
`denied_shapes` (#940) is optional, at most 8 non-null `QueryShape` names; an unknown name is 400
`VALIDATION_ERROR` (`error.datasource_body_unreadable` — every `/datasources` endpoint answers an
unreadable body, such as an unknown `db_type`, with this 400 rather than a 500), too many is 400 (`validation.denied_shapes.too_many`).
It is stored in declaration order with duplicates dropped, recorded in the grant audit metadata when
non-empty, and supported only on the in-process relational engines. `can_break_glass` (AF-385, optional,
default `false`) grants the emergency break-glass submission mode on this datasource — time-boxed via
`expires_at`. The flag is returned on the permission object alongside `can_read`/`can_write`/`can_ddl`.
`bytes_scanned_limit_override` (#941, optional, `@Min(1)`) is a bytes-scanned cap in raw bytes for
this grantee: the smaller of it and the datasource's `max_bytes_scanned_per_query` applies, and
across a user's direct and group grants the smallest wins. It is accepted only on BigQuery,
Snowflake and Databricks datasources (422 `BYTES_SCANNED_CAP_NOT_SUPPORTED` otherwise).
`row_limit_override` (optional, `@Min(1)`; omit or `null` for no override) is re-checked by the
service for callers that bypass the web layer (400 `INVALID_ROW_LIMIT_OVERRIDE`) and by a database
`CHECK` constraint (#1085).

**Response 201:** Permission object. `Location` header points to `/api/v1/datasources/{id}/permissions/{permId}`.
**Response 400:** `row_limit_override` below 1. `error: VALIDATION_ERROR` from the web layer, or `INVALID_ROW_LIMIT_OVERRIDE` from the service (#1085).
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 409:** A permission row already exists for `(user_id, datasource_id)`. `error: DATASOURCE_PERMISSION_ALREADY_EXISTS`.
**Response 422:** Target user does not exist or does not belong to the caller's organization. `error: ILLEGAL_DATASOURCE_PERMISSION`.
**Response 422:** `denied_columns` is non-empty on an engine-managed datasource (every engine plugin, warehouses included). `error: DENIED_COLUMNS_NOT_SUPPORTED`, with `dbType`.
**Response 422:** `denied_shapes` is non-empty on an engine-managed datasource. `error: DENIED_SHAPES_NOT_SUPPORTED`, with `dbType`.
**Response 422:** `bytes_scanned_limit_override` on an engine without a bytes estimate. `error: BYTES_SCANNED_CAP_NOT_SUPPORTED`, with `dbType`.

### DELETE /datasources/{id}/permissions/{permId}

**Response 204:** No content.
**Response 404:** Permission does not exist or belongs to a different datasource. `error: DATASOURCE_PERMISSION_NOT_FOUND`.

### GET /datasources/{id}/permissions/groups — Response 200

Group-based access grants (AF-530). A grant to a **user group** is inherited by every member; a user's
**effective** access is the most-permissive union of their direct grant and every unexpired group grant
for a group they belong to (flags OR-ed; allow-lists unioned; `restricted_columns` intersected so a
column is masked only when every contributing grant masks it; `denied_schemas` / `denied_tables` (#939),
`denied_columns` (#1099) and `denied_shapes` (#940) **unioned**, so a group grant's denial binds every member and no permissive
grant can lift a denial from another). Same shape as the per-user list, keyed on
the group instead of a user:

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "group_id": "uuid",
      "group_name": "Analysts",
      "member_count": 12,
      "can_read": true,
      "can_write": false,
      "can_ddl": false,
      "can_break_glass": false,
      "row_limit_override": null,
      "bytes_scanned_limit_override": null,
      "allowed_schemas": ["public"],
      "allowed_tables": null,
      "restricted_columns": ["public.users.ssn"],
      "denied_columns": [],
      "denied_schemas": null,
      "denied_tables": null,
      "denied_shapes": null,
      "expires_at": null,
      "created_by": "uuid",
      "created_at": "2026-05-04T10:15:00Z"
    }
  ]
}
```

### POST /datasources/{id}/permissions/groups — Request Body

Same body as the per-user grant with `group_id` in place of `user_id`:

```json
{
  "group_id": "uuid",
  "can_read": true,
  "can_write": false,
  "can_ddl": false,
  "can_break_glass": false,
  "row_limit_override": 1000,
  "bytes_scanned_limit_override": 500000000000,
  "allowed_schemas": ["public"],
  "allowed_tables": ["users", "orders"],
  "restricted_columns": ["public.users.ssn"],
  "denied_columns": ["public.users.password_hash"],
  "denied_schemas": ["audit"],
  "denied_tables": ["public.salary"],
  "denied_shapes": ["JOIN"],
  "expires_at": "2026-12-31T23:59:59Z"
}
```

**Response 201:** Group permission object. `Location` header points to `/api/v1/datasources/{id}/permissions/groups/{permId}`.
**Response 400:** `row_limit_override` below 1. `error: VALIDATION_ERROR` from the web layer, or `INVALID_ROW_LIMIT_OVERRIDE` from the service (#1085).
**Response 404:** Datasource or group does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND` / `USER_GROUP_NOT_FOUND`.
**Response 409:** A permission row already exists for `(group_id, datasource_id)`. `error: DATASOURCE_GROUP_PERMISSION_ALREADY_EXISTS`.
**Response 422:** `denied_columns` on an engine-managed datasource. `error: DENIED_COLUMNS_NOT_SUPPORTED`.
**Response 422:** `denied_shapes` on an engine-managed datasource. `error: DENIED_SHAPES_NOT_SUPPORTED`.
**Response 422:** `bytes_scanned_limit_override` on an engine without a bytes estimate. `error: BYTES_SCANNED_CAP_NOT_SUPPORTED`.

### DELETE /datasources/{id}/permissions/groups/{permId}

**Response 204:** No content.
**Response 404:** Group permission does not exist or belongs to a different datasource. `error: DATASOURCE_PERMISSION_NOT_FOUND`.

---

### Masking policies (AF-381)

Admin-only, organization-scoped per-column dynamic data masking. A policy renders a column's value via
a **strategy** for query submitters who are *not* revealed by it; a submitter whose role, group, or
user id is listed in `reveal_to_*` sees the unmasked value. Masking is applied at result-read time in
the proxy, before serialization and before the result snapshot is stored — unmasked values never
persist. Applied policy ids are recorded in the `QUERY_EXECUTED` audit metadata
(`applied_masking_policy_ids`); unmasked values are never logged.

#### POST /datasources/{id}/masking-policies — Request Body

```json
{
  "column_ref": "public.users.email",
  "strategy": "PARTIAL",
  "strategy_params": { "visible_suffix": "4" },
  "reveal_to_roles": ["ADMIN"],
  "reveal_to_group_ids": ["uuid"],
  "reveal_to_user_ids": ["uuid"],
  "enabled": true
}
```

`column_ref` is required (non-blank, ≤ 512 chars) and matched against result columns with the same
`schema.table.column` → `table.column` → bare-column precedence as `restricted_columns`. `strategy` is
required: one of `FULL` (→ `***`), `PARTIAL` (keep last N via `strategy_params.visible_suffix`, default
4), `HASH` (stable SHA-256 hex), `EMAIL` (`j***@domain`), `FORMAT_PRESERVING` (preserve length/shape),
`KEEP_FIRST` (keep first N via `visible_prefix`, default 4), `CONSTANT` (`replacement`), `NULLIFY` (→
`null`), `REGEX_REPLACE` (`pattern` + `replacement`, `$n` / `${name}` group references), `NUMERIC_BUCKET`
(`bucket_size` **or** `boundaries`, e.g. `"18,30,65"`) or `DATE_GENERALIZE` (`precision`: `YEAR` \|
`QUARTER` \| `MONTH`). `strategy_params` values are strings and are validated here, at save time — the
accepted keys per strategy are in [03-data-model.md](03-data-model.md) → `masking_policy`, and an
unaccepted key is rejected. Every strategy fails closed to `***` on a value it cannot apply to (an
unmatched regex, a non-numeric value under `NUMERIC_BUCKET`, a non-date under `DATE_GENERALIZE`).

```json
{
  "column_ref": "public.users.phone",
  "strategy": "REGEX_REPLACE",
  "strategy_params": { "pattern": "^(\\d{4})\\d+$", "replacement": "$1******" }
}
```
The `reveal_to_*` lists are optional; reveal targets must belong to the caller's organization.

**Response 201:** Masking policy object. `Location` header points to
`/api/v1/datasources/{id}/masking-policies/{policyId}`.
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** Invalid strategy params, unknown reveal role, or a reveal user/group outside the
organization. `error: ILLEGAL_MASKING_POLICY`. For strategy params the `detail` names the problem —
an unaccepted key, an out-of-range length, a regex that does not compile (with the error position) or matches the empty string, a
replacement referencing an undefined group, a malformed `boundaries` list, or an unknown `precision`.
The same rules apply on `PUT`.

#### GET /datasources/{id}/masking-policies — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "column_ref": "public.users.email",
      "strategy": "PARTIAL",
      "strategy_params": { "visible_suffix": "4" },
      "reveal_to_roles": ["ADMIN"],
      "reveal_to_group_ids": [],
      "reveal_to_user_ids": ["uuid"],
      "enabled": true,
      "created_at": "2026-06-01T10:00:00Z",
      "updated_at": "2026-06-01T10:00:00Z"
    }
  ]
}
```

#### PUT /datasources/{id}/masking-policies/{policyId}

Same body as `POST`; replaces the policy. **Response 200:** updated policy object. **Response 404:**
`MASKING_POLICY_NOT_FOUND` when the policy is missing or belongs to a different datasource.

#### DELETE /datasources/{id}/masking-policies/{policyId}

**Response 204:** No content. **Response 404:** `MASKING_POLICY_NOT_FOUND`.

> A draft masking policy can be dry-run against historical traffic before it is saved —
> see [Policy simulator (AF-630)](#policy-simulator-af-630).

---

### Row security policies (AF-380)

Admin-only, organization-scoped per-table row-level security. A policy injects a structured predicate
(`column operator value`) into queries against the table so a scoped submitter only sees (SELECT) or
affects (UPDATE/DELETE) authorised rows. Enforced in the proxy at the AST layer with the value bound as
a JDBC parameter. Applied policy ids are recorded in the `QUERY_EXECUTED` audit metadata
(`applied_row_security_policy_ids`); no row data is logged.

#### POST /datasources/{id}/row-security-policies — Request Body

```json
{
  "table_name": "public.orders",
  "column_name": "region",
  "operator": "EQUALS",
  "value_type": "VARIABLE",
  "value_expression": ":user.region",
  "applies_to_roles": ["ANALYST"],
  "applies_to_group_ids": ["uuid"],
  "applies_to_user_ids": ["uuid"],
  "enabled": true
}
```

`table_name` and `column_name` are required (non-blank, ≤ 512 chars). `operator` is one of `EQUALS`,
`NOT_EQUALS`, `LESS_THAN`, `LESS_THAN_OR_EQUAL`, `GREATER_THAN`, `GREATER_THAN_OR_EQUAL`, `IN`, `NOT_IN`.
`value_type` is `VARIABLE` or `LITERAL`. `value_expression` is required (≤ 512 chars): for `VARIABLE` a
`user.<key>` reference (built-ins `user.id` / `user.email` / `user.role` / `user.groups`, or a
`users.attributes` key — a leading `:` is accepted and stripped); for `LITERAL` the fixed value. The
`applies_to_*` lists are optional — **all empty ⇒ applies to every submitter** (non-empty narrows by
role / group / user id); targets must belong to the caller's organization.

**Response 201:** Row-security policy object. `Location` header points to
`/api/v1/datasources/{id}/row-security-policies/{policyId}`.
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** Blank table/column/value, a variable outside the `user.*` namespace, a list variable
(`user.groups`) with a scalar operator, an unknown applies-to role, or an applies-to user/group outside
the organization. `error: ILLEGAL_ROW_SECURITY_POLICY`.

#### GET /datasources/{id}/row-security-policies — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "table_name": "public.orders",
      "column_name": "region",
      "operator": "EQUALS",
      "value_type": "VARIABLE",
      "value_expression": "user.region",
      "applies_to_roles": ["ANALYST"],
      "applies_to_group_ids": [],
      "applies_to_user_ids": [],
      "enabled": true,
      "created_at": "2026-06-01T10:00:00Z",
      "updated_at": "2026-06-01T10:00:00Z"
    }
  ]
}
```

#### PUT /datasources/{id}/row-security-policies/{policyId}

Same body as `POST`; replaces the policy. **Response 200:** updated policy object. **Response 404:**
`ROW_SECURITY_POLICY_NOT_FOUND` when the policy is missing or belongs to a different datasource.

#### DELETE /datasources/{id}/row-security-policies/{policyId}

**Response 204:** No content. **Response 404:** `ROW_SECURITY_POLICY_NOT_FOUND`.

> A draft row-security policy can be dry-run against historical traffic before it is saved — including
> the query shapes it would fail closed on — see [Policy simulator (AF-630)](#policy-simulator-af-630).

> **Enforcement note.** When a query references a policied table in a shape the proxy cannot safely
> rewrite (a policied table inside a `UNION`, a CTE, a sub-select, an `INSERT … SELECT`, or an
> `UPDATE … FROM` / `DELETE … USING` join onto another policied table), execution returns **HTTP 422**
> `error: ROW_SECURITY_UNREWRITABLE` rather than running unfiltered.

---

### Row-limit policies (#934)

Admin-only, organization-scoped **per-table SELECT row caps**. Requires the
`ROW_LIMIT_POLICY_MANAGE` permission (ADMIN by default). A policy caps how many rows a SELECT may
return when it references the policy's table, optionally only for the listed roles / groups / users.
Policies only ever **lower** the limit: the effective cap is the minimum of the global
`ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS`, the datasource's `max_rows_per_query`, the grantee's
`row_limit_override` and every matching policy. A query touching several limited tables takes the
lowest matching cap. The ids of the lowest-cap matching policies are recorded on the
`QUERY_EXECUTED` audit metadata (`applied_row_limit_policy_ids`) when that cap is at or below both
the grant override and the datasource cap. `GET /datasources/{id}/sample-rows` is capped the same
way.

Table matching is lenient because a match can only tighten the cap: a policy matches when the table
names are equal and either both name the same schema, the query names no schema, or the policy names
no schema. A database or project prefix (`mydb.crm.customer`) still matches, and names compare
case-insensitively. A query whose referenced tables cannot be determined matches no policy.

#### POST /datasources/{id}/row-limit-policies — Request Body

```json
{
  "schema_name": "crm",
  "table_name": "customer",
  "max_rows": 200,
  "applies_to_roles": ["ANALYST"],
  "applies_to_group_ids": ["uuid"],
  "applies_to_user_ids": ["uuid"],
  "enabled": true
}
```

`table_name` is required (non-blank, ≤ 255 chars). `schema_name` is optional (≤ 255 chars); omit it
or send `null` to match the table in any schema. Both are stored lowercased with quotes stripped.
`max_rows` is required, between 1 and 1,000,000. The `applies_to_*` lists are optional: **all empty
means the policy applies to every submitter**, admins included. Targets must belong to the caller's
organization.

**Response 201:** Row-limit policy object. `Location` header points to
`/api/v1/datasources/{id}/row-limit-policies/{policyId}`.
**Response 400:** Bean Validation failure (blank table, missing or out-of-range `max_rows`).
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** An unknown applies-to role, or an applies-to user/group outside the organization.
`error: ILLEGAL_ROW_LIMIT_POLICY`.

#### GET /datasources/{id}/row-limit-policies — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "schema_name": "crm",
      "table_name": "customer",
      "max_rows": 200,
      "applies_to_roles": ["ANALYST"],
      "applies_to_group_ids": [],
      "applies_to_user_ids": [],
      "enabled": true,
      "created_at": "2026-09-23T10:00:00Z",
      "updated_at": "2026-09-23T10:00:00Z"
    }
  ]
}
```

`schema_name` is omitted when the policy matches the table in any schema.

#### PUT /datasources/{id}/row-limit-policies/{policyId}

Same body and validation as `POST`. The update is a full replacement: an omitted `schema_name` or
applies-to list is cleared. **Response 200:** the updated policy object. **Response 404:**
`DATASOURCE_NOT_FOUND` or `ROW_LIMIT_POLICY_NOT_FOUND`. **Response 422:** `ILLEGAL_ROW_LIMIT_POLICY`.

#### DELETE /datasources/{id}/row-limit-policies/{policyId}

**Response 204:** No content. **Response 404:** `DATASOURCE_NOT_FOUND` or `ROW_LIMIT_POLICY_NOT_FOUND`.

Create, update and delete write `ROW_LIMIT_POLICY_CREATED` / `_UPDATED` / `_DELETED` audit rows
(resource `row_limit_policy`).

---

### Data budgets (#942)

Per-user **data-volume budgets** on a datasource: how many result rows and/or result bytes **each**
targeted user may read from it over a rolling window. CRUD requires the `DATA_BUDGET_MANAGE`
permission (ADMIN by default); reading your own standing requires only authentication. A budget
bounds the *sum* of a user's reads; the per-query caps (`max_rows_per_query`, row-limit policies, the
byte cap) still bound each one. See
[05-backend.md → Per-user data-volume budgets](05-backend.md#per-user-data-volume-budgets-942) for
the enforcement semantics.

- **What counts.** Every delivered SELECT result: interactive, scheduled, recurring, break-glass,
  request-group members and table previews (`GET /datasources/{id}/sample-rows`). Rows are what the
  user actually received — after row security and every cap, masked rows included. Bytes are the
  proxy's estimated in-memory result size, measured the same way for every engine — an estimate, not
  wire bytes. Writes never count. Usage is recorded only while a budget applies to the user, so it is
  charged from the moment a budget exists.
- **Window.** `window_minutes` is a rolling window trailing back from now (60–44,640 minutes, 1 hour to
  31 days); usage ages out continuously — there is no reset time.
- **Scope.** The `applies_to_*` model of row-limit policies: all three empty ⇒ every user of the
  datasource. Each user gets their own allowance; a group target is not a shared pool. Several
  applying budgets combine to the most constrained (smallest remaining rows / bytes; `REJECT` beats
  `REQUIRE_REVIEW` once exhausted).
- **Enforcement.** While allowance remains, a SELECT's result is capped to it (`truncated_reason:
  "DATA_BUDGET"` when the budget was the binding cap). Once a budget is used up, a SELECT is rejected
  (`breach_action: REJECT` — status `REJECTED` at submission, `FAILED` at execution) or held for a
  person (`REQUIRE_REVIEW` — every automatic approval is suppressed, and the run executes once a human
  approved it — only an approval given for a review the exhausted budget forced lifts it). Break-glass is counted but never capped or blocked by a budget. A table preview has no review to
  fall back on: an exhausted budget answers **409** `DATA_BUDGET_EXHAUSTED` whatever the action.

#### POST /datasources/{datasourceId}/data-budgets — Request Body

```json
{
  "name": "Analyst daily read budget",
  "max_rows": 500000,
  "max_bytes": 2000000000,
  "window_minutes": 1440,
  "breach_action": "REQUIRE_REVIEW",
  "warn_threshold_percent": 80,
  "applies_to_roles": ["ANALYST"],
  "applies_to_group_ids": [],
  "applies_to_user_ids": [],
  "enabled": true
}
```

`name` is required (non-blank, ≤ 120 chars). `max_rows` and `max_bytes` are optional (`≥ 1`) but at
least one must be set. `window_minutes` defaults to `1440` (60–44,640). `breach_action` is `REJECT` or
`REQUIRE_REVIEW` (default). `warn_threshold_percent` is optional (1–99); crossing it sends the user a
`DATA_BUDGET_THRESHOLD_REACHED` notification, and reaching the limit sends `DATA_BUDGET_EXHAUSTED` to
the user and every `DATA_BUDGET_MANAGE` holder (see [08-notifications.md](08-notifications.md)).
`enabled` defaults to `true`. Applies-to targets must belong to the caller's organization.

**Response 201:** Data budget object. `Location` header points to
`/api/v1/datasources/{datasourceId}/data-budgets/{budgetId}`.
**Response 400:** Bean Validation failure (blank or over-long `name`, a limit below 1, a window or
threshold out of range).
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** No limit set, a value out of range, an unknown applies-to role, or an applies-to
user/group outside the organization. `error: ILLEGAL_DATA_BUDGET`.

#### GET /datasources/{datasourceId}/data-budgets — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "name": "Analyst daily read budget",
      "max_rows": 500000,
      "max_bytes": 2000000000,
      "window_minutes": 1440,
      "breach_action": "REQUIRE_REVIEW",
      "warn_threshold_percent": 80,
      "applies_to_roles": ["ANALYST"],
      "applies_to_group_ids": [],
      "applies_to_user_ids": [],
      "enabled": true,
      "created_at": "2026-09-25T10:00:00Z",
      "updated_at": "2026-09-25T10:00:00Z"
    }
  ]
}
```

A limit the budget does not set, and an unset `warn_threshold_percent`, are omitted.

#### PUT /datasources/{datasourceId}/data-budgets/{budgetId}

Same body and validation as `POST`. The update is a full replacement: an omitted limit, threshold or
applies-to list is cleared. **Response 200:** the updated budget object. **Response 404:**
`DATASOURCE_NOT_FOUND` or `DATA_BUDGET_NOT_FOUND`. **Response 422:** `ILLEGAL_DATA_BUDGET`.

#### DELETE /datasources/{datasourceId}/data-budgets/{budgetId}

**Response 204:** No content. **Response 404:** `DATASOURCE_NOT_FOUND` or `DATA_BUDGET_NOT_FOUND`.
Recorded usage is kept until it ages out of the ledger.

Create, update and delete write `DATA_BUDGET_CREATED` / `_UPDATED` / `_DELETED` audit rows
(resource `data_budget`).

#### GET /datasources/{datasourceId}/data-budgets/me — Response 200

The caller's own standing on the datasource — what the query editor shows. Any authenticated user;
the datasource is resolved first (`QUERY_ADMIN` / `DATASOURCE_MANAGE` holders see any datasource in the
organization, everyone else needs a permission on it), so an invisible datasource is **404**, never an
empty 200.

```json
{
  "datasource_id": "uuid",
  "datasource_name": "Production DB",
  "exhausted": false,
  "remaining_rows": 120000,
  "remaining_bytes": 850000000,
  "used_percent": 76,
  "budgets": [
    {
      "id": "uuid",
      "name": "Analyst daily read budget",
      "max_rows": 500000,
      "max_bytes": 2000000000,
      "window_minutes": 1440,
      "breach_action": "REQUIRE_REVIEW",
      "warn_threshold_percent": 80,
      "used_rows": 380000,
      "used_bytes": 1150000000,
      "remaining_rows": 120000,
      "remaining_bytes": 850000000,
      "used_percent": 76,
      "exhausted": false
    }
  ]
}
```

The top-level fields are the effective (most constrained) standing across `budgets`: `used_percent`
is the highest share any budget has used (floored, may exceed 100), `remaining_rows` /
`remaining_bytes` the smallest remaining allowance per metric (omitted when no applying budget sets
that limit), and `breach_action` — present only while `exhausted` — the strictest action among
exhausted budgets. When no budget applies, `budgets` is `[]`, `exhausted` is `false` and the other
effective fields are omitted. **Response 404:** `DATASOURCE_NOT_FOUND`.

#### GET /admin/users/{userId}/data-budget-usage — Response 200

A user's standing on every datasource where a budget applies to them — the users page's *Data usage*
drawer. Requires `DATA_BUDGET_MANAGE` or `USER_MANAGE`.

```json
{ "content": [ { "datasource_id": "uuid", "datasource_name": "Production DB", "exhausted": false, "budgets": [ … ] } ] }
```

Each entry has the shape of `GET /datasources/{datasourceId}/data-budgets/me`. **Response 404:** the
user does not exist in the caller's organization. `error: USER_NOT_FOUND`.

---

### Result-export policies (#626)

Admin-only, organization-scoped result-export governance (DLP) per datasource. A policy governs how a
query's persisted result set may leave AccessFlow — via `GET /queries/{id}/results/export` and via the
results-CSV attachment on recurring-execution emails. Targeting uses the row-security polarity: the
`applies_to_*` lists are optional and **all empty ⇒ applies to every exporter** (non-empty narrows by
role name / group / user id); there is **no implicit ADMIN bypass**. When several policies apply, the
most restrictive mode wins (`ALLOW < WATERMARK < ROW_CAP < DENY_CLASSIFIED`); the effective row cap is
the minimum across applicable `ROW_CAP` policies; a `DENY_CLASSIFIED` policy only participates when the
result actually contains a column classified with one of its `deny_classifications` (empty list = any
classification). No applicable policy ⇒ exports are allowed, unwatermarked.

#### POST /datasources/{id}/export-policies — Request Body

```json
{
  "mode": "ROW_CAP",
  "row_cap": 1000,
  "deny_classifications": [],
  "applies_to_roles": ["ANALYST"],
  "applies_to_group_ids": ["uuid"],
  "applies_to_user_ids": ["uuid"],
  "enabled": true
}
```

`mode` is required: `ALLOW`, `WATERMARK`, `ROW_CAP`, or `DENY_CLASSIFIED`. `row_cap` (1 – 1 000 000) is
required for `ROW_CAP` and rejected for any other mode. `deny_classifications` (values of
`data_classification`: `PII`, `PCI`, `PHI`, `GDPR`, `FINANCIAL`, `SENSITIVE`) is only accepted for
`DENY_CLASSIFIED` — empty or omitted means the policy denies on **any** classified column. The
`applies_to_*` lists follow the row-security semantics above; targets must belong to the caller's
organization.

**Response 201:** Export policy object. `Location` header points to
`/api/v1/datasources/{id}/export-policies/{policyId}`.
**Response 404:** Datasource does not exist in the caller's organization. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** Missing/extra `row_cap`, `deny_classifications` on a non-deny mode, an unknown
applies-to role, or an applies-to user/group outside the organization. `error: ILLEGAL_EXPORT_POLICY`.

#### GET /datasources/{id}/export-policies — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource_id": "uuid",
      "mode": "ROW_CAP",
      "row_cap": 1000,
      "deny_classifications": [],
      "applies_to_roles": ["ANALYST"],
      "applies_to_group_ids": [],
      "applies_to_user_ids": [],
      "enabled": true,
      "created_at": "2026-08-01T10:00:00Z",
      "updated_at": "2026-08-01T10:00:00Z"
    }
  ]
}
```

#### PUT /datasources/{id}/export-policies/{policyId}

Same body as `POST`; replaces the policy. **Response 200:** updated policy object. **Response 404:**
`EXPORT_POLICY_NOT_FOUND` when the policy is missing or belongs to a different datasource.

#### DELETE /datasources/{id}/export-policies/{policyId}

**Response 204:** No content. **Response 404:** `EXPORT_POLICY_NOT_FOUND`.

Every mutation is audited (`EXPORT_POLICY_CREATED` / `…_UPDATED` / `…_DELETED`).

---

### Data classification tags (AF-447)

Tag datasource tables and columns with one or more data classifications — `PII`, `PCI`, `PHI`,
`GDPR`, `FINANCIAL`, `SENSITIVE`. Tagging a **column** auto-applies a derived masking policy
(idempotent), the AI analyzer raises a query's risk score when it references a tagged object, and a
derivation preview suggests a stricter review posture. Tags are **immutable** (create / delete only —
re-classify by deleting and re-creating) and audited (`DATA_CLASSIFICATION_TAG_ADDED` /
`DATA_CLASSIFICATION_TAG_REMOVED`). All endpoints are ADMIN-only and organization-scoped.

#### POST /datasources/{id}/classification-tags — Request Body

```json
{
  "table_name": "public.users",
  "column_name": "email",
  "classifications": ["PII", "GDPR"],
  "note": "contact info",
  "apply_masking": true
}
```

`table_name` is required (non-blank, ≤ 256 chars). `column_name` is optional (≤ 256 chars); when
omitted/blank the tag is **table-level** (informational — raises review posture and AI risk but
derives no masking). `classifications` is required and non-empty; **one tag row is created per
classification**. `apply_masking` defaults `true` and only applies to column-level tags: it
idempotently creates a masking policy for `table_name.column_name` from the classification's default
strategy (PII/GDPR/FINANCIAL → `PARTIAL`, PCI/PHI → `FULL`, SENSITIVE → `HASH`), skipped when an
enabled policy already covers the column.

**Response 201:** `{ "content": [ <tag>, … ] }` — the created tags. `Location` points to the
collection. **Response 404:** `DATASOURCE_NOT_FOUND`. **Response 422:** blank table, empty
classifications, or a duplicate `(object, classification)` tag — `error: ILLEGAL_DATA_CLASSIFICATION_TAG`.

#### DELETE /datasources/{id}/classification-tags/{tagId}

**Response 204:** No content. **Response 404:** `DATA_CLASSIFICATION_TAG_NOT_FOUND`. Deleting a tag
**does not** remove the masking policy it derived — that policy is independently editable on the
Masking tab; remove it there if no longer needed.

#### GET /datasources/{id}/classification-tags/derivation-preview — Response 200

```json
{
  "suggested_review_posture": {
    "requires_ai_review": true,
    "requires_human_approval": true,
    "min_approvals": 2,
    "driven_by": ["PII", "PCI"]
  },
  "masking_suggestions": [
    {
      "column_ref": "public.users.email",
      "classification": "PII",
      "suggested_strategy": "PARTIAL",
      "suggested_params": { "visible_suffix": "4" },
      "already_applied": true
    }
  ]
}
```

Read-only. The posture is the strictest aggregate over the datasource's tags (`requires_*` OR-ed,
`min_approvals` MAX-ed) — it is a **suggestion**, never auto-applied to the shared review plan.

#### GET /admin/data-classifications — Response 200

`{ "content": [ { id, datasource_id, datasource_name, table_name, column_name, classification, note,
created_at, updated_at }, … ] }` — every classification tag in the organization across all
datasources, the evidence base for compliance reporting.

---

### Data change ledger settings (#1656)

Opt-in, per datasource: keep the row values an `UPDATE` or `DELETE` changed. Both endpoints require
the `RETENTION_POLICY_MANAGE` permission. What is and is not recorded, and what a refused statement
looks like, is in [docs/05-backend.md](05-backend.md) → "Data change ledger".

#### GET /datasources/{id}/change-ledger — Response 200

```json
{
  "datasource_id": "9f7c…",
  "supported": true,
  "enabled": false,
  "max_rows": 10000,
  "retention_days": 365,
  "reject_unrecordable": true,
  "updated_at": null,
  "version": null
}
```

A datasource with no stored settings answers the defaults above, with `version: null`. `supported`
is `true` for PostgreSQL, MySQL and MariaDB datasources. `404 DATASOURCE_NOT_FOUND` for a datasource
outside the caller's organization.

#### PUT /datasources/{id}/change-ledger — Request Body

```json
{
  "enabled": true,
  "max_rows": 10000,
  "retention_days": 365,
  "reject_unrecordable": true,
  "version": null
}
```

Replaces the settings; every field except `version` is required. `version` is the one last read,
omitted or `null` on the first save. `max_rows` 1–100000: the most rows one query may change while
it is recorded. `retention_days` 1–3650; a change applies to later records only.
`reject_unrecordable`: an `UPDATE`, `DELETE` or upsert that cannot be recorded — past `max_rows`
included — fails; when `false` it runs and leaves an entry with the reason but no values. What the
statement's text already shows is refused when it is submitted (`422 DATA_CHANGE_UNRECORDABLE`, see
[`POST /queries`](#post-queries--response-202-accepted)), the rest when it runs. Response 200 mirrors the GET shape.

| Status | `error` | When |
|---|---|---|
| 400 | `VALIDATION_ERROR` | a required field is missing or out of range |
| 404 | `DATASOURCE_NOT_FOUND` | unknown datasource |
| 409 | `CHANGE_LEDGER_SETTINGS_CONCURRENT_UPDATE` | the settings changed since `version` was read |
| 422 | `CHANGE_LEDGER_UNSUPPORTED_ENGINE` | `enabled: true` on an engine that cannot be recorded (`db_type` names it) |

Every save is audited as `CHANGE_LEDGER_SETTINGS_UPDATED`. The row is written before the save
commits: if it cannot be written, nothing is saved. The audit log commits on its own connection, so a
save that is then rolled back is followed by a `CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED` row carrying
the attempted settings (a commit reported as unknown writes no row and is logged at ERROR). The limits
are in [07-security.md → Data change ledger](07-security.md#data-change-ledger-1656).

#### GET /datasources/{id}/change-ledger/recorded-values — Response 200 (#1680)

Optional query parameters, combined with AND: `from` and `to` (ISO-8601 instants, both inclusive,
compared with the time of the change) and `query_request_id`.

```json
{
  "tables": [
    {
      "table_name": "public.accounts",
      "entries": 2,
      "rows": 40,
      "first_captured_at": "2026-12-24T09:00:00Z",
      "last_captured_at": "2026-12-30T16:20:00Z"
    }
  ]
}
```

One element per recorded table name, as the SQL wrote it: `accounts` and `public.accounts` are two.
Only statements that still hold values count, so unrecorded and purged ones are left out. Values
whose retention has ended but which the retention job has not deleted yet are included.

#### POST /datasources/{id}/change-ledger/recorded-values/purge — Request Body (#1680)

```json
{
  "tables": ["public.accounts", "accounts"],
  "from": "2026-12-01T00:00:00Z",
  "to": "2026-12-31T23:59:59Z",
  "query_request_id": null,
  "reason": "Erasure request 4c1e…"
}
```

Deletes the recorded values that match every filter given. **An omitted filter does not narrow the
purge: with `reason` alone it covers the whole datasource.** Omitted
and `null` are the same; a blank value is refused. `tables` (1–1000 names) are matched
exactly as the listing above spells them; a `to` in the future is read as now. `reason` is required, at
most 500 characters, and is kept in the audit log.

Response 200; both counts are `0` when nothing matched:

```json
{ "purged_entries": 2, "purged_rows": 40 }
```

The entries stay in `GET /queries/{id}/data-changes` with `purged_at` set. This cannot be undone. It
is audited as `DATA_CHANGE_VALUES_PURGED` before it commits: if that row cannot be written, nothing is
deleted.

Both endpoints:

| Status | `error` | When |
|---|---|---|
| 400 | `VALIDATION_ERROR` | purge: `reason` is missing or too long, `tables` is empty, has over 1000 names or one that is blank or over 1000 characters, `from` / `to` is not an ISO-8601 string (a number is refused) or `query_request_id` not a UUID, or the body has a field that is not listed above (a misspelled filter would otherwise purge more than was meant) |
| 400 | `RECORDED_VALUES_RANGE_INVALID` | `from` is after `to` |
| 404 | `DATASOURCE_NOT_FOUND` | unknown datasource, or one of another organization |

### Sensitive-data discovery (AF-623)

A scheduled scanner samples column data through the same governance-aware sampling path as
`GET /datasources/{id}/sample-rows`, detects sensitive data with local regex + checksum detectors
(email, credit-card PAN with Luhn, US SSN, IBAN with mod-97, phone) and optionally the org's bound
AI analyzer, then **proposes** classification tags an admin confirms or dismisses. All endpoints
require the `DATA_CLASSIFICATION_MANAGE` permission (same as manual classification tags).

#### GET /datasources/{id}/discovery/config — Response 200

```json
{
  "datasource_id": "9f7c…",
  "enabled": false,
  "sample_size": 100,
  "scan_interval_hours": 24,
  "ai_classification_enabled": false,
  "last_scan_at": "2026-07-27T02:00:00Z",
  "last_scan_error": null
}
```

When the datasource has no persisted config, the defaults above are synthesized
(`last_scan_at: null`). `last_scan_error` carries the failure summary of the most recent scan
(`null` on success; a "partial" note when the table cap or time budget truncated the run).

#### PUT /datasources/{id}/discovery/config — Request Body

```json
{
  "enabled": true,
  "sample_size": 100,
  "scan_interval_hours": 24,
  "ai_classification_enabled": false
}
```

Upserts the config row; omitted (`null`) fields keep their current value. Validation:
`sample_size` 10–1000, `scan_interval_hours` 1–720. Response 200 mirrors the GET shape. The
optional AI pass sends **only column names, types, and redacted samples** (format-preserving
masking) to the org's first usable `ai_config` — raw sampled values never leave the platform.

#### GET /datasources/{id}/discovery/findings — Response 200

Query params: `status` (`PENDING` | `CONFIRMED` | `DISMISSED` | `STALE`, omitted = all), `page`,
`size`. Sorted by `last_detected_at` descending. `STALE` (AF-659) is a proposal recent scans
sampled but stopped finding — an aged `PENDING`, not a decision, so it is still confirmable and
dismissable, and re-detection returns it to `PENDING`.

```json
{
  "content": [
    {
      "id": "3d2a…",
      "schema_name": "public",
      "table_name": "customers",
      "column_name": "email",
      "classification": "PII",
      "detector": "EMAIL",
      "confidence": 96,
      "sample_redacted": "*************.com",
      "rationale": null,
      "match_count": 48,
      "sample_count": 50,
      "status": "PENDING",
      "first_detected_at": "2026-07-20T02:00:00Z",
      "last_detected_at": "2026-07-27T02:00:00Z",
      "decided_by": null,
      "decided_at": null
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`detector` is `EMAIL | CREDIT_CARD | SSN | IBAN | PHONE | AI`; `rationale` is populated for `AI`
findings only. `sample_redacted` is always a redacted value — raw sampled data is never stored.

#### POST /datasources/{id}/discovery/findings/bulk-decision — Request Body

```json
{ "finding_ids": ["3d2a…", "77b1…"], "decision": "CONFIRM" }
```

`decision` is `CONFIRM` | `DISMISS`; 1–100 ids per call. Each finding is decided independently
(partial success). Confirming applies the classification tag through the AF-447 service — which
auto-derives a masking policy for the column — and marks the finding `CONFIRMED`; dismissing marks
it `DISMISSED`, permanently suppressing the proposal on future scans. Response 200:

```json
{
  "results": [
    { "finding_id": "3d2a…", "status": "SUCCESS", "new_status": "CONFIRMED" },
    { "finding_id": "77b1…", "status": "TAG_CONFLICT", "new_status": "CONFIRMED" }
  ]
}
```

Row `status` values: `SUCCESS`, `NOT_FOUND` (unknown id in this datasource/org),
`INVALID_STATE` (finding already `CONFIRMED` or `DISMISSED`; a `STALE` finding is still
decidable), `TAG_CONFLICT` (the tag already existed — e.g. added
manually since the scan; the finding is still marked `CONFIRMED` so the worklist clears, but no
new tag or masking is derived), `ERROR` (unexpected failure; the finding keeps the status it had, `PENDING` or `STALE`).

#### POST /datasources/{id}/discovery/scan — Response 202

Triggers an immediate scan on a background virtual thread — allowed even when `enabled` is false
(ad-hoc preview before opting into the schedule). `409 DISCOVERY_SCAN_ALREADY_RUNNING` when a scan
for the datasource is already running on *any* replica (the guard is the cluster-wide
`discoveryScan:<datasourceId>` lock, AF-660); `404` for an unknown datasource. Scan runs are audited as
`DISCOVERY_SCAN_COMPLETED`; confirmations/dismissals as `DISCOVERY_FINDING_CONFIRMED` /
`DISCOVERY_FINDING_DISMISSED`; findings a scan retires as `STALE` as `DISCOVERY_FINDING_EXPIRED`.

---

### GET /datasources/{id}/reviewers — Response 200

Admin-only. Returns per-datasource reviewer assignments. An empty list means the datasource falls back to plan approvers; a non-empty list **scopes** reviewer eligibility to the listed users plus the members of the listed groups (intersected with plan-approver rules).

```json
{
  "reviewers": [
    {
      "id": "84f1…",
      "datasource_id": "9f7c…",
      "user_id": "11aa…",
      "user_email": "alice@example.com",
      "user_display_name": "Alice Engineer",
      "group_id": null,
      "group_name": null,
      "created_by": "00ad…",
      "created_at": "2026-05-28T12:00:00Z"
    },
    {
      "id": "32d4…",
      "datasource_id": "9f7c…",
      "user_id": null,
      "user_email": null,
      "user_display_name": null,
      "group_id": "55ee…",
      "group_name": "Billing Reviewers",
      "created_by": "00ad…",
      "created_at": "2026-05-28T12:00:00Z"
    }
  ]
}
```

### POST /datasources/{id}/reviewers — Request Body

Admin-only. Provide exactly one of `user_id` or `group_id`.

```json
{ "user_id": "11aa…" }
```
or
```json
{ "group_id": "55ee…" }
```

**Response 201:** `DatasourceReviewer` envelope (same shape as the list item above).
**Response 404:** Datasource, user, or group not found in caller's organization. `error: DATASOURCE_NOT_FOUND` / `USER_NOT_FOUND` / `USER_GROUP_NOT_FOUND`.
**Response 409:** Reviewer already exists for this datasource. `error: DATASOURCE_REVIEWER_ALREADY_EXISTS`.
**Response 422:** Both or neither of `user_id` / `group_id` provided. `error: ILLEGAL_DATASOURCE_REVIEWER`.

### DELETE /datasources/{id}/reviewers/{reviewerId}

Admin-only.

**Response 204:** No content.
**Response 404:** Reviewer not found or belongs to a different datasource. `error: DATASOURCE_REVIEWER_NOT_FOUND`.

---

### Automatic query suggestions (#776)

Draft queries mined from the organisation's own **approved** query history on a datasource, offered
in the editor's right rail before the analyst has written anything. A suggestion is a draft and
nothing more: applying one fills the editor, and submitting it goes through `POST /queries`
unchanged — analysed, routed and reviewed like any other query. Being derived from an approved query
grants it nothing, and the suggestion path never touches routing policies, grant-covered
auto-approval or any other decision path.

Rows are precomputed per datasource by `QuerySuggestionAggregationJob` (see
[docs/05-backend.md](05-backend.md) → "Automatic query suggestions") and filtered per caller at read
time against their own effective permission, so a suggestion can never disclose a table the caller
is not allow-listed for.

| Method | Path | Status |
|--------|------|--------|
| `GET` | `/datasources/{id}/query-suggestions` | Ranked suggestions the caller may run on this datasource |
| `POST` | `/datasources/{id}/query-suggestions/recompute` | Rebuild this datasource's suggestions now (`QUERY_ADMIN`) |

### GET /datasources/{id}/query-suggestions — Response 200

Query parameter `limit` (optional, `0`–`50`; `0` or absent means the configured default of 10). A
capped rail rather than a paginated collection — nobody pages through suggestions, and an offset
into a ranking recomputed per caller would not be stable between requests.

```json
{
  "suggestions": [
    {
      "id": "7f1c9e2a-5d3b-4a10-9c77-2e6b4a8f0d31",
      "sql": "SELECT id, total FROM orders WHERE created_at > now() - interval '1 day'",
      "query_type": "SELECT",
      "referenced_tables": ["public.orders"],
      "approved_count": 14,
      "distinct_submitter_count": 3,
      "first_submitted_at": "2026-06-01T08:12:04Z",
      "last_submitted_at": "2026-09-09T17:41:22Z"
    }
  ]
}
```

`sql` is the raw text of the most recent approved request in the group, not the normalised form the
group was keyed by. `approved_count` and `distinct_submitter_count` are the evidence the rail shows;
submitter identities are never returned. Ordering is by the server's ranking heuristic
(frequency × recency × overlap with the caller's own recent tables) — the score itself is an internal
sort key and is not part of the response.

Authorization: any authenticated caller who can see the datasource. Results are filtered to the
caller's effective permission — the capability the query type needs, and every referenced table
inside their allow-list. A `QUERY_ADMIN` caller skips that filter, exactly as they skip the
submission path's permission verify. An empty array is a normal answer: the datasource may have no
qualifying history yet, or none the caller may reach.

**Errors:**
- `400` — `limit` outside `0`–`50`.
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `404 DATASOURCE_NOT_FOUND` — unknown datasource, or one the caller cannot see. Never `403`:
  datasource visibility is itself grant-based, so a caller without a grant is told the datasource
  does not exist rather than that it exists and is closed to them.

### POST /datasources/{id}/query-suggestions/recompute — Response 202

Rebuilds this datasource's suggestions immediately instead of waiting for the next scheduled pass —
for an operator who has just imported history, widened the lookback, or onboarded a datasource. The
rebuild runs asynchronously; the response carries no body.

Requires `QUERY_ADMIN`. The cluster-wide lock is taken synchronously, so the status code is an
accurate answer across every replica rather than a guess.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `403` — caller lacks `QUERY_ADMIN`.
- `404 DATASOURCE_NOT_FOUND` — unknown datasource in the caller's organisation. Checked before the
  lock, so an unknown datasource is never distinguishable from a busy one.
- `409 QUERY_SUGGESTION_RECOMPUTE_IN_PROGRESS` — another replica, or the scheduled job, is already
  rebuilding this datasource.
- `500` — the cluster lock backing the recompute guard is unreachable (for example Redis is down).
  Fail-closed: no rebuild is started.

---

## Custom JDBC Driver Endpoints

Admin-only. Storage budget: max **50 MB** per JAR (`spring.servlet.multipart.max-file-size`).
Uploaded drivers are scoped to the caller's organization.

### POST /datasources/drivers — Upload

Request: `multipart/form-data`

| Field | Type | Notes |
|-------|------|-------|
| `jar` | file | The driver JAR. Must end with `.jar`. ≤ 50 MB. |
| `vendor_name` | text | 1–100 chars. Display name (e.g. "Snowflake", "Acme"). |
| `target_db_type` | text | One of `POSTGRESQL`/`MYSQL`/`MARIADB`/`ORACLE`/`MSSQL`/`CUSTOM`. |
| `driver_class` | text | Fully-qualified Java class name (e.g. `com.acme.JdbcDriver`). Validated against `^[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)+$`. |
| `expected_sha256` | text | Exactly 64 hex chars. The admin's locally-computed SHA-256 of the JAR. |

Server flow:
1. Stream the upload to a temp file under the driver cache dir, computing SHA-256 inline.
2. Reject with `422 CUSTOM_DRIVER_CHECKSUM_MISMATCH` if the actual SHA-256 doesn't match `expected_sha256`.
3. Probe-load the driver class from the JAR in a throwaway `URLClassLoader`; reject with `422 CUSTOM_DRIVER_INVALID_JAR` if the class is missing or does not implement `java.sql.Driver`.
4. Atomically move the temp file into place and persist the `custom_jdbc_driver` row.

**Response 201:**
```json
{
  "id": "uuid",
  "organization_id": "uuid",
  "vendor_name": "Acme",
  "target_db_type": "CUSTOM",
  "driver_class": "com.acme.JdbcDriver",
  "jar_filename": "acme-driver.jar",
  "jar_sha256": "abcdef…",
  "jar_size_bytes": 8123456,
  "uploaded_by_user_id": "uuid",
  "uploaded_by_display_name": "Alice",
  "created_at": "2026-05-12T17:50:00Z"
}
```

**Response 400:** Validation error (missing field, malformed driver class, bad SHA hex). `error: VALIDATION_ERROR`.
**Response 403:** Caller is not an ADMIN. `error: FORBIDDEN`.
**Response 409:** A driver with this SHA-256 is already registered for the organization. `error: CUSTOM_DRIVER_DUPLICATE`. Body includes `existingDriverId`.
**Response 413:** JAR exceeds the multipart limit. `error: CUSTOM_DRIVER_TOO_LARGE`. Body includes `maxBytes`.
**Response 422:** SHA-256 mismatch or driver class missing. `error: CUSTOM_DRIVER_CHECKSUM_MISMATCH` or `CUSTOM_DRIVER_INVALID_JAR`.

### GET /datasources/drivers — Response 200

```json
{ "drivers": [ /* same shape as the upload response */ ] }
```

Returns the caller-org's uploaded drivers, newest first.

### GET /datasources/drivers/{id} — Response 200

Single driver object. **Response 404:** `CUSTOM_DRIVER_NOT_FOUND` if not in caller's organization.

### DELETE /datasources/drivers/{id}

**Response 204:** Driver removed (entity, JAR file, and any cached classloader).
**Response 404:** `CUSTOM_DRIVER_NOT_FOUND`.
**Response 409:** Driver is still referenced by one or more datasources. `error: CUSTOM_DRIVER_IN_USE`. Body includes `referencedBy: [datasource_id, …]`.

---

## Connector Endpoints

Admin-only. Connectors are the curated, declarative driver catalog (see
[14-connectors.md](./14-connectors.md)) — distinct from the org-scoped uploaded-driver endpoints
above. A datasource references a `CUSTOM`-dialect connector via `connector_id`.

### GET /datasources/connectors — Response 200

```json
{
  "connectors": [
    {
      "id": "clickhouse",
      "db_type": "CUSTOM",
      "name": "ClickHouse",
      "icon_url": "/db-icons/clickhouse.svg",
      "vendor": "ClickHouse, Inc.",
      "description": "Column-oriented OLAP database for real-time analytics.",
      "documentation_url": "https://clickhouse.com/docs/integrations/java",
      "default_port": 8123,
      "default_ssl_mode": "DISABLE",
      "jdbc_url_template": "jdbc:ch://{host}:{port}/{database_name}",
      "driver_class": "com.clickhouse.jdbc.ClickHouseDriver",
      "driver_status": "AVAILABLE",
      "bundled": false
    }
  ]
}
```

`driver_status` is `READY` (bundled or JAR cached), `AVAILABLE` (downloadable), or `UNAVAILABLE`
(offline and not cached).

### POST /datasources/connectors/{id}/install

Downloads + SHA-256-verifies + caches the connector's driver JAR (bundled connectors are a no-op).
Synchronous.

**Response 200:** the connector's refreshed catalog row (same shape as above; `driver_status` now
`READY`).
**Response 403:** Caller is not an ADMIN. `error: FORBIDDEN`.
**Response 404:** Unknown connector id. `error: CONNECTOR_NOT_FOUND`. Body includes `connectorId`.
**Response 422:** Driver download or checksum verification failed. `error: DATASOURCE_DRIVER_UNAVAILABLE`.

---

## Query Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/queries` | Submit a query for review/execution |
| `POST` | `/queries/break-glass` | **Emergency access (AF-385):** execute a query immediately, bypassing pre-approval. Requires a `can_break_glass` grant on the datasource; justification mandatory. Returns **200 synchronously** (execution already ran), not 202 |
| `GET` | `/me/break-glass` | List the datasources the caller may currently break-glass on (backs the editor's "Emergency access" button gating) |
| `GET` | `/me/access` | The caller's own access: every datasource they hold a grant on, with capabilities, expiry and where each grant comes from (#1448) |
| `GET` | `/me/access/datasources/{datasourceId}` | The caller's own access on one datasource in full: scope, denials, row cap, and the names of masked columns and row-filtered tables (#1448) |
| `GET` | `/queries` | List query requests (filterable by status, datasource, user, date range) |
| `GET` | `/queries/{id}` | Get full query request details including AI analysis |
| `POST` | `/queries/{id}/cancel` | Cancel a pending query (submitter only, while `PENDING_AI`, `PENDING_REVIEW`, or `APPROVED` with `scheduled_for` set). For a recurring series (#627, `recurrence_rule` set) the `APPROVED` parent may additionally be cancelled by any holder of `QUERY_REVIEW` in the organization |
| `POST` | `/queries/{id}/nudge` | Remind the reviewers of your own query in review (submitter only, once per cooldown — #1455). [See below](#post-queriesidnudge--response-204) |
| `GET` | `/queries/{id}/occurrences` | List the executed occurrences of a recurring query series (#627), newest first, paginated |
| `POST` | `/queries/{id}/execute` | Manually trigger execution of an approved query. `409 QUERY_NOT_EXECUTABLE` when the query is not `APPROVED` (carries `currentStatus`); `409 QUERY_EXECUTION_IN_PROGRESS` when another call is executing it right now, or when an earlier run already sent it to the target and its outcome was never recorded (#1398 — the query then moves to `FAILED` on its own) — the statement runs once, so do not retry, read the query's status instead |
| `POST` | `/queries/{id}/replay` | Replay an executed query's immutable snapshot against a test datasource (`?targetDatasourceId=`), re-entering the full review workflow (AF-449) |
| `GET` | `/queries/{id}/results` | Stream paginated query results (SELECT only) |
| `GET` | `/queries/{id}/results/export` | Download the persisted result set as a signed, watermark-governed CSV or PDF file (#626) |
| `GET` | `/queries/{id}/results/export-decision` | The caller's effective export-policy decision for this query's results — backs the export button state (#626) |
| `GET` | `/queries/{id}/data-changes` | The `UPDATE` / `DELETE` statements the data change ledger recorded for this query, without row values (#1656) |
| `GET` | `/queries/{id}/data-changes/{entryId}` | Page through one recorded statement's rows, before and after |
| `GET` | `/queries/{id}/diff` | Compare this run's outcome to the linked previous run (rows affected, execution duration, result row count) |
| `POST` | `/queries/analyze` | Submit SQL for AI analysis only — no execution, no review created |
| `POST` | `/queries/dry-run` | Return a non-committing execution plan + estimated row impact for the SQL without executing or mutating data (AF-445); no review created. Engines without a plan concept degrade gracefully |
| `POST` | `/sql-review/evaluate` | Evaluate SQL against the datasource's deterministic SQL review ruleset — read-only editor lint, nothing persisted or audited (#863) |
| `GET` | `/sql-review/rules` | The organization's SQL review rule catalog — localized built-ins, then its enabled custom rules (#863, #1009) *(`SQL_REVIEW_MANAGE`)* |
| `POST` | `/queries/generate-sql` | Translate a natural-language prompt into a draft query in the datasource engine's native language (text-to-query; SQL, MongoDB shell/JSON, Cypher, CQL, Elasticsearch Query DSL, redis-cli, SQL++, PartiQL). No execution, no review created — the draft is returned to the editor and submitted through `POST /queries` like any hand-written query |
| `GET` | `/queries/{id}/comments` | List the inline collaboration comment threads on a query (AF-441) |
| `POST` | `/queries/{id}/comments` | Open a new comment thread anchored to a line range of the query's SQL |
| `POST` | `/queries/{id}/comments/{commentId}/replies` | Reply to a comment thread |
| `POST` | `/queries/{id}/comments/{commentId}/resolve` | Resolve a comment thread |
| `POST` | `/queries/{id}/comments/{commentId}/reopen` | Reopen a resolved comment thread |

### Query comment endpoints (AF-441)

Inline comments are anchored to a 1-based line range of a query's SQL while the query is in a
co-authorable state (`PENDING_REVIEW`). Only the submitter, an eligible reviewer, or an admin may read
or write them; others receive `403 COLLABORATION_FORBIDDEN`. An unknown/out-of-organization query is
`404`; an unknown comment is `404 QUERY_COMMENT_NOT_FOUND`. Every mutation is audited
(`QUERY_COMMENT_ADDED` / `…_REPLIED` / `…_RESOLVED` / `…_REOPENED`) and broadcasts a `collab.comment`
WebSocket event to the query's collaborators.

`POST /queries/{id}/comments` request body:

```json
{
  "anchor_start_line": 2,
  "anchor_end_line": 4,
  "anchor_snapshot": "UPDATE orders SET status = 'shipped'",
  "body": "This needs a WHERE clause before it can be approved."
}
```

Validation: `body` is required, ≤ 4000 chars; `anchor_start_line` / `anchor_end_line` are required and
≥ 1. A reply body uses the same `{ "body": "…" }` shape. Resolve/reopen take no body and are idempotent
(resolving an already-resolved thread returns it unchanged). The single-comment response shape:

```json
{
  "id": "uuid",
  "query_request_id": "uuid",
  "parent_comment_id": null,
  "author": { "id": "uuid", "display_name": "Ann Analyst", "email": "ann@example.com" },
  "anchor_start_line": 2,
  "anchor_end_line": 4,
  "anchor_snapshot": "UPDATE orders SET status = 'shipped'",
  "body": "This needs a WHERE clause before it can be approved.",
  "status": "OPEN",
  "resolved_by": null,
  "resolved_at": null,
  "created_at": "2026-06-17T10:00:00Z",
  "updated_at": "2026-06-17T10:00:00Z"
}
```

`GET /queries/{id}/comments` returns an array of threads, each `{ "root": <comment>, "replies": [<comment>…] }`.

### POST /queries — Request Body

```json
{
  "datasource_id": "uuid",
  "sql": "UPDATE orders SET status = 'shipped' WHERE id = 123",
  "justification": "Customer support ticket #8821 — order stuck in processing",
  "scheduled_for": "2026-06-01T03:00:00Z",
  "recurrence_rule": "0 0 8 * * MON",
  "recurrence_until": "2026-09-01T00:00:00Z",
  "submission_reason": "USER_SUBMITTED",
  "resubmission_of": "uuid"
}
```

The `sql` field carries the query text for **every** engine. For a `MONGODB` datasource it holds a MongoDB query in either the shell form (`db.users.find({ age: { $gt: 21 } })`) or a JSON command document (`{ "find": "users", "filter": { … } }`); the backend auto-detects the form. A MongoDB submission may also be a **batch of writes** (#1264) — several `;`-separated statements, a `db.c.bulkWrite([…])`, or a JSON `update` / `delete` command with several elements — which runs in order with no rollback; wrapping it in `BEGIN; … COMMIT;` or `session.startTransaction(); … session.commitTransaction();` runs it as one transaction instead (see [docs/05-backend.md → MongoDB engine](05-backend.md#mongodb-engine)). For a `COUCHBASE` datasource it holds a single SQL++ (N1QL) statement (`SELECT name FROM users WHERE age > 21`). The same field powers `POST /queries/analyze` (risk analysis works unchanged for both); `POST /queries/generate-sql` (text-to-query, AF-439) is offered for **every** engine — for MongoDB it drafts a shell/JSON query, for Couchbase a SQL++ statement. Results for both engines are served by the standard `GET /queries/{id}/results` payload (columns = the union of top-level document fields; nested values preserved) — the frontend renders that same payload as either a flattened table or reconstructed JSON documents.

`scheduled_for` is optional. When supplied it must be a valid ISO-8601 timestamp strictly in the future (enforced by `@Future` Bean Validation — invalid values produce HTTP 400). When set, the query still goes through the normal AI / review flow; the difference comes after approval: instead of waiting for a manual `POST /queries/{id}/execute`, the backend's `ScheduledQueryRunJob` (cluster-locked via ShedLock) picks the row up at `scheduled_for ≤ now()` and triggers execution as a system-initiated action — the submitter is recorded as the audit actor and the audit metadata carries `"trigger": "scheduled"`. While the query is `APPROVED` with a future `scheduled_for`, the submitter may cancel it via `POST /queries/{id}/cancel` (transitions to `CANCELLED`).

`recurrence_rule` + `recurrence_until` (#627) turn the request into a **recurring series**: the query, cadence, and expiry are reviewed and approved **once**, then the backend's `RecurringQueryRunJob` (cluster-locked via ShedLock) executes each occurrence through the full proxy pipeline with the policy state current at that moment. `recurrence_rule` is either a **6-field Spring cron expression** evaluated in **UTC** (`"0 0 8 * * MON"` — every Monday 08:00 UTC) or an **ISO-8601 duration** (`"PT6H"` — every 6 hours from approval). `recurrence_until` is **mandatory** when `recurrence_rule` is present, must be strictly in the future, and hard-stops the series. `recurrence_rule` is mutually exclusive with `scheduled_for` (HTTP 400 when both are supplied). The gap between occurrences must be at least `ACCESSFLOW_WORKFLOW_RECURRENCE_MIN_INTERVAL` (default 5 minutes) — shorter rules produce HTTP 400. Every recurrence-validation failure produces a `400` ProblemDetail with `error: RECURRENCE_INVALID` and a localized `detail`. Each occurrence is recorded as its own child `query_requests` row (`recurring_parent_id` = the series parent, `submission_reason` = `RECURRING`) created directly in `APPROVED` and executed immediately with audit metadata `"trigger": "recurring"` — the parent row **stays `APPROVED`** for the lifetime of the series. Missed occurrences (e.g. during downtime) are not backfilled; the schedule advances from the current time. When an occurrence of a `SELECT` completes, the submitter is notified through the review plan's notification channels — email channels receive the results as a capped `results.csv` attachment (not in a [summary of held emails](08-notifications.md#personal-preferences)), chat channels a summary with a link (see [docs/08-notifications.md](08-notifications.md)). The series **halts fail-closed** — `recurrence_next_run_at` cleared, `recurrence_halted_reason` recorded, `RECURRING_SERIES_HALTED` audit row — when the submitter's permission on the datasource disappears, expires, or loses the required capability/table coverage, when the SQL no longer re-parses, or when the datasource is deactivated. When `recurrence_until` passes, the series completes: the parent keeps status `APPROVED` with `recurrence_next_run_at = null` and clients derive "Series completed".

`submission_reason` is optional (default `USER_SUBMITTED`; the client-suppliable values are `AI_SUGGESTION` and `HISTORY_SUGGESTION`). The frontend sends `AI_SUGGESTION` when the submitted SQL came from applying an AI optimization suggestion in the editor (AF-451), and `HISTORY_SUGGESTION` when it came from applying an automatic suggestion mined from the organisation's approved history (#776) — the two are kept apart so the provenance of a draft stays legible in the audit trail. It is persisted on `query_requests.submission_reason` and recorded in the `QUERY_SUBMITTED` audit metadata (`"submission_reason"`). There is **no** separate "apply suggestion" endpoint — applying a suggestion just pre-fills the editor and reuses this endpoint. The system-only values `EMERGENCY_ACCESS` (stamped by the break-glass endpoint, AF-385) and `RECURRING` (stamped on occurrence rows by the recurring job, #627) are rejected here with `403 FORBIDDEN` so a client cannot pollute the audit trail with a system provenance.

<a id="resubmission"></a>
`resubmission_of` is optional (#1456): the id of the caller's own earlier query that this one replaces. The new query is an ordinary submission. It runs the whole pipeline and inherits nothing: no approval, AI result or routing decision. The link is display data, and no decision reads it. The target datasource may differ from the original's. The original must be the caller's own and `REJECTED`, `TIMED_OUT`, `FAILED` or `CANCELLED`. A query with requested changes stays `PENDING_REVIEW`, so cancel it before resubmitting. Refusals, decided before anything is stored:

- `404 RESUBMISSION_SOURCE_NOT_FOUND` — no such query, or it belongs to another user or organization, or its datasource is outside the caller's network zone. The answer is the same in every case.
- `422 RESUBMISSION_SOURCE_INVALID` — the original is in another status; `reason` holds that status. For an occurrence of a recurring series, in any status, `reason` is `RECURRING_OCCURRENCE`.

The `QUERY_SUBMITTED` audit row then carries `"trigger": "resubmission"` and `"resubmission_of_id"`. `POST /queries/break-glass` has no such field, and a [replay](#post-queriesidreplay--response-202) is not a resubmission. `POST /api-requests` takes the same field under the same rule.

**Client-context capture (AF-446).** On submission the backend captures the source IP (`X-Forwarded-For` first hop when it is an IP address literal, else remote address), the `User-Agent` header, and a CI/CD-origin flag, persisting them on `query_requests` for the context-aware routing conditions (`source_ip`, `user_agent`, `cicd_origin`). The CI/CD-origin flag is set when the request is authenticated via an API key **or** carries the optional **`X-AccessFlow-CI`** request header with a truthy value (`true` / `1` / `yes` / `ci` / `cicd`) — pipelines using a JWT instead of an API key set this header to opt into CI/CD-origin routing. See [docs/05-backend.md → "Policy-as-code routing engine"](05-backend.md#policy-as-code-routing-engine-af-379).

**Calling application (#938).** Every submission path (REST submit, break-glass, replay, the MCP `submit_query` tool) records *which application* submitted the query as `application_name` + `application_name_source` on `query_requests`, and every audit row written on the request carries the same pair in `metadata` (`application_name`, `application_name_source` = `api_key` \| `header`). Resolution, most trusted first:

1. The `application_name` stored on the **API key** that authenticated the request (source `API_KEY`). Trustworthy — it cannot be forged without the key — and it always wins: a named key's caller cannot relabel itself with the header.
2. Otherwise the optional **`X-AccessFlow-Application`** request header (source `HEADER`) — works for JWT sessions and unnamed keys, but is **entirely client-controlled**, so the UI labels it *Untrusted*. Trimmed; dropped when blank or containing control characters; truncated to 100 characters.
3. Otherwise nothing is recorded.

Identification and audit only — never an authorization input and not a routing operand (the same trust split as `cicd_origin`'s API-key vs `X-AccessFlow-CI` sources). The header is honoured on every endpoint, so rows the request writes elsewhere (API calls, deployments, request groups, admin actions) are attributable on the audit log too.

### POST /queries — Response 202 Accepted

```json
{
  "id": "uuid",
  "status": "PENDING_AI",
  "ai_analysis": null,
  "review_plan": {
    "requires_ai_review": true,
    "requires_human_approval": true,
    "min_approvals_required": 1
  },
  "estimated_review_completion": "2025-01-15T14:30:00Z"
}
```

`review_plan` and `estimated_review_completion` are returned as `null` until the review-plan resolution and SLA estimation features ship; the AI analyzer is triggered asynchronously and the persisted query starts in `PENDING_AI`.

**Errors:**
- `400 VALIDATION_ERROR` — request body missing `datasource_id` or `sql`.
- `403 DATASOURCE_ACCESS_DENIED` — the caller's permission on the datasource does not cover the statement (#1447). See [Permission refusal](#permission-refusal-403-datasource_access_denied) below. `QUERY_ADMIN` holders bypass this check.
- `403 FORBIDDEN` — `submission_reason` is one of the values reserved for the system (`RECURRING`, `EMERGENCY_ACCESS`).
- `404 DATASOURCE_NOT_FOUND` — datasource does not exist in the caller's organization, or — for non-admin callers — the caller has no unexpired permission for it, direct or through a group.
- `404 RESUBMISSION_SOURCE_NOT_FOUND`, `422 RESUBMISSION_SOURCE_INVALID` — `resubmission_of` was refused, see [above](#resubmission).
- `422 INVALID_SQL` — SQL did not parse, contained multiple statements without a `BEGIN/COMMIT` envelope, or classified as `OTHER`. The `detail` field carries the specific reason. On a MySQL or MariaDB datasource the metadata statements `SHOW TABLES`, `SHOW COLUMNS` / `SHOW FIELDS`, `SHOW INDEX` / `SHOW INDEXES` / `SHOW KEYS`, `SHOW CREATE TABLE` and `DESCRIBE` / `DESC` are accepted as `SELECT` (#1246) — with an optional `FULL` and a plain `LIKE 'pattern'` (letters, digits, `_`, `$`, `-`, `%`, `\`), no `WHERE`, no comments; the full grammar is in [docs/05-backend.md](05-backend.md#mysql--mariadb-metadata-statements-1246). Every other `SHOW` form, and all of them on any other engine, are refused as before — classified `OTHER`, or a parse failure. Distinct sub-cases include:
  - mixed SELECT with INSERT/UPDATE/DELETE inside a transaction → "Transactions cannot mix SELECT with INSERT/UPDATE/DELETE; submit them as separate query requests";
  - SELECT-only transaction → "SELECT statements do not require a transaction";
  - DDL inside a transaction → "DDL statements are not allowed inside a transaction";
  - `ROLLBACK` / `SAVEPOINT` / nested `BEGIN` inside a transaction → respective rejection;
  - unmatched `BEGIN` (no closing `COMMIT`) or unmatched `COMMIT` (no opening `BEGIN`);
  - MongoDB only (#1264) — a read, a DDL operation or `findOneAndUpdate` inside a write batch or transaction; a write carrying an option the engine does not honour (`collation`, `arrayFilters`, `hint`, `writeConcern`, …); an update that is not a non-empty document of `$` operators; a JSON `delete` element whose `limit` is not `0` or `1`, or a JSON `update` / `delete` element with no `q`; unbalanced brackets, an unterminated string or regex literal, a regex with an unescaped `/` inside a character class or spanning a line, or two values with no separator between them. Several MongoDB write statements are otherwise a valid batch, not a multi-statement error.
- `422 DATASOURCE_UNAVAILABLE` — datasource exists but is inactive.
- `422 DATA_CHANGE_UNRECORDABLE` — the datasource has the [data change ledger](#data-change-ledger-settings-1656) on with `reject_unrecordable`, and the statement's text shows that it cannot be recorded (#1683). `reason` is `UNSUPPORTED_STATEMENT` (a join, `WITH`, `USING`, `LIMIT`, …) or `UPSERT`; `detail` says what to write instead. Nothing is saved. Checked after the permission. What only the database can tell (too many rows, rows that can no longer be told apart because the table has no primary key or its key does not cover them, a storage engine without transactions, a MySQL or MariaDB view) still fails at execution. The same check runs for a replay.

#### Permission refusal (`403 DATASOURCE_ACCESS_DENIED`)

```json
{
  "title": "Forbidden",
  "status": 403,
  "detail": "Query references one or more tables that are not in the user's allow-list: public.orders",
  "error": "DATASOURCE_ACCESS_DENIED",
  "timestamp": "2026-12-28T10:15:30Z",
  "reason": "TABLE_NOT_ALLOWED",
  "datasource_id": "uuid",
  "capability": "READ",
  "objects": ["public.orders"],
  "requestable": true
}
```

| Property | Meaning |
|----------|---------|
| `reason` | Why the statement was refused; see the next table. |
| `datasource_id` | The datasource the statement was submitted against. |
| `capability` | What the statement needs: `READ` (SELECT), `WRITE` (INSERT / UPDATE / DELETE) or `DDL`. Present for every reason, not only `MISSING_CAPABILITY`. |
| `objects` | The refused names; `[]` for the first three reasons. |
| `requestable` | `true` when an approved access request (`POST /access-requests`) could cure the refusal. |

`detail` is localized and never contains the datasource id. The checks run in the order below and the first one that fails is the one reported.

| `reason` | Refused because | `objects` |
|----------|-----------------|-----------|
| `NO_ACTIVE_GRANT` | The caller has no active permission on the datasource. | `[]` |
| `GRANT_EXPIRED` | The caller's permission has expired. | `[]` |
| `MISSING_CAPABILITY` | The permission lacks `can_read`, `can_write` or `can_ddl`, whichever the statement needs. | `[]` |
| `TABLE_NOT_ALLOWED` | A table is outside `allowed_schemas` / `allowed_tables` (see [docs/05-backend.md → "Schema / table allow-list enforcement"](05-backend.md#schema--table-allow-list-enforcement)). | The tables outside the allow-list. |
| `TABLE_DENIED` | A table is on `denied_schemas` / `denied_tables` (#939); a denial beats the allow-list. | The denied tables. |
| `COLUMN_DENIED` | The statement reaches a column on `denied_columns` (#935), or could reach one. | The `denied_columns` entries concerned, which may include columns the statement does not mention. |
| `SHAPE_DENIED` | The permission has `denied_shapes` (#940), and the statement has one of them or could not be analysed. | The denied `QueryShape` names it has, in declaration order; all the denied shapes when it could not be analysed. |

- **`requestable` is `false`** when the statement hits any deny-list, even if an earlier check is the one reported, because an approved access request keeps the existing denials. It is also `false` when the caller has a direct permission with no expiry: approving a request would fail with `409 ACCESS_GRANT_ALREADY_EXISTS`. In both cases an administrator has to change the permission.
- **`NO_ACTIVE_GRANT` and `GRANT_EXPIRED` are rare here.** A caller with no unexpired permission normally gets `404 DATASOURCE_NOT_FOUND` before this check runs, so the API does not reveal that the datasource exists. The two reasons cover a permission that lapses while the request is being handled.
- **Table names come from the submitted statement**, never from the database catalog. On the relational engines they are normalised: `"Public"."Orders"` is returned as `public.orders`. `*` in `objects` is not a table: it means the statement reaches data it does not name, for example through `query_to_xml`.
- **Denied columns are the permission's own entries**, not the statement's spelling. `SELECT *` on a table with a denied column names that column, DDL names every denied column of the tables it touches, and a statement whose columns could not be analysed names every entry. Do not present them as columns the user wrote.

#### Transactional submissions

A request may bundle multiple data-modifying statements inside a `BEGIN; … COMMIT;` envelope so that they execute atomically against the customer database. The proxy recognises the following opening markers (case-insensitive, optional trailing `;`): `BEGIN`, `BEGIN WORK`, `BEGIN TRANSACTION`, `START TRANSACTION`. Recognised closing markers: `COMMIT`, `COMMIT WORK`, `COMMIT TRANSACTION`, `END`. Whitespace and SQL comments around the markers are tolerated.

Inside the envelope, every statement must classify as `INSERT`, `UPDATE`, or `DELETE`. Mixing SELECT with DML, SELECT-only transactions, DDL, `ROLLBACK`, `SAVEPOINT`, and nested `BEGIN` blocks are all rejected with HTTP 422 — see the error sub-cases above. The persisted `query_requests` row carries the original SQL text verbatim and a `transactional=true` flag (see [docs/03-data-model.md](03-data-model.md)). The representative `query_type` is the first inner statement's type. For the `has_where` routing condition, the envelope has a WHERE only when it contains an `UPDATE` or `DELETE` and every one of them has a `WHERE`: one filtered statement does not answer for an unfiltered one beside it, and an `INSERT`-only envelope has none. On execute, the proxy re-parses the SQL, opens a single JDBC connection with `autoCommit=false`, runs each inner statement, and commits — or rolls back atomically on any `SQLException`. `rows_affected` is the sum across inner statements.

**MongoDB (#1264).** A MongoDB datasource accepts the same envelope, and the alternative spelling `session.startTransaction(); … session.commitTransaction();`, around a batch of insert / update / replace / delete operations. Two things differ from the relational case. The representative `query_type` is the **strongest** write in the envelope (`DELETE` over `UPDATE` over `INSERT`), not the first. And the engine runs the batch as one MongoDB multi-document transaction, which needs a replica set or a sharded cluster: on a standalone server the execution fails before any write. Without an envelope, several MongoDB write statements are still accepted, but as a non-atomic batch with `transactional=false` — see [docs/05-backend.md → MongoDB engine](05-backend.md#mongodb-engine).

### POST /queries/break-glass — Emergency access (AF-385)

Executes a query **immediately**, bypassing AI analysis and human review, through all the usual proxy
guards (allow-list, masking, row-security, row caps). Gated by a per-user/per-datasource
`can_break_glass` grant — **required for everyone, including admins**. A justification is mandatory.
Opens a mandatory retrospective review and fans out to all org admins (incl. PagerDuty).

**Request Body**
```json
{ "datasource_id": "uuid", "sql": "SELECT …", "justification": "prod is on fire" }
```
`justification` is required (`@NotBlank`, max 4000); `sql` is required (max 100,000).

**Response 200** (synchronous — execution already ran, unlike normal submit's 202):
```json
{ "id": "uuid", "event_id": "uuid", "status": "EXECUTED", "rows_affected": 12, "duration_ms": 48 }
```
`status` is the executed query's terminal status (`EXECUTED` / `FAILED`); `event_id` is the opened
`break_glass_events` retro-review.

**Errors:** `400 VALIDATION_ERROR` (missing justification / sql / datasource_id) · `403
BREAK_GLASS_NOT_PERMITTED` (no effective `can_break_glass` grant, or the grant lacks the capability /
allow-list for the query) · `404 DATASOURCE_NOT_FOUND` · `422 INVALID_SQL` (unparseable / unsupported
type) · `422 DATASOURCE_UNAVAILABLE` (inactive).

The `403` here carries no `reason`, `objects` or `requestable`: break-glass has its own permission check
and does not use the [`DATASOURCE_ACCESS_DENIED`](#permission-refusal-403-datasource_access_denied) body
of `POST /queries` (#1447).

A `403`/`404` and the `422`s above are raised before anything is saved. A `422` raised while
executing — `ROW_SECURITY_UNREWRITABLE` (the row-security filter cannot be applied to the query), or
`INVALID_SQL` from the re-parse at execution — comes after the request and its retro-review row were
saved: the query is recorded `FAILED` (the statement did not run) and appears in the caller's query
history and in the admin break-glass log (`GET /admin/break-glass`) with its retro-review open. The
admins are notified as for any break-glass request (#1397). A break-glass request can only ever run
through this endpoint: `POST /queries/{id}/execute` refuses one with `409`.

### GET /me/break-glass — Break-glass eligibility (AF-385)

Returns the datasources the caller may currently break-glass on (non-expired `can_break_glass`
grants). Any authenticated role. Backs the editor's conditional "Emergency access" button.

**Response 200**
```json
{ "eligible_datasources": [{ "datasource_id": "uuid", "expires_at": "2026-12-31T23:59:59Z" }] }
```

### GET /me/access — The caller's own access (#1448)

Every active datasource the caller holds an unexpired grant on, directly or through a group. Any
authenticated user, no permission needed. The subject is always the authenticated user: no path,
query parameter or body names another one. An API key answers for the user who owns it. The list is
not paginated (one row per datasource, sorted by name). Read-only and not audited.

**Response 200**
```json
{
  "query_admin": false,
  "datasources": [
    {
      "datasource_id": "3b1c…",
      "name": "prod-orders",
      "db_type": "POSTGRESQL",
      "can_read": true,
      "can_write": true,
      "can_ddl": false,
      "can_break_glass": false,
      "expires_at": "2026-10-06T00:00:00Z",
      "jit_requestable": true,
      "sources": [
        { "kind": "DIRECT", "can_read": true, "can_write": true, "can_ddl": false,
          "can_break_glass": false, "expires_at": "2026-10-01T12:00:00Z",
          "access_request_id": "77aa…" },
        { "kind": "GROUP", "group_name": "analysts", "can_read": true, "can_write": false,
          "can_ddl": false, "can_break_glass": false, "expires_at": "2026-10-06T00:00:00Z" }
      ]
    }
  ]
}
```

- **`query_admin: true`** means the caller's role skips the per-datasource grant check, so they can
  submit against datasources that are not listed here. The list still holds only their grants, and on a
  listed datasource their `can_*` flags, allow-lists and denials are not consulted either.
- **`can_*` and `expires_at`** are the merged result of all sources, as enforcement computes it.
  `expires_at` is the latest expiry of any source, and absent when one of them never expires. A single
  capability can end earlier: in the example, write access ends with the direct grant on 1 October. Read each
  source's own `expires_at` for that.
- **`sources`** holds the caller's own grants, each with its own flags and expiry: the direct grant
  first, then group grants by group name. `kind` is `DIRECT` or `GROUP`. `group_name` is present only
  on a `GROUP` source, `access_request_id` only on a `DIRECT` source created by an approved access
  request.
- **`jit_requestable`** is `false` when the caller's direct grant has no expiry: approving an access
  request would then fail with `409 ACCESS_GRANT_ALREADY_EXISTS`.
- Fields without a value are omitted, not sent as `null`.
- When [network zones](07-security.md#network-zones-1423) are on, datasources the caller's network
  cannot reach are left out.

**Response 401:** no valid credentials.

### GET /me/access/datasources/{datasourceId} — The caller's own access on one datasource (#1448)

The row above plus the scope of the access. Same rules: any authenticated user, about themselves only,
not audited. For a caller with `query_admin: true` in the overview, the capabilities, allow-lists and
denials describe grants that are not consulted when they submit.

**Response 200**
```json
{
  "datasource_id": "3b1c…",
  "name": "prod-orders",
  "db_type": "POSTGRESQL",
  "can_read": true,
  "can_write": true,
  "can_ddl": false,
  "can_break_glass": false,
  "expires_at": "2026-10-06T00:00:00Z",
  "jit_requestable": true,
  "sources": [
    { "kind": "DIRECT", "can_read": true, "can_write": true, "can_ddl": false,
      "can_break_glass": false, "expires_at": "2026-10-01T12:00:00Z", "access_request_id": "77aa…" },
    { "kind": "GROUP", "group_name": "analysts", "can_read": true, "can_write": false,
      "can_ddl": false, "can_break_glass": false, "expires_at": "2026-10-06T00:00:00Z" }
  ],
  "allowed_schemas": { "unrestricted": true, "entries": [] },
  "allowed_tables": { "unrestricted": false,
                      "entries": [{ "value": "public.orders", "source_indexes": [0, 1] }] },
  "denied_schemas": [],
  "denied_tables": [],
  "denied_columns": [{ "value": "public.users.ssn", "source_indexes": [0] }],
  "restricted_columns": [],
  "denied_shapes": [{ "value": "CTE", "source_indexes": [1] }],
  "row_cap": { "value": 50, "source_indexes": [1] },
  "table_row_limits": [{ "schema": "public", "table": "orders", "max_rows": 10 }],
  "masked_columns": ["public.users.email"],
  "row_filtered_tables": ["orders"]
}
```

- **`source_indexes`** are zero-based positions in `sources` of the grants an entry comes from.
- **Scopes.** `unrestricted: true` means only that this one list is empty. The two allow-lists work
  together: when both are unrestricted every table is allowed, otherwise a table must be covered by an
  entry in one of them. In the example only `public.orders` can be queried. Denials from any source
  apply, whatever another source allows.
- **`restricted_columns`** can be queried, but their values come back as `***`. `denied_columns` cannot
  be queried at all.
- **`row_cap`** is the most rows a query returns when it touches no table in `table_row_limits`. Empty
  `source_indexes` mean the limit comes from the datasource or the deployment, not from a grant.
  A data budget can shorten a result further and is not shown.
- **`table_row_limits`** has one entry per schema and table, with the lowest limit that applies to the
  caller. An entry without `schema` covers the table in every schema. When several entries match a query
  the lowest applies, and it can only lower `row_cap`, never raise it.
- **`bytes_scanned_limit`** (`{ "value", "source_indexes" }`, BigQuery, Snowflake and Databricks only) is
  the limit set by the caller's grants. It is absent when no grant sets one, which does not mean there is
  no limit: the datasource can have its own, it is not shown here, and the lower of the two applies.
- **`masked_columns` and `row_filtered_tables` are names only**: columns that are masked for the caller,
  and tables of which they see only some rows. They cover masking and row-security policies as well as
  data-lifecycle rules (retention masks, soft-delete filters). `restricted_columns` are masked too and
  are not repeated in `masked_columns`.
- **These two lists and `table_row_limits` cover the whole datasource.** They are not narrowed to the
  tables the caller may query, so they can name an object outside the caller's scope.

**What is left out on purpose.** This is a separate, smaller response, not the admin one of
[`GET /admin/effective-access/users/{userId}/datasources/{datasourceId}`](#get-admineffective-accessusersuseriddatasourcesdatasourceid--effective-permission-explorer-946).
It never contains a policy or grant id, a masking strategy or its parameters, the masks that are
revealed to the caller, a row-security column, value or expression, the reason a policy matches
(`matched_by`), the name of a group that gives the caller no access here, or the caller's email and
display name.

**Response 401:** no valid credentials.
**Response 404:** `error: DATASOURCE_NOT_FOUND` when the caller holds no unexpired grant on the
datasource, and equally when it does not exist, is inactive, belongs to another organization or is
outside the caller's network zone. The cases are not told apart, and none of them is a `403`. A
`QUERY_ADMIN` holder without a grant gets the same 404; `query_admin` in the overview tells them why
they need none.

### GET /admin/break-glass — Break-glass log (AF-385)

Paginated, newest-first list of `break_glass_events` for the caller's organization (ADMIN/AUDITOR).
The log spans all three break-glass target kinds — queries (AF-385), API requests (AF-500), and
deployments (#692); exactly one of `queryRequestId` / `apiRequestId` / `deploymentRequestId` is set
per row. Query params: `status` (`PENDING_REVIEW` / `REVIEWED`), `datasourceId`, `userId`, `from`,
`to`, `page`, `size` (max 200) — `datasourceId` naturally matches only query rows. Each item
carries the target ids (plus `connectorId` / `pipelineId` for the non-query kinds and the executed
query's SQL + status for query rows), submitter, `on_behalf_of_user_id` (the human an agent broke
glass for via `X-AccessFlow-On-Behalf-Of`, #874; omitted for a human submission — #1129), datasource,
justification, and review fields.
Query rows also carry `sql_review_findings` (#864) — the deterministic SQL review findings recorded
when the emergency query was submitted, in the same rendered per-finding shape as
[`GET /queries/{id}`](#get-queriesid--response); an empty array for the non-query kinds and for a
clean or not-applicable evaluation. Break-glass bypasses the decision chain the `BLOCK` guard lives
in by design, so these findings never gated the execution — they are here for the retro-review, and
`GET /admin/break-glass/{id}` returns the same object.
`POST /admin/break-glass/{id}/acknowledge` (ADMIN, optional `{ "comment": "…" }`)
transitions `PENDING_REVIEW → REVIEWED` and audits `BREAK_GLASS_REVIEWED`. It rejects a
self-acknowledge with 403 `SELF_ACKNOWLEDGE_NOT_ALLOWED` — the submitter and the
`on_behalf_of_user_id` human (#1129) alike — and an already-reviewed event with 409
`BREAK_GLASS_ALREADY_REVIEWED`.

### GET /queries — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `status` | string | Filter by status enum value |
| `datasource_id` | UUID | Filter by datasource |
| `submitted_by` | UUID | Filter by submitter |
| `from` | ISO datetime | Created after |
| `to` | ISO datetime | Created before |
| `query_type` | string | SELECT, INSERT, UPDATE, DELETE, DDL |
| `application_name` | string | Exact match on the recorded calling application (#938; trimmed, blank = no filter) |
| `exclude_occurrences` | boolean | `true` leaves out the runs of recurring series (#1836; rows with a `recurring_parent_id`, #627); the series itself stays. Default `false`: every run is a row. Read the runs of one series through [`GET /queries/{id}/occurrences`](#get-queriesidoccurrences--response-200) |
| `q` | string | Matches the start of the query id; also matches the SQL text of listed queries the caller could open (#1477; max 100 characters, see below) |
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 100) |
| `sort` | string | `createdAt` or `id`, e.g. `createdAt,asc`; any other property is ignored (see **Sorting** under [General](#general)) |

The default order is newest first (`createdAt,desc`), then `id`. The SQL text is not sortable: a
caller who holds `QUERY_ADMIN` without `QUERY_VIEW_ALL` lists queries they cannot open, and the order
would reveal what their SQL contains.

**Searching with `q` (#1477).** `q` searches the rows the list would show without it: every query of the
organization for a holder of `QUERY_ADMIN`, and only their own for everyone else, reviewers included.
A row is kept when either rule matches:

- **Id:** the query id starts with the text. This applies to every listed row. The id is compared as
  it is displayed, dashes included, in either case. Text with any character other than a hexadecimal
  digit or `-` is not compared with the id.
- **SQL text:** the SQL contains the text. This applies only to listed rows the caller could open with
  `GET /queries/{id}`: their own, or every listed row for a holder of `QUERY_VIEW_ALL`. A caller who
  holds `QUERY_ADMIN` without `QUERY_VIEW_ALL` still lists every query, but `q` does not search the
  SQL of other people's queries for them.

Trimming, case, the literal `%`, `_` and `\`, and the `400` above 100 characters follow the shared
**Text filter** rule under [General](#general). The rows do not say which rule matched, and they
carry no SQL. `GET /queries/export.csv` does not take `q`.

The camelCase spellings `datasourceId`, `submittedBy` and `queryType` are still accepted as
deprecated aliases (they were the only bound names before the snake_case filters were wired up);
when a filter is sent under both spellings, the snake_case value wins. New clients should use the
snake_case names above. The same applies to `GET /queries/export.csv`.

Each row in the paginated response carries the summary fields shown on `QueryListPage`: `id`, `datasource`, `submitted_by`, `query_type`, `status`, `risk_level`, `risk_score`, `ai_failed`, `scheduled_for` (nullable ISO-8601 — non-null when the submitter requested a scheduled execution, so the frontend can render a clock indicator on the row), `recurring` (boolean — `true` when the row is a recurring-series parent, #627, so the frontend can render a repeat indicator), `recurring_parent_id` (nullable UUID — set on occurrence rows), `resubmission_of_id` (UUID of the query this one replaces, #1456; omitted when there is none), `created_at`, and — when one was recorded — `application_name` / `application_name_source` (`API_KEY` \| `HEADER`, #938). The full SQL text and AI analysis are only on `GET /queries/{id}`.

### GET /queries/export.csv — CSV export

Streams a CSV of query requests matching the same filter set as `GET /queries`, minus pagination
and the text search (`page`, `size` and `q` are ignored if supplied). Authorization is identical to
`GET /queries`: non-admin callers see only their own queries; admins may pass `submitted_by` to scope
to a specific user.
Results are ordered by `created_at DESC`, then `id` — the order of `GET /queries`.

**Query parameters** (all optional): `status`, `datasource_id`, `submitted_by` (admin-only
override), `from`, `to`, `query_type`, `application_name`, `exclude_occurrences` — same semantics as
`GET /queries`.

**Response**:
- `200 OK`
- `Content-Type: text/csv; charset=utf-8`
- `Content-Disposition: attachment; filename="queries-YYYYMMDD-HHmmss.csv"` (UTC timestamp).
- `X-AccessFlow-Export-Truncated: true` is set when the filter matches more than 50,000 rows;
  the body stops at 50,000 and the client should advise the user to apply tighter filters.

**Body** — RFC 4180 CSV with the header row:

```
id,created_at,query_type,status,ai_risk_level,ai_risk_score,datasource_id,datasource_name,submitter_email,submitter_display_name
```

Each subsequent row contains the same fields as `QueryListItemView`. `ai_risk_level` and
`ai_risk_score` are empty when no AI analysis has been recorded for the query. The SQL text is
**not** included — fetch `GET /queries/{id}` for the full SQL on a per-query basis.
`datasource_name`, `submitter_email` and `submitter_display_name` are text cells: see
**CSV responses** under [General](#general).

### GET /queries/{id} — Response

```json
{
  "id": "uuid",
  "datasource": { "id": "uuid", "name": "Production PostgreSQL" },
  "db_type": "POSTGRESQL",
  "submitted_by": { "id": "uuid", "email": "alice@company.com", "display_name": "Alice" },
  "application_name": "reporting-service",
  "application_name_source": "API_KEY",
  "sql_text": "UPDATE orders SET status = 'shipped' WHERE id = 123",
  "effective_sql": null,
  "query_type": "UPDATE",
  "status": "PENDING_REVIEW",
  "justification": "Customer support ticket #8821",
  "ai_analysis": {
    "risk_score": 42,
    "risk_level": "MEDIUM",
    "summary": "Single-row UPDATE with indexed WHERE clause. No issues detected.",
    "issues": [],
    "optimizations": [],
    "missing_indexes_detected": false,
    "affects_row_estimate": 1,
    "failed": false,
    "error_message": null
  },
  "cost_estimate": {
    "id": "uuid",
    "engine_id": "postgresql",
    "query_type": "UPDATE",
    "supported": true,
    "estimated_rows": 1,
    "affected_row_count": 1,
    "scan_type": "Index Scan",
    "estimated_cost": 8.29,
    "plan": { "operation": "Index Scan", "target": "orders", "estimated_rows": 1, "estimated_cost": 8.29, "detail": "(id = 123)", "children": [] },
    "raw_plan": "[...]",
    "unsupported_reason": null,
    "failed": false,
    "error_message": null,
    "duration_ms": 12,
    "estimated_bytes_scanned": null
  },
  "bytes_scanned_cap": null,
  "approval_prediction": {
    "id": "uuid",
    "probability": 0.78,
    "skipped": false,
    "skipped_reason": null,
    "failed": false,
    "created_at": "2025-01-15T10:00:20Z"
  },
  "review_decisions": [
    {
      "id": "uuid",
      "reviewer": {
        "id": "uuid",
        "email": "bob@company.com",
        "display_name": "Bob",
        "role": "REVIEWER"
      },
      "decision": "REJECTED",
      "comment": "Need a WHERE clause",
      "stage": 1,
      "decided_at": "2025-01-15T10:00:45Z"
    }
  ],
  "review_plan_name": "Production reviews",
  "approval_timeout_hours": 24,
  "matched_policy": {
    "policy_id": "uuid",
    "policy_name": "Block prod payroll deletes",
    "action": "AUTO_REJECT",
    "reason": "Payroll deletes require an out-of-band change request"
  },
  "decision_explanation": {
    "cause": "ROUTING_POLICY_REJECTED",
    "factors": []
  },
  "approved_by_grant": {
    "grant_id": "uuid",
    "approver_id": "uuid",
    "approver_email": "reviewer@company.com",
    "approved_at": "2026-07-01T09:00:00Z",
    "expires_at": "2026-07-01T13:00:00Z"
  },
  "previous_run_id": "uuid",
  "linked_tickets": [
    {
      "id": "uuid",
      "system": "SERVICENOW",
      "trigger_event": "QUERY_REJECTED",
      "external_key": "INC0010023",
      "url": "https://company.service-now.com/nav_to.do?uri=incident.do?sys_id=abc123",
      "status": "In Progress",
      "resolution": null,
      "created_at": "2025-01-15T10:01:00Z",
      "updated_at": "2025-01-15T11:20:00Z"
    }
  ],
  "sql_review_findings": [
    {
      "rule_id": "missing_where_on_update",
      "severity": "BLOCK",
      "statement_index": 0,
      "line_number": 1,
      "message": "UPDATE on orders has no WHERE clause and rewrites every row"
    }
  ],
  "scheduled_for": "2026-06-01T03:00:00Z",
  "recurrence_rule": null,
  "recurrence_until": null,
  "recurrence_next_run_at": null,
  "recurrence_halted_reason": null,
  "recurring_parent_id": null,
  "created_at": "2025-01-15T10:00:00Z",
  "updated_at": "2025-01-15T10:01:00Z"
}
```

`review_decisions[].reviewer.role` is the role the reviewer held **when deciding** — a system role (`ADMIN`, `REVIEWER`, …) or a custom role's name. It is stored with the decision in `review_decisions.reviewer_role_name` (#1368), so a later role change does not alter it. A decision recorded before that column existed has no stored role and shows the reviewer's current role instead. `on_behalf_of.role` is always the delegator's **current** role (#1312).

`review_progress` (#1312) is present only while the query is `PENDING_REVIEW` and its datasource's review plan has approver rules; in every other status the key is **omitted** (null fields are never sent as `null`). It is what the detail page's *Human review* timeline step renders, and it is the same for every caller who may read the query:

```json
"review_progress": {
  "current_stage": 1,
  "required_approvals": 2,
  "stages": [
    {
      "stage": 1,
      "approvals_granted": 1,
      "state": "CURRENT",
      "pending_approvers": [
        { "user": { "id": "uuid", "email": "carol@company.com", "display_name": "Carol", "role": "ADMIN" } },
        { "role": "REVIEWER" }
      ]
    }
  ]
}
```

- `required_approvals` is the per-stage minimum actually in force — a routing-policy or decision-hook override when one was recorded, otherwise the plan's `min_approvals_required`.
- `stages[].state` is `COMPLETED` (minimum reached), `CURRENT` (the lowest stage still short) or `UPCOMING`. `current_stage` is the `CURRENT` stage's number; in the narrow window where every stage has reached its minimum but the status has not moved yet, no stage is `CURRENT` and it falls back to the plan's highest stage.
- `pending_approvers` is **rule-level** and empty for a `COMPLETED` stage: a plan rule naming a user yields that `user`; a role rule yields the `role` name only (the other key is omitted in each case) — a role is never expanded into its members, so the submitter never receives the reviewer roster. A rule carrying both a user and a role lists both, as two entries, so the role stays listed after its named user drops out. A named user is omitted when inactive, when they are the submitter (or the human the query was submitted on behalf of), or when their approval at that stage is already recorded — their own or one cast under their delegated authority. A role rule is **not** removed when one of its members approves: it stays listed until the stage reaches `required_approvals`, because it means "one more approval from this role would count", not "this role has not voted".
- It is display data. Who may actually decide is still determined by the review service alone (datasource reviewer scope, `QUERY_REVIEW`, delegation), so a row here is not a guarantee of eligibility.

`matched_policy` is the routing policy that decided this query's routing (AF-379); `null` when no policy matched and the query fell through to the datasource's review plan. `policy_name` is `null` when the matched policy was later deleted. The frontend renders a "matched policy" alert on the detail page when this object is present. See [docs/05-backend.md → "Policy-as-code routing engine"](05-backend.md#policy-as-code-routing-engine-af-379).

`decision_explanation` (#1449) says why the query was approved automatically, rejected automatically or sent to review. It is recorded once, when that decision is made, and never recalculated: later policy changes, a re-run of a failed AI analysis and the reviewers' own decisions do not alter it. Every caller who may read the query gets the same value. Both fields hold only the values below, never free text, ids, policy conditions or thresholds; clients translate them.

`cause` is the one rule that decided:

| `cause` | Meaning |
|---------|---------|
| `ROUTING_POLICY_APPROVED` | A routing policy approved the query. |
| `ROUTING_POLICY_REJECTED` | A routing policy rejected the query. |
| `ROUTING_POLICY_REQUIRED_REVIEW` | A routing policy matched and the query needs a reviewer. This includes an `AUTO_APPROVE` policy whose approval was held back; `factors` then says by what. |
| `DECISION_HOOK_REJECTED` | The external decision hook rejected the query. |
| `DECISION_HOOK_REQUIRED_REVIEW` | The external decision hook escalated the query or required approvals. |
| `GRANT_PRE_APPROVED` | An access grant with query pre-approval covered the query (see `approved_by_grant`). |
| `REVIEW_PLAN_APPROVED` | The datasource's review plan approved the query without a reviewer. |
| `REVIEW_PLAN_REQUIRES_REVIEW` | No earlier rule decided and the query needs a reviewer: the review plan requires one, the datasource has no plan (`NO_REVIEW_PLAN`), or the plan's automatic approval was held back by one of the first four factors. |
| `AI_ANALYSIS_FAILED` | The AI analysis failed, so the query needs a reviewer. |
| `BYTES_SCANNED_CAP_REJECTED` | The bytes-scanned cap refused the query (see `bytes_scanned_cap`). |
| `DATA_BUDGET_REJECTED` | The submitter's data budget is used up and refuses further reads. |

`factors` lists what else contributed to the query needing a reviewer. It is always present, and empty for a query that was approved or rejected automatically:

| `factors[]` | Meaning |
|-------------|---------|
| `SQL_REVIEW_BLOCK` | A blocking SQL review finding held back an automatic approval (see `sql_review_findings`). |
| `BYTES_ESTIMATE_MISSING` | A bytes-scanned cap applies and there was no estimate to compare with it, which held back an automatic approval. |
| `DATA_BUDGET_EXHAUSTED` | The submitter's data budget is used up, which held back an automatic approval. |
| `DECISION_HOOK_FAILED` | The external decision hook gave no usable answer (it could not be reached, or its response was refused), so no automatic approval was possible. Listed even when the query needed a reviewer anyway. |
| `PRE_APPROVAL_WITHHELD` | The submitter holds a pre-approving access grant on the datasource, but pre-approval was not applied to this query. The API does not say why. Its absence does not mean there is no such grant: see below. |
| `PRE_APPROVAL_NOT_COVERING` | The submitter holds a pre-approving access grant on the datasource, but it does not cover this query's tables or statement type. |
| `NO_REVIEW_PLAN` | The datasource has no review plan. |

`PRE_APPROVAL_WITHHELD` and `PRE_APPROVAL_NOT_COVERING` do not cover every case in which a pre-approving grant went unused. Neither is reported when a routing policy, the decision hook or a failed AI analysis decided first, when one of the first four factors held the grant back (only that factor is listed), or when the statement could not be parsed again to check the grant's scope.

The key is **omitted** while the query is `PENDING_AI`, for a query cancelled before it was decided, for break-glass queries and recurring occurrences (neither goes through this decision), and for queries decided before this field existed.

`cost_estimate` is the query's persisted pre-flight cost / blast-radius estimate (AF-624), computed automatically and asynchronously right after submission — `null` while it is still being computed (typically only during `PENDING_AI`). `supported=false` with a localized `unsupported_reason` marks engines/statement shapes with no plan concept; `failed=true` with `error_message` marks a computation error. `affected_row_count` is the exact governed row count for UPDATE/DELETE (relational `SELECT COUNT(*)` rewrite, or the engine's native non-mutating count) and is `null` when the shape cannot be provably counted; `estimated_rows`/`scan_type`/`estimated_cost` come from the plan root, and `plan` reuses the dry-run endpoint's plan-node shape (row-security values are never exposed — see below) — see [POST /queries/dry-run](#post-queriesdry-run--response-200) and [docs/05-backend.md → "Automatic pre-flight cost estimate"](05-backend.md#automatic-pre-flight-cost-estimate-af-624). The `query.estimate_complete` WebSocket event signals completion. `estimated_bytes_scanned` (#941) is the warehouse engine's pre-flight scan estimate in raw bytes (BigQuery / Snowflake / Databricks) and is omitted for every other engine.

**Row-security values in `plan` / `raw_plan`.** The estimate is planned with the submitter's row-security values bound, but no value bound for the submitter is ever returned. On PostgreSQL a node's `detail` shows `$1…$n` placeholders when a generic plan of the same shape is available (#1093). Otherwise, and in `raw_plan`, each value is replaced with the literal marker `<row-security>` (#1094) — e.g. `((email)::text = '<row-security>'::text)`. A `detail` or `raw_plan` that might still carry a value in another form is `null` instead (#1092): `raw_plan` always on MongoDB, and all predicate text on Elasticsearch / OpenSearch, Snowflake and Databricks.

`bytes_scanned_cap` (#941) is the bytes-scanned cap that bound the submitter when the query left `PENDING_AI` — `{ "limit": 1000000000000, "source": "DATASOURCE" | "GRANT", "outcome": "WITHIN" | "EXCEEDED" | "NO_ESTIMATE_REVIEW" | "NO_ESTIMATE_REJECTED" }`, omitted when no cap applied. `EXCEEDED` and `NO_ESTIMATE_REJECTED` accompany status `REJECTED`; `NO_ESTIMATE_REVIEW` means an automatic approval was held for a person. A refusal by the re-check just before execution does not change this object: the query is `FAILED` and `error_message` names the estimate and the cap.

`approval_prediction` is the query's advisory approval-outcome prediction (AF-645) — the probability that a human reviewer approves it, computed from the organization's own decision history. It is a **triage signal only**: it never auto-approves, auto-rejects, or feeds the routing engine, grant coverage, or any other decision path, and clients must present it in neutral wording rather than as an instruction. The block is `null` until the asynchronous scoring pass persists a row (a query only ever gets one — auto-approved, auto-rejected, grant-covered and break-glass queries never reach review, so they never get scored at all). Once present, exactly one of three shapes applies: `probability` in `[0,1]` with `skipped=false, failed=false`; `skipped=true` with a `skipped_reason` machine token the client localizes — the closed set is `DISABLED` (the feature is switched off) and `MODEL_NOT_SERVING` (the org has too little history, the model failed its holdout quality gate, or it was trained against an older feature schema); or `failed=true`, the sentinel for an unexpected scoring error. `probability` is `null` on both sentinel shapes. The block is **omitted entirely** — not merely blanked — for callers who lack `QUERY_REVIEW` and for the query's own submitter, a reviewer reading their own request included: the prediction is a triage aid for whoever decides, and letting a submitter read the likely verdict on their own query would invite cancelling and resubmitting until it looks better. See [docs/05-backend.md → "Approval-outcome prediction"](05-backend.md#approval-outcome-prediction-af-645). The `query.prediction_complete` WebSocket event signals completion.

`approved_by_grant` is the provenance of a grant-covered auto-approval (#582); `null` for every query that was not auto-approved by a pre-approving JIT access grant. `grant_id` always reflects the query's persisted `approved_by_grant_id`; the approver fields (`approver_id`, `approver_email`, `approved_at` — the grant's final-stage approval) and `expires_at` are resolved from the grant row at read time and are `null` when the grant row or its approver is no longer resolvable. The frontend renders an "auto-approved under an access grant" alert on the detail page when this object is present. See [docs/05-backend.md → "Grant-covered query auto-approval"](05-backend.md#grant-covered-query-auto-approval-582).

`linked_tickets` lists the tickets auto-created in an external ticketing system (ServiceNow / Jira, AF-453) for this query's workflow events, oldest first — empty array when none. `system` is `SERVICENOW` | `JIRA`; `status` / `resolution` reflect the external system's labels as last synced by the [ticketing inbound webhook](08-notifications.md#ticketing-inbound-webhooks--bi-directional-sync-af-453).

`sql_review_findings` are the deterministic SQL review findings recorded for this query at submission (#864, epic #860) — the same per-finding shape as [`POST /sql-review/evaluate`](#post-sql-reviewevaluate--request-body-863), ordered statement → line, with `message` rendered into the caller's `Accept-Language` at read time from the stored `rule_id` + `args` (never from stored text). Always present: an empty array for a datasource the rule catalog does not cover, for an organization with no ruleset bound, and for a clean evaluation. `line_number` is omitted when unknown. A `BLOCK` finding here explains why the query could not auto-approve: it suppressed routing `AUTO_APPROVE`, the grant fast path and the plan's own approvals and forced `PENDING_REVIEW` — it never rejects, and a routing `AUTO_REJECT` still rejects. Findings are evaluated once, at submission, so they are present even when AI analysis was skipped or failed, and are **not** re-evaluated on reanalysis or for recurring occurrences. See the "Submission enforcement (#864)" paragraph of [docs/05-backend.md → Deterministic SQL review rules](05-backend.md#deterministic-sql-review-rules-sqlreview-862).

`application_name` / `application_name_source` (#938) are the calling application recorded at submission — `API_KEY` when it came from the authenticating key (trustworthy), `HEADER` when it came from the caller-supplied `X-AccessFlow-Application` header (client-controlled; the UI marks it *Untrusted*). Both omitted when none was recorded.

`effective_sql` is the statement **as it actually executed** (#937), read from the query's immutable `query_snapshots` row: the submitted SQL with row-security predicates and soft-delete rewrites spliced in, every bound value left as a `?` placeholder (predicate values such as user attributes are never stored). For a transactional `BEGIN; … COMMIT;` batch it holds every statement's effective form joined by `;` + newline (the envelope markers are not included). It is omitted (`null`) when no rewrite occurred, when the query has not executed, and always for engine-plugin datasources (MongoDB, Redis, …), which splice filters into native commands and have no redacted form. Frozen at execution time — editing or deleting a policy afterwards never changes it. Visible under the same rule as the rest of the detail (the submitter or a `QUERY_VIEW_ALL` holder).

`scheduled_for` echoes back the optional ISO-8601 instant supplied at submission; `null` for queries that are submitted for immediate review.

The recurrence block (#627): `recurrence_rule` / `recurrence_until` echo the submitted series definition (`null` for non-recurring queries). `recurrence_next_run_at` is the next occurrence the `RecurringQueryRunJob` will fire — `null` once the series has completed (`recurrence_until` passed), halted, or been cancelled. `recurrence_halted_reason` is a human-readable reason set only when the series was halted fail-closed (permission lost/expired, SQL no longer parses, datasource deactivated); `null` for an active, completed, or cancelled series. `recurring_parent_id` is set on **occurrence** rows and points at the series parent, letting clients render a "part of a recurring series" banner; occurrences are listed via [`GET /queries/{id}/occurrences`](#get-queriesidoccurrences--response-200).

`previous_run_id` is set on a successful execution when an earlier `EXECUTED` row exists for the same `(submitted_by, datasource_id, canonical_sql)` — the same submitter re-running the same query against the same datasource (whitespace, comments, and case are ignored). When non-null, clients should expose a "Compare to previous run" affordance and fetch [`GET /queries/{id}/diff`](#get-queriesiddiff--response-200) for the deltas. `null` for queries that have not yet executed, or whose canonical SQL has no prior match.

`status` is one of `PENDING_AI` | `PENDING_REVIEW` | `APPROVED` | `REJECTED` | `TIMED_OUT` | `EXECUTED` | `FAILED` | `CANCELLED`. `TIMED_OUT` is the terminal state for queries that exceeded the review plan's `approval_timeout_hours` without a human decision (see [03-data-model.md → Approval timeout](03-data-model.md#approval-timeout)); a query on a datasource with no review plan times out after the deployment's `accessflow.workflow.default-approval-timeout` instead (#1517). `review_plan_name` and `approval_timeout_hours` reflect the review plan attached to the datasource at the time of fetch (both `null` when no plan is configured — the deployment default then applies and is not echoed); they are populated for every query so clients can render "auto-rejects in N hours" hints, not just for `TIMED_OUT` rows.

The top-level `error_message` (distinct from `ai_analysis.error_message`) is `null` for every status except `FAILED`. On a `FAILED` execution it carries the **verbatim database/driver error** (e.g. `ERROR: invalid input value for enum query_status: "PENDING"`) so the detail page can show the real cause to the submitter / reviewer / admin who may read the query (AF-408). It is a persisted diagnostic on the caller's own query — not an RFC 9457 error envelope — so it is not subject to the "no internal details in API error responses" rule; the live execution `422 QUERY_EXECUTION_FAILED` still returns only the generic localized message plus `sqlState` / `vendorCode`. For a MongoDB write batch that failed part-way (#1264) the localized message itself — in both places — states which operations failed, how many others completed and how many documents the failed operation is known to have written (or, for a transaction, that it was rolled back — or that the commit outcome is unknown); the persisted `error_message` then adds the driver error for each failed operation.

Authorization: per the [docs/07-security.md role matrix](07-security.md#authorization--role-matrix), `ADMIN` and `REVIEWER` may read any query in the organization, while `ANALYST` and `READONLY` may only read queries they submitted themselves. Non-matching callers receive `404 QUERY_REQUEST_NOT_FOUND` (the response is identical to the "row does not exist" case, so callers cannot probe other users' query ids).

`GET /queries/{id}` additionally carries `escalated_at` (nullable timestamp — when the escalation
job raised the request, null if never) and `escalation_after_hours` (the plan's configured window,
null when escalation is off). The frontend renders an escalation banner while the request is still
`PENDING_REVIEW`.

It also carries `nudge_available_at` (#1455): the first instant at which
[`POST /queries/{id}/nudge`](#post-queriesidnudge--response-204) is allowed, which may already be in
the past. It is sent only to the submitter and only while the query is `PENDING_REVIEW`; otherwise
the key is omitted. `GET /api-requests/{id}` and `GET /deployment-requests/{id}` carry the same
field under the same rule. The list endpoints never do.

A [resubmitted](#resubmission) query links both ways (#1456). Each key is omitted when it does not
apply:

- `resubmission_of` — `{ "id", "status" }` of the query this one replaces.
- `resubmitted_as_id` — the newest query that replaces this one.

`GET /api-requests/{id}` carries the same two fields. They follow the detail read's own visibility
and widen nothing: a reader who may open this query but not the linked one sees only its id and
status.

### POST /queries/{id}/cancel — Response 204

Cancels a query that is still pending AI analysis or human review. The request body is empty.

Authorization: the original submitter may cancel the query (admins cannot cancel on behalf of someone else). **Exception — recurring series kill-switch (#627):** when the query has a `recurrence_rule`, any caller holding `QUERY_REVIEW` in the organization may also cancel it, stopping the whole series; the audit metadata carries `"cancelled_by_reviewer": true` when the canceller is not the submitter. Cancellation is permitted while `status` is `PENDING_AI` or `PENDING_REVIEW`, and additionally while `status` is `APPROVED` with a non-null `scheduled_for` (the deferred execution is cancelled before the scheduler fires) or a non-null `recurrence_rule` (the recurring series is stopped; already-executed occurrences are unaffected). Once the query reaches any other state it is no longer cancellable.

On success the query transitions to `CANCELLED`, a `QUERY_CANCELLED` audit row is written synchronously from the controller (capturing the caller's IP and User-Agent), and a `query.status_changed` WebSocket event is broadcast to subscribers.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `403 FORBIDDEN` — caller is not the original submitter (nor, for a recurring series, a `QUERY_REVIEW` holder).
- `404 QUERY_REQUEST_NOT_FOUND` — query does not exist in the caller's organization.
- `409 QUERY_NOT_CANCELLABLE` — query is no longer in a cancellable state. The response carries the offending `currentStatus` as an extension property. A scheduled `APPROVED` query that has already been sent to the target is not cancellable either (#1398): it may have run, and it moves to `FAILED` on its own if its outcome was not recorded.

### POST /queries/{id}/nudge — Response 204

Sends the reviewers of a query in `PENDING_REVIEW` the same `REVIEW_NUDGE` reminder that the review
plan's `nudge_interval_hours` sends, because the submitter asked for it (#1455). Request and response
bodies are empty. It works whether or not the plan has a nudge cadence.

**One reminder per cooldown.** A nudge is allowed once
`ACCESSFLOW_CORE_MANUAL_NUDGE_COOLDOWN` (default 4 hours) has passed since the later of the
submission and the last reminder. Manual and scheduled reminders share that clock
(`last_nudged_at`): a scheduled reminder starts the submitter's cooldown, and a manual one postpones
the next scheduled one. Two calls at the same moment send one reminder.

**It is only a reminder.** It decides nothing and changes nobody's right to decide. Neither the
submitter nor the human a service account submitted for receives it.

Authorization: the submitter only. There is no exception for reviewers or admins. On success a
`QUERY_REVIEW_NUDGED` audit row is written with `trigger: "manual"`.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `403 FORBIDDEN` — the caller may read the query but did not submit it.
- `404 QUERY_REQUEST_NOT_FOUND` — the query does not exist in the caller's organization, or the caller may not read it.
- `409 REVIEW_NUDGE_NOT_PENDING` — the query is not in `PENDING_REVIEW`.
- `429 REVIEW_NUDGE_TOO_SOON` — the cooldown has not passed. `Retry-After` holds the seconds left, rounded up, and the body names the instant:

```json
{
  "status": 429,
  "detail": "Reviewers were reminded recently, or the request is too new. Try again later",
  "error": "REVIEW_NUDGE_TOO_SOON",
  "nudge_available_at": "2026-12-28T14:00:00Z",
  "timestamp": "2026-12-28T12:30:00Z"
}
```

### GET /queries/{id}/occurrences — Response 200

Lists the executed occurrences of a recurring query series (#627) — the child `query_requests` rows created by the `RecurringQueryRunJob` — newest first. Standard pagination (`page` 0-indexed, `size` default 20, max 100). Returns an empty page for a non-recurring query or a series that has not fired yet.

```json
{
  "items": [
    {
      "id": "uuid",
      "status": "EXECUTED",
      "rows_affected": 12,
      "execution_duration_ms": 240,
      "executed_at": "2026-06-08T08:00:03Z",
      "error_message": null,
      "created_at": "2026-06-08T08:00:02Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`status` is `EXECUTED` or `FAILED` (an occurrence is created directly in `APPROVED` and executed in the same job tick, so other statuses are transient). `executed_at` is the execution completion instant; `error_message` carries the verbatim driver error for `FAILED` occurrences (same rules as the detail response). Each occurrence is a full query request — fetch `GET /queries/{occurrence_id}` / `GET /queries/{occurrence_id}/results` for its detail and result rows.

Authorization mirrors `GET /queries/{id}`: `ADMIN` and `REVIEWER` (`QUERY_VIEW_ALL`) may read any series in the organization; other callers only their own. Non-matching callers receive `404 QUERY_REQUEST_NOT_FOUND`.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `404 QUERY_REQUEST_NOT_FOUND` — query does not exist in the caller's organization, or the caller is not allowed to read it.

### POST /queries/{id}/reanalyze — Response 202

Re-runs AI analysis on a query whose previous AI analysis failed. The request body is empty.

Authorization: only `REVIEWER` or `ADMIN` may call this endpoint.

Behavior: the existing sentinel `ai_analyses` row (with `failed=true`) is removed, an `AiReanalysisRequestedEvent` is published, and the `ai` module's listener (`AiAnalysisListener.onReanalysisRequested`) runs the analysis asynchronously. The endpoint returns immediately with `202 Accepted`. The fresh analysis row is broadcast via the existing `ai.analysis_complete` WebSocket event when it succeeds; a re-run that fails again is recorded as a new failed analysis (and a `QUERY_AI_FAILED` audit row) with no WebSocket event of its own. The controller writes a `QUERY_AI_REANALYZE_REQUESTED` audit row synchronously (capturing the caller's IP and User-Agent).

Re-analysis is only valid when:
- the query is in `PENDING_REVIEW`, **and**
- a previous `ai_analyses` row exists with `failed=true`.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `403 FORBIDDEN` — caller is not a `REVIEWER` or `ADMIN`.
- `404 QUERY_REQUEST_NOT_FOUND` — query does not exist in the caller's organization.
- `409 QUERY_NOT_REANALYZABLE` — query is not in `PENDING_REVIEW`, or the previous analysis did not fail. The response carries the offending `currentStatus` as an extension property.

### POST /queries/{id}/replay — Response 202

Replays the immutable snapshot of an **executed** query against a different (test) datasource (AF-449). The target is named with the required query parameter `?targetDatasourceId={uuid}`; the request body is empty.

```
POST /api/v1/queries/{id}/replay?targetDatasourceId=2b1f…  → 202 Accepted
```

When a query reaches `EXECUTED`, AccessFlow writes an immutable `query_snapshots` row capturing the exact `sql_text`, the source datasource's schema fingerprint (`schema_hash`), the AI analysis, and the approval decisions as they stood at execution time. Replay loads that snapshot, validates that the target datasource is compatible, then **re-submits the exact SQL through the full review workflow** against the target — it never bypasses approval. The new query is created with the **caller** as submitter (so the self-approval guard still applies — a user cannot approve their own replay) and `scheduled_for` forced to `null`. The response is the standard `POST /queries` envelope (`id` = the **new** query request, `status` = `PENDING_AI`).

**Who may replay.** Replay hands the stored SQL to the caller as their own submission, so the caller must be allowed to read the source query: its submitter, a `QUERY_VIEW_ALL` holder (the `GET /queries/{id}` rule), or a `QUERY_ADMIN` holder. Anyone else gets `404 QUERY_SNAPSHOT_NOT_FOUND` — the answer for a query with no snapshot — before the target datasource is looked at.

Schema-compatibility gate (validated before re-submission):
- The target datasource must be the **same `db_type`** as the snapshot — replaying a `POSTGRESQL` query against a `MYSQL` datasource is rejected.
- Every table the snapshotted query references must **exist in the target** datasource (verified by a fresh introspection of the target). The full schemas need not match (a test DB legitimately diverges) — only the referenced tables must be present.
- If the target schema cannot be introspected, the replay is rejected (fail-closed) rather than skipping the check.

The replay is **distinctly audited**: a `QUERY_SUBMITTED` audit row is written on the **new** query id with metadata `{ "trigger": "replay", "original_query_id": "<id>", "source_datasource_id": "…", "target_datasource_id": "…", "source_schema_hash": "…", "target_schema_hash": "…" }` — mirroring the `trigger=scheduled` convention so an auditor can both distinguish a replay and see whether the schema drifted between source and target.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `403 DATASOURCE_ACCESS_DENIED` — the caller's permission on the target datasource does not cover the statement; same body as [`POST /queries`](#permission-refusal-403-datasource_access_denied).
- `404 QUERY_SNAPSHOT_NOT_FOUND` — no execution snapshot exists for the query (it never executed, or it is in another organization), or the caller may not read the query.
- `404 DATASOURCE_NOT_FOUND` — the target datasource does not exist in the caller's organization, or — for non-admin callers — the caller has no unexpired permission for it, direct or through a group.
- `422 REPLAY_SCHEMA_INCOMPATIBLE` — the target is a different engine, or is missing tables the query references. The response carries `missing_tables` (when applicable) as an extension property.
- `422 DATA_CHANGE_UNRECORDABLE` — the target's data change ledger cannot record the statement and refuses what it cannot record; same as [`POST /queries`](#post-queries--response-202-accepted).

### GET /queries/{id}/results — Response 200

```json
{
  "columns": [
    { "name": "id", "type": "int4", "restricted": false },
    { "name": "ssn", "type": "varchar", "restricted": true }
  ],
  "rows": [[1, "***"], [2, "***"]],
  "row_count": 2,
  "truncated": false,
  "truncated_reason": null,
  "page": 0,
  "size": 100
}
```

`truncated_reason` is `"ROW_LIMIT"` when the stored result hit the row cap, `"BYTE_LIMIT"` when it hit a per-result byte cap — `ACCESSFLOW_PROXY_EXECUTION_MAX_RESULT_BYTES` on the relational JDBC path (#49), or an engine's own equivalent, currently only `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_MAX_RESULT_BYTES` (#633), `"DATA_BUDGET"` when the submitter's remaining data-budget allowance (#942) was the binding cap on rows or bytes, and `null` when the result was not truncated (or was persisted before the field existed).

`columns[].restricted` is `true` when the column matched a `restricted_columns` entry on the caller's `(user_id, datasource_id)` permission row. The matcher (in priority order: `schema.table.column` → `table.column` → bare `column`) flags the column at proxy-result-set time, and the value in `rows` is replaced with `"***"` before persistence — the raw sensitive value is never written to `query_request_results.rows`. Frontends should render restricted columns with a visual marker (lock icon, muted styling) so the user understands the value was redacted.

### GET /queries/{id}/results/export — Signed result-set export (#626)

Downloads the persisted result snapshot (`query_request_results`) as a file, governed by the
datasource's result-export policies. Query parameter `format` is `CSV` (default) or `PDF`.
Authorization mirrors `GET /queries/{id}/results`: `QUERY_ADMIN` holders or the submitter; anyone else
receives `404 QUERY_REQUEST_NOT_FOUND`. Only `SELECT` queries with a persisted result are exportable —
`422 RESULTS_NOT_AVAILABLE` otherwise.

**Response 200:** the file bytes, `Content-Type: text/csv` or `application/pdf`,
`Content-Disposition: attachment; filename="query-results-<first8-of-id>-<yyyyMMddTHHmmssZ>.<ext>"`.
Like the compliance report export, the payload is signed — the response carries
`X-AccessFlow-Signature` (Base64 detached signature over the exact bytes),
`X-AccessFlow-Signature-Algorithm` (`SHA256withRSA`), `X-AccessFlow-Content-SHA256`, and
`X-AccessFlow-Export-Truncated: true` when the export hit the configured row cap
(`ACCESSFLOW_COMPLIANCE_RESULT_EXPORT_MAX_ROWS`, default 50 000 for CSV;
`ACCESSFLOW_COMPLIANCE_RESULT_EXPORT_MAX_PDF_ROWS`, default 5 000 for PDF) or a policy `row_cap`.

In the CSV, result cells and column names are text cells (see **CSV responses** under
[General](#general)): one that a spreadsheet could read as a formula carries a single quote in
front, so the file is not always an exact copy of the stored rows. The signature is over the file
as delivered.

When the effective policy mode is `WATERMARK` or `ROW_CAP`, the export is watermarked with the
exporter's email, the UTC timestamp, and the query request id — as a header and footer record in CSV,
and as document metadata plus a visible stamp in PDF. The watermark is baked into the bytes **before**
signing, so a stripped watermark invalidates the signature.

Every successful export writes a `RESULT_EXPORTED` audit row (format, row count, truncation,
watermark flag, applied policy ids, classifications present, content SHA-256). Exports whose result
contains classified columns additionally raise a `SENSITIVE_RESULT_EXPORTED` notification to
organization admins.

**Response 403:** the effective policy denies the export. `error: RESULT_EXPORT_DENIED`; the
`ProblemDetail` `detail` names the matched classifications when the deny was classification-driven.
**Response 404:** unknown query, foreign organization, caller not allowed to read it, or no
persisted result snapshot (mirrors `GET /queries/{id}/results`).
**Response 422:** the query is not a SELECT. `error: RESULTS_NOT_AVAILABLE`.

### GET /queries/{id}/results/export-decision — Response 200 (#626)

The caller's effective export decision for this query's results, server-computed from the datasource's
export policies and the classifications present in the persisted result. Backs the export button state
on the query detail page (disabled + tooltip when denied) and whether the results grid offers to copy whole
rows and columns. Same authorization and 404/422 semantics as
the export endpoint.

```json
{
  "allowed": true,
  "effective_mode": "ROW_CAP",
  "row_cap": 1000,
  "watermark": true,
  "policy_ids": ["uuid"],
  "classifications_present": ["PCI"]
}
```

`effective_mode` is the winning mode after most-restrictive-wins combination (`ALLOW` when no policy
applies). `row_cap` is `null` unless `effective_mode` is `ROW_CAP`. `watermark` is `true` for
`WATERMARK` and `ROW_CAP`. `classifications_present` lists the distinct `data_classification` values
matching the result's columns (table-level tags on the query's referenced tables classify every
returned column of that table; column-level tags match returned columns by name, case-insensitively).

### GET /queries/{id}/data-changes — Response 200 (#1656)

```json
{
  "values_readable": true,
  "entries": [
    {
      "id": "4c1e…",
      "statement_index": 0,
      "table_name": "public.accounts",
      "operation": "UPDATE",
      "row_count": 2,
      "primary_key_columns": ["id"],
      "after_state": "RECORDED",
      "state": "COMMITTED",
      "captured_at": "2026-12-24T09:00:00Z",
      "expires_at": "2027-12-24T09:00:00Z"
    }
  ]
}
```

Whoever may read the query may read this list; anyone else receives `404 QUERY_REQUEST_NOT_FOUND`.
`entries` is ordered by `captured_at`, then `statement_index`, and is empty when nothing was recorded.
`values_readable` says whether the caller may also read the rows below.

- `operation`: `UPDATE` or `DELETE`, as it ran.
- `after_state`: `RECORDED`, `NO_PRIMARY_KEY`, `PRIMARY_KEY_CHANGED` (values before only) or `DELETED`.
  Absent when the statement was not recorded.
- `unrecorded_reason`: present instead of `after_state` when the statement ran but its rows are not in
  the ledger: `UNSUPPORTED_STATEMENT`, `UNSTABLE_ROWS`, `NO_TRANSACTIONS`, `UPSERT`,
  `REQUEST_GROUP`, `TOO_MANY_ROWS`, `TOO_LARGE`, `ROWS_DIFFER` or `READ_FAILED` (see
  [05-backend.md → Data change ledger](05-backend.md#data-change-ledger-1656)). `row_count` is then the
  affected-row count, and the rows below are empty.
- `state`: `COMMITTED`, or `PENDING` when AccessFlow could not confirm that the change was committed:
  it may or may not have been applied.
- `purged_at`: present when an administrator purged the values early (#1680). `row_count` is unchanged,
  the rows below are empty and `readable_rows` is `0`.

### GET /queries/{id}/data-changes/{entryId} — Response 200 (#1656)

Query parameters `page` (default 0) and `size` (default 20, at most 100) are brought into range; the
response carries the ones used. `readable_rows` is how many rows the caller can page through: all of
`entry.row_count`, or fewer when the caller is the submitter and their row limit is lower.

```json
{
  "entry": { "id": "4c1e…", "table_name": "public.accounts", "row_count": 2 },
  "columns": [
    { "name": "id", "primary_key": true, "masked": false },
    { "name": "email", "primary_key": false, "masked": true },
    { "name": "balance", "primary_key": false, "masked": false }
  ],
  "rows": [
    { "before": ["1", "***", "100"], "after": ["1", "***", "0"], "changed": [false, false, true] },
    { "before": ["2", "***", null], "changed": [false, false, false] }
  ],
  "readable_rows": 2,
  "cut_by_budget": false,
  "page": 0,
  "size": 20
}
```

`entry` has the fields of the list above. Values are text, in column order; `null` is SQL `NULL`.
They were masked as the submitter's own results were when the query ran, before they were stored, so
every reader sees the same. `changed` was decided on the real values, so it is also set for a masked
column. `after` is absent when the row has
no recorded values afterwards; with `after_state` `RECORDED` that means the row was not found again.

Columns in the submitter's `denied_columns` are not recorded, so they appear in neither response.

Each page the submitter reads counts towards their data budgets on the datasource, and holds no more rows
than what is left of them covers; `cut_by_budget` is then `true`. Each page anyone else reads is audited
as `DATA_CHANGE_VALUES_READ`: when the audit row cannot be written, the request fails and returns no
values.

| Status | `error` | When |
|---|---|---|
| 403 | `DATA_CHANGE_VALUES_FORBIDDEN` | the caller may read the query but not the values: those are for `QUERY_ADMIN` holders and for the submitter, who also needs `can_read` on the datasource |
| 404 | `QUERY_REQUEST_NOT_FOUND` | the query does not exist or the caller may not read it |
| 404 | `DATA_CHANGE_NOT_FOUND` | the query has no such record, or its retention ended (`expires_at` has passed) |
| 409 | `DATA_BUDGET_EXHAUSTED` | the caller is the submitter and has used up a data budget of the datasource |

### GET /queries/{id}/diff — Response 200

Returns the deltas between the current query's outcome and the most recent prior `EXECUTED` run linked via `previous_run_id`. Useful for rendering a "Compare to previous run" panel on the query detail page (AF-361). The endpoint is only meaningful once the query itself has executed — call it from the detail page when `status == EXECUTED && previous_run_id != null`.

Authorization mirrors `GET /queries/{id}`: `ADMIN` and `REVIEWER` may read any query's diff in the organization, while `ANALYST` and `READONLY` may only read diffs for queries they submitted themselves. Non-matching callers receive `404 QUERY_REQUEST_NOT_FOUND`.

```json
{
  "current_run_id": "uuid",
  "previous_run_id": "uuid",
  "rows_affected_delta": 2,
  "execution_ms_delta": -20,
  "row_count_delta": 2
}
```

Each delta is `current - previous`. A positive value means the new run returned more rows / took longer; a negative value means fewer / faster.

- `rows_affected_delta` — difference of `query_requests.rows_affected`. `null` when either run did not record a row count (rare — should only happen for queries that failed before reporting one).
- `execution_ms_delta` — difference of `query_requests.execution_duration_ms`. `null` under the same conditions as above.
- `row_count_delta` — difference of `query_request_results.row_count`. Only populated when **both** runs are `SELECT` queries **and** both have a persisted result snapshot. `null` for non-SELECT diffs (UPDATE/INSERT/DELETE/DDL) and when either result row has been pruned.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `404 QUERY_REQUEST_NOT_FOUND` — query does not exist in the caller's organization, or the caller is not allowed to read it.
- `404 QUERY_DIFF_NOT_AVAILABLE` — query exists but has no linked previous run (i.e. `previous_run_id IS NULL`, or the row it pointed to has been deleted). The response carries `queryRequestId` as an extension property.

### POST /queries/analyze — Request Body

```json
{
  "datasource_id": "uuid",
  "sql": "SELECT * FROM users"
}
```

**Response 200:**
```json
{
  "risk_score": 75,
  "risk_level": "HIGH",
  "summary": "SELECT * returns all columns including sensitive fields. No LIMIT clause.",
  "issues": [
    {
      "severity": "HIGH",
      "category": "SELECT_STAR",
      "message": "SELECT * returns all columns including potentially sensitive data",
      "suggestion": "Specify only the columns you need: SELECT id, name, email FROM users"
    },
    {
      "severity": "MEDIUM",
      "category": "NO_LIMIT",
      "message": "Query has no LIMIT clause and could return millions of rows",
      "suggestion": "Add LIMIT 1000 or a WHERE clause to restrict results"
    }
  ],
  "missing_indexes_detected": false,
  "affects_row_estimate": null,
  "optimizations": [
    {
      "type": "REWRITE",
      "title": "Select explicit columns instead of *",
      "rationale": "Avoids returning sensitive columns and reduces payload size.",
      "sql": "SELECT id, name, email FROM users LIMIT 1000"
    }
  ]
}
```

`optimizations` (AF-451) carries concrete, dialect-aware suggestions — `type` is `INDEX` (an index-definition statement) or `REWRITE` (an equivalent, more efficient query). Each `sql` is a ready-to-run statement the editor can load via the **"Apply as draft"** button; applying it pre-fills the editor and the user submits it through `POST /queries` with `submission_reason=AI_SUGGESTION`. The array is empty when the model finds no worthwhile optimization (and on older / custom analyzer prompts that omit the field). The same `optimizations` array appears on the persisted analysis in `GET /queries/{id}`.

**Errors:** AI is optional, so a target without it is an ordinary answer, not a failure (#580): `409 AI_ANALYSIS_DISABLED` when the datasource has `ai_analysis_enabled = false`, `409 AI_NOT_CONFIGURED` when it is on but no usable AI configuration is bound (none, a deleted one, one of another organization, or one without the API key its provider needs). In addition to `503 AI_PROVIDER_UNAVAILABLE` (provider call failed) and `422 AI_RESPONSE_INVALID` (unparseable response), this endpoint enforces the per-organization AI guardrails (AF-55) — `429 AI_RATE_LIMIT_EXCEEDED` (per-minute request cap; the `ProblemDetail` carries `limit` and `retryAfterSeconds`) and `429 AI_BUDGET_EXCEEDED` (monthly token budget exhausted). The same two 429s apply to `POST /queries/generate-sql`, and the async submitted-query analysis records a sentinel `CRITICAL` analysis row instead. When the per-minute limit cannot be checked because Redis is unreachable, both endpoints answer `503 AI_PROVIDER_UNAVAILABLE` with the localized detail `error.ai_rate_limiter_unavailable` (en: "AI analysis is temporarily unavailable. Try again in a moment.") and the AI call is not made; a submitted query records a sentinel row summarised `AI rate limiter unavailable` and goes to human review.

**Same inputs as the submitted analysis.** The preview is given what the analysis after submission
gets, including a pre-flight cost estimate from a governed dry-run of the statement as the caller.
Nothing is persisted, and the estimate is left out when the engine has no plan, the caller may not
run the statement, or the dry-run fails. One input exists only after submission: the exact
affected-row count of an `UPDATE` / `DELETE`. The two are separate model calls, so the scores can
still differ slightly.

### POST /queries/dry-run — Request Body

```json
{
  "datasource_id": "uuid",
  "sql": "SELECT * FROM users WHERE age > 21"
}
```

Returns a **non-committing dry-run** (AF-445): the engine's execution plan and a best-effort estimated row impact, produced **without executing or mutating data** and **without creating a `query_request`**. Like the sample-rows path, it applies full governance — the caller must have datasource access, the referenced tables must be inside their allow-list with the matching capability, and the caller's row-security predicates are injected so the plan reflects the governed query. The statement timeout reuses `ACCESSFLOW_PROXY_EXECUTION_STATEMENT_TIMEOUT`; SELECT dry-runs prefer the read replica when one is configured.

**Response 200 (supported engine):**
```json
{
  "supported": true,
  "engine_id": "postgresql",
  "query_type": "SELECT",
  "estimated_rows": 1000,
  "estimated_bytes_scanned": null,
  "plan": {
    "operation": "Seq Scan",
    "target": "users",
    "estimated_rows": 1000.0,
    "estimated_cost": 25.5,
    "detail": "(age > 21)",
    "children": [],
    "attributes": { "Schema": "public", "Startup Cost": "0.0", "Plan Width": "72" }
  },
  "raw_plan": "[ { \"Plan\": { … } } ]",
  "unsupported_reason": null,
  "duration_ms": 12
}
```

The dialect EXPLAIN is non-executing: PostgreSQL `EXPLAIN (FORMAT JSON)`, MySQL/MariaDB `EXPLAIN FORMAT=JSON`, Oracle `EXPLAIN PLAN FOR` + `PLAN_TABLE`, SQL Server `SET SHOWPLAN_ALL ON` (over a plain `Statement` — see the AF-762 note below), MongoDB `explain` (queryPlanner verbosity), Couchbase / Neo4j `EXPLAIN`, Elasticsearch/OpenSearch `_validate/query?explain`, Snowflake `EXPLAIN USING TABULAR`, Databricks `EXPLAIN COST`, BigQuery a native dry-run job. `plan` is a recursive node tree (`operation`, `target`, `estimated_rows`, `estimated_cost`, `detail`, `children`, `attributes`); `estimated_rows`/`plan`/`raw_plan` are individually nullable when an engine's plan does not expose them.

**Native plan fields (#1341).** `attributes` is an ordered string→string map of the engine's remaining plan fields for that node, keyed by the engine's own field name — never translated, and empty (`{}`) when the engine reports none. What it carries per engine:

| Engine | `attributes` keys |
|---|---|
| MySQL / MariaDB | table access: `partitions`, `access_type`, `possible_keys`, `key`, `used_key_parts`, `key_length`, `ref`, `rows_examined_per_scan` / `rows`, `rows_produced_per_join`, `filtered`, `using_index`, `using_index_condition`, `read_cost` / `eval_cost` / `prefix_cost`, …; structural steps: `select_id`, `using_filesort`, `using_temporary_table`, `dependent`, `cacheable`, `query_cost`, … |
| PostgreSQL | `Parent Relationship`, `Join Type`, `Strategy`, `Schema`, `Alias`, `Index Name`, `Scan Direction`, `Startup Cost`, `Plan Width`, `Parallel Aware`, `Workers Planned`, … |
| Oracle | `object_owner`, `object_type`, `optimizer`, `bytes`, `cpu_cost`, `io_cost`, `time`, `partition_start`, `partition_stop`, `partition_id`, … |
| SQL Server | `LogicalOp`, `Type`, `EstimateIO`, `EstimateCPU`, `AvgRowSize`, `EstimateExecutions`, `Parallel`, `Warnings` |
| MongoDB | `indexName`, `direction`, `isMultiKey`, `isUnique`, `isSparse`, `isPartial`, `sortPattern`, … |
| Couchbase | `namespace`, `bucket`, `scope`, `keyspace`, `index`, `index_id`, `using`, optimizer `cardinality` / `cost` / `size`, … |
| Neo4j | `planner`, `runtime`, their `-impl` / `-version` forms, `batch-size`, … |
| Snowflake | `partitionsAssigned`, `partitionsTotal`, `bytesAssigned`, `alias` |

A row ending in "…" lists the common keys, not all of them. Elasticsearch / OpenSearch nodes carry `{}`; Databricks and BigQuery return no plan tree at all. **`attributes` never holds predicate text or a row-security value** — conditions stay in `detail` and `raw_plan`, the only plan text the row-security redaction masks or drops. (MongoDB's `limitAmount` / `skipAmount` are the statement's own figures.)

The MySQL / MariaDB tree keeps the plan's own nesting: `query_block` → `ordering_operation` / `grouping_operation` → `nested_loop` → table accesses, with subqueries and unions as child blocks (before #1341 every table was a direct child of the root).

`plan_table` is the engine's native tabular plan. It is present only for MySQL and MariaDB — like every null field it is omitted from the response, not sent as `null`:

```json
"plan_table": {
  "columns": ["id", "select_type", "table", "partitions", "type", "possible_keys", "key", "key_len", "ref", "rows", "filtered", "Extra"],
  "rows": [["1", "SIMPLE", "orders", "p2025", "range", "idx_created", "idx_created", "5", null, "40", "30.00", "Using index condition; Using filesort"]]
}
```

`columns` are the server's own names; a cell is `null` for SQL `NULL`. It comes from a second, plain `EXPLAIN` (the JSON form has no `select_type` or `Extra`) and is best-effort — absent when the server refuses it, or answers with anything but the classic columns (a server set to `explain_format=TREE` or `JSON` returns plan text there). MariaDB lists `partitions` and `filtered` only under `EXPLAIN PARTITIONS` / `EXPLAIN EXTENDED`, so there the two columns are fetched with their own statements and merged in. `estimated_bytes_scanned` (AF-634) is the warehouse engine's native pre-flight scan estimate in raw bytes — BigQuery reports the dry-run job's `totalBytesProcessed` (the on-demand billing basis), Snowflake the EXPLAIN GlobalStats `bytesAssigned` after partition pruning, Databricks the optimized plan's top-level `Statistics` `sizeInBytes` — and is `null` for engines without one.

**Response 200 (engine without a plan concept):**
```json
{
  "supported": false,
  "engine_id": "redis",
  "query_type": null,
  "estimated_rows": null,
  "estimated_bytes_scanned": null,
  "plan": null,
  "raw_plan": null,
  "unsupported_reason": "Dry-run is not supported for the redis engine",
  "duration_ms": 0
}
```

Redis, Cassandra/ScyllaDB, DynamoDB, and custom JDBC drivers degrade gracefully with `supported: false` and a localized `unsupported_reason`. Four further cases return the same envelope rather than an error (AF-762):

- **SQL Server under row security.** SHOWPLAN is only reachable over a plain `Statement`, which cannot carry the bound parameters a row-security policy contributes, so the plan is unavailable for that caller (`unsupported_reason` names row security as the cause). Real execution of the same query is unaffected.
- **A transactional `BEGIN; … COMMIT;` envelope.** An envelope has no single statement to plan; it is refused before reaching any dialect planner.
- **A MySQL / MariaDB metadata statement** (#1246). `SHOW …` and `DESCRIBE` have no execution plan; the response is `supported: false` without contacting the database, and the automatic pre-flight estimate of such a query is recorded as unsupported, not failed.
- **A multi-operation MongoDB batch without an envelope** (#1264). A batch has no single plan either. Row security is still applied first, so a batch containing an operation it cannot filter is rejected with `422 ROW_SECURITY_UNREWRITABLE` rather than reported as unsupported. A MongoDB batch *inside* an envelope is transactional and falls under the previous bullet.

**Response 403:** Caller lacks the capability or allow-list entry for a referenced table. `error: FORBIDDEN`.
**Response 404:** Datasource not found or not accessible. `error: DATASOURCE_NOT_FOUND`.
**Response 422:** SQL could not be parsed (`error: INVALID_SQL`), or the dry-run failed against the customer database.

### POST /sql-review/evaluate — Request Body (#863)

Deterministic SQL review (epic #860): evaluates the SQL against the ruleset resolved for the datasource — the ruleset bound to the datasource's `environment`, else the organization-wide default, else no rules — and returns one finding per rule violation per statement. This is the editor's live-lint endpoint: it is called on a debounce as the author types, so it is **read-only** (no `query_sql_review_findings` row, no `audit_log` row, no event, no AI call) and cheap (no schema introspection, no customer-database connection). See [docs/05-backend.md → Deterministic SQL review rules](05-backend.md#deterministic-sql-review-rules-sqlreview-862) for the rule catalog and resolution semantics.

```json
{
  "datasource_id": "uuid",
  "sql": "DELETE FROM payroll.salaries"
}
```

`datasource_id` is required; `sql` is required and at most 100 000 characters.

**Authorization.** Exactly as `POST /queries/analyze` and `POST /queries/dry-run`: the caller must be able to see the datasource (a direct or group permission, or `QUERY_ADMIN`). A datasource the caller cannot see is reported as **404** `DATASOURCE_NOT_FOUND`, never 403 — the endpoint must not reveal a datasource's ruleset to a user who cannot reach the datasource.

**Response 200:**

```json
{
  "applicable": true,
  "findings": [
    { "rule_id": "dml_without_transaction", "severity": "WARN", "statement_index": 0, "line_number": 1, "message": "The data change is not wrapped in a BEGIN ... COMMIT transaction" },
    { "rule_id": "missing_where_on_delete", "severity": "BLOCK", "statement_index": 0, "line_number": 1, "message": "DELETE on payroll.salaries has no WHERE clause and removes every row" },
    { "rule_id": "protected_table", "severity": "BLOCK", "statement_index": 0, "line_number": 1, "message": "The statement touches protected table payroll.salaries (matches payroll.*)" }
  ]
}
```

- `applicable` is `false` — with an empty `findings` list — for a datasource whose engine the rule catalog does not cover (every engine plugin: MongoDB, Redis, Cassandra, Elasticsearch, DynamoDB, Neo4j, Snowflake, BigQuery, Databricks, Couchbase). Only the in-process relational dialects (PostgreSQL, MySQL, MariaDB, Oracle, SQL Server, `CUSTOM`) are evaluated; an unsupported engine never fails closed.
- `findings` is ordered by `statement_index`, then `line_number` (unknown last), then `rule_id` — which is why `dml_without_transaction` leads the example above. `severity` is `WARN` or `BLOCK` (`OFF` rules are never evaluated). `statement_index` is the zero-based statement inside a `BEGIN … COMMIT` envelope (`0` for a single statement). `line_number` is the one-based line of the offending construct and is **absent** for every member of a transaction envelope and for constructs JSqlParser gives no position for.
- `message` is rendered server-side from the rule's message key and the finding's arguments in the **request locale** (the caller's preferred language, else `Accept-Language`, else English) — clients never format rule messages themselves.

**Response 400:** `VALIDATION_ERROR` — missing `datasource_id`, blank `sql`, `sql` over 100 000 characters, or a body that does not deserialize (a non-UUID `datasource_id`).
**Response 404:** `DATASOURCE_NOT_FOUND` — the datasource is missing, in another organization, or not visible to the caller.
**Response 422:** `INVALID_SQL` — the SQL did not parse, or is a multi-statement input outside a `BEGIN … COMMIT` envelope. An unparseable query is a 422, never an empty (clean-looking) finding list. One kind of statement does return an empty list by design: a MySQL / MariaDB metadata statement (`SHOW TABLES`, `SHOW COLUMNS`, `SHOW INDEX`, `SHOW CREATE TABLE`, `DESCRIBE` — #1246) is valid SQL with no syntax tree for a rule to walk, so it answers `applicable: true` with no findings. The same holds for `POST /admin/sql-review-rules/test` with a `MYSQL` or `MARIADB` dialect.

### GET /sql-review/rules — Response 200 (#863)

The caller's organization's rule catalog: the built-in rules in catalog order, localized in the request locale, followed by the organization's enabled custom rules (#1009) in rule-id order. Requires `SQL_REVIEW_MANAGE`; the admin ruleset editor renders its severity table from it. `default_severity` is the severity a rule runs at when the resolved ruleset has no config row for it. `custom` is `true` for an organization-defined rule (`rule_id` = `custom_<slug>`), whose `name` and `description` are returned as their author wrote them — not localized — and whose `params` is always empty. A custom rule with no description omits the `description` key (null fields are not serialized).

```json
[
  {
    "rule_id": "select_star",
    "category": "PERFORMANCE",
    "default_severity": "WARN",
    "name": "SELECT *",
    "description": "The select list is a bare * with no explicit column list; every column is fetched, including ones added later.",
    "params": [],
    "custom": false
  },
  {
    "rule_id": "protected_table",
    "category": "DATA_PROTECTION",
    "default_severity": "BLOCK",
    "name": "Protected table",
    "description": "The statement touches a table matching one of the organisation's protected-table patterns.",
    "params": [
      { "key": "globs", "required": true, "defaults": [], "value_pattern": "[A-Za-z0-9_$*.-]+" }
    ],
    "custom": false
  },
  {
    "rule_id": "custom_no_dblink",
    "category": "STATEMENT_SAFETY",
    "default_severity": "BLOCK",
    "name": "No dblink",
    "description": "Cross-database calls bypass review on the remote side.",
    "params": [],
    "custom": true
  }
]
```

`category` is one of `STATEMENT_SAFETY`, `PERFORMANCE`, `SCHEMA_CHANGE`, `DATA_PROTECTION`. `params` describes the rule's list-valued parameters: `key` is the JSON key inside a rule config's `params` object, `required` whether a config that supplies the rule must supply a non-empty list (a required param with non-empty `defaults` may still be omitted — `disallowed_function.names` defaults to `pg_sleep`, `sleep`, `benchmark`, `load_file`), and `value_pattern` the whole-string regular expression every entry must match. Sixteen of the eighteen rules take no params.

**Response 403:** `FORBIDDEN` — caller lacks `SQL_REVIEW_MANAGE`.

### POST /queries/generate-sql — Request Body

Natural-language → query generation (AF-335, AF-439). Applies to **every** engine, not just SQL:
the draft is produced in the datasource engine's native query language (SQL, SQL++, PartiQL, MongoDB
shell/JSON, CQL, Elasticsearch Query DSL, redis-cli, Cypher). Requires the datasource to have
`text_to_sql_enabled = true` and a bound `ai_config_id` (the same AI configuration used for risk
analysis). The returned `sql` is a **draft** — nothing is persisted or executed. The user reviews/edits
it and submits it through `POST /api/v1/queries`, where engine validation (JSqlParser for SQL, the
engine plugin's parser for NoSQL), permission checks, AI risk analysis and human review still apply.

```json
{
  "datasource_id": "uuid",
  "prompt": "I want to see order numbers for the last 5 days"
}
```

`prompt` is required (`@NotBlank`, max 4000 chars).

**Response 200:**
```json
{
  "sql": "SELECT order_number FROM orders WHERE created_at >= now() - interval '5 days'",
  "ai_provider": "ANTHROPIC",
  "ai_model": "claude-sonnet-4-20250514",
  "prompt_tokens": 320,
  "completion_tokens": 28,
  "syntax": "sql"
}
```

`syntax` is the editor syntax id for the draft, matching the frontend `engineModes` ids
(`sql` / `shell` / `json` / `cli` / `cql` / `query_dsl` / `cypher` / `sqlpp` / `partiql`) — the editor
mounts the matching CodeMirror mode for the inserted draft. For a `MONGODB` datasource it is `shell`
for a `db.coll.find({…})` draft or `json` for a JSON command document.

**Errors:**
- `400 VALIDATION_ERROR` — blank/oversized prompt or missing `datasource_id`.
- `400 TEXT_TO_SQL_NOT_CONFIGURED` — no `ai_config` is bound to the datasource.
- `409 AI_NOT_CONFIGURED` — one is bound, but it was deleted, belongs to another organization, or lacks the API key its provider needs (#580). The response does not say which.
- `409 TEXT_TO_SQL_DISABLED` — the datasource has `text_to_sql_enabled = false`.
- `422 AI_RESPONSE_INVALID` — the provider returned no usable query, or the draft did not parse for the engine. The `ProblemDetail` carries a `reason` property with the specific cause (e.g. `Generated query did not parse for MONGODB: …`, `AI response was not valid JSON: …`) so the editor can tell the user what went wrong; the backend also logs it at `WARN`.
- `429 AI_RATE_LIMIT_EXCEEDED` — the organization exceeded its per-minute AI request limit (`accessflow.ai.rate-limit.requests-per-minute`, AF-55). The `ProblemDetail` carries `limit` and `retryAfterSeconds` properties.
- `429 AI_BUDGET_EXCEEDED` — the organization has consumed its monthly AI token budget (`accessflow.ai.rate-limit.tokens-per-month`, AF-55).
- `503 AI_PROVIDER_UNAVAILABLE` — the provider call failed, or the AF-55 per-minute limit could not be checked because Redis was unreachable (its own detail; logged at `WARN`; the underlying message is not surfaced to the client).

---

## Review Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/reviews/pending` | List all query requests awaiting the current user's review |
| `POST` | `/reviews/{queryId}/approve` | Approve a query request |
| `POST` | `/reviews/{queryId}/reject` | Reject a query request |
| `POST` | `/reviews/{queryId}/request-changes` | Request changes from submitter before re-submission |
| `POST` | `/reviews/{queryId}/decide` | Commit an approve/reject from a one-tap push action; requires a step-up token (AF-444) |
| `POST` | `/reviews/bulk` | Apply the same decision to a batch of queries; returns per-row outcomes |
| `GET` | `/review-plans` | List all review plans |
| `GET` | `/review-plans/templates` | List built-in review plan templates |
| `GET` | `/review-plans/approver-role-service-accounts` | Count active service accounts per role, for approver-rule warnings *(REVIEW_PLAN_MANAGE)* (#1131) |
| `POST` | `/review-plans` | Create a new review plan *(ADMIN only)* |
| `PUT` | `/review-plans/{id}` | Update a review plan *(ADMIN only)* |
| `DELETE` | `/review-plans/{id}` | Delete a review plan *(ADMIN only)* |

Review-plan bodies additionally accept two optional escalation knobs (#622), both nullable with
**null meaning off** so existing plans are unaffected:

| Field | Rules |
|---|---|
| `escalation_after_hours` | Optional, 1–8760, and must be **strictly less than** `approval_timeout_hours` — a longer window can never fire, because `QueryTimeoutJob` auto-rejects first (HTTP 400 `ILLEGAL_REVIEW_PLAN`). Hours a request may sit in `PENDING_REVIEW` before it is escalated to the reviewers at its current stage plus org admins. Omit or send `null` to disable. |
| `nudge_interval_hours` | Optional, 1–8760. Hours between reminders to the reviewers at the request's current stage. Omit or send `null` to disable. |

Both are echoed on every review-plan response. On `PUT`, an explicit `null` **clears** the setting —
these are the only two review-plan fields where null is meaningful rather than "leave unchanged", so
escalation can be switched back off. Escalation is **notify-only** — neither field is read by any
eligibility path, so a request that has been escalated is still decidable by exactly the same people
as before.

Out-of-office delegation of review duty is documented separately under
[Review Delegation Endpoints](#review-delegation-endpoints-622).

All `/reviews/*` endpoints require `REVIEWER` or `ADMIN` role. The submitter of a query is **never** allowed to approve, reject, or request changes on it (HTTP 403, regardless of role). Reviewers must additionally match a `review_plan_approvers` row at the query's *current* stage.

`min_approvals_required` on the review plan is interpreted **per stage**: each stage must collect that many `APPROVED` decisions before the next stage's approvers are considered current. A single `REJECTED` decision at any stage transitions the query to `REJECTED`. `REQUESTED_CHANGES` is recorded but does not transition the query — it remains in `PENDING_REVIEW` until another decision is made.

### GET /reviews/pending — Query Parameters

Standard pagination (`page`, `size`) plus an optional `sort` (e.g. `sort=createdAt,desc` — the entity property name, not the `created_at` wire field). Only `createdAt` and `id` are sortable; any other property is ignored (see **Sorting** under [General](#general)). Without `sort` the order is `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. `total_elements` is an upper bound: the current-stage check runs after each page is loaded, so a page may hold fewer rows than `size`. Result is filtered to queries the caller can act on at the current stage; queries the reviewer can see but cannot yet act on (e.g. they're a stage-2 approver and stage 1 is still pending) are omitted.

**Response 200:**

```json
{
  "content": [
    {
      "id": "uuid",
      "datasource": { "id": "uuid", "name": "Production PostgreSQL" },
      "submitted_by": { "id": "uuid", "email": "alice@company.com" },
      "sql_text": "UPDATE orders SET status = 'shipped' WHERE id = 123",
      "query_type": "UPDATE",
      "justification": "Customer support ticket #8821",
      "ai_analysis": {
        "id": "uuid",
        "risk_level": "MEDIUM",
        "risk_score": 42,
        "summary": "Single-row UPDATE with indexed WHERE clause."
      },
      "approval_probability": 0.78,
      "current_stage": 1,
      "review_progress": {
        "current_stage": 1,
        "stage_position": 1,
        "total_stages": 2,
        "required_approvals": 2,
        "approvals_granted": 1,
        "approvers": [
          { "id": "uuid", "email": "bob@company.com", "display_name": "Bob", "role": "REVIEWER" }
        ]
      },
      "created_at": "2025-01-15T10:00:00Z",
      "sql_review_blocking_count": 1
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`review_progress` (#1363) is where the row stands at the stage it is waiting on, so the queue can
show "1 of 2 approvals" and who gave them without opening the request. It is omitted when the
datasource's review plan has no approver rules.

- `required_approvals` is the routing-policy or decision-hook override when one was recorded for
  the query, otherwise the plan's `min_approvals_required` — the same value as
  `review_progress.required_approvals` on [GET /queries/{id}](#get-queriesid--response).
- `current_stage` is the plan stage number, equal to the row's own `current_stage`.
  `stage_position` is its 1-based position among the plan's `total_stages` stages; the two differ
  when stage numbers have gaps, and "Stage X of Y" should be built from the position.
- `approvals_granted` counts `APPROVED` decisions at the current stage only. Approvals that
  completed an earlier stage are not included, and neither is a `REQUESTED_CHANGES` decision.
- `approvers` are the reviewers behind those approvals, in decision order. `role` is the role held
  when approving (the current role for an approval older than #1368), as on
  `review_decisions[].reviewer`; a delegator's `role` is their current one. An approval given
  under an out-of-office delegation (#622) carries `on_behalf_of` — the delegator, in the same shape. A reviewer whose
  account no longer resolves is counted in `approvals_granted` but left out of the list; a
  delegator who no longer resolves leaves the approver listed without `on_behalf_of`.
- Display data only: it never decides who may review. The detail endpoint's `review_progress` is
  the fuller view (every stage, and the approver rules still waiting); the queue row is computed
  from the same current stage and the same approval count, so the two cannot disagree.

The decisions, the routing overrides and the approvers' user records are each read once for the
whole page, and a review plan once per distinct datasource on it — never once per row.

`sql_review_blocking_count` (#864) is how many deterministic SQL review findings fired at `BLOCK`
severity for the row — the signal that the query could not auto-approve and is in front of a human
because of a rule the organization wrote down; `0` when none. Resolved for the whole page in one
grouped count, not one query per row. The findings themselves, with localized messages, are on
[GET /queries/{id}](#get-queriesid--response) as `sql_review_findings`.

`approval_probability` is the advisory approval-outcome prediction (AF-645) for the row, in `[0,1]` —
the same triage signal as `approval_prediction.probability` on [GET /queries/{id}](#get-queriesid--response),
and equally never an input to any decision path. It is `null` when the query has not been scored yet
or its persisted prediction is a skipped / failed sentinel; the queue simply shows no badge in that
case, and the detail endpoint carries the reason. The whole page is resolved in one batch lookup, so
adding the field costs no extra query per row.

### POST /reviews/{queryId}/approve — Request Body

```json
{
  "comment": "Looks good — single row, indexed WHERE clause, justification matches ticket."
}
```

`comment` is optional. When the per-stage threshold is met AND it's the last stage, the query transitions to `APPROVED`. Otherwise it stays `PENDING_REVIEW` (more approvers needed at this stage, or higher stages remain).

### POST /reviews/{queryId}/reject — Request Body

```json
{
  "comment": "Please add a more specific WHERE clause. The current one could match multiple rows."
}
```

`comment` is **required** (≥ 1 non-whitespace character, ≤ 4,000 characters) — an empty or missing comment returns HTTP 400 `VALIDATION_ERROR`. The query is immediately transitioned to `REJECTED`. The persisted comment surfaces in the rejected stage of the timeline on `/queries/:id` so the submitter sees the reason without scraping the audit log.

### POST /reviews/{queryId}/request-changes — Request Body

```json
{
  "comment": "Please narrow the WHERE clause to the specific order id."
}
```

`comment` is **required** (≥ 1 non-whitespace character, ≤ 4,000 characters; HTTP 400 `VALIDATION_ERROR` if blank or missing). The decision is recorded with type `REQUESTED_CHANGES`; the query remains in `PENDING_REVIEW` so the submitter (or another reviewer) can act on the comment. The frontend renders a "Changes requested" alert at the top of `/queries/:id` whenever the latest `review_decisions[]` entry has `decision: REQUESTED_CHANGES` and the query is still `PENDING_REVIEW`.

### POST /reviews/{queryId}/decide — Request Body

The one-tap push decision endpoint (AF-444). Only approve and reject are available from push — request-changes stays an in-app action.

```json
{
  "decision": "APPROVE",
  "comment": "Looks good.",
  "step_up_token": "<single-use-token-from-/auth/step-up>"
}
```

`decision` is `APPROVE` or `REJECT` (required). `comment` is optional (≤ 4,000 characters). `step_up_token` is **required** — the single-use token from `POST /auth/step-up`, bound to the caller; a missing/expired/foreign token returns HTTP 401 `STEP_UP_REQUIRED`. On success the decision goes through the **same** `ReviewService` path as the in-app endpoints — the self-approval guard (HTTP 403 when the caller is the submitter, regardless of channel), reviewer-eligibility, and status guards all apply. The decision is audited as `QUERY_APPROVED` / `QUERY_REJECTED` with metadata `channel=PUSH, step_up=true`. **Response 200** mirrors `POST /reviews/{queryId}/approve`.

## Web Push Endpoints (AF-444)

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/push/vapid-public-key` | Returns the deployment VAPID public key (`{ "public_key": "<base64url>" }`) so the browser can create a subscription |
| `POST` | `/push/subscriptions` | Store (or refresh) the caller's push subscription for this device → 201 |
| `DELETE` | `/push/subscriptions` | Remove the caller's push subscription for this device → 204 (idempotent) |

All three require an authenticated user; subscriptions are always scoped to the caller. `POST /push/subscriptions` body mirrors the browser's `PushSubscription.toJSON()`:

```json
{
  "endpoint": "https://fcm.googleapis.com/fcm/send/…",
  "keys": { "p256dh": "<base64url>", "auth": "<base64url>" },
  "user_agent": "Mozilla/5.0 …"
}
```

`DELETE /push/subscriptions` takes `{ "endpoint": "https://…" }`. Web-push delivery itself is server-initiated when a query becomes ready for review — it is not a REST endpoint. See [docs/08-notifications.md](08-notifications.md) → "Web Push".

### POST /reviews/bulk — Request Body

```json
{
  "query_ids": ["uuid", "uuid", "uuid"],
  "decision": "APPROVED",
  "comment": "Looks good — single-row, indexed WHERE."
}
```

- `query_ids` is **required** (1–100 entries; HTTP 400 `VALIDATION_ERROR` if empty or > 100).
- `decision` is **required**; one of `APPROVED`, `REJECTED`, `REQUESTED_CHANGES`.
- `comment` is optional for `APPROVED`, **required** for `REJECTED` and `REQUESTED_CHANGES` (≤ 4,000 characters). A blank comment on a non-approve decision returns HTTP 400 `VALIDATION_ERROR`.

The same shared `comment` is recorded against every successful row.

**Response 200:**

```json
{
  "results": [
    {
      "query_request_id": "uuid",
      "status": "SUCCESS",
      "decision": "APPROVED",
      "resulting_status": "APPROVED",
      "decision_id": "uuid",
      "idempotent_replay": false
    },
    {
      "query_request_id": "uuid",
      "status": "FORBIDDEN",
      "error_code": "REVIEWER_NOT_ELIGIBLE",
      "error": "You are not eligible to review this query at the current stage"
    },
    {
      "query_request_id": "uuid",
      "status": "INVALID_STATE",
      "error_code": "QUERY_NOT_PENDING_REVIEW",
      "error": "Query is not pending review"
    },
    {
      "query_request_id": "uuid",
      "status": "NOT_FOUND",
      "error_code": "QUERY_REQUEST_NOT_FOUND",
      "error": "Query request not found"
    }
  ]
}
```

Per-row `status` semantics:

| `status` | When |
|---|---|
| `SUCCESS` | The decision was recorded; `decision`, `resulting_status`, and `decision_id` are populated. `idempotent_replay = true` when the same reviewer previously submitted the same decision at the same stage. |
| `FORBIDDEN` | Self-approval blocked, caller is not an eligible approver at the row's current stage, or caller's role lacks `REVIEWER`/`ADMIN` access. `error_code` is `FORBIDDEN` or `REVIEWER_NOT_ELIGIBLE`. |
| `INVALID_STATE` | The query is no longer `PENDING_REVIEW`. `error_code` is `QUERY_NOT_PENDING_REVIEW`. |
| `NOT_FOUND` | The query does not exist or belongs to another organization. `error_code` is `QUERY_REQUEST_NOT_FOUND`. |

**Partial failures do not roll back successful rows** — each row is evaluated independently against the same per-row guards as the single-row endpoints. Each `SUCCESS` row publishes the same domain events (`ReviewDecisionMadeEvent` plus `QueryApprovedEvent` / `QueryRejectedEvent` as applicable), so audit-log writes and notifications fire exactly as they would for a sequence of single-row calls.

Whole-batch validation errors (empty list, oversized list, missing required comment for `REJECTED` / `REQUESTED_CHANGES`) return HTTP 400 `VALIDATION_ERROR` without partial application.

### Common Response Body (approve / reject / request-changes)

```json
{
  "query_request_id": "uuid",
  "decision_id": "uuid",
  "decision": "APPROVED",
  "resulting_status": "APPROVED",
  "idempotent_replay": false
}
```

`idempotent_replay` is `true` if the same reviewer submitted the same decision at the same stage previously (the existing decision is returned unchanged). The unique index `(query_request_id, reviewer_id, stage)` enforces single-decision-per-stage at the database level.

### Common Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Comment missing on `request-changes` |
| 401 | `UNAUTHORIZED` | Missing or invalid JWT |
| 403 | `FORBIDDEN` | Caller is the submitter (self-approval blocked) |
| 403 | `REVIEWER_NOT_ELIGIBLE` | Caller is not an approver at the current stage |
| 404 | `QUERY_REQUEST_NOT_FOUND` | Query doesn't exist or belongs to a different organization |
| 409 | `QUERY_NOT_PENDING_REVIEW` | Query is not in `PENDING_REVIEW` (already terminal, or still in `PENDING_AI`) |
| 409 | `ILLEGAL_STATUS_TRANSITION` | Lower-level state-machine guard fired |

### GET /review-plans

Returns every review plan visible to the caller's organization (no pagination — picker-friendly). Authenticated users in the org can read; only `ADMIN` can mutate.

**Response 200:**

```json
{
  "content": [
    {
      "id": "uuid",
      "organization_id": "uuid",
      "name": "PII writes",
      "description": "All writes against PII tables",
      "requires_ai_review": true,
      "requires_human_approval": true,
      "min_approvals_required": 1,
      "approval_timeout_hours": 24,
      "auto_approve_reads": false,
      "notify_channels": [],
      "approvers": [
        { "user_id": null, "role": "REVIEWER", "stage": 1 }
      ],
      "created_at": "2026-05-01T00:00:00Z"
    }
  ]
}
```

### POST /review-plans — Request Body *(ADMIN only)*

```json
{
  "name": "PII writes",
  "description": "All writes against PII tables",
  "requires_ai_review": true,
  "requires_human_approval": true,
  "min_approvals_required": 1,
  "approval_timeout_hours": 24,
  "auto_approve_reads": false,
  "notify_channels": [],
  "approvers": [
    { "user_id": null, "role": "REVIEWER", "stage": 1 }
  ]
}
```

Validation: `name` non-blank, ≤255 chars; `description` ≤2000; `min_approvals_required` 1–10; `approval_timeout_hours` 1–8760. Each approver must specify `user_id` OR `role` (`role` must be `ADMIN` or `REVIEWER`); `stage` ≥ 1. When `requires_human_approval=true` at least one approver is required.

**Response 201**: full review plan body (same shape as `GET /review-plans/{id}`); `Location` header points to the new resource.

**Response 409:** Another review plan in the organization already uses that name (`error: REVIEW_PLAN_NAME_ALREADY_EXISTS`).

### GET /review-plans/{id}

Returns a single review plan in the caller's organization. 404 if missing or in another organization.

### PUT /review-plans/{id} — Request Body *(ADMIN only)*

Same shape as `POST` but every field is optional. When `approvers` is provided, the entire approver set is replaced atomically; omit it to keep the existing approvers.

### DELETE /review-plans/{id} *(ADMIN only)*

Returns 204 on success. Returns **409 `REVIEW_PLAN_IN_USE`** if any datasource still references the plan; reassign datasources to a different plan before deletion. Approver rows attached to the plan are removed inside the same transaction.

### GET /review-plans/templates

Returns the built-in review plan templates. Available to any authenticated user (no `ADMIN` role required). Templates are static constants compiled into the backend; they are not persisted as DB rows and are global (no org scoping). Names and descriptions are English defaults — frontends typically render `admin.review_plans.templates.<key>.{name,description}` i18n keys instead.

The `defaults` object mirrors the `POST /review-plans` request body minus `name`, `description`, and `notify_channels`, so the frontend can spread it directly into the create-plan form. The `approvers` list never includes a `user_id` (templates pre-fill only `role` + `stage`, since users are organization-scoped).

**Response 200:**

```json
{
  "content": [
    {
      "key": "STRICT_WRITES_2_APPROVALS",
      "name": "Strict — writes need 2 approvals",
      "description": "AI required, two reviewers must approve every write.",
      "defaults": {
        "requires_ai_review": true,
        "requires_human_approval": true,
        "min_approvals_required": 2,
        "approval_timeout_hours": 24,
        "auto_approve_reads": false,
        "approvers": [
          { "role": "REVIEWER", "stage": 1 },
          { "role": "REVIEWER", "stage": 2 }
        ]
      }
    },
    {
      "key": "LENIENT_READS_AUTO_APPROVED",
      "name": "Lenient — reads auto-approved",
      "description": "Low/medium-risk reads are auto-approved; writes need one reviewer.",
      "defaults": {
        "requires_ai_review": true,
        "requires_human_approval": true,
        "min_approvals_required": 1,
        "approval_timeout_hours": 24,
        "auto_approve_reads": true,
        "approvers": [{ "role": "REVIEWER", "stage": 1 }]
      }
    },
    {
      "key": "AI_ONLY_NO_HUMAN",
      "name": "AI-only — no human approval",
      "description": "AI analyzes every query; no human reviewer is required.",
      "defaults": {
        "requires_ai_review": true,
        "requires_human_approval": false,
        "min_approvals_required": 1,
        "approval_timeout_hours": 24,
        "auto_approve_reads": false,
        "approvers": []
      }
    },
    {
      "key": "STANDARD_AI_PLUS_ONE_REVIEWER",
      "name": "Standard — AI + 1 reviewer",
      "description": "AI plus a single reviewer; low/medium-risk reads auto-approved.",
      "defaults": {
        "requires_ai_review": true,
        "requires_human_approval": true,
        "min_approvals_required": 1,
        "approval_timeout_hours": 24,
        "auto_approve_reads": true,
        "approvers": [{ "role": "REVIEWER", "stage": 1 }]
      }
    }
  ]
}
```

### GET /review-plans/approver-role-service-accounts *(REVIEW_PLAN_MANAGE)*

Counts the **active** service accounts (`principal_type = SERVICE_ACCOUNT`, [22-service-accounts.md](22-service-accounts.md)) in the caller's organization, grouped by effective role name. The effective name is the assigned role's name, or the legacy system-role column for a row not yet linked to a role. A role-targeted approver rule expands to every holder of the role, service accounts included. The review-plan editor uses this to warn on each rule whose role would make an agent an eligible approver (#1131).

It sits behind `REVIEW_PLAN_MANAGE`, not `USER_MANAGE`, so an operator who may edit plans but not users still sees the warning. Roles held by no active service account are omitted. `items` are ordered by `role_name`. Clients match a rule's role to `role_name` case-insensitively, the same way rule expansion does.

**Response 200:**

```json
{
  "items": [
    { "role_name": "REVIEWER", "service_account_count": 2 },
    { "role_name": "Triage bots", "service_account_count": 1 }
  ]
}
```

**Response 403:** caller lacks `REVIEW_PLAN_MANAGE`.

### Review-plans Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure on the request body |
| 403 | `FORBIDDEN` | Caller is not an `ADMIN` (mutations only) |
| 404 | `REVIEW_PLAN_NOT_FOUND` | Plan does not exist or is in another organization |
| 409 | `REVIEW_PLAN_IN_USE` | One or more datasources still reference the plan |
| 409 | `REVIEW_PLAN_NAME_ALREADY_EXISTS` | Another plan in the organization already uses that name |
| 422 | `ILLEGAL_REVIEW_PLAN` | Approver configuration invalid, etc. |

---

## Review Delegation Endpoints (#622)

Out-of-office delegation. A reviewer names a **delegate** for a time window; while the window is
open the delegate is an eligible approver **everywhere the delegator was** — query review
(`/reviews`), governed API-request review (`/reviews?tab=api`), and grouped requests
(`/request-groups/reviews`). Decisions taken under a delegation record **both** identities: the
acting reviewer in `reviewer_id` and the delegator in `on_behalf_of_user_id`.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/me/review-delegations` | Delegations the caller granted **and** delegations granted to the caller |
| `GET` | `/me/review-delegations/candidates` | Colleagues the caller may name as their delegate |
| `POST` | `/me/review-delegations` | Create a delegation naming a delegate and a window |
| `DELETE` | `/me/review-delegations/{id}` | Revoke a delegation the caller granted |
| `GET` | `/admin/review-delegations` | Org-wide read for oversight *(`QUERY_ADMIN`)* |

The `/me/*` endpoints require no role or permission — delegating your own review duty is a
self-service action available to any authenticated user. Holding a review permission is what makes a
delegation *do* anything; a delegation from a user who has none simply resolves to no eligibility.

### Invariants

These are enforced in the service layer, not the UI:

- **A delegation never grants a permission.** The delegate still needs `QUERY_REVIEW` /
  `API_REQUEST_REVIEW` in their own right. Delegation widens *which requests* an already-permitted
  reviewer may act on, never *whether* they may review at all.
- **The self-approval ban covers both identities.** A delegate can never decide their own request,
  and can never use a delegation from user A to decide a request **A** submitted. Such a request
  does not appear in the delegate's queue and returns HTTP 403 if decided directly.
- **No transitivity.** Delegation resolves exactly one hop: if A delegates to B and B delegates to
  C, C gains nothing from A.
- **Both parties must be active.** A delegation stops resolving the moment either the delegator or
  the delegate is deactivated, without waiting for a cleanup job.
- **Revocation is not deletion.** `DELETE` sets `revoked_at`; the row survives for the audit trail
  and still appears in the `GET` responses with `"status": "REVOKED"`.

### GET /me/review-delegations/candidates — Response 200

```json
[{ "id": "uuid", "email": "bob@company.com", "display_name": "Bob" }]
```

Active users in the caller's organization, excluding the caller, ordered by display name. This
exists separately from `GET /admin/users` because that listing requires `USER_MANAGE`, which most
reviewers do not hold — without it the delegate picker would be empty for exactly the people the
feature is for. It is a deliberately narrow disclosure: id, email and display name only, with no
role, permission, or activity information, and within an organization reviewers already see each
other's names on approval timelines and review queues.

### POST /me/review-delegations — Request Body

```json
{
  "delegate_user_id": "uuid",
  "scope_kind": "DATASOURCE",
  "scope_id": "uuid",
  "starts_at": "2026-08-20T00:00:00Z",
  "ends_at": "2026-08-30T00:00:00Z",
  "reason": "Annual leave"
}
```

| Field | Rules |
|---|---|
| `delegate_user_id` | Required. Must be an active user in the caller's organization, and **not** the caller. |
| `scope_kind` | Optional. `DATASOURCE` \| `API_CONNECTOR`. Omit (with `scope_id`) to delegate across every review queue. |
| `scope_id` | Required **iff** `scope_kind` is set, and must resolve to a resource of that kind in the caller's org. |
| `starts_at` / `ends_at` | Both required; `ends_at` must be strictly after `starts_at`. |
| `reason` | Optional, ≤ 500 characters. |

A **grouped request mixes datasources and API connectors**, so a scoped delegation covers a bundle
when its resource is one of the bundle's members — consistent with the union-over-members
eligibility a group already uses, and never broader than what the delegator could do alone.

Overlapping delegations are permitted: a reviewer may delegate different resources to different
people over the same window, and the resolved eligibility is their union.

**Response 201 Created** with a `Location` header, body as in `GET` below.

### GET /me/review-delegations — Response 200

```json
{
  "granted": [
    {
      "id": "uuid",
      "delegator": { "id": "uuid", "email": "alice@company.com", "display_name": "Alice" },
      "delegate": { "id": "uuid", "email": "bob@company.com", "display_name": "Bob" },
      "scope_kind": "DATASOURCE",
      "scope_id": "uuid",
      "scope_name": "Production PostgreSQL",
      "starts_at": "2026-08-20T00:00:00Z",
      "ends_at": "2026-08-30T00:00:00Z",
      "reason": "Annual leave",
      "revoked_at": null,
      "status": "ACTIVE",
      "created_at": "2026-08-16T09:00:00Z"
    }
  ],
  "received": []
}
```

`status` is derived, never stored: `SCHEDULED` (window not yet open), `ACTIVE`, `EXPIRED`
(`ends_at` passed), or `REVOKED`. `scope_name` resolves the datasource or connector name for
display and is `null` for an unscoped delegation.

### DELETE /me/review-delegations/{id} — Response 204

Only the **delegator** may revoke; a delegate attempting to revoke a delegation granted to them
gets HTTP 404, not 403 — the endpoint never confirms that someone else's delegation exists.
Revoking an already-revoked delegation is idempotent, still returns 204, and writes no second audit
row.

### GET /admin/review-delegations — Query Parameters

Standard pagination (`page`, `size`), plus optional `delegator_id`, `delegate_id`, and
`active_only` (boolean, default `false`). Requires `QUERY_ADMIN`. Response is a paginated envelope
whose `content` entries have the same shape as the `granted` rows above.

### Review-delegation Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure — a missing `delegate_user_id` / `starts_at` / `ends_at`, or a `reason` over 500 characters |
| 403 | `FORBIDDEN` | Caller lacks `QUERY_ADMIN` (admin list only) |
| 404 | `REVIEW_DELEGATION_NOT_FOUND` | Delegation does not exist, belongs to another organization, **or the caller is not its delegator** — revoke deliberately returns 404 rather than 403, so the endpoint cannot be used to enumerate other people's delegations |
| 422 | `ILLEGAL_REVIEW_DELEGATION` | Every other rule, all service-side: delegate is the caller, delegate or delegator is not an active member, **the delegate is a service account** (review authority can never be handed to an agent — #874; agents are also omitted from `GET /me/review-delegations/candidates`), `ends_at` ≤ `starts_at`, a window that has already closed, `scope_kind`/`scope_id` set inconsistently, a `scope_id` that does not resolve to a resource of that kind, or the caller's open-delegation cap |

### Effect on existing review responses

- `GET /reviews/pending` gains a nullable `delegated_for` object
  (`{ "id": "uuid", "email": "…", "display_name": "…" }`) on each row — present when the caller is
  only eligible for that row through a delegation, naming the delegator. It is `null` when the
  caller is eligible in their own right, even if a delegation also covers it. The API-request and
  grouped-request queues honour delegations for *eligibility* but do not yet carry this field.
- `review_decisions[]` on `GET /queries/{id}` gains a nullable `on_behalf_of` object of the same
  shape. `api_review_decisions` and `group_review_decisions` persist the same provenance columns,
  but their read models do not expose them yet.

---

## Me: service-account delegations (#874)

A human's own consent surface for [on-behalf-of attribution](#general): "this service account may act for me". Any signed-in user; no permission beyond that, because a grant confers nothing on the agent and the caller can only ever be the principal. The admin counterpart — granting on a human's behalf — is [`/admin/service-accounts/{id}/delegated-principals`](#service-accounts-adminservice-accounts-service_account_manage-871); both share the delegation object documented there.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/me/service-account-delegations` | Every grant naming the caller, revoked and expired included |
| `POST` | `/me/service-account-delegations` | Consent to be named by a service account, optionally expiring |
| `DELETE` | `/me/service-account-delegations/{id}` | Revoke a grant the caller gave |

### GET /me/service-account-delegations

Every grant naming the caller, newest first, revoked and expired included. **Response 200:** array of delegation objects.

### POST /me/service-account-delegations

```json
{ "service_account_user_id": "uuid", "expires_at": "2026-12-31T00:00:00Z" }
```
`service_account_user_id` is required and must be a service account of the caller's organization; `expires_at` is optional and, when present, in the future. **Response 201:** the delegation object. Audited as `SERVICE_ACCOUNT_DELEGATION_GRANTED` against the account (`channel=self_service`). **Errors:** `400 VALIDATION_ERROR`; `404 SERVICE_ACCOUNT_NOT_FOUND`; `409 SERVICE_ACCOUNT_DELEGATION_EXISTS`; `422 SERVICE_ACCOUNT_DELEGATION_PRINCIPAL_INVALID` — including when the caller is itself a service account using its key (an agent can never be a principal); `422 SERVICE_ACCOUNT_DELEGATION_INVALID`.

### DELETE /me/service-account-delegations/{id}

Soft-revokes a grant the caller gave. Idempotent. **Response 204.** **404 `SERVICE_ACCOUNT_DELEGATION_NOT_FOUND`** when the grant does not exist, belongs to another organization, or names a different human — deliberately 404 rather than 403, so the endpoint cannot be used to enumerate other people's grants.

### Effect on submission and review responses

- `on_behalf_of_user_id` (nullable) is exposed on the query detail (`on_behalf_of: { id, email }` on `GET /queries/{id}`), the API-request detail and list (`on_behalf_of_user_id`, `on_behalf_of_email`), the deployment-request detail (`on_behalf_of_user_id`, `on_behalf_of_email`), the request-group detail (`on_behalf_of_user_id`), and every pending-review row (`GET /reviews/pending`, `GET /api-reviews`, `GET /deployment-reviews` — `on_behalf_of_user_id`). Null for a human submission.
- `POST /queries/{id}/replay` and `POST /request-groups/{id}/submit` honour the header like a fresh submission. A request-group **draft** already naming a *different* principal cannot be submitted for another — `409 REQUEST_GROUP_ON_BEHALF_OF_CONFLICT`; a draft created without the header and submitted with it takes the principal at submit. The deployment trigger's idempotent replay (same `external_run_id`) returns the original row **with the original principal** — a different header on the replay is neither applied nor refused, because the replay never re-submits.
- The named human is a **submitter identity** for the self-approval ban on all four surfaces: their approval is refused exactly as the submitter's would be (`403` / `409` per surface), the request is hidden from their review queue, and a reviewer covering for them through a reviewer delegation is not eligible either. `review_decisions.on_behalf_of_user_id` (the #622 provenance column) is **never** written from this header — it means "borrowed the delegator's authority" and confers reviewer eligibility.
- The header is refused (`403 ON_BEHALF_OF_REVIEW_FORBIDDEN`) on `/reviews/**` (attestation reviews included), `/api-reviews/**`, `/deployment-reviews/**`, `/deployment-rollback-reviews/**`, `/request-groups/{id}/approve|reject`, `/lifecycle/erasure-reviews/**`, `/admin/access-requests/**` and `/admin/break-glass/**`; the MCP `review_query` tool answers `permission_denied` when a principal is present.

---

## Access Request Endpoints (AF-378, AF-567)

Just-in-time, time-bound access requests. A user requests temporary scoped access to **a datasource or an API connector** (AF-567); it flows through the same reviewer-eligibility + multi-stage approval machinery as query review (a requester can never approve their own request — enforced at the service layer). On final-stage approval a time-boxed `datasource_user_permissions` (datasource kind) or `api_connector_user_permissions` (connector kind) row is materialised (`expires_at = now + requested_duration`) and `AccessGrantExpiryJob` revokes it on expiry.

**Admin fallback.** Admins are the backstop approver: an `ADMIN` sees **every** `PENDING` access request in their organization (except their own) on the queue below and may approve/reject it regardless of the resource's review plan — including resources with no plan, or a plan that does not route to them. A single admin approval finalises such a request immediately. When the resource *does* route to the admin as a configured stage approver, the normal multi-stage chain still applies (their approval advances one stage). Non-admin `REVIEWER`s remain strictly plan-gated. If a submitted request's plan resolves no eligible approver, the submission notification falls back to all active admins. It is an inbox notification only, so an approver or admin who turned the bell off for `REVIEW_REQUESTS` is not told; the request is in the queue either way. Datasource requests resolve the plan attached to the datasource; connector requests resolve the connector's `review_plan_id` (the same plan that gates its governed API calls). Connector requests skip the datasource-reviewer scope filter — reviewer scoping is a datasource-only concept.

### POST /access-requests — Request Body *(any authenticated user)*

```json
{
  "datasource_id": "uuid",
  "connector_id": null,
  "can_read": true,
  "can_write": false,
  "can_ddl": false,
  "allowed_schemas": ["analytics"],
  "allowed_tables": null,
  "allowed_operations": null,
  "requested_duration": "PT4H",
  "justification": "Investigate incident #1234",
  "pre_approve_queries": false
}
```

**Exactly one** of `datasource_id` / `connector_id` must be set (AF-567). A connector request may carry `allowed_operations` — an optional operation-id allow-list validated against the connector's operation catalog (`null`/empty = all operations) — and must **not** carry `can_ddl`, `pre_approve_queries`, or `allowed_schemas`/`allowed_tables`; a datasource request must not carry `allowed_operations` (all enforced by Bean Validation, mirrored in the frontend form). `can_break_glass` is deliberately not self-requestable, and neither are deny-lists (#939, #940) — there is no `denied_schemas` / `denied_tables` / `denied_shapes` field. The materialised grant never lifts a denial: denials union across grants, and a replaced expiring direct row's denials, masks (`restricted_columns`, or `restricted_response_fields` on a connector) and row and bytes-scanned caps carry over onto it. `requested_duration` is an ISO-8601 period (days/hours/minutes/seconds; no months) bounded by `accessflow.access.min-duration` / `max-duration`. At least one of `can_read`/`can_write`/`can_ddl` is required. `pre_approve_queries` (optional, default `false` — #582) opts the resulting grant into **query pre-approval**: while the grant is `APPROVED` and unexpired, a submitted query it covers (capability + table scope) is auto-approved after AI analysis instead of routing to human review — see [docs/05-backend.md → "Grant-covered query auto-approval"](05-backend.md#grant-covered-query-auto-approval-582). The flag is echoed on every access-request response (own list, admin queue item) so the approving reviewer sees exactly what they authorize. **Response 201** returns the created request (`status: "PENDING"`); every access-request response carries `resource_kind` (`DATASOURCE` | `API_CONNECTOR`) plus the matching `datasource_*` / `connector_*` name fields, and the admin queue item nests a `datasource` **or** `connector` `{ id, name }` summary.

### GET /access-requests — Query Parameters

`page`, `size`, optional `status`. Returns the caller's own access requests (paginated, newest first).

### DELETE /access-requests/{id} — Response 204

Requester cancels their own request. Only a `PENDING` request is cancellable (`409 ACCESS_REQUEST_NOT_CANCELLABLE` otherwise); a foreign/unknown id returns `404 ACCESS_REQUEST_NOT_FOUND`.

### GET /access-requests/datasources — Response 200 *(any authenticated user)*

`[{ "id": "uuid", "name": "analytics-prod" }]` — active datasources in the organization the caller may target. Not scoped to existing permissions (id + name only; no connection details).

### GET /access-requests/datasources/{id}/schema — Response 200 *(any authenticated user)* (AF-389)

Introspects the live schema of a requestable datasource so the request form can populate its **Schemas** / **Tables** dropdowns. Unlike `GET /datasources/{id}/schema` (which is permission-gated and 404s for callers without an existing grant), this endpoint is **org-scoped but not permission-gated** — JIT access exists precisely to scope access a user does not yet have. To keep exposure minimal it returns **schema and table names only** (no columns or foreign keys):

```json
{ "schemas": [{ "name": "public", "tables": ["orders", "customers"] }] }
```

`404 DATASOURCE_NOT_FOUND` when the datasource is not active in the caller's organization; `422 DATASOURCE_CONNECTION_TEST_FAILED` when live introspection fails, with the same `reason` and `detail` contract as `POST /datasources/{id}/test`.

### GET /access-requests/connectors — Response 200 *(any authenticated user)* (AF-567)

`[{ "id": "uuid", "name": "billing-api", "protocol": "REST" }]` — active API connectors in the organization the caller may target. Mirrors `/access-requests/datasources`: not scoped to existing permissions (id, name, protocol only; no connection or auth details).

### GET /access-requests/connectors/{id}/operations — Response 200 *(any authenticated user)* (AF-567)

The connector's operation catalog so the request form can populate its **Allowed operations** selector. Org-scoped but not permission-gated, mirroring the datasource schema endpoint. Empty array when the connector has no uploaded schema.

```json
[{ "operation_id": "listPets", "verb": "GET", "path": "/pets", "summary": "List pets", "write": false }]
```

`404 API_CONNECTOR_NOT_FOUND` when the connector is not an active connector in the caller's organization.

### GET /admin/access-requests — Query Parameters *(REVIEWER / ADMIN)*

Paginated queue of access requests the caller can currently act on, self-requests excluded. For a `REVIEWER` this is current-stage + datasource-scope filtered, mirroring `/reviews/pending`. For an `ADMIN` it is **every** `PENDING` request in the organization (the admin-fallback backstop), so requests on plan-less datasources are still visible.

### POST /admin/access-requests/{id}/approve — Request Body *(REVIEWER / ADMIN)*

`{ "comment": "approved" }` (optional). Records an approval; on final stage the grant is materialised. An admin acting outside the plan (no plan / not a named approver) finalises the request with this single approval. **Response 200** → `{ access_request_id, decision_id, decision, resulting_status, idempotent_replay }`.

### POST /admin/access-requests/{id}/reject — Request Body *(REVIEWER / ADMIN)*

`{ "comment": "denied" }` (**required**). **Response 200**, same shape as approve.

### POST /admin/access-requests/{id}/revoke — Request Body *(ADMIN only)*

`{ "comment": "offboarded" }` (optional). Early-revokes an active grant before its natural expiry — revokes the materialised permission and transitions the request to `REVOKED`. If a newer approved request for the same resource has replaced this one, the permission belongs to the newer request and stays; revoke that one to end the access. An API connector permission that an admin has since granted or extended to last longer than the request stays too; remove it with `DELETE /api-connectors/{id}/permissions/{permissionId}`. Idempotent (`no_op: true` when already inactive). **Response 200** → `{ access_request_id, resulting_status, no_op, permission_retained, permission_outcome }`.

`resulting_status: REVOKED` is about the request. **`permission_retained` says whether the requester still has direct access to the resource**, and `permission_outcome` says why and where to end it:

| `permission_outcome` | `permission_retained` | Meaning |
|---|---|---|
| `REMOVED` | `false` | The permission was removed. |
| `ALREADY_GONE` | `false` | There was nothing left to remove, and the requester has no direct permission in force. |
| `KEPT_FOR_ANOTHER_REQUEST` | `true` | Another approved request, normally a newer one, holds the access. Revoke that request to end it. |
| `KEPT_AS_ADMIN_GRANT` | `true` | An admin granted or extended the permission. Remove it with `DELETE /api-connectors/{id}/permissions/{permissionId}` or `DELETE /datasources/{id}/permissions/{permId}`. |

On `no_op: true` both fields describe what the requester holds now, so repeating the call gives a current answer. That also holds for a request that was never approved: nothing is revoked, but access from elsewhere is reported. Access through a user group is not covered.

### Access Request Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure (not exactly one of datasource/connector, bad duration format, no capability, DDL/pre-approval/schema scope on a connector request, operations on a datasource request, justification too long) |
| 403 | `FORBIDDEN` | Requester attempted to review their own request |
| 403 | `ACCESS_REVIEWER_NOT_ELIGIBLE` | Caller is not an eligible reviewer at the current stage |
| 404 | `ACCESS_REQUEST_NOT_FOUND` | Request does not exist or belongs to another user/org |
| 404 | `API_CONNECTOR_NOT_FOUND` | Connector request/listing targets a connector that is not active in the caller's organization (AF-567) |
| 409 | `ACCESS_REQUEST_NOT_PENDING` | Decision attempted on a non-pending request |
| 409 | `ACCESS_REQUEST_NOT_CANCELLABLE` | Cancel attempted on a non-pending request |
| 409 | `ACCESS_GRANT_ALREADY_EXISTS` | Requester already holds a standing (non-expiring) permission on the datasource or API connector |
| 422 | `INVALID_ACCESS_DURATION` | Requested duration outside the configured min/max bounds |
| 422 | `INVALID_ACCESS_OPERATIONS` | `allowed_operations` names operation ids absent from the connector's catalog (AF-567) |

---

## Attestation / Recertification Endpoints (AF-384)

Recurring access-recertification campaigns. A campaign snapshots the current standing
`datasource_user_permissions` grants — or, for the connector scopes (#1328), the standing
`api_connector_user_permissions` grants — into per-grant **items** at open time; reviewers certify or
revoke each item; at the due date a scheduled job closes the campaign and applies the per-campaign
default (`KEEP` / `REVOKE`) to anything still `PENDING`. A `REVOKE` decision routes through the
existing permission-revoke service of the grant's kind (hard-deletes the grant; an already-absent
grant, or a deleted connector, is tolerated). Item snapshots are denormalized so the
evidence record survives even after the underlying permission is revoked or deleted.

### Campaign management *(ADMIN)* — base `/admin/attestation-campaigns`

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/attestation-campaigns?status=&page=&size=` | List campaigns, optionally filtered by `status` (`SCHEDULED`/`OPEN`/`CLOSED`/`CANCELLED`). Without a `sort` the order is `createdAt,desc` (newest first) with `id,asc` as the tie-breaker |
| `POST` | `/admin/attestation-campaigns` | Create a `SCHEDULED` campaign → `201` |
| `GET` | `/admin/attestation-campaigns/{id}` | Get a campaign with its item-decision breakdown |
| `GET` | `/admin/attestation-campaigns/{id}/items?page=&size=` | List the items (snapshotted grants). Without a `sort` the order is the reviewer worklist's: never-used grants first, then longest idle, then `id` |
| `POST` | `/admin/attestation-campaigns/{id}/open` | Open a `SCHEDULED` campaign immediately (snapshots grants); idempotent → `200` |
| `POST` | `/admin/attestation-campaigns/{id}/cancel` | Cancel a `SCHEDULED` campaign → `204` |
| `GET` | `/admin/attestation-campaigns/{id}/evidence.csv` | Export attestation evidence as CSV *(ADMIN or AUDITOR)*; `Content-Disposition: attachment`, header `X-AccessFlow-Export-Truncated` |

**POST `/admin/attestation-campaigns` — Request Body**

```json
{
  "name": "Q3 standing-access review",
  "description": "Quarterly SOC2 recertification",
  "scope": "DATASOURCE",
  "datasource_id": "5c61f240-1144-4a84-b670-f13d66278f19",
  "pending_default": "KEEP",
  "scheduled_open_at": "2026-07-01T00:00:00Z",
  "due_at": "2026-07-08T00:00:00Z"
}
```

`scope` is one of:

| `scope` | Snapshots | Target field |
|---------|-----------|--------------|
| `ORGANIZATION` | every active datasource's user grants | neither |
| `DATASOURCE` | one datasource's user grants | `datasource_id` required |
| `ORGANIZATION_CONNECTORS` | every active API connector's user grants (#1328) | neither |
| `CONNECTOR` | one API connector's user grants (#1328) | `connector_id` required |

`ORGANIZATION` stays datasource-only. Group grants (`datasource_group_permissions`,
`api_connector_group_permissions`) are not attested. `pending_default` defaults to `KEEP`. Bean
Validation: `name` 3–100 chars, `description` ≤ 2000, `due_at` after `scheduled_open_at`,
`datasource_id` required iff `scope=DATASOURCE`, `connector_id` required iff `scope=CONNECTOR`. A
`connector_id` from another organization is `404 API_CONNECTOR_NOT_FOUND`. Campaign responses carry
`connector_id` / `connector_name` next to `datasource_id` / `datasource_name`.

### Reviewer worklist *(REVIEWER / ADMIN)* — base `/reviews/attestations`

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/reviews/attestations/items?page=&size=` | Items the caller can act on across OPEN campaigns (eligibility + self-review filtered) |
| `POST` | `/reviews/attestations/items/{itemId}/certify` | Certify an item — access retained; body `{ "comment": "…" }` (optional) |
| `POST` | `/reviews/attestations/items/{itemId}/revoke` | Revoke an item — removes the grant; body `{ "comment": "…" }` (**required**) |
| `POST` | `/reviews/attestations/items/bulk` | Apply one decision (`CERTIFIED`/`REVOKED`) to many items; per-row independent outcomes |

Reviewer eligibility derives from the item's datasource reviewers (`datasource_reviewers`, resolved
via `ReviewerEligibilityService`), falling back to active org admins when a datasource has none. For
an API connector item (#1328) it derives from the approver rules of the connector's review plan — any
stage, matched by user id or role name — falling back to org admins (`REVIEW_OVERRIDE`) when the
connector has no plan or the plan has no approver rules. The campaign-opened notification goes to
those approvers plus every active org admin — as for datasource items, an admin may be notified about
an item they are not eligible to review.
**Self-review is unconditionally blocked**: a reviewer can never attest their own grant (enforced at
the service layer). `POST /items/bulk` request body: `{ "item_ids": [...], "decision": "CERTIFIED",
"comment": "…" }` (max 100 ids); the response carries a `results` array with a per-row `status`
(`SUCCESS`/`FORBIDDEN`/`INVALID_STATE`/`NOT_FOUND`).

Every item row (`/admin/attestation-campaigns/{id}/items` and `/reviews/attestations/items`) carries
the snapshotted `subject_user_id` / `subject_user_email` / `subject_user_display_name` plus three
fields resolved at read time (#875): `subject_principal_type` (`HUMAN` / `SERVICE_ACCOUNT`, `null`
when the subject no longer exists) and, for a service account, `subject_owner_email` /
`subject_owner_display_name` (its owning person, `null` when it has none) — so a reviewer recognises
a robot's grant and the human accountable for it instead of revoking what they do not recognise.
The evidence CSV keeps its snapshot columns only.

Items also carry row-limit evidence frozen at campaign open (#1084): `row_limit_override` (the
reviewed grant's own configured cap, `null` when it sets none), `effective_row_limit` (the cap the
proxy actually applies to the subject — the smallest live override across their direct and group
grants, clamped by the datasource `max_rows_per_query` and `ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS`),
and `row_limit_source` — `grant`, `group:<name>`, `datasource_cap` or `global_ceiling`, or
`no_live_grant` (with a `null` `effective_row_limit`) when the subject had no unexpired grant at all.
Per-table row-limit policies depend on the query and are not included. `effective_row_limit` and
`row_limit_source` are `null` on items snapshotted before this evidence existed; their
`row_limit_override` was lifted from the frozen `permission_snapshot`, so it still means "the grant
sets none" when `null`. The evidence CSV adds the same three
columns (`row_limit_override`, `effective_row_limit`, `row_limit_source`) after
`permission_expires_at`, empty for `null`.

An item attests either a datasource grant (`datasource_id` / `datasource_name` set) or an API
connector grant (`connector_id` / `connector_name` set), never both (#1328). Connector items also
carry `can_override_variables`, `allowed_operations` (the grant's operation allow-list at open; `[]` =
every operation) and `removed_operations` — the operations the grant allows that the connector's
governed catalog no longer had when the campaign opened, so the grant can never call them. It is
frozen at open, and `[]` when nothing was removed or the connector had no schema (an empty catalog
validates no operation id). Both lists are `[]` on datasource items; the row-limit fields and
`can_ddl` are `null` / `false` on connector items. The evidence CSV appends `connector_name`,
`can_override_variables`, `allowed_operations` and `removed_operations` after `decision_comment`
(lists `;`-joined, cells empty on datasource rows); `datasource_name` is empty on connector rows.

### Attestation Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure (name length, missing dates, non-terminal bulk decision) |
| 400 | `ATTESTATION_INVALID_SCOPE` | Scope and `datasource_id` / `connector_id` selection are inconsistent |
| 403 | `ATTESTATION_REVIEWER_NOT_ELIGIBLE` | Caller is the subject of the grant, or not an eligible reviewer |
| 404 | `ATTESTATION_CAMPAIGN_NOT_FOUND` | Campaign does not exist or belongs to another org |
| 404 | `ATTESTATION_ITEM_NOT_FOUND` | Item does not exist or belongs to another org |
| 409 | `ATTESTATION_CAMPAIGN_INVALID_STATE` | Action attempted in a forbidden state (e.g. cancel a non-SCHEDULED campaign, act on an item of a non-OPEN campaign) |

New audit actions: `ATTESTATION_CAMPAIGN_OPENED`, `ATTESTATION_CAMPAIGN_CLOSED`,
`ATTESTATION_CAMPAIGN_CANCELLED`, `ATTESTATION_ITEM_CERTIFIED`, `ATTESTATION_ITEM_REVOKED`,
`ATTESTATION_EVIDENCE_EXPORTED`.

---

## Over-Provisioned Access Endpoints (#625)

Least-privilege intelligence: per-standing-grant usage evidence folded out of the audit log by
`GrantUsageAggregationJob`, and the revocation recommendation derived from it. Covers both grant
kinds — `datasource_user_permissions` (scope = allowed tables) and `api_connector_user_permissions`
(scope = allowed operations). Group-inherited grants (AF-530/531) are **not** covered.

**Advisory only.** Nothing in the product acts on a recommendation; it is read by this report and by
attestation reviewers, and never by routing, grant coverage, break-glass, or any decision path.

The rows are a derived cache refreshed each tick, not a record: a grant created since the last run
simply has no row yet, and a revoked grant's row is deleted rather than kept as permanently idle.

### Report *(ADMIN or AUDITOR)* — base `/admin/over-provisioned-access`

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/over-provisioned-access?resource_kind=&recommendation=&resource_id=&user_id=&page=&size=` | Paged standing-grant usage report. Defaults to worst-first (never-used, then longest-idle) |
| `GET` | `/admin/over-provisioned-access/export.csv?resource_kind=&recommendation=&resource_id=&user_id=` | Same rows as CSV *(ADMIN or AUDITOR)*; `Content-Disposition: attachment`, header `X-AccessFlow-Export-Truncated` |

Both require `ACCESS_USAGE_REPORT_VIEW`. `recommendation` is repeatable
(`?recommendation=NEVER_USED&recommendation=STALE`); omitting it returns every recommendation.

**`GET /admin/over-provisioned-access` — Response `200`**

```json
{
  "content": [
    {
      "id": "8f1b…",
      "resource_kind": "DATASOURCE",
      "resource_id": "3c2a…",
      "resource_name": "analytics-prod",
      "permission_id": "b71e…",
      "user_id": "d40c…",
      "user_email": "dev@example.com",
      "user_display_name": "Dev Example",
      "granted_at": "2025-11-02T09:14:00Z",
      "expires_at": null,
      "granted_target_count": 12,
      "used_targets": ["public.orders", "public.customers"],
      "used_target_count": 2,
      "unused_target_count": 10,
      "usage_count": 37,
      "first_used_at": "2026-01-08T11:02:00Z",
      "last_used_at": "2026-05-30T16:41:00Z",
      "observed_since": "2026-03-03T00:00:00Z",
      "days_since_last_use": 2,
      "usage_per_week": 2.9,
      "recommendation": "OVER_SCOPED"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`granted_target_count`, `unused_target_count` and `usage_per_week` are **nullable**, and null does
not mean zero:

| Field | Null means |
|---|---|
| `granted_target_count` | The grant is **unrestricted** — it allows every table / operation. Such a grant is never reported `OVER_SCOPED`, because there is no granted scope to under-use. |
| `unused_target_count` | Same — no allow-list to subtract from. |
| `days_since_last_use` | The grant has **never** been used. Render this differently from a large number of days. |
| `usage_per_week` | The observation window is under a day; any rate over it would be noise. |

`recommendation` is one of:

| Value | Meaning |
|---|---|
| `INSUFFICIENT_DATA` | Observed for less than `min-observation-window`; too new to judge |
| `NEVER_USED` | Observed long enough and never exercised |
| `STALE` | Last exercised longer ago than `staleness-threshold` |
| `OVER_SCOPED` | Used recently, but across less than `over-scoped-threshold` of its granted scope |
| `ACTIVE` | Used recently and broadly enough that the grant looks justified |

New audit action: `OVER_PROVISIONED_ACCESS_EXPORTED` (resource type `GRANT_USAGE_SUMMARY`), written
on the CSV export with `row_count` / `truncated` / the applied filters in its metadata.

---

## Help Chat Endpoints (AF-905)

The in-app documentation help assistant (AF-905, epic AF-899). Every endpoint requires nothing more
than a valid token — the agent is a documentation reader with no data access, so there is nothing here
a user could learn that the product's own public documentation does not already say. Whether it runs
at all is an admin decision made on `/admin/help-agent`.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/help-chat/availability` | Whether the assistant can answer for the caller's organization |
| `GET` | `/help-chat/sessions` | The caller's sessions, most recently active first (paginated) |
| `POST` | `/help-chat/sessions` | Start an empty session |
| `GET` | `/help-chat/sessions/{id}` | One session with all its messages |
| `POST` | `/help-chat/sessions/{id}/messages` | Ask a question and store the answer |
| `DELETE` | `/help-chat/sessions/{id}` | Delete a session and its messages |

A **session** is one help conversation: the row these endpoints address, plus the messages under it.

Every session belongs to the caller. One belonging to somebody else returns **404, never 403** — the
same answer a session that never existed, was deleted, or aged out of retention gets, so no caller can
probe another's session ids. There is no admin read path over stored sessions.

Answers are synchronous: the response carries the finished answer. There is no token streaming and no
server-sent-events transport in v1 (epic AF-899 decision 8), so a client shows a typing indicator and
waits.

### GET /help-chat/availability

Whether the assistant can answer for the caller's organization. Never fails because the agent is off:
that is the answer, and a client asks this so it can hide the launcher rather than discover the
problem through a failed `POST`.

**Response 200:**
```json
{ "enabled": true, "retrieval_active": true, "corpus_version": "c0ac599ef7fc", "chunk_count": 512 }
```

| Field | Meaning |
|---|---|
| `enabled` | The agent is switched on **and** bound to an AI configuration, so a question will be attempted. Rate limits and provider failures are still possible |
| `retrieval_active` | Answers will cite documentation sections. `false` is the supported degraded mode — the agent answers from the bundled quick-reference block and cites nothing |
| `corpus_version` | The documentation revision currently being answered from, or `""` when no corpus could be loaded. Normally the revision this build ships; on an install that opted into the remote corpus refresh it can be a newer one (see [09-deployment.md](./09-deployment.md#remote-corpus-refresh-and-why-it-is-off)) |
| `chunk_count` | How many documentation chunks that bundle holds, or `0` |

It deliberately says nothing about *why* an agent is off: the provider, the bound configuration and
any index error are admin information, readable on `GET /admin/help-agent`.

### GET /help-chat/sessions

The caller's conversations, most recently active first, without their messages. Ordering is by
`last_message_at` falling back to `created_at`, so an empty conversation someone opened and abandoned
still sorts by when it was opened.

**Query parameters:** `page` (0-indexed, default 0), `size` (default 20, **clamped** to 100 rather
than refused). A `sort` parameter is accepted by the binding and ignored — ordering is fixed.

**Response 200:**
```json
{
  "content": [
    { "id": "session-uuid", "title": "How do I submit a query?", "message_count": 4,
      "last_message_at": "2026-09-08T10:15:00Z", "created_at": "2026-09-08T10:02:00Z" }
  ],
  "page": 0, "size": 20, "total_elements": 1, "total_pages": 1
}
```

`title` is derived from the first question asked and is `""` for a session never used.

### POST /help-chat/sessions

Starts an empty session. No request body — the title is filled in from the first question, so nothing
has to be named before it is used.

**Response 201:** The new session, in the shape above, with `message_count: 0` and `title: ""`.
**Response 409:** The agent is off or unbound (`HELP_AGENT_DISABLED` / `HELP_AGENT_NOT_CONFIGURED`).

The 409 is a data-lifecycle guard, not a convenience. Nothing prunes `help_chat_sessions` except the
retention job, and that job's work list is the organizations that have **saved** a help configuration
— so a session opened in an organization that never visited `/admin/help-agent` would never be deleted
by anything. Refusing to open one there is what keeps the retention promise below true, and it costs
nothing: a session in which no question can be asked has no purpose.

### GET /help-chat/sessions/{id}

One conversation and every message in it, oldest first.

**Response 200:**
```json
{
  "session": { "id": "session-uuid", "title": "How do I submit a query?", "message_count": 2,
               "last_message_at": "2026-09-08T10:15:00Z", "created_at": "2026-09-08T10:02:00Z" },
  "messages": [
    { "id": "msg-uuid-1", "role": "USER", "content": "How do I submit a query?",
      "citations": [], "created_at": "2026-09-08T10:15:00Z" },
    { "id": "msg-uuid-2", "role": "ASSISTANT", "content": "Open the query editor … [1]",
      "citations": [
        { "index": 1, "chunk_id": "chunk-7", "title": "Submitting a query", "section": "Guides",
          "anchor": "submitting", "url": "https://accessflow.io/docs/#submitting" }
      ],
      "corpus_version": "c0ac599ef7fc", "latency_ms": 1840,
      "created_at": "2026-09-08T10:15:00Z" }
  ]
}
```

Null fields are **omitted**, not sent as `null`: a user message carries no `corpus_version` and no
`latency_ms`, so a client must treat those keys as absent rather than null.

`content` is **text**, and an assistant answer may carry Markdown. A client may render at most this
subset — headings, bold, italic, inline code, fenced code blocks, ordered and unordered lists,
blockquotes, paragraphs and line breaks — and must render **no anchor, no image, and no raw HTML**,
whatever the text contains: no `dangerouslySetInnerHTML`, no URL auto-linking, and no element that
fetches a URL on render. Anything outside the subset is text. The `[n]` markers are left in place so
a client can align them with `citations`, and **`citations` is the only place a link may come from**:
each entry was resolved server-side from the chunk the model was actually given, and replayed
verbatim from storage on every reload rather than re-parsed out of the text (epic decision 6). An
index the model invented produces no citation at all. The reference implementation is
`frontend/src/components/help/helpMarkdown.ts` (#919), whose parser has no node that can carry a URL
— see [docs/06-frontend.md](06-frontend.md) → "In-app help chat".

The provider model and the turn's token counts are stored but not returned: they are AI-spend
accounting an admin reads on the AI pages.

**Response 404:** No such conversation for this caller (`error: HELP_CHAT_SESSION_NOT_FOUND`).

### POST /help-chat/sessions/{id}/messages

Asks a question in an open session and stores the completed turn. **200, not 201**: the two messages
it writes are not individually addressable — there is no `/messages/{id}` — so this is an ask that
returns an answer, not a resource creation.

**Request body:**
```json
{ "question": "How do I submit a query for review?", "route_name": "Query editor" }
```

| Field | Rules |
|---|---|
| `question` | Required, non-blank, ≤ **10000** characters. The ceiling is the highest value `help_agent_config.max_question_chars` can be set to, not its default — a flat 2,000 would make a raised setting unusable, so this is also the only bound on what is *stored*. The organization's own limit **truncates** what reaches the model; the transcript keeps the question as typed |
| `route_name` | Optional, ≤ **120** characters. A human **label** for the screen the user is on ("Review queue"), never a URL |

`route_name` is sanitized server-side and dropped **whole** — not scrubbed in place — when it still
reads as a location or carries an identifier. It is dropped when it contains a forward slash or a
backslash (which covers `/reviews`, `scheme://host` and a bare `queries/detail` alike), a `?` or a
`#`; and when it contains a UUID, a run of six or more digits, or a hex blob of sixteen or more
characters. A label that survives is truncated to 120 characters and collapsed to one line. Losing a
real label costs a line of prompt context; keeping the rule loose would cost the guarantee that
`/queries/<uuid>` never reaches the AI provider. Nothing else about the caller comes from the body:
the permissions and language sent to the model are read from the token and the request locale.

**Response 200:**
```json
{
  "session": { "id": "session-uuid", "title": "How do I submit a query?", "message_count": 2,
               "last_message_at": "2026-09-08T10:15:00Z", "created_at": "2026-09-08T10:02:00Z" },
  "user_message": { "id": "msg-uuid-1", "role": "USER", "…": "…" },
  "assistant_message": { "id": "msg-uuid-2", "role": "ASSISTANT", "…": "…" }
}
```

Both messages carry the same shape as `GET /help-chat/sessions/{id}`, so a client can append the
exchange without re-reading the conversation.

| Failure | Response |
|---|---|
| `question` blank, or either field over its length | **400** `VALIDATION_ERROR` with the usual per-field `fields` map |
| The question is blank once the server has trimmed it | **400** `HELP_CHAT_QUESTION_REQUIRED` — reachable only by a direct service caller in practice, since `@NotBlank` answers `VALIDATION_ERROR` first |
| No such conversation for this caller | **404** `HELP_CHAT_SESSION_NOT_FOUND` |
| The agent is switched off, or no configuration has ever been saved | **409** `HELP_AGENT_DISABLED` |
| The agent is on but bound to no AI configuration — what deleting the bound `ai_config` leaves behind (`ON DELETE SET NULL`) | **409** `HELP_AGENT_NOT_CONFIGURED` |
| The bound AI configuration lacks the API key its provider needs (#580) | **409** `AI_NOT_CONFIGURED` |
| The caller is over their organization's `per_user_requests_per_minute` | **429** `HELP_CHAT_RATE_LIMITED`, with `limit` and `retryAfterSeconds` |
| The organization is over its AI per-minute limit | **429** `AI_RATE_LIMIT_EXCEEDED` |
| The organization is over `ACCESSFLOW_AI_RATE_LIMIT_TOKENS_PER_MONTH` — help turns count against it | **429** `AI_BUDGET_EXCEEDED` |
| The provider call failed, or a rate limit could not be checked because Redis is unreachable | **503** `AI_PROVIDER_UNAVAILABLE` |

Both rate-limit counters are incremented **before** the model call, so a turn that then fails still
counts — otherwise a client retrying on error would never be limited at all. Every `detail` is
localized against the caller's locale, and no stack trace or raw provider text is ever surfaced.

> The corpus being unavailable is not a failure here. Retrieval switched off, an unindexed or stale
> store, or a search that matched nothing all fall back to the bundled quick-reference block: the user
> still gets an answer, it simply cites nothing and `assistant_message.corpus_version` is `null`.
> `HELP_CORPUS_MISSING` belongs to the **enable** path (`PUT /admin/help-agent`), not to asking.

### DELETE /help-chat/sessions/{id}

Deletes one of the caller's conversations and, by cascade, its messages.

**Response 204:** Deleted.
**Response 404:** No such conversation for this caller.

> Conversations do not live forever regardless: `help_agent_config.retention_days` (default 90) bounds
> them and a scheduled job enforces it, so a session id that worked last quarter may simply be gone.

---

## Admin Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/users` | List all users in the organization |
| `GET` | `/admin/users/options` | Active users, reduced to what a user select needs; open to the settings screens that pick a user |
| `POST` | `/admin/users` | Create local user (LOCAL auth provider) |
| `PUT` | `/admin/users/{id}` | Update user role, active status, display name, or `attributes` (AF-380) |
| `GET` | `/admin/users/{id}/attributes` | Get a user's admin-set attribute map (used by row-security predicates, AF-380) |
| `DELETE` | `/admin/users/{id}` | Deactivate user |
| `GET` | `/admin/users/invitations` | List user invitations (paginated); optional `status` and `q` filters (#1491) |
| `POST` | `/admin/users/invitations` | Invite a user by email, optionally into user groups (#1491) |
| `POST` | `/admin/users/invitations/bulk` | Invite up to 100 people; returns per-row outcomes (#1492) |
| `POST` | `/admin/users/invitations/bulk-action` | Resend or revoke up to 100 invitations; returns per-id outcomes (#1492) |
| `POST` | `/admin/users/invitations/{id}/resend` | Reissue the token and resend the invitation email |
| `DELETE` | `/admin/users/invitations/{id}` | Revoke a pending invitation |
| `GET` | `/admin/service-accounts` | List the organization's service accounts, paginated, newest first; optional `managed_by=UI|BOOTSTRAP` (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `POST` | `/admin/service-accounts` | Create a service account (`201`, `Location` header) — a `SERVICE_ACCOUNT` user with an unusable password, `managed_by = UI`, default role `READONLY` (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `GET` | `/admin/service-accounts/{id}` | Get a service account with its API keys (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `PUT` | `/admin/service-accounts/{id}` | Update a service account — every field null-means-unchanged, UI-owned fields reset by name via `clear`; a changed bootstrap-declared field on a `BOOTSTRAP` account is `409 SERVICE_ACCOUNT_BOOTSTRAP_MANAGED` (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `DELETE` | `/admin/service-accounts/{id}` | Deactivate a service account (`204`; its keys stop authenticating, nothing is revoked) (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `POST` | `/admin/service-accounts/{id}/api-keys` | Issue an API key on behalf of the account — plaintext shown once (`201`) (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `POST` | `/admin/service-accounts/{id}/api-keys/{keyId}/rotate` | Rotate a key: issue the replacement and expire the old one after a grace window (`201`) (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `DELETE` | `/admin/service-accounts/{id}/api-keys/{keyId}` | Revoke a key (`204`); a bootstrap-declared key is refused with `409 SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED` (#871) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `GET` | `/admin/service-accounts/mcp-tools` | The MCP tool names an allow-list may reference, in catalog order — what the admin UI's MCP tools tab is built from (#875) *(`SERVICE_ACCOUNT_MANAGE`)* |
| `GET` | `/admin/service-accounts/{id}/delegated-principals` | Humans the account may name in `X-AccessFlow-On-Behalf-Of`, revoked and expired included (#874) *(`SERVICE_ACCOUNT_MANAGE` or `USER_MANAGE`)* |
| `POST` | `/admin/service-accounts/{id}/delegated-principals` | Grant a human's consent to be named, optionally expiring (`201`) (#874) *(`SERVICE_ACCOUNT_MANAGE` or `USER_MANAGE`)* |
| `DELETE` | `/admin/service-accounts/{id}/delegated-principals/{delegationId}` | Soft-revoke a grant (`204`, idempotent) (#874) *(`SERVICE_ACCOUNT_MANAGE` or `USER_MANAGE`)* |
| `GET` | `/admin/system-smtp` | Get the organization's system SMTP configuration (404 when unset) |
| `PUT` | `/admin/system-smtp` | Create or update the system SMTP configuration |
| `DELETE` | `/admin/system-smtp` | Remove the system SMTP configuration |
| `POST` | `/admin/system-smtp/test` | Send a synthetic test email (optionally against an override config) |
| `GET` | `/admin/audit-log` | Query audit log with filters (see below) |
| `GET` | `/admin/audit-log/verify` | Verify the HMAC hash chain for the caller's org (tamper detection) |
| `GET` | `/admin/compliance/reports/classified-access` | Classified-data access report over a period *(AUDITOR or ADMIN)* |
| `GET` | `/admin/compliance/reports/regulatory-audit-trail` | DDL/DELETE regulatory audit trail with approvers *(AUDITOR or ADMIN)* |
| `GET` | `/admin/compliance/reports/retention-adherence` | Retention + erasure lifecycle runs over a period *(AUDITOR or ADMIN)* |
| `GET` | `/admin/compliance/reports/deployment-metrics` | DORA + approval-SLA metrics per pipeline × environment over a period (#986) *(`COMPLIANCE_REPORT_VIEW` — AUDITOR or ADMIN)* |
| `GET` | `/admin/compliance/reports/export` | Signed PDF/CSV compliance export *(AUDITOR or ADMIN)* |
| `GET` | `/admin/compliance/signing-certificate` | Public key to verify a signed export *(AUDITOR or ADMIN)* |
| `GET` | `/admin/anomalies` | List behavioural anomalies with filters (UBA, AF-383) *(AUDITOR or ADMIN)* |
| `GET` | `/admin/anomalies/{id}` | Get a single behavioural anomaly *(AUDITOR or ADMIN)* |
| `POST` | `/admin/anomalies/{id}/acknowledge` | Acknowledge an open anomaly *(ADMIN only)* |
| `POST` | `/admin/anomalies/{id}/dismiss` | Dismiss an anomaly as a false positive *(ADMIN only)* |
| `GET` | `/dashboard/summary` | Self-scoped dashboard summary — counts + recent lists (AF-498) *(any authenticated user)* |
| `GET` | `/dashboard/my-query-trends` | Self-scoped status/risk query trend series (AF-498) *(any authenticated user)* |
| `GET` | `/dashboard/my-api-request-trends` | Self-scoped status/risk API-request trend series (AF-500) *(any authenticated user)* |
| `GET` | `/dashboard/suggestions` | The caller's AI optimization-suggestion backlog (AF-498) *(any authenticated user)* |
| `POST` | `/dashboard/suggestions/{id}/dismiss` | Dismiss a suggestion from the caller's backlog (AF-498) *(any authenticated user)* |
| `GET` / `PUT` | `/dashboard/digest-subscription` | Read / toggle the caller's weekly-digest opt-in (AF-498) *(any authenticated user)* |
| `GET` | `/dashboard/summary/export` | Signed PDF/CSV weekly-summary export (AF-498) *(any authenticated user)* |
| `GET` | `/anomalies/mine` | The caller's own behavioural anomalies (AF-498) *(any authenticated user)* |
| `POST` | `/anomalies/mine/{id}/acknowledge` | Acknowledge one of the caller's own anomalies (AF-498) *(any authenticated user)* |
| `POST` | `/anomalies/mine/{id}/dismiss` | Dismiss one of the caller's own anomalies (AF-498) *(any authenticated user)* |
| `GET` | `/admin/break-glass` | List break-glass events with filters (status, datasource, user, date range), newest first (AF-385) *(AUDITOR or ADMIN)* |
| `GET` | `/admin/break-glass/{id}` | Get a single break-glass event *(AUDITOR or ADMIN)* |
| `POST` | `/admin/break-glass/{id}/acknowledge` | Acknowledge (reconcile) a pending break-glass event; optional `{ "comment": "…" }`. Neither the submitter nor the human it was run on behalf of can acknowledge it (403 `SELF_ACKNOWLEDGE_NOT_ALLOWED`, #1129); already-reviewed is 409 `BREAK_GLASS_ALREADY_REVIEWED` *(ADMIN only)* |
| `GET` | `/admin/routing-policies` | List routing policies (priority order) *(ADMIN only)* |
| `POST` | `/admin/routing-policies` | Create a routing policy *(ADMIN only)* |
| `GET` | `/admin/routing-policies/{id}` | Get a routing policy *(ADMIN only)* |
| `PUT` | `/admin/routing-policies/{id}` | Update a routing policy (full replace) *(ADMIN only)* |
| `DELETE` | `/admin/routing-policies/{id}` | Delete a routing policy *(ADMIN only)* |
| `PUT` | `/admin/routing-policies/reorder` | Reorder routing policies by priority *(ADMIN only)* |
| `POST` | `/admin/routing-policies/simulate` | Dry-run a draft routing policy against historical traffic (AF-630) *(ADMIN only)* |
| `GET` | `/admin/sql-review-rulesets` | List the organization's SQL review rulesets (#863) *(`SQL_REVIEW_MANAGE`)* |
| `POST` | `/admin/sql-review-rulesets` | Create a SQL review ruleset (`201`, `Location` header). `409 SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` / `SQL_REVIEW_RULESET_DEFAULT_CONFLICT`, `422 SQL_REVIEW_RULESET_INVALID` *(`SQL_REVIEW_MANAGE`)* |
| `GET` | `/admin/sql-review-rulesets/{id}` | Get a SQL review ruleset with its per-rule severities and params *(`SQL_REVIEW_MANAGE`)* |
| `PUT` | `/admin/sql-review-rulesets/{id}` | Replace a SQL review ruleset (name, description, environment, enabled and the full rule-config set) *(`SQL_REVIEW_MANAGE`)* |
| `DELETE` | `/admin/sql-review-rulesets/{id}` | Delete a SQL review ruleset (`204`) *(`SQL_REVIEW_MANAGE`)* |
| `GET` | `/admin/sql-review-rules` | List the organization's custom SQL review rules, enabled and disabled, by `rule_id` (#1010) *(`SQL_REVIEW_MANAGE`)* |
| `POST` | `/admin/sql-review-rules` | Create a custom SQL review rule (`201`, `Location` header). `409 SQL_REVIEW_RULE_CONFLICT`, `422 SQL_REVIEW_RULE_INVALID` *(`SQL_REVIEW_MANAGE`)* |
| `GET` | `/admin/sql-review-rules/{id}` | Get a custom SQL review rule with its condition tree *(`SQL_REVIEW_MANAGE`)* |
| `PUT` | `/admin/sql-review-rules/{id}` | Replace a custom SQL review rule — `rule_id` is immutable (`422`) *(`SQL_REVIEW_MANAGE`)* |
| `DELETE` | `/admin/sql-review-rules/{id}` | Delete a custom SQL review rule and every ruleset's config row for it (`204`) *(`SQL_REVIEW_MANAGE`)* |
| `POST` | `/admin/sql-review-rules/test` | Run a draft custom rule against SQL and return the findings it would produce — nothing persisted, audited or published *(`SQL_REVIEW_MANAGE`)* |
| `POST` | `/admin/access-simulations` | Trace one hypothetical request through the live submission-and-routing evaluators (AF-859) *(`DATASOURCE_PERMISSION_MANAGE`)* |
| `GET` | `/admin/effective-access` | Who could submit a statement class against one table, and from which grant (AF-859) *(`DATASOURCE_PERMISSION_MANAGE` or `ACCESS_USAGE_REPORT_VIEW`)* |
| `GET` | `/admin/effective-access/users/{userId}/datasources/{datasourceId}` | One user's merged effective access on one datasource, with the provenance of every element and the effective row cap (#946) *(`DATASOURCE_PERMISSION_MANAGE`)* |
| `GET` | `/admin/privileged-access` | Org-wide: every identity that can reach data with no permission row — `QUERY_ADMIN` holders and break-glass grantees — with query evidence (#968) *(`DATASOURCE_PERMISSION_MANAGE` or `ACCESS_USAGE_REPORT_VIEW`)* |
| `POST` | `/admin/api-call-simulations` | Trace one hypothetical API call through the live apigov evaluator (AF-967) *(`API_CONNECTOR_MANAGE`)* |
| `POST` | `/admin/deployment-simulations` | Trace one hypothetical deployment through the live deploygov evaluator and release gate (AF-967) *(`DEPLOYMENT_PIPELINE_MANAGE`)* |
| `GET` | `/admin/notification-channels` | List notification channels |
| `POST` | `/admin/notification-channels` | Add a notification channel |
| `PUT` | `/admin/notification-channels/{id}` | Update channel configuration |
| `DELETE` | `/admin/notification-channels/{id}` | Delete a notification channel |
| `POST` | `/admin/notification-channels/{id}/test` | Send a test notification |
| `GET` | `/admin/audit-sinks` | List external audit sinks with embedded delivery health (#628) *(`AUDIT_SINK_MANAGE`)* |
| `POST` | `/admin/audit-sinks` | Add an external audit sink (SIEM / WORM destination) *(`AUDIT_SINK_MANAGE`)* |
| `PUT` | `/admin/audit-sinks/{id}` | Update sink name, enabled flag, or config *(`AUDIT_SINK_MANAGE`)* |
| `DELETE` | `/admin/audit-sinks/{id}` | Delete an audit sink *(`AUDIT_SINK_MANAGE`)* |
| `POST` | `/admin/audit-sinks/{id}/test` | Synchronously deliver a synthetic test event through the sink *(`AUDIT_SINK_MANAGE`)* |
| `GET` | `/admin/ai-config` | Get current AI analyzer configuration |
| `PUT` | `/admin/ai-config` | Update AI provider, model, API key *(ADMIN only)* |
| `GET` | `/admin/saml-config` | Get SAML configuration *(ADMIN only)* |
| `PUT` | `/admin/saml-config` | Update SAML configuration *(ADMIN only)* |
| `GET` | `/admin/scim-config` | Get SCIM provisioning configuration (#621) *(ADMIN only)* |
| `PUT` | `/admin/scim-config` | Update SCIM provisioning configuration *(ADMIN only)* |
| `GET` | `/admin/scim/tokens` | List SCIM bearer tokens — prefixes only, never the raw token *(ADMIN only)* |
| `POST` | `/admin/scim/tokens` | Create a SCIM bearer token; the raw value is returned exactly once *(ADMIN only)* |
| `DELETE` | `/admin/scim/tokens/{id}` | Revoke a SCIM bearer token *(ADMIN only)* |
| `GET` | `/admin/network-zones` | Get network-zone settings (#1423) *(`NETWORK_ZONE_MANAGE`)* |
| `PUT` | `/admin/network-zones` | Replace network-zone settings; stale `version` → `409` *(`NETWORK_ZONE_MANAGE`)* |
| `GET` | `/network-zone/me` | How the server classified the caller's network *(any signed-in user)* |
| `GET` | `/admin/slack-app-config` | Get the Slack app configuration; `404` when unconfigured *(ADMIN only)* |
| `PUT` | `/admin/slack-app-config` | Create or update the Slack app configuration *(ADMIN only)* |
| `DELETE` | `/admin/slack-app-config` | Delete the Slack app configuration *(ADMIN only)* |
| `POST` | `/admin/slack-app-config/test` | Post a test message to the default channel via the bot token *(ADMIN only)* |
| `GET` | `/admin/setup-progress` | Onboarding progress for the caller's organization *(ADMIN only)* |
| `GET` | `/admin/configuration-checkup` | Read-only checks for broken or risky configuration (#1462) *(`SETUP_PROGRESS_VIEW`)* |
| `GET` | `/admin/governance-domains` | Which governance domains the caller's organization uses and which self-service surfaces it offers (#926) *(ADMIN only)* |
| `PUT` | `/admin/governance-domains` | Replace the governance-domain flags and change the self-service surface flags for the caller's organization (#926) *(ADMIN only)* |
| `GET` | `/admin/governance-presets` | Quick-start governance presets, previewed for the caller's organization (#1434) *(needs `REVIEW_PLAN_MANAGE`, `ROUTING_POLICY_MANAGE` and `SQL_REVIEW_MANAGE`)* |
| `POST` | `/admin/governance-presets/{key}/apply` | Create the objects of a governance preset that the caller's organization does not have yet (#1435) *(needs `REVIEW_PLAN_MANAGE`, `ROUTING_POLICY_MANAGE` and `SQL_REVIEW_MANAGE`)* |
| `GET` | `/admin/datasource-health` | Per-datasource pool gauges + 24h query volume / latency / errors *(ADMIN only)* |
| `GET` | `/system/info` | Returns version and feature flags |
| `GET` | `/system/update-status` | Latest stable release vs. the running build, with a changelog link *(any authenticated user)* |

### GET /admin/users — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 100) |
| `sort` | string | `email`, `displayName`, `lastLoginAt`, `createdAt` or `id`, e.g. `email,asc`; any other property is ignored (see **Sorting** under [General](#general)). When omitted, defaults to `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. |
| `principal_type` | enum | Optional — `HUMAN` or `SERVICE_ACCOUNT` (#875). Omitted = every principal. An unknown literal is `400 VALIDATION_ERROR`. |
| `q` | string | Optional — keeps the users whose `email` or `display_name` contains the text (max 100 characters; see **Text filter** under [General](#general), #1476). |

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "email": "alice@company.com",
      "display_name": "Alice",
      "role": "ANALYST",
      "role_id": "uuid",
      "role_name": "ANALYST",
      "auth_provider": "LOCAL",
      "active": true,
      "last_login_at": "2026-05-04T10:15:00Z",
      "created_at": "2026-04-01T09:00:00Z",
      "principal_type": "HUMAN"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

Results are scoped to the caller's organization. Service accounts (#867) are listed alongside
people — `principal_type` tells them apart so the admin UI can badge them (#875); filter with
`principal_type=HUMAN` for a people-only picker.

### GET /admin/users/options

The organization's **active** users, people and service accounts, with only what a user select needs. For
the settings screens that pick a user without managing users. Requires **any one** of
`DATASOURCE_PERMISSION_MANAGE`, `MASKING_POLICY_MANAGE`, `ROW_SECURITY_MANAGE`, `ROW_LIMIT_POLICY_MANAGE`,
`EXPORT_POLICY_MANAGE`, `DATA_BUDGET_MANAGE`, `API_CONNECTOR_MANAGE`, `DEPLOYMENT_PIPELINE_MANAGE`,
`GROUP_MANAGE` or `SERVICE_ACCOUNT_MANAGE`. `USER_MANAGE` alone does not open it: its holders have
`GET /admin/users`.

**Response 200:**
```json
{
  "users": [
    { "id": "uuid", "email": "alice@company.com", "display_name": "Alice", "principal_type": "HUMAN" }
  ]
}
```

The list is complete rather than paginated, so a select can search all of it. It is ordered by display name
(by email for a user without one), ignoring case, then by email. `email` is there because a display name is
optional and not unique. A user's role, sign-in method, last sign-in and attributes are never returned.

**Response 403:** the caller holds none of these permissions.

### POST /admin/users — Request Body

```json
{
  "email": "newuser@company.com",
  "password": "InitialPassword123!",
  "display_name": "New User",
  "role": "ANALYST",
  "role_id": "uuid"
}
```

Exactly one of `role` (a system-role enum name, kept for backward compatibility with bootstrap /
Terraform / CI callers) or `role_id` (any role visible to the org — system or custom, AF-522) is
required; `role_id` wins when both are sent. The new user is created with `auth_provider=LOCAL` in
the caller's organization. `role` in responses is the legacy enum (null for custom-role users);
`role_name` is always the effective role name.

**Response 201:** Single user object (same shape as a `content[]` element above). The `Location` header points to `/api/v1/admin/users/{id}`.

**Response 400:** Validation error (invalid email, password too short, missing role).
**Response 409:** A user with this email already exists. `error: EMAIL_ALREADY_EXISTS`.

### PUT /admin/users/{id} — Request Body

All fields optional. Omitted fields are left unchanged.

```json
{
  "role": "REVIEWER",
  "role_id": "uuid",
  "active": true,
  "display_name": "Updated Name",
  "attributes": { "region": "EU", "tenant": "acme" }
}
```

`role_id` (AF-522) assigns any visible role (system or custom) and wins over the legacy `role`
enum when both are present.

`attributes` (AF-380) is an optional key/value map (≤ 50 entries; key non-blank and ≤ 128 chars, value
non-null and ≤ 512 chars — any violation is `400 VALIDATION_ERROR`). When
present it **replaces** the user's attribute map; omit it to leave attributes unchanged. These values
resolve in row-security predicates as `:user.<key>`. They are admin-set, **not** synced from the IdP.

**Response 200:** Updated user object.
**Response 404:** User does not exist in the caller's organization. `error: USER_NOT_FOUND`.
**Response 409:** The user is a service account (`principal_type = SERVICE_ACCOUNT`, #1130) — every field is refused, `attributes` included. Change its role, active flag, display name or `attributes` through `PUT /admin/service-accounts/{id}` behind `SERVICE_ACCOUNT_MANAGE`, which carries the same `attributes` field with the same bounds. `error: USER_IS_SERVICE_ACCOUNT`, with `service_account_path` (e.g. `/api/v1/admin/service-accounts/{id}`). Checked after the organization (404) and before the self-protection rules.
**Response 422:** Self-protection violation — admins cannot change their own role to one that lacks the `USER_MANAGE` permission, or set `active=false` on their own account. `error: ILLEGAL_USER_OPERATION`.

### GET /admin/users/{id}/attributes — Response 200

Returns the user's admin-set attribute map (AF-380), used to prefill the attributes editor.

```json
{ "attributes": { "region": "EU", "tenant": "acme" } }
```

**Response 404:** User does not exist in the caller's organization. `error: USER_NOT_FOUND`.

### DELETE /admin/users/{id}

Soft-deactivates the user (`active=false`) and revokes all of their refresh tokens, forcing logout across all sessions.

**Response 204:** No content.
**Response 404:** User does not exist in the caller's organization. `error: USER_NOT_FOUND`.
**Response 409:** The user is a service account (#1130) — deactivate it with `DELETE /admin/service-accounts/{id}` instead. `error: USER_IS_SERVICE_ACCOUNT`, with `service_account_path`.
**Response 422:** Admins cannot deactivate their own account. `error: ILLEGAL_USER_OPERATION`.

### Service Accounts (`/admin/service-accounts`) *(`SERVICE_ACCOUNT_MANAGE`)* (#871)

Admin management of non-human identities (epic #867): a service account is a `users` row with `principal_type = SERVICE_ACCOUNT` plus a 1:1 [`service_accounts`](03-data-model.md#service_accounts-serviceaccounts-868--epic-867) detail row. It can never sign in interactively (#869) — its API keys are its only credential — so this surface is also where an admin issues, rotates and revokes keys **on behalf of** the account (the self-service [`/me/api-keys`](#api-keys-meapi-keys) routes remain owner-scoped).

All endpoints require `SERVICE_ACCOUNT_MANAGE` (`USERS` group, held by the system `ADMIN` role) and operate within the caller's organization — an account in another organization is indistinguishable from a missing one (`404`, never `403`). Every mutation writes an audit row against resource type `service_account` (`resource_id` = the account's user id): `SERVICE_ACCOUNT_CREATED` / `SERVICE_ACCOUNT_UPDATED` / `SERVICE_ACCOUNT_DEACTIVATED` / `SERVICE_ACCOUNT_KEY_ISSUED` / `SERVICE_ACCOUNT_KEY_ROTATED` / `SERVICE_ACCOUNT_KEY_REVOKED`. (Accounts reconciled from bootstrap YAML are additionally audited as `API_KEY_CREATED` / `API_KEY_UPDATED` with `source = BOOTSTRAP`, as before.)

**Coexistence with the bootstrap reconciler.** `managed_by` says which surface owns the account's *declared* fields:

| Field | `managed_by = UI` | `managed_by = BOOTSTRAP` |
|-------|-------------------|--------------------------|
| `email` | immutable (never updatable here) | immutable |
| `display_name`, `role` / `role_id` | editable | **read-only** — a value that *differs* from the current one is `409 SERVICE_ACCOUNT_BOOTSTRAP_MANAGED`; sending the current value is a no-op |
| the bootstrap-declared API key (`bootstrap_declared: true`) | n/a | **cannot be revoked or rotated** (`409 SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED`) — the next changed reconcile would silently reactivate it; rotate the secret in the bootstrap source and restart instead |
| `active` | editable | editable — the reconciler never resurrects a deactivated account; `PUT { "active": true }` is the remediation (and, every field being null-means-unchanged, touches nothing else) |
| `description`, `owner_user_id`, `mcp_tool_allow_list`, `rate_limit_per_minute`, `rate_limit_per_day`, `attributes` | editable | editable — never touched by a bootstrap re-run (the spec cannot declare attributes) |
| additional (undeclared) API keys | issue / rotate / revoke | issue / rotate / revoke |

This split is what lets an existing install adopt the feature without editing a line of YAML.

#### Service account object

```json
{
  "id": "uuid",
  "email": "ci-bot@company.com",
  "display_name": "GitHub Actions deployer",
  "role": "READONLY",
  "role_id": "uuid",
  "role_name": "READONLY",
  "active": true,
  "managed_by": "UI",
  "description": "Runs the nightly reporting queries",
  "owner_user_id": "uuid",
  "owner_email": "alice@company.com",
  "owner_display_name": "Alice",
  "mcp_tool_allow_list": ["list_datasources", "validate_sql"],
  "rate_limit_per_minute": 60,
  "rate_limit_per_day": null,
  "active_api_key_count": 1,
  "last_used_at": "2026-09-16T08:11:02Z",
  "last_login_at": null,
  "created_at": "2026-09-10T12:00:00Z",
  "updated_at": "2026-09-16T08:00:00Z",
  "api_keys": [
    {
      "id": "uuid",
      "name": "github-actions",
      "key_prefix": "af_kQ7abcde",
      "bootstrap_declared": false,
      "created_at": "2026-09-10T12:00:00Z",
      "last_used_at": "2026-09-16T08:11:02Z",
      "expires_at": null,
      "revoked_at": null
    }
  ],
  "attributes": { "region": "EU" }
}
```

`id` is the account's `users.id` — the same value every actor FK in the system points at. `role` is the legacy system-role enum (`null` on a custom role); `role_name` is always populated. `owner_email` / `owner_display_name` (#875) are resolved from `owner_user_id` at read time in the same user lookup as the account itself — `null` when there is no owner, or the owner was hard-deleted. `mcp_tool_allow_list` is `null` for *every tool* and `[]` for *none* — stored and validated here and enforced at every MCP `tools/call` (#872, [13-mcp.md §4](13-mcp.md#4-limits-errors-and-audit)); `tools/list` still advertises every tool. `rate_limit_*` are `null` when the account inherits the deployment defaults (`ACCESSFLOW_SERVICEACCOUNTS_RATE_LIMIT_REQUESTS_PER_MINUTE` / `_PER_DAY`), and a positive integer overrides them for this account — enforced on every API-key request since #873 (see *Rate limits* under General); "unlimited" for one account is not expressible, only the deployment-wide `0`. `active_api_key_count` counts keys that are neither revoked nor expired; `last_used_at` is the latest `last_used_at` across the account's keys (`null` if never used). `api_keys` (newest first, raw secrets never included) is populated on `GET /{id}` only — the list always returns it as `[]`, and the summary fields are the way to read key state there. `attributes` (#1130) is the account's row-security map (`users.attributes`, resolved as `:user.<key>` in row-security predicates) — `{}` when none are set, returned on `GET /{id}` and on the `PUT` response only and omitted from the list. It is the same map `GET /admin/users/{id}/attributes` returns.

#### GET /admin/service-accounts — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 100) |
| `sort` | string | Only `createdAt` is sortable (default `createdAt,desc`); accounts created at the same instant are ordered by `id` — the user columns live in another module and are joined after paging |
| `managed_by` | `UI` \| `BOOTSTRAP` | Optional filter |

**Response 200:** `{ "content": [ … ], "page": 0, "size": 20, "total_elements": 1, "total_pages": 1 }` — each `content[]` element is a service account object with `api_keys: []`.

#### POST /admin/service-accounts — Request Body

```json
{
  "email": "ci-bot@company.com",
  "display_name": "GitHub Actions deployer",
  "role": "READONLY",
  "role_id": null,
  "description": "Runs the nightly reporting queries",
  "owner_user_id": "uuid",
  "mcp_tool_allow_list": ["list_datasources", "validate_sql"],
  "rate_limit_per_minute": 60,
  "rate_limit_per_day": null
}
```

| Field | Constraints |
|-------|-------------|
| `email` | `@NotBlank`, `@Email`, `@Size(max=255)` — globally unique across organizations, like every user |
| `display_name` | `@NotBlank`, `@Size(max=255)` |
| `role` / `role_id` | Both optional; `role_id` (any role visible to the org) wins over the legacy enum. **Defaults to `READONLY`** — deliberately narrow, unlike the bootstrap reconciler's `ADMIN` default |
| `description` | Optional, `@Size(max=500)` |
| `owner_user_id` | Optional — must be an active `HUMAN` user of the same organization; it records who the account acts for and confers nothing |
| `mcp_tool_allow_list` | Optional (`null` = every tool, `[]` = none); every entry `@NotBlank` and a known tool name from the [MCP catalog](13-mcp.md) |
| `rate_limit_per_minute`, `rate_limit_per_day` | Optional, `@Positive` |

The account is created with `auth_provider = LOCAL`, an unusable random password hash (exactly as the bootstrap reconciler does), `principal_type = SERVICE_ACCOUNT`, `managed_by = UI` and `active = true`. It counts toward the organization's user quota. No key is issued — call `POST /{id}/api-keys` next.

**Response 201:** Service account object (with an empty `api_keys`). `Location` header points to `/api/v1/admin/service-accounts/{id}`.
**Response 400:** `VALIDATION_ERROR`.
**Response 404:** `ROLE_NOT_FOUND` — `role_id` is not visible to the organization.
**Response 409:** `EMAIL_ALREADY_EXISTS`; `QUOTA_EXCEEDED`.
**Response 422:** `SERVICE_ACCOUNT_OWNER_INVALID` — `owner_user_id` is unknown, inactive, in another organization or itself a service account; `SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL` — an allow-list entry is not a known tool name (the `ProblemDetail` carries `tool`).

#### GET /admin/service-accounts/{id} — Response 200

Full service account object including `api_keys` and `attributes`. **Response 404:** `SERVICE_ACCOUNT_NOT_FOUND` — the id is unknown, belongs to another organization, or is a human user.

#### PUT /admin/service-accounts/{id} — Request Body

```json
{
  "display_name": "GitHub Actions deployer",
  "role": null,
  "role_id": "uuid",
  "active": true,
  "description": "Runs the nightly reporting queries",
  "owner_user_id": "uuid",
  "mcp_tool_allow_list": ["list_datasources"],
  "rate_limit_per_minute": 60,
  "rate_limit_per_day": null,
  "attributes": { "region": "EU", "tenant": "acme" },
  "clear": ["RATE_LIMIT_PER_DAY"]
}
```

**Every field is `null` / omitted = unchanged.** A client that sends only what it means to change can never widen anything by accident — in particular an omitted `mcp_tool_allow_list` never re-opens every tool, which is why `PUT { "active": true }` is a safe reactivation.

- **Declared fields** — `display_name`, `role` / `role_id`. On a `BOOTSTRAP` account a value that differs from the current one is `409 SERVICE_ACCOUNT_BOOTSTRAP_MANAGED` (the `ProblemDetail` carries `field`); an equal value is accepted as a no-op, so a full-form client need not special-case bootstrap accounts. `display_name`, when sent, must not be blank.
- **`active`** — never bootstrap-declared. `false` behaves like `DELETE`; `true` reactivates.
- **UI-owned fields** — `description`, `owner_user_id`, `mcp_tool_allow_list` (`[]` = no tool), `rate_limit_per_minute`, `rate_limit_per_day` — are set when sent and **reset by name** through `clear`, a set of `DESCRIPTION` \| `OWNER_USER_ID` \| `MCP_TOOL_ALLOW_LIST` (→ `null`, every tool) \| `RATE_LIMIT_PER_MINUTE` \| `RATE_LIMIT_PER_DAY` (→ `null`, back to the deployment default). A field that is both sent and named in `clear` is `400 VALIDATION_ERROR`.
- **`attributes`** (#1130) — the row-security attribute map, UI-owned (the bootstrap spec cannot declare it), so it is editable on a `BOOTSTRAP` account too. When sent it **replaces** the whole map; `{}` removes every attribute. Same bounds as `PUT /admin/users/{id}`: `@Size(max=50)` entries, every key `@NotBlank` and `@Size(max=128)`, every value non-null and `@Size(max=512)` (blank allowed). Since `PUT /admin/users/{id}` refuses service accounts (`409 USER_IS_SERVICE_ACCOUNT`), this is the only write path for a service account's attributes. Audit metadata lists `attributes` among the `fields` — never the values.

**Response 200:** Updated service account object. **Response 400:** `VALIDATION_ERROR`. **Response 404:** `SERVICE_ACCOUNT_NOT_FOUND` / `ROLE_NOT_FOUND`. **Response 409:** `SERVICE_ACCOUNT_BOOTSTRAP_MANAGED`. **Response 422:** `SERVICE_ACCOUNT_OWNER_INVALID` / `SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL`; `ILLEGAL_USER_OPERATION` when the caller is itself the target (a service account on an admin role, authenticating with its own key, cannot deactivate itself or drop its own user-management role — the same self-protection as `PUT /admin/users/{id}`).

#### DELETE /admin/service-accounts/{id}

Soft-deactivates the account (`active = false`) — the same `UserDeactivatedEvent` fan-out as `DELETE /admin/users/{id}` (JIT grants revoked, sessions revoked). Its API keys are **not** revoked: the API-key filter already rejects an inactive user, and leaving the keys intact makes `PUT { "active": true }` a clean restore (of the account exactly as it was — the update never touches an omitted field). Idempotent.

**Response 204:** No content. **Response 404:** `SERVICE_ACCOUNT_NOT_FOUND`. **Response 422:** `ILLEGAL_USER_OPERATION` — the caller is the target account itself.

#### POST /admin/service-accounts/{id}/api-keys — Request Body

Issues a key owned by the service account. The plaintext `raw_key` is the only chance to capture the secret — it is never persisted and never audited.

```json
{ "name": "github-actions", "expires_at": null, "application_name": "deploy-pipeline" }
```

| Field | Constraints |
|-------|-------------|
| `name` | `@NotBlank`, `@Size(max=100)` — unique per account |
| `expires_at` | Optional ISO-8601 timestamp; `null` for non-expiring |
| `application_name` | Optional, `@Size(max=100)` (#938) — the calling application the key identifies, as on `POST /me/api-keys` |

**Response 201:**
```json
{
  "api_key": { "id": "uuid", "name": "github-actions", "key_prefix": "af_kQ7abcde", "bootstrap_declared": false, "application_name": "deploy-pipeline", "created_at": "…", "last_used_at": null, "expires_at": null, "revoked_at": null },
  "raw_key": "af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX"
}
```

**Response 400:** `VALIDATION_ERROR`. **Response 404:** `SERVICE_ACCOUNT_NOT_FOUND`. **Response 409:** `SERVICE_ACCOUNT_KEY_NAME_CONFLICT` — the account already has a key with this name.

#### POST /admin/service-accounts/{id}/api-keys/{keyId}/rotate — Request Body

Rotation must not kill a running agent: it issues a **replacement** key and sets the old key's `expires_at = now + grace_period` (or the old key's own `expires_at` if that is sooner), leaving `revoked_at` untouched. The old key keeps authenticating until the window elapses, so a deployment can swap the secret without a hard cut-over.

```json
{ "name": "github-actions-2026-09", "expires_at": null, "grace_period": "PT24H" }
```

| Field | Constraints |
|-------|-------------|
| `name` | `@NotBlank`, `@Size(max=100)` — the replacement key's name; must not collide with an existing key of the account |
| `expires_at` | Optional expiry of the **replacement** key |
| `grace_period` | Optional ISO-8601 duration, must be positive. Defaults to `ACCESSFLOW_SERVICEACCOUNTS_ROTATION_GRACE` (`PT24H`, see [09-deployment.md](09-deployment.md)) |
| `application_name` | Optional, `@Size(max=100)` (#938). Absent or `null` = the replacement **inherits** the superseded key's application name, so a rotation never silently drops the attribution; an explicit blank string clears it |

**Response 201:**
```json
{
  "api_key": { "id": "uuid", "name": "github-actions-2026-09", "key_prefix": "af_9zXabcde", "bootstrap_declared": false, "created_at": "…", "last_used_at": null, "expires_at": null, "revoked_at": null },
  "raw_key": "af_9zXabcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX",
  "superseded_key": { "id": "uuid", "name": "github-actions", "key_prefix": "af_kQ7abcde", "bootstrap_declared": false, "created_at": "…", "last_used_at": "…", "expires_at": "2026-09-17T08:00:00Z", "revoked_at": null }
}
```

`Location` points at the account (`/api/v1/admin/service-accounts/{id}`). **Response 400:** `VALIDATION_ERROR` (blank `name`, non-positive `grace_period`). **Response 404:** `SERVICE_ACCOUNT_NOT_FOUND` / `SERVICE_ACCOUNT_KEY_NOT_FOUND` (unknown key, or a key owned by someone else). **Response 409:** `SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED` (the declared key's expiry belongs to the bootstrap source); `SERVICE_ACCOUNT_KEY_REVOKED` (rotate a live key, or issue a fresh one); `SERVICE_ACCOUNT_KEY_NAME_CONFLICT`.

#### DELETE /admin/service-accounts/{id}/api-keys/{keyId}

Revokes the key immediately (`revoked_at = now`). Idempotent for an already-revoked key.

A **bootstrap-declared** key is refused rather than silently un-revoked later: `DefaultApiKeyService.importOrUpdate` clears `revoked_at` on every changed reconcile, so a revoke here would only appear to succeed until the next restart. The `detail` names the real remediation — rotate the secret in the bootstrap source (the YAML / Secret feeding `accessflow.bootstrap.service-accounts[].api-key`), then restart. The same guard applies to the account revoking its own declared key through `DELETE /me/api-keys/{id}` (`409 API_KEY_BOOTSTRAP_DECLARED`).

**Response 204:** No content. **Response 404:** `SERVICE_ACCOUNT_NOT_FOUND` / `SERVICE_ACCOUNT_KEY_NOT_FOUND`. **Response 409:** `SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED`.

#### Delegated principals (`/admin/service-accounts/{id}/delegated-principals`) (#874)

Which humans this service account may name in `X-AccessFlow-On-Behalf-Of`. A grant is **consent to be named**, not a transfer of anything: it confers no permission on the account and no review authority in either direction (it is the mirror image of a [reviewer delegation](#review-delegation-endpoints-622), which is why a reviewer delegation can never target a service account — `422 ILLEGAL_REVIEW_DELEGATION`). Grants are soft-revoked so the evidence behind a past submission survives; at most one **live** (unrevoked) grant exists per (account, human) pair. These three endpoints accept `SERVICE_ACCOUNT_MANAGE` **or** `USER_MANAGE` — an admin grants on a human's behalf; the human's own consent surface is [`/me/service-account-delegations`](#me-service-account-delegations-874).

**Delegation object:**
```json
{
  "id": "uuid",
  "service_account_user_id": "uuid",
  "service_account_email": "ci-bot@example.com",
  "principal_user_id": "uuid",
  "principal_email": "alice@example.com",
  "granted_by": "uuid",
  "created_at": "2026-09-18T10:00:00Z",
  "expires_at": "2026-12-31T00:00:00Z",
  "revoked_at": null,
  "status": "ACTIVE"
}
```
`status` is computed at read time — `ACTIVE`, `EXPIRED` (`expires_at` passed) or `REVOKED`; `expires_at` null means open-ended. Emails are resolved at read time and null when the user row is gone.

**`GET /admin/service-accounts/{id}/delegated-principals`** — every grant of the account, newest first, revoked and expired included. **Response 200:** array of delegation objects. **404:** `SERVICE_ACCOUNT_NOT_FOUND`.

**`POST /admin/service-accounts/{id}/delegated-principals`**
```json
{ "principal_user_id": "uuid", "expires_at": "2026-12-31T00:00:00Z" }
```
`principal_user_id` is required; `expires_at` is optional and, when present, must be in the future. **Response 201:** the delegation object. Audited as `SERVICE_ACCOUNT_DELEGATION_GRANTED` against the account (`delegation_id`, `principal_user_id`, `expires_at`, `channel=admin`). **Errors:** `400 VALIDATION_ERROR`; `404 SERVICE_ACCOUNT_NOT_FOUND` (also for a *human* id — a person can never be made to act for a person); `409 SERVICE_ACCOUNT_DELEGATION_EXISTS` (a live — unrevoked, unexpired — grant already exists; a raced concurrent grant is translated to the same code; an *expired* unrevoked grant is retired and replaced instead); `422 SERVICE_ACCOUNT_DELEGATION_PRINCIPAL_INVALID` (principal unknown, in another organization, inactive, or a service account); `422 SERVICE_ACCOUNT_DELEGATION_INVALID` (`expires_at` in the past).

**`DELETE /admin/service-accounts/{id}/delegated-principals/{delegationId}`** — soft-revokes (`revoked_at`, `revoked_by`). Idempotent, and scoped to the account in the path: a grant of a different account is `404 SERVICE_ACCOUNT_DELEGATION_NOT_FOUND`, so the audit row can never name the wrong account. **Response 204.** Audited as `SERVICE_ACCOUNT_DELEGATION_REVOKED`.

#### Service-accounts Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure (including a field both sent and named in `clear`), or an unreadable body (unknown `role` / `clear` / `managed_by` literal, malformed `grace_period`) |
| 403 | `FORBIDDEN` | Caller lacks `SERVICE_ACCOUNT_MANAGE` (or, on the delegated-principals endpoints, both `SERVICE_ACCOUNT_MANAGE` and `USER_MANAGE`) |
| 403 | `ON_BEHALF_OF_NOT_PERMITTED` | Not this surface's own error — `X-AccessFlow-On-Behalf-Of` on a JWT session (`reason=not_api_key`) or naming a human the calling service account may not act for (`reason=not_permitted`, deliberately opaque) (#874) |
| 403 | `ON_BEHALF_OF_REVIEW_FORBIDDEN` | Not this surface's own error — `X-AccessFlow-On-Behalf-Of` sent to a review / decision endpoint (#874) |
| 404 | `SERVICE_ACCOUNT_NOT_FOUND` | Unknown id, another organization, or a human user |
| 404 | `SERVICE_ACCOUNT_DELEGATION_NOT_FOUND` | Unknown delegation id, another organization, a grant of a different account (admin surface), or not the caller's own grant (`/me`) (#874) |
| 404 | `SERVICE_ACCOUNT_KEY_NOT_FOUND` | Unknown key id, or the key is not owned by this account |
| 404 | `ROLE_NOT_FOUND` | `role_id` is not visible to the organization |
| 409 | `SERVICE_ACCOUNT_BOOTSTRAP_MANAGED` | A bootstrap-declared field (`display_name`, `role`, `role_id`) would change on a `BOOTSTRAP` account (`field` property) |
| 409 | `SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED` | Revoke / rotate of the key declared in bootstrap YAML — rotate the secret at the source and restart |
| 409 | `SERVICE_ACCOUNT_KEY_REVOKED` | Rotate of an already-revoked key |
| 409 | `SERVICE_ACCOUNT_KEY_NAME_CONFLICT` | The account already has a key with that name |
| 409 | `SERVICE_ACCOUNT_DELEGATION_EXISTS` | A live (unrevoked, unexpired) grant already lets this account act for that human — an expired one is retired and replaced (#874) |
| 409 | `EMAIL_ALREADY_EXISTS` | A user (of any organization) already has that email |
| 409 | `QUOTA_EXCEEDED` | The organization's user quota is exhausted — service accounts count |
| 422 | `SERVICE_ACCOUNT_OWNER_INVALID` | `owner_user_id` is unknown, inactive, in another organization or not a human |
| 422 | `SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL` | An `mcp_tool_allow_list` entry is not a catalog tool name (`tool` property) |
| 422 | `SERVICE_ACCOUNT_DELEGATION_PRINCIPAL_INVALID` | The named human is unknown, in another organization, inactive, or a service account (#874) |
| 422 | `SERVICE_ACCOUNT_DELEGATION_INVALID` | `expires_at` is not in the future (#874) |
| 422 | `ILLEGAL_USER_OPERATION` | The caller (a service account on an admin role, using its own key) tried to deactivate itself or drop its own user-management role |
| 429 | `SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` | Not this surface's own error — any API-key-authenticated request, on any endpoint, over the identity's per-minute or per-day cap (#873). Carries `limit`, `retryAfterSeconds` and a `Retry-After` header; written by the rate-limit filter, so `traceId` is present but the body never goes through the controller advices |

### Roles & the permission catalog (`/admin/roles`, `/admin/permissions`) *(ROLE_MANAGE — system ADMIN)* (AF-522)

Every endpoint here needs `ROLE_MANAGE`, with two exceptions, both reads:

- `GET /admin/roles` also accepts `USER_MANAGE` and `SERVICE_ACCOUNT_MANAGE`, because the forms that
  invite, create and edit users and service accounts choose the role to assign from that list.
- `GET /admin/roles/options` serves the settings screens that only name a role.

#### GET /admin/permissions

Read-only view of the fixed, code-defined functional-permission catalog, grouped for the
permission-matrix UI. Admins compose roles from the catalog but can never add or edit permissions.

**Response 200:**
```json
{
  "groups": [
    { "group": "QUERIES", "permissions": ["QUERY_SUBMIT_SELECT", "QUERY_SUBMIT_DML", "QUERY_SUBMIT_DDL", "QUERY_VIEW_ALL", "QUERY_REVIEW", "REVIEW_OVERRIDE", "QUERY_ADMIN"] },
    { "group": "USERS", "permissions": ["USER_MANAGE", "GROUP_MANAGE", "ROLE_MANAGE", "SERVICE_ACCOUNT_MANAGE"] }
  ]
}
```

#### GET /admin/roles

Lists the 5 immutable global system roles plus the caller organization's custom roles. Requires
`ROLE_MANAGE`, `USER_MANAGE` **or** `SERVICE_ACCOUNT_MANAGE`. `assigned_user_count` counts only the
caller organization's users, also for a system role.

**Response 200:**
```json
{
  "roles": [
    {
      "id": "uuid",
      "organization_id": null,
      "name": "ADMIN",
      "description": "Full administrative access to every AccessFlow capability.",
      "system": true,
      "permissions": ["..."],
      "assigned_user_count": 2,
      "created_at": "2026-07-01T00:00:00Z",
      "updated_at": "2026-07-01T00:00:00Z"
    }
  ]
}
```

#### GET /admin/roles/options

The same roles in the same order, with only what a role select needs. For the screens that store a role
by name: review-plan approvers, the role condition of a routing policy, and the roles a masking,
row-security, row-limit, export or data-budget policy applies to or reveals data to. Requires **any one**
of `REVIEW_PLAN_MANAGE`, `ROUTING_POLICY_MANAGE`, `MASKING_POLICY_MANAGE`, `ROW_SECURITY_MANAGE`,
`ROW_LIMIT_POLICY_MANAGE`, `EXPORT_POLICY_MANAGE`, `DATA_BUDGET_MANAGE` or `API_CONNECTOR_MANAGE`.
It never returns a role's description, permissions or user count.

**Response 200:**
```json
{
  "roles": [
    { "id": "uuid", "name": "ADMIN", "system": true },
    { "id": "uuid", "name": "Data Steward", "system": false }
  ]
}
```

**Response 403:** the caller holds none of these permissions.

#### POST /admin/roles — Request Body

```json
{
  "name": "Data Steward",
  "description": "Reviews queries and manages masking policies",
  "permissions": ["QUERY_REVIEW", "MASKING_POLICY_MANAGE"]
}
```

`name` required (≤ 100 chars, case-insensitively unique among system + org roles); `description`
≤ 500 chars; `permissions` required (may be empty), values from the catalog.

**Response 201:** the created role (shape as above); `Location: /api/v1/admin/roles/{id}`.
**Response 409:** `error: ROLE_NAME_ALREADY_EXISTS`.

#### GET /admin/roles/{id}

**Response 200:** single role object. **Response 404:** `error: ROLE_NOT_FOUND` (not visible to the caller's org).

#### PUT /admin/roles/{id} — Request Body

All fields optional; omitted fields are unchanged. Same validation as create.

**Response 200:** updated role.
**Response 409:** `error: ROLE_SYSTEM_IMMUTABLE` (system roles cannot be edited) or `ROLE_NAME_ALREADY_EXISTS`.

#### DELETE /admin/roles/{id}

**Response 204:** deleted.
**Response 409:** `error: ROLE_SYSTEM_IMMUTABLE`, or `ROLE_IN_USE` when the role is still assigned to one or more users (reassign them first).

### User Groups (`/admin/groups`) *(GROUP_MANAGE — system ADMIN)*

Every endpoint here needs `GROUP_MANAGE`, except the read `GET /admin/groups/options`.

User groups bundle reviewers so admins can assign reviewer access by group instead of per-user (see `/datasources/{id}/reviewers`). Groups can also be auto-synced from OAuth2 / SAML IdP claims via `group_mappings` on the IdP config.

#### Default groups for new users

A group with `default_for_new_users: true` (#1490) is joined by every newly created person, who gets the group's grants and reviewer assignments with it.

- **Who:** a person created by accepting an invitation, by `POST /admin/users`, by an SSO sign-in that creates the account, or by a SCIM create. Service accounts, the bootstrap admin and the setup-wizard admin are never added.
- **When:** once, at creation. Marking a group adds no existing user, and unmarking it removes nobody.
- **How:** as a `MANUAL` membership, so SSO and SCIM group sync never remove it. It is audited as `USER_GROUP_MEMBER_ADDED` with no actor and `user_id` and `trigger=default_group` in the metadata.
- **Not for a SCIM group:** a group with a SCIM `externalId` cannot be marked, and a marked group is skipped once an identity provider sets one. This API does not return the external id.

See [docs/05-backend.md → "Default groups for new users"](05-backend.md#default-groups-for-new-users-1490) for how this interacts with an identity provider.

#### GET /admin/groups — Query Parameters

| Param | Type | Notes |
|-------|------|-------|
| `page` | integer | 0-indexed, default 0 |
| `size` | integer | default 20, max 100 |
| `sort` | string | `name`, `createdAt` or `id`, e.g. `name,asc`; any other property is ignored (see **Sorting** under [General](#general)). When omitted, defaults to `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. |
| `q` | string | Optional — keeps the groups whose `name` contains the text (max 100 characters; see **Text filter** under [General](#general), #1476). |

**Response 200:** Paginated `UserGroup` envelope.

```json
{
  "content": [
    {
      "id": "55ee…",
      "organization_id": "00aa…",
      "name": "Billing Reviewers",
      "description": "Reviews queries against prod-billing",
      "member_count": 3,
      "default_for_new_users": false,
      "created_at": "2026-05-28T12:00:00Z",
      "updated_at": "2026-05-28T12:00:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

#### GET /admin/groups/options

The organization's groups with only what a group select needs, for the settings screens that pick a group
without managing groups. Requires **any one** of `DATASOURCE_PERMISSION_MANAGE`, `ROUTING_POLICY_MANAGE`,
`MASKING_POLICY_MANAGE`, `ROW_SECURITY_MANAGE`, `ROW_LIMIT_POLICY_MANAGE`, `EXPORT_POLICY_MANAGE`,
`DATA_BUDGET_MANAGE`, `API_CONNECTOR_MANAGE` or `DEPLOYMENT_PIPELINE_MANAGE`. `GROUP_MANAGE` alone does not
open it: its holders have `GET /admin/groups`.

**Response 200:**
```json
{
  "groups": [
    { "id": "55ee…", "name": "Billing Reviewers" }
  ]
}
```

The list is complete rather than paginated, ordered by name, ignoring case. A group's description, members
and member count are never returned.

**Response 403:** the caller holds none of these permissions.

#### POST /admin/groups — Request Body

```json
{ "name": "Billing Reviewers", "description": "Reviews prod-billing", "default_for_new_users": false }
```

`default_for_new_users` is optional and defaults to `false` (see [Default groups for new users](#default-groups-for-new-users)).

**Response 201:** `UserGroup` envelope.
**Response 409:** A group with this name already exists in the organization. `error: USER_GROUP_NAME_ALREADY_EXISTS`.

#### GET /admin/groups/{id}

**Response 200:** `UserGroup` envelope (member_count included).
**Response 404:** `error: USER_GROUP_NOT_FOUND`.

#### PUT /admin/groups/{id} — Request Body

```json
{ "name": "Billing Reviewers v2", "description": "Updated", "default_for_new_users": true }
```

All fields are optional, and an omitted or `null` field stays as it is. To clear the description, send an empty string: a blank `description` is stored as `null`.

**Response 200:** `UserGroup` envelope.
**Response 404:** `error: USER_GROUP_NOT_FOUND`.
**Response 409:** `error: USER_GROUP_NAME_ALREADY_EXISTS` when the new name is already in use, or `USER_GROUP_DEFAULT_SCIM_MANAGED` when the request marks a group that has a SCIM `externalId` as [default for new users](#default-groups-for-new-users). Sending `true` for a group that is already marked is accepted, so a client that sends the whole group back can still rename one that got its `externalId` later.

#### DELETE /admin/groups/{id}

Deletes the group and cascades to memberships and `datasource_reviewers` rows that reference it.

**Response 204:** No content.

#### GET /admin/groups/{id}/members

**Response 200:**

```json
{
  "members": [
    {
      "user_id": "11aa…",
      "group_id": "55ee…",
      "email": "alice@example.com",
      "display_name": "Alice Engineer",
      "source": "MANUAL",
      "joined_at": "2026-05-28T12:00:00Z",
      "principal_type": "HUMAN"
    }
  ]
}
```

`source` is `MANUAL` for admin-added members and for default groups joined at creation, `IDP` for memberships synced from a SAML/OAuth2 login, and `SCIM` for members an identity provider pushed over SCIM. `principal_type` (`HUMAN` / `SERVICE_ACCOUNT`, #875) lets the group page badge a service account that was added as a member.

#### POST /admin/groups/{id}/members — Request Body

```json
{ "user_id": "11aa…" }
```

**Response 201:** `UserGroupMember` envelope. Adds a `MANUAL`-sourced membership. If the user is already a member (including via `IDP`), the existing row is returned unchanged.
**Response 404:** Group or user not found in caller's organization.

#### DELETE /admin/groups/{id}/members/{userId}

**Response 204:** No content.
**Response 404:** `error: USER_GROUP_MEMBERSHIP_NOT_FOUND` when the user is not a member.

### Routing Policies (`/admin/routing-policies`) *(ADMIN only)* (AF-379)

Ordered, attribute-based policy-as-code routing rules. The workflow state machine evaluates them after AI analysis and before reviewer fan-out: the **first enabled policy by ascending `priority` whose `condition` matches** decides how the query is routed; on no match the query falls through to the datasource's review plan. See [docs/05-backend.md → "Policy-as-code routing engine"](05-backend.md#policy-as-code-routing-engine-af-379) for evaluation semantics and [docs/03-data-model.md → routing_policy](03-data-model.md#routing_policy) for the `condition` JSONB wire format.

All endpoints require `role=ADMIN` and operate within the caller's organization.

#### POST /admin/routing-policies — Request Body

```json
{
  "name": "Block prod payroll deletes",
  "description": "Deletes against payroll.* are auto-rejected",
  "datasource_id": null,
  "priority": 10,
  "enabled": true,
  "condition": {
    "type": "and",
    "children": [
      { "type": "query_type", "any_of": ["DELETE"] },
      { "type": "referenced_table", "globs": ["payroll.*"] }
    ]
  },
  "action": "AUTO_REJECT",
  "required_approvals": null,
  "reason": "Payroll deletes require an out-of-band change request"
}
```

`name`, `condition`, and `action` are **required**. `datasource_id` is optional (null = org-wide). `priority` must be unique within the organization. `required_approvals` is required (and only meaningful) for `action: REQUIRE_APPROVALS` (absolute minimum approvers) and `action: ESCALATE` (delta added to the review-plan minimum, default 1); it must be null for `AUTO_APPROVE` / `AUTO_REJECT`. The `condition` is the typed `"type"`-discriminated tree documented in the data model — including the AF-446 client-context operands `source_ip` (CIDR allow-list; deny via `not`), `user_agent`, `time_since_last_approval`, and `cicd_origin`, which **fail closed** when their signal is absent. An `AUTO_APPROVE` policy matches only when its condition is true whatever an absent signal would have been, so `not(<a signal the query does not have>)` never auto-approves; the other actions keep reading it as a match (docs/05-backend.md → "A missing signal"). A malformed CIDR in a `source_ip` leaf is rejected with **422** `ROUTING_POLICY_INVALID`. The `query_shape` operand (#940) — `{"type": "query_shape", "any_of": ["JOIN", "SUBQUERY"]}` — matches a query that has any listed shape (`JOIN`, `UNION`, `SUBQUERY`, `CTE`, `GROUP_BY`, `HAVING`, `AGGREGATE`, `WINDOW_FUNCTION`) anywhere in the statement; an empty `any_of` is rejected with **422** `ROUTING_POLICY_INVALID`, and the leaf fails closed when the SQL cannot be parsed for its shape. Routing re-parses the stored SQL text with JSqlParser whatever the engine, so on a plugin datasource the leaf matches only when that text happens to be standard SQL JSqlParser can read (often true for a warehouse, never for a MongoDB or Redis command). Pair it with `ESCALATE` or `REQUIRE_APPROVALS` to send, say, every joined query to a second reviewer, or with `AUTO_REJECT` to refuse it outright; a grant's `denied_shapes` refuses at submission instead. The `estimated_bytes_scanned` operand (#941) — `{"type": "estimated_bytes_scanned", "operator": "GT", "value": 1000000000000}` — compares the warehouse's pre-flight bytes-scanned estimate (raw bytes, `value ≥ 0`) and, like `estimated_rows`, **fails closed**: it is `false` whenever no bytes estimate exists, which is every engine except BigQuery, Snowflake and Databricks. It is the advisory counterpart of the datasource and grant bytes-scanned cap. The `data_budget_used_percent` operand (#942) — `{"type": "data_budget_used_percent", "operator": "GTE", "value": 80}` — compares the share of the submitter's most-used applying data budget on the datasource, as a whole percent (`value ≥ 0`; usage may exceed 100). It **fails closed**: `false` when no budget applies, for a non-SELECT, and in the policy simulator's historical replay (past usage is not reconstructed). Pair it with `ESCALATE` to send a heavy reader's queries to a second reviewer before the budget itself stops them.

**Response 201:** Full routing-policy object (see the list shape below). `Location` header points to `/api/v1/admin/routing-policies/{id}`.
**Response 400:** Bean Validation failure on the request body. `error: VALIDATION_ERROR`. This includes a key the body does not have (`validation.routing_policy_unknown_field`), on `POST` and `PUT`: a camelCase or misspelled `datasource_id` would otherwise be dropped and leave a policy for every datasource of the organization.
**Response 409:** Another policy in the organization already uses that `priority`. `error: ROUTING_POLICY_PRIORITY_CONFLICT`.
**Response 422:** Malformed `condition` tree, or `required_approvals` does not match the chosen `action`. `error: ROUTING_POLICY_INVALID`. A submitted condition is read strictly: a key a node does not have (`childs` for `children`, `anyOf` for `any_of`) and an `and` / `or` without its `children` array are malformed, not ignored — ignoring them would leave an `and` with no children, which matches every query. `{"type": "and", "children": []}` remains the deliberate "any query" condition.

#### GET /admin/routing-policies — Response 200

Returns every routing policy in the caller's organization in ascending `priority` order (no pagination).

```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "datasource_id": null,
    "name": "Block prod payroll deletes",
    "description": "Deletes against payroll.* are auto-rejected",
    "priority": 10,
    "enabled": true,
    "condition": {
      "type": "and",
      "children": [
        { "type": "query_type", "any_of": ["DELETE"] },
        { "type": "referenced_table", "globs": ["payroll.*"] }
      ]
    },
    "action": "AUTO_REJECT",
    "required_approvals": null,
    "reason": "Payroll deletes require an out-of-band change request",
    "version": 0,
    "created_at": "2026-06-01T10:00:00Z",
    "updated_at": "2026-06-01T10:00:00Z"
  }
]
```

#### GET /admin/routing-policies/{id} — Response 200

Single routing-policy object (same shape as a list element). **Response 404:** `ROUTING_POLICY_NOT_FOUND` when the policy is missing or in another organization.

#### PUT /admin/routing-policies/{id}

Full replace — same body as `POST`, unknown keys refused the same way (`400`). **Response 200:** updated policy object. **Response 404:** `ROUTING_POLICY_NOT_FOUND`. **Response 409:** `ROUTING_POLICY_PRIORITY_CONFLICT`. **Response 422:** `ROUTING_POLICY_INVALID`.

#### DELETE /admin/routing-policies/{id}

**Response 204:** No content. **Response 404:** `ROUTING_POLICY_NOT_FOUND`.

#### PUT /admin/routing-policies/reorder — Request Body

Rewrites the priority order of the org's policies atomically.

```json
{ "ordered_ids": ["uuid-a", "uuid-b", "uuid-c"] }
```

`ordered_ids` must contain **every** policy id in the organization, in the desired ascending-priority order. **Response 200:** the reordered policy array (same shape as the list endpoint). **Response 422:** `ROUTING_POLICY_INVALID` when the supplied set does not exactly match the organization's policy ids.

#### Routing-policies Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure on the request body |
| 403 | `FORBIDDEN` | Caller is not an `ADMIN` |
| 404 | `ROUTING_POLICY_NOT_FOUND` | Policy does not exist or is in another organization |
| 409 | `ROUTING_POLICY_PRIORITY_CONFLICT` | Another policy in the organization already uses that priority |
| 422 | `ROUTING_POLICY_INVALID` | Malformed condition tree, action/`required_approvals` mismatch, or a reorder set that doesn't match the org's policies |

### External Decision Hooks (`/admin/decision-hooks`) *(`ROUTING_POLICY_MANAGE`)* (#945)

An operator-run HTTP endpoint (an OPA sidecar, an in-house policy service) that the routing chain consults when **no local routing policy matched**, immediately before the grant-covered fast path. The hook can leave the decision alone (`ALLOW`), ask for more approvals (`ESCALATE`, `REQUIRE_APPROVALS`) or refuse the query (`REJECT`). **It can never approve**, and every failure sends the query to human review. Evaluation semantics: [docs/05-backend.md → "External decision hook"](05-backend.md#external-decision-hook-945). Trust model and SSRF rules: [docs/07-security.md → "External decision hook trust model"](07-security.md#external-decision-hook-trust-model-945). Storage: [docs/03-data-model.md → decision_hooks](03-data-model.md#decision_hooks-945).

A hook is organization-wide (`datasource_id` absent) or bound to one datasource. A datasource resolves to its own hook, else the organization default, else none. A **disabled** datasource-bound hook means "no hook" for that datasource: it does not fall back to the organization default. There is at most one hook per datasource and one organization default.

All endpoints require `ROUTING_POLICY_MANAGE` and operate within the caller's organization. Every mutation writes an audit row against resource type `decision_hook`: `DECISION_HOOK_CREATED`, `DECISION_HOOK_UPDATED`, `DECISION_HOOK_DELETED`, `DECISION_HOOK_TESTED`. The secret never appears in a response, a log line or an audit row.

#### POST /admin/decision-hooks — Request Body

```json
{
  "name": "OPA production gate",
  "datasource_id": null,
  "endpoint_url": "https://opa.internal.example.com/v1/data/accessflow/decision",
  "timeout_ms": 2000,
  "secret": "a-random-string-of-at-least-32-characters",
  "include_sql": false,
  "enabled": true
}
```

| Field | Rules |
|---|---|
| `name` | Required, 1–255 characters. |
| `datasource_id` | Optional. Absent or null makes this the organization default. A datasource from another organization is `404 DATASOURCE_NOT_FOUND`. |
| `endpoint_url` | Required, ≤ 2048 characters, `https://` with no user-info. Plain `http://` and hosts that are, or resolve to, loopback / private / link-local / CGNAT / unique-local / multicast addresses are refused with **422** `DECISION_HOOK_INVALID` by default. `ACCESSFLOW_WORKFLOW_DECISION_HOOK_ALLOW_PRIVATE_NETWORK=true` admits `http://` and every address except link-local addresses and the cloud metadata endpoints, which are refused with it on too (#1332). The same check runs again, after DNS resolution, on every call. |
| `timeout_ms` | Optional, 100–10000, default 2000. The whole call (connect, send, read) must finish inside it. |
| `secret` | Required on create, 32–512 characters. HMAC-SHA256 key for both directions. Stored AES-256-GCM encrypted. |
| `include_sql` | Optional, default `false`. When `true` the request payload carries the SQL text. Off by default because the SQL can contain literal values, and sending them to a third-party endpoint is a disclosure an operator should choose deliberately. |
| `enabled` | Optional, default `true`. |

**Response 201:** the hook object (shape below), with a `Location` header.
**Response 400:** `VALIDATION_ERROR`.
**Response 404:** `DATASOURCE_NOT_FOUND`.
**Response 409:** `DECISION_HOOK_SCOPE_CONFLICT` — the datasource (or the organization default) already has a hook.
**Response 422:** `DECISION_HOOK_INVALID` — the URL failed the scheme / address check.

#### GET /admin/decision-hooks — Response 200

Every hook in the caller's organization, organization default first, then by name. No pagination.

```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "datasource_id": null,
    "name": "OPA production gate",
    "endpoint_url": "https://opa.internal.example.com/v1/data/accessflow/decision",
    "timeout_ms": 2000,
    "include_sql": false,
    "enabled": true,
    "secret_configured": true,
    "version": 0,
    "created_at": "2026-09-28T10:00:00Z",
    "updated_at": "2026-09-28T10:00:00Z"
  }
]
```

#### GET /admin/decision-hooks/{id}

A single hook. **Response 404:** `DECISION_HOOK_NOT_FOUND` when it is missing or belongs to another organization.

#### PUT /admin/decision-hooks/{id}

Full replace with the `POST` body, except that `secret` is optional: omit it (or send null) to keep the stored one. **Response 200:** the updated hook. **Response 404 / 409 / 422:** as for `POST`. Updating or deleting a hook resets its circuit breaker.

#### DELETE /admin/decision-hooks/{id}

**Response 204.** **Response 404:** `DECISION_HOOK_NOT_FOUND`. Past `decision_hook_results` rows keep the hook id.

#### POST /admin/decision-hooks/{id}/test — Response 200

Sends one signed request with a synthetic payload (`"test": true`, `X-AccessFlow-Event: QUERY_DECISION_TEST`, no real query) and reports what the live path would have concluded. It runs the full client — address check, timeout, signature verification, response parsing — but bypasses and does not feed the circuit breaker, and it touches no query. It works on a disabled hook.

```json
{
  "outcome": "FAILED",
  "failure": "SIGNATURE_MISMATCH",
  "requested_approvals": null,
  "reason": null,
  "http_status": 200,
  "latency_ms": 41
}
```

**Response 404:** `DECISION_HOOK_NOT_FOUND`.

#### Wire contract

AccessFlow sends `POST <endpoint_url>` with `Content-Type: application/json` and these headers:

| Header | Value |
|---|---|
| `X-AccessFlow-Event` | `QUERY_DECISION` (or `QUERY_DECISION_TEST` from the test endpoint) |
| `X-AccessFlow-Delivery` | the payload's `request_id` |
| `X-AccessFlow-Signature` | `sha256=<lowercase hex HMAC-SHA256 of the raw request body, keyed with the secret>` — the same contract as notification webhooks |

Request body (keys are omitted when the value is unknown; `sql` is present only when `include_sql` is on):

```json
{
  "request_id": "5c1f0c3e-…",
  "event": "QUERY_DECISION",
  "test": false,
  "timestamp": "2026-09-28T10:00:00Z",
  "organization_id": "uuid",
  "query_request_id": "uuid",
  "submitter": {
    "user_id": "uuid",
    "email": "ana@example.com",
    "display_name": "Ana",
    "role": "ANALYST",
    "principal_type": "HUMAN",
    "group_ids": ["uuid"],
    "on_behalf_of_user_id": null
  },
  "datasource": { "id": "uuid", "name": "prod-orders", "db_type": "POSTGRESQL", "environment": "PRODUCTION" },
  "query": {
    "type": "SELECT",
    "statement_types": ["SELECT"],
    "referenced_tables": ["public.orders"],
    "shapes": ["JOIN"],
    "has_where_clause": true,
    "filtered_write_types": [],
    "has_limit_clause": false,
    "transactional": false
  },
  "ai": { "outcome": "COMPLETED", "risk_level": "LOW", "risk_score": 12 },
  "cost_estimate": { "estimated_rows": 1200, "estimated_bytes_scanned": null, "scan_type": "INDEX" },
  "client": { "ip": "10.0.0.7", "user_agent": "Mozilla/5.0 …", "ci_cd_origin": false }
}
```

`query.type` is the query's one stored type. `query.statement_types` lists every kind of statement in the submission, sorted: a `BEGIN … COMMIT` batch, a MongoDB write batch or a Cypher statement can insert, update and delete together, so a hook that decides by type should read the list (for example `["DELETE", "INSERT"]` on a batch stored as `INSERT`). One statement can do the same: an upsert lists `["INSERT", "UPDATE"]`, a `MERGE` the kind of each of its branches. It is empty only when `type` is absent.

`query.has_where_clause` is one flag for the whole submission, and an upsert or a `MERGE` has no `WHERE` although the update it makes reaches only the rows its keys or its `ON` condition single out. `query.filtered_write_types` lists those kinds, sorted — `["UPDATE"]` for `INSERT … ON CONFLICT DO UPDATE` — so a hook that refuses an update or a delete without a `WHERE` should treat a kind in this list as filtered. It is empty for every other submission. See [05-backend.md](05-backend.md#routing-filtered-write-kinds).

The endpoint must answer **2xx** with a JSON body **and** an `X-AccessFlow-Signature: sha256=<hex HMAC-SHA256 of the raw response body>` header keyed with the same secret:

```json
{ "request_id": "5c1f0c3e-…", "decision": "ESCALATE", "approvals": 1, "reason": "Touches PII outside business hours" }
```

| `decision` | Effect |
|---|---|
| `ALLOW` | No effect. The grant fast path and the review plan decide exactly as if no hook existed. |
| `ESCALATE` | Human review with the plan's minimum plus `approvals` (1–10, default 1). |
| `REQUIRE_APPROVALS` | Human review with `max(approvals, plan minimum)` approvals (`approvals` 1–10, required). A hook can raise the bar but never lower it. |
| `REJECT` | The query is rejected. |

`request_id` must echo the request's. `reason` is optional and truncated to 500 characters. The response body is read up to 64 KiB. **Every other outcome is a failure** and sends the query to human review at the plan's minimum, with the grant fast path and the plan's own auto-approval suppressed: timeout, connection error, a non-2xx status (redirects are not followed, so a 3xx counts), a missing or wrong response signature, a `request_id` mismatch, an unparseable or oversized body, a `decision` outside the four above — `AUTO_APPROVE` and `APPROVE` included — a missing or out-of-range `approvals`, an address refused at call time, or an open circuit breaker.

#### Query detail

`GET /queries/{id}` gains:

- `matched_policy.source` — `POLICY` or `DECISION_HOOK` — and `matched_policy.decision_hook_id`. A hook that escalated, required approvals or rejected is recorded on the query's routing decision with `source: DECISION_HOOK` and a null `policy_id`.
- `decision_hook` — present whenever a hook was consulted, including `ALLOW` and failures:

```json
"decision_hook": {
  "decision_hook_id": "uuid",
  "decision_hook_name": "OPA production gate",
  "outcome": "FAILED",
  "failure": "TIMEOUT",
  "requested_approvals": null,
  "reason": null,
  "http_status": null,
  "latency_ms": 2003,
  "evaluated_at": "2026-09-28T10:00:02Z"
}
```

`outcome` is `ALLOW`, `ESCALATE`, `REQUIRE_APPROVALS`, `REJECT` or `FAILED`. `failure` is set only for `FAILED`: `TIMEOUT`, `TRANSPORT_ERROR`, `NON_2XX`, `UNPARSEABLE`, `SIGNATURE_MISMATCH`, `INVALID_DECISION`, `SSRF_BLOCKED` or `CIRCUIT_OPEN`.

#### Decision-hook Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure on the request body |
| 403 | `FORBIDDEN` | Caller lacks `ROUTING_POLICY_MANAGE` |
| 404 | `DECISION_HOOK_NOT_FOUND` | Hook does not exist or is in another organization |
| 404 | `DATASOURCE_NOT_FOUND` | `datasource_id` does not exist in the caller's organization |
| 409 | `DECISION_HOOK_SCOPE_CONFLICT` | The datasource, or the organization default, already has a hook |
| 422 | `DECISION_HOOK_INVALID` | The endpoint URL failed the scheme or address check |

### SQL Review Rulesets (`/admin/sql-review-rulesets`) *(`SQL_REVIEW_MANAGE`)* (#863)

Administration of the deterministic SQL review rulesets (epic #860): one ruleset per `environment` per organization (`DEVELOPMENT` / `TEST` / `STAGING` / `PRODUCTION`) plus at most one organization-wide default (`environment` absent). A datasource resolves to the ruleset bound to its `environment`, else the default, else no rules. A ruleset assigns each built-in rule a severity — `OFF` (not evaluated), `WARN` (reported, no workflow effect), `BLOCK` (reported and, since #864, the query can never auto-approve — every auto-approve path is suppressed and it lands in `PENDING_REVIEW`; `BLOCK` never rejects) — and, for the two parameterised rules, its params. Every catalog rule not named in a ruleset runs at its built-in default severity (see [GET /sql-review/rules](#get-sql-reviewrules--response-200-863)). Storage: [docs/03-data-model.md → SQL review](03-data-model.md#sql-review-sqlreview-861--epic-860).

All endpoints require the `SQL_REVIEW_MANAGE` permission (`WORKFLOW_ADMIN` group, held by the system `ADMIN` role) and operate within the caller's organization. Every mutation writes an audit row — `SQL_REVIEW_RULESET_CREATED` / `SQL_REVIEW_RULESET_UPDATED` / `SQL_REVIEW_RULESET_DELETED` against resource type `sql_review_ruleset`.

#### POST /admin/sql-review-rulesets — Request Body

```json
{
  "name": "Production",
  "description": "Payroll is off limits; every unbounded write goes to a human",
  "environment": "PRODUCTION",
  "enabled": true,
  "rules": [
    { "rule_id": "select_star", "severity": "OFF" },
    { "rule_id": "missing_limit_on_select", "severity": "BLOCK" },
    { "rule_id": "protected_table", "severity": "BLOCK", "params": { "globs": ["payroll.*", "*.audit_log"] } },
    { "rule_id": "disallowed_function", "severity": "BLOCK", "params": { "names": ["pg_sleep", "dblink"] } }
  ]
}
```

`name` is **required** (≤ 255 characters). `description` is optional (≤ 2000). `environment` is optional — omit it (or send `null`) to create the organization-wide default. `enabled` defaults to `true`; a disabled ruleset that is bound to a datasource's environment resolves to *no rules* and does **not** fall through to the default. `rules` is optional (default: no rows — every rule at its built-in severity); each entry needs `rule_id` (a catalog id, ≤ 100 characters) and `severity`, and `params` is a JSON object of **string arrays** keyed by the rule's declared param key. A rule id may appear at most once.

**Response 201:** Full ruleset object (see the list shape below). `Location` header points to `/api/v1/admin/sql-review-rulesets/{id}`.
**Response 400:** Bean Validation failure on the request body, or a body that does not deserialize (an unknown `severity` / `environment` literal). `error: VALIDATION_ERROR`.
**Response 409:** Another ruleset in the organization is already bound to that `environment` — `error: SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` (the `ProblemDetail` carries `environment`) — or the organization already has a default ruleset — `error: SQL_REVIEW_RULESET_DEFAULT_CONFLICT`.
**Response 422:** Malformed rule configuration — a `rule_id` the catalog does not know, a duplicate `rule_id`, `params` on a parameterless rule or under an undeclared key, a required list that is absent (with no built-in defaults), an empty list or a blank entry, or an entry that does not match the param's `value_pattern`. `error: SQL_REVIEW_RULESET_INVALID`; `detail` names the offending rule / value.

#### GET /admin/sql-review-rulesets — Response 200

Returns every ruleset in the caller's organization, ordered by `name` (no pagination — at most five per organization).

```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "name": "Production",
    "description": "Payroll is off limits; every unbounded write goes to a human",
    "environment": "PRODUCTION",
    "enabled": true,
    "rules": [
      { "rule_id": "disallowed_function", "severity": "BLOCK", "params": { "names": ["pg_sleep", "dblink"] } },
      { "rule_id": "missing_limit_on_select", "severity": "BLOCK", "params": {} },
      { "rule_id": "protected_table", "severity": "BLOCK", "params": { "globs": ["payroll.*", "*.audit_log"] } },
      { "rule_id": "select_star", "severity": "OFF", "params": {} }
    ],
    "created_at": "2026-09-11T10:00:00Z",
    "updated_at": "2026-09-11T10:00:00Z"
  }
]
```

`rules` is ordered by `rule_id` and lists only the rules the ruleset configures explicitly. `environment` and `description` are **absent** (not `null`) on the organization-wide default / when unset — a client must test for presence, not for `null`.

#### GET /admin/sql-review-rulesets/{id} — Response 200

Single ruleset object (same shape as a list element). **Response 404:** `SQL_REVIEW_RULESET_NOT_FOUND` when the ruleset is missing or in another organization.

#### PUT /admin/sql-review-rulesets/{id}

Full replace — same body as `POST`, every field taken as sent: an omitted `description` clears it, an omitted `environment` turns the ruleset into the organization-wide default, an omitted `enabled` means `true`, and `rules` is the **complete** new rule-config set (an omitted or empty list removes every configured row). **Response 200:** updated ruleset object. **Response 400:** `VALIDATION_ERROR`. **Response 404:** `SQL_REVIEW_RULESET_NOT_FOUND`. **Response 409:** `SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` / `SQL_REVIEW_RULESET_DEFAULT_CONFLICT` when the new binding is already taken by *another* ruleset. **Response 422:** `SQL_REVIEW_RULESET_INVALID`.

#### DELETE /admin/sql-review-rulesets/{id}

Deletes the ruleset and its rule configs. Findings already recorded on queries are untouched. **Response 204:** No content. **Response 404:** `SQL_REVIEW_RULESET_NOT_FOUND`.

#### SQL-review-rulesets Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure, or an unreadable body (unknown `severity` / `environment` literal) |
| 403 | `FORBIDDEN` | Caller lacks `SQL_REVIEW_MANAGE` |
| 404 | `SQL_REVIEW_RULESET_NOT_FOUND` | Ruleset does not exist or is in another organization |
| 409 | `SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` | Another ruleset in the organization is already bound to that environment (`environment` property) |
| 409 | `SQL_REVIEW_RULESET_DEFAULT_CONFLICT` | The organization already has a default ruleset |
| 422 | `SQL_REVIEW_RULESET_INVALID` | Unknown or duplicate `rule_id`, or malformed `params` |

### SQL Review Custom Rules (`/admin/sql-review-rules`) *(`SQL_REVIEW_MANAGE`)* (#1010)

Administration of an organization's own SQL review rules (epic #1008). A custom rule is a condition tree over facts derived from one parsed statement — the criteria vocabulary, limits and evaluation semantics are in [docs/19-sql-review.md → Custom rules](19-sql-review.md#custom-rules-1009-epic-1008) — plus the message a matching statement is reported with. A saved, enabled rule joins the catalog: it is listed by [GET /sql-review/rules](#get-sql-reviewrules--response-200-863) with `custom: true`, can be configured in any ruleset like a built-in (`rule_id` in `rules[]`, no `params`), runs at its own `default_severity` where a ruleset does not configure it, and is evaluated by `POST /sql-review/evaluate` and at submission. Storage: [docs/03-data-model.md → SQL review](03-data-model.md#sql-review-sqlreview-861--epic-860).

All endpoints require `SQL_REVIEW_MANAGE` and operate within the caller's organization. Every mutation writes an audit row — `SQL_REVIEW_RULE_CREATED` / `SQL_REVIEW_RULE_UPDATED` / `SQL_REVIEW_RULE_DELETED` against resource type `sql_review_rule` (metadata `rule_id`, `name`, `category`, `default_severity`, `enabled`). `POST /test` writes nothing.

#### POST /admin/sql-review-rules — Request Body

```json
{
  "rule_id": "custom_no_unbounded_billing_update",
  "name": "No unbounded billing updates",
  "description": "Every UPDATE on the billing schema needs a WHERE clause",
  "message": "{statement_type} on {tables} has no WHERE clause",
  "category": "STATEMENT_SAFETY",
  "default_severity": "BLOCK",
  "enabled": true,
  "condition": {
    "type": "and",
    "children": [
      { "type": "query_type", "any_of": ["UPDATE"] },
      { "type": "referenced_table", "globs": ["billing.*"] },
      { "type": "has_where", "expected": false }
    ]
  }
}
```

| Field | Rule |
|-------|------|
| `rule_id` | **Required.** `custom_` followed by a slug matching `^[a-z][a-z0-9_]{2,60}$`. Unique per organization; **immutable** after create. |
| `name` | **Required**, ≤ 255 characters. Shown as written — never localized. |
| `description` | Optional, ≤ 2000 characters. |
| `message` | **Required**, ≤ 500 characters. `{tables}`, `{functions}` and `{statement_type}` are substituted per statement; the rendered text is snapshotted into each finding. |
| `category` | **Required.** `STATEMENT_SAFETY` / `PERFORMANCE` / `SCHEMA_CHANGE` / `DATA_PROTECTION`. |
| `default_severity` | **Required.** `OFF` / `WARN` / `BLOCK` — the severity wherever a ruleset does not configure the rule. |
| `enabled` | Optional, default `true`. A disabled rule leaves evaluation and the catalog but keeps its ruleset configs. |
| `condition` | **Required.** The `"type"`-discriminated condition tree — depth ≤ 5, ≤ 20 leaves, every list non-empty, a `sql_matches` regex ≤ 500 characters that compiles. |

An organization holds at most **50** custom rules.

**Response 201:** Full rule object (see the list shape below). `Location` header points to `/api/v1/admin/sql-review-rules/{id}`.
**Response 400:** Bean Validation failure — a missing field, a `rule_id` that does not match the pattern, a blank or over-long `name` / `message` / `description` — or a body that does not deserialize (an unknown `category` / `default_severity` literal). `error: VALIDATION_ERROR`.
**Response 409:** The organization already has a rule with that `rule_id` (also when a concurrent create wins the race). `error: SQL_REVIEW_RULE_CONFLICT`; the `ProblemDetail` carries `rule_id`.
**Response 422:** A malformed rule the request shape cannot catch — a condition that does not decode or breaks a limit (depth, leaf count, an empty list, an invalid glob or function name), an uncompilable or over-long regex — or the 50-rule cap reached. `error: SQL_REVIEW_RULE_INVALID`; `detail` names the problem.

#### GET /admin/sql-review-rules — Response 200

Every custom rule of the caller's organization, enabled or not, ordered by `rule_id` (no pagination — at most 50).

```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "rule_id": "custom_no_unbounded_billing_update",
    "name": "No unbounded billing updates",
    "description": "Every UPDATE on the billing schema needs a WHERE clause",
    "message": "{statement_type} on {tables} has no WHERE clause",
    "category": "STATEMENT_SAFETY",
    "default_severity": "BLOCK",
    "enabled": true,
    "condition": {
      "type": "and",
      "children": [
        { "type": "query_type", "any_of": ["UPDATE"] },
        { "type": "referenced_table", "globs": ["billing.*"] },
        { "type": "has_where", "expected": false }
      ]
    },
    "created_at": "2026-10-06T10:00:00Z",
    "updated_at": "2026-10-06T10:00:00Z"
  }
]
```

`description` is **absent** (not `null`) when unset.

#### GET /admin/sql-review-rules/{id} — Response 200

Single rule object (same shape as a list element). **Response 404:** `SQL_REVIEW_RULE_NOT_FOUND` when the rule is missing or in another organization.

#### PUT /admin/sql-review-rules/{id}

Full replace — same body as `POST`, every field taken as sent (an omitted `description` clears it, an omitted `enabled` means `true`). `rule_id` must equal the stored one; changing it is `422 SQL_REVIEW_RULE_INVALID` (delete and re-create instead — ruleset configs and recorded findings reference the id). **Response 200:** updated rule object. **Response 400:** `VALIDATION_ERROR`. **Response 404:** `SQL_REVIEW_RULE_NOT_FOUND`. **Response 422:** `SQL_REVIEW_RULE_INVALID`.

#### DELETE /admin/sql-review-rules/{id}

Deletes the rule and every `sql_review_rule_configs` row that names it in the organization's rulesets. Findings already recorded keep the rule id and their snapshotted message. **Response 204:** No content. **Response 404:** `SQL_REVIEW_RULE_NOT_FOUND`.

#### POST /admin/sql-review-rules/test — Request Body

Runs a **draft** rule against SQL and returns the findings it would produce — the drawer's "Test against SQL" panel. Nothing is persisted, audited or published, and the rule need not be saved: `rule` is validated exactly like a `POST` body (but its `rule_id` is not checked for uniqueness and the 50-rule cap does not apply).

```json
{
  "rule": { "rule_id": "custom_no_unbounded_billing_update", "name": "…", "message": "{statement_type} on {tables} has no WHERE clause",
            "category": "STATEMENT_SAFETY", "default_severity": "BLOCK", "condition": { "type": "has_where", "expected": false } },
  "sql": "UPDATE billing.invoices SET paid = true",
  "dialect": "POSTGRESQL"
}
```

`sql` is **required** (≤ 100 000 characters). `dialect` is optional (default `POSTGRESQL`) and must be one of the relational types — the criteria are dialect-neutral, so it only decides whether the request is accepted — `POSTGRESQL`, `MYSQL`, `MARIADB`, `ORACLE`, `MSSQL`, `CUSTOM`.

**Response 200:**

```json
{
  "findings": [
    { "rule_id": "custom_no_unbounded_billing_update", "severity": "BLOCK", "statement_index": 0, "line_number": 1,
      "message": "UPDATE on billing.invoices has no WHERE clause" }
  ]
}
```

Findings carry the draft's `default_severity` (a draft at `OFF` is run at `WARN`, so its condition can still be checked), are ordered like `POST /sql-review/evaluate`, and `message` is the rule's message with its placeholders substituted. **Response 400:** `VALIDATION_ERROR`. **Response 422:** `SQL_REVIEW_RULE_INVALID` for a malformed draft or an unsupported `dialect`, or `INVALID_SQL` when the SQL does not parse.

#### SQL-review-rules Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure (missing field, `rule_id` not matching the pattern, blank or over-long text), or an unreadable body (unknown `category` / `default_severity` / `dialect` literal) |
| 403 | `FORBIDDEN` | Caller lacks `SQL_REVIEW_MANAGE` |
| 404 | `SQL_REVIEW_RULE_NOT_FOUND` | Rule does not exist or is in another organization |
| 409 | `SQL_REVIEW_RULE_CONFLICT` | The organization already has a rule with that `rule_id` (`rule_id` property) |
| 422 | `SQL_REVIEW_RULE_INVALID` | Changed `rule_id` on `PUT`, a condition that does not decode or breaks a limit, a bad regex, 50-rule cap reached, unsupported test `dialect` |
| 422 | `INVALID_SQL` | `POST /test` only — the SQL does not parse |

### Policy simulator (AF-630)

A **read-only dry run** of a draft policy against the organization's own historical query traffic,
so an admin can see the blast radius *before* saving. Nothing is persisted, and nothing is ever
executed against a customer database — row-security shapes are classified statically (see
[docs/05-backend.md → Policy simulator](05-backend.md#policy-simulator-af-630)).

There is one endpoint per policy kind, each gated by the permission that already governs that
policy — there is no umbrella simulate endpoint and no new permission:

| Method | Path | Permission |
|--------|------|------------|
| `POST` | `/admin/routing-policies/simulate` | `ROUTING_POLICY_MANAGE` |
| `POST` | `/datasources/{id}/row-security-policies/simulate` | `ROW_SECURITY_MANAGE` |
| `POST` | `/datasources/{id}/masking-policies/simulate` | `MASKING_POLICY_MANAGE` |

**A/B semantics.** Every simulation evaluates the corpus **twice** — once against the org's current
policy set (*baseline*), once against that set with the draft applied (*simulated*) — and reports
the diff between those two runs. It deliberately does **not** diff against what actually happened
historically: real outcomes are confounded by the grant fast-path (#582), review-plan fall-through,
break-glass (AF-385), external-ticket decisions (AF-453) and the AI-failure path, none of which the
draft changes. The historical status is still carried on each sample row as context, never as the
baseline.

**The draft.** `draft` carries the same fields as the matching `POST` body, plus an optional
`replaces_policy_id`. When set, the named policy is *replaced* by the draft in the simulated set
(the "edit an existing policy" case); when null the draft is *added* (the "new policy" case). The
draft is validated exactly as a create would be — the same `422` codes — but never written.

**Bounding.** `from`/`to` are required and `to` must be after `from`; the window may not exceed
`accessflow.policy-simulation.max-window` (default 90 days). At most
`accessflow.policy-simulation.max-rows` rows (default 5 000) are evaluated, newest first; when more
match, `truncated` is `true` and every count is over the evaluated subset only. `samples` is capped
independently at 100 rows — the counts are the answer, the samples are the drill-down.

**Caveats.** Replaying past traffic cannot reconstruct every signal as it stood at submission. Each
response carries a `caveats` array naming the approximations that applied, so a client can render
them rather than imply a precision the data does not have:

| `caveats` value | Meaning |
|---|---|
| `MEMBERSHIP_STATE_CURRENT` | The submitter's role and group memberships are read as they are **now**, not as of submission. |
| `ANOMALY_STATE_CURRENT` | The UBA anomaly signal (AF-383) is read as it is **now**. Routing only. |
| `COLUMN_MATCH_BARE_NAME` | Persisted result columns record a name only (no schema/table), so a column the statement does not name (one a `*` expands to) is matched on its bare name and may be over-reported where two tables share a column name. Masking only. |
| `ENGINE_CLASSIFICATION_UNAVAILABLE` | At least one row could not be classified offline — the datasource's engine needs live schema knowledge (Cassandra / ScyllaDB). Those rows are counted in `unclassifiable_count` and are **never** reported as safe. Row security only. |

#### POST /admin/routing-policies/simulate — Request Body

```json
{
  "from": "2026-06-01T00:00:00Z",
  "to": "2026-09-01T00:00:00Z",
  "datasource_id": null,
  "draft": {
    "replaces_policy_id": null,
    "name": "Block prod payroll deletes",
    "datasource_id": null,
    "priority": 10,
    "enabled": true,
    "condition": {
      "type": "and",
      "children": [
        { "type": "query_type", "any_of": ["DELETE"] },
        { "type": "referenced_table", "globs": ["payroll.*"] }
      ]
    },
    "action": "AUTO_REJECT",
    "required_approvals": null,
    "reason": "Payroll deletes require an out-of-band change request"
  }
}
```

`from`, `to` and `draft` are required. `datasource_id` at the top level narrows the **corpus** to one
datasource; `draft.datasource_id` is the draft policy's own scope (null = org-wide), exactly as on
`POST /admin/routing-policies`. The corpus is every `query_requests` row created in the window,
whatever its final status — routing runs at submission, so restricting to executed queries would
under-report.

A key that is not one of these fields — at the top level or in `draft` — is `400`, as on create and
update: the application's mapper would otherwise drop a misspelled or camelCase `datasourceId`
and preview a different policy, over different traffic, than the one about to be saved.

#### POST /admin/routing-policies/simulate — Response 200

```json
{
  "period_from": "2026-06-01T00:00:00Z",
  "period_to": "2026-09-01T00:00:00Z",
  "datasource_id": null,
  "evaluated_count": 1284,
  "changed_count": 312,
  "skipped_ai_failed_count": 7,
  "truncated": false,
  "outcome_deltas": [
    { "baseline_action": "NO_MATCH", "simulated_action": "AUTO_REJECT", "count": 297 },
    { "baseline_action": "ESCALATE", "simulated_action": "AUTO_REJECT", "count": 15 }
  ],
  "user_impacts": [
    {
      "user_id": "uuid",
      "email": "analyst@example.com",
      "display_name": "Dana Analyst",
      "changed_count": 47,
      "simulated_actions": ["AUTO_REJECT"]
    }
  ],
  "samples": [
    {
      "query_request_id": "uuid",
      "submitted_by_email": "analyst@example.com",
      "datasource_name": "prod-payroll",
      "query_type": "DELETE",
      "created_at": "2026-07-14T09:12:00Z",
      "historical_status": "EXECUTED",
      "baseline": null,
      "simulated": {
        "action": "AUTO_REJECT",
        "policy_id": null,
        "policy_name": "Block prod payroll deletes",
        "is_draft": true,
        "required_approvals": null
      }
    }
  ],
  "caveats": ["MEMBERSHIP_STATE_CURRENT", "ANOMALY_STATE_CURRENT"]
}
```

`skipped_ai_failed_count` is the number of rows excluded because AI analysis failed on them:
production sends those straight to human review without consulting routing at all, so replaying them
would credit a draft with traffic it would never have seen. They are outside `evaluated_count`.

`baseline` and `simulated` are each `null` when **no** policy matched on that side — the query falls
through to the grant fast-path and then the datasource's review plan, exactly as in production.
`is_draft` is `true` when the match is the draft itself (which has no id yet). `required_approvals`
is the matched policy's raw column: an absolute minimum for `REQUIRE_APPROVALS`, a **delta** added to
the review plan's minimum for `ESCALATE`, and `null` for the two auto actions — the same semantics as
the CRUD endpoint. `outcome_deltas` lists only rows where the two sides differ, so
`changed_count` is its sum. `user_impacts` is ordered by `changed_count` descending.

#### POST /datasources/{id}/row-security-policies/simulate — Request Body

```json
{
  "from": "2026-06-01T00:00:00Z",
  "to": "2026-09-01T00:00:00Z",
  "draft": {
    "replaces_policy_id": null,
    "table_name": "public.orders",
    "column_name": "tenant_id",
    "operator": "EQUALS",
    "value_type": "VARIABLE",
    "value_expression": "user.tenant",
    "applies_to_roles": [],
    "applies_to_group_ids": [],
    "applies_to_user_ids": [],
    "enabled": true
  }
}
```

The corpus is the datasource's `query_requests` in the window, restricted to `EXECUTED` rows — row
security acts on what actually ran, so only executed queries carry a meaningful SQL shape. (All three
simulators read `query_requests` through `core.api`; `query_snapshots` lives in the `workflow` module,
and `proxy`/`security` reading it would close a Spring Modulith cycle.)

#### POST /datasources/{id}/row-security-policies/simulate — Response 200

```json
{
  "period_from": "2026-06-01T00:00:00Z",
  "period_to": "2026-09-01T00:00:00Z",
  "datasource_id": "uuid",
  "evaluated_count": 812,
  "changed_count": 41,
  "unclassifiable_count": 0,
  "truncated": false,
  "transition_counts": [
    { "transition": "NEWLY_FILTERED", "count": 20 },
    { "transition": "NEWLY_DENY_ALL", "count": 12 },
    { "transition": "NEWLY_FAILS_CLOSED", "count": 9 }
  ],
  "user_impacts": [
    {
      "user_id": "uuid",
      "email": "analyst@example.com",
      "display_name": "Dana Analyst",
      "newly_filtered_count": 20,
      "newly_denied_count": 12,
      "newly_fails_closed_count": 9
    }
  ],
  "samples": [
    {
      "query_request_id": "uuid",
      "submitted_by_email": "analyst@example.com",
      "query_type": "SELECT",
      "created_at": "2026-07-14T09:12:00Z",
      "transition": "NEWLY_FAILS_CLOSED",
      "baseline_outcome": "NOT_APPLICABLE",
      "simulated_outcome": "FAIL_CLOSED",
      "reason": "Row security cannot be applied to a query with set operations (UNION/INTERSECT/EXCEPT) over a protected table"
    }
  ],
  "caveats": ["MEMBERSHIP_STATE_CURRENT"]
}
```

`baseline_outcome` / `simulated_outcome` are `RowSecurityOutcome` values — `APPLIED`, `DENY_ALL`,
`FAIL_CLOSED`, `NOT_APPLICABLE`, `UNKNOWN`. `transition` is the diff between them:
`NEWLY_FILTERED`, `NEWLY_DENY_ALL`, `NEWLY_FAILS_CLOSED`, `NO_LONGER_FILTERED`, `UNCHANGED`, or
`UNCLASSIFIABLE`. `reason` carries the engine's own localized explanation for a fail-closed shape —
the same message the query would have been rejected with at runtime (`ROW_SECURITY_UNREWRITABLE`).
An `UNCLASSIFIABLE` row means the engine cannot answer without live schema knowledge; it is counted
in `unclassifiable_count`, listed in `transition_counts`, and must never be presented as safe.

#### POST /datasources/{id}/masking-policies/simulate — Request Body

```json
{
  "from": "2026-06-01T00:00:00Z",
  "to": "2026-09-01T00:00:00Z",
  "draft": {
    "replaces_policy_id": null,
    "column_ref": "customers.email",
    "strategy": "PARTIAL",
    "strategy_params": { "visible_suffix": "4" },
    "reveal_to_roles": ["ADMIN"],
    "reveal_to_group_ids": [],
    "reveal_to_user_ids": [],
    "enabled": true
  }
}
```

#### POST /datasources/{id}/masking-policies/simulate — Response 200

```json
{
  "period_from": "2026-06-01T00:00:00Z",
  "period_to": "2026-09-01T00:00:00Z",
  "datasource_id": "uuid",
  "evaluated_count": 812,
  "changed_count": 130,
  "newly_masked_count": 130,
  "newly_revealed_count": 0,
  "truncated": false,
  "user_impacts": [
    {
      "user_id": "uuid",
      "email": "analyst@example.com",
      "display_name": "Dana Analyst",
      "newly_masked_columns": ["email"],
      "newly_revealed_columns": [],
      "affected_query_count": 43
    }
  ],
  "column_impacts": [
    { "column_name": "email", "newly_masked_query_count": 130, "newly_revealed_query_count": 0 }
  ],
  "samples": [
    {
      "query_request_id": "uuid",
      "submitted_by_email": "analyst@example.com",
      "created_at": "2026-07-14T09:12:00Z",
      "newly_masked_columns": ["email"],
      "newly_revealed_columns": []
    }
  ],
  "caveats": ["MEMBERSHIP_STATE_CURRENT", "COLUMN_MATCH_BARE_NAME"]
}
```

Only executed SELECTs with a persisted result set (`query_request_results`) contribute — a query with
no stored result has no columns to compare, and is skipped rather than counted as unchanged, so
`evaluated_count` reports how many rows actually carried column metadata. `changed_count` is the
number of those where at least one column's masked-ness flips.

A column is masked in the replay by what the stored statement read, as at execution: a masked column
returned under an alias or inside an expression is reported under the name it was returned as
(`SELECT ssn AS x` reports `x`), and a computed value counts as fully masked whatever the strategy.
On an engine datasource (MongoDB, Redis, …) columns are matched by name alone.

The response carries **no SQL text**. A per-user impact list is inherent to the feature ("these four
users would lose access"), but the statements themselves are not: `MASKING_POLICY_MANAGE` and
`ROW_SECURITY_MANAGE` do not otherwise grant read access to other people's queries, and a simulation
must not become a side channel for them. Drill-down rows carry the query id, so a caller who *does*
hold `QUERY_VIEW_ALL` can follow the link.

#### Policy-simulator Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure on the request body |
| 400 | `INVALID_SIMULATION_PERIOD` | `from`/`to` missing, inverted, or spanning more than `max-window` |
| 403 | `FORBIDDEN` | Caller lacks the policy kind's manage permission |
| 404 | `DATASOURCE_NOT_FOUND` | Datasource missing or in another organization |
| 404 | `ROUTING_POLICY_NOT_FOUND` / `ROW_SECURITY_POLICY_NOT_FOUND` / `MASKING_POLICY_NOT_FOUND` | `replaces_policy_id` names a policy that does not exist here |
| 422 | `ROUTING_POLICY_INVALID` / `ILLEGAL_ROW_SECURITY_POLICY` / `ILLEGAL_MASKING_POLICY` | The draft would be rejected as a create |


### Access explainer (AF-859)

Two **read-only** admin endpoints that answer *why* a query would be decided the way it would, and
*who* can reach a table — both by driving the **same evaluators production uses** rather than
re-deriving their rules. A second implementation would drift from enforcement, and an explainer that
disagrees with the gate is worse than none.

| Method | Path | Permission |
|--------|------|------------|
| `POST` | `/admin/access-simulations` | `DATASOURCE_PERMISSION_MANAGE` |
| `GET` | `/admin/effective-access` | `DATASOURCE_PERMISSION_MANAGE` **or** `ACCESS_USAGE_REPORT_VIEW` |
| `GET` | `/admin/effective-access/users/{userId}/datasources/{datasourceId}` | `DATASOURCE_PERMISSION_MANAGE` only (#946) |

`effective-access` also admits `ACCESS_USAGE_REPORT_VIEW` so auditors — who already read exactly this
class of data at [`/admin/over-provisioned-access`](#over-provisioned-access-endpoints-625) — can use it
read-only. Neither endpoint adds a `Permission` value.

The sibling traces for the other two governed request kinds are
[Decision traces for API calls and deployments (AF-967)](#decision-traces-for-api-calls-and-deployments-af-967).

**Not the policy simulator.** [Policy simulator (AF-630)](#policy-simulator-af-630) replays *historical
traffic* against a *draft policy* and reports an aggregated A/B diff. This replays *current policy* against
*one hypothetical request* and returns a per-step trace for a single decision. Neither is an umbrella over
the other — which is why the trace endpoint is `access-simulations` rather than the `policy-simulations`
the issue proposed: the latter name would have read as the umbrella over the three per-policy-kind
endpoints that AF-630 deliberately declined to build.

**Read-only guarantee.** A simulation creates no `query_requests` row, opens no connection to a customer
database, publishes no event, sends no notification, and makes no AI call. `risk_level` / `risk_score` are
the *hypothetical* verdict supplied by the caller — the simulator never calls the AI provider, which would
spend the organization's budget against the AF-55 guardrails and make the endpoint non-deterministic.

**Scope boundary.** `effective-access` answers *who may submit*, not *what would happen*. For the latter,
follow up with one simulation per user of interest. It is deliberately not an N-user simulation loop.

#### POST /admin/access-simulations — Request Body

```json
{
  "user_id": "8f14e45f-ceea-467a-9fb2-6e1f9c1f6a11",
  "datasource_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "sql": "UPDATE payments SET status = 'void' WHERE id = 42",
  "ai_outcome": "COMPLETED",
  "risk_level": "HIGH",
  "risk_score": 82
}
```

`ai_outcome` selects which of the three production listener branches to model:

| `ai_outcome` | Models | Effect on the trace |
|---|---|---|
| `COMPLETED` | AI analysis returned a verdict | Full chain with the supplied risk signal |
| `SKIPPED` | `datasource.ai_analysis_enabled = false` | Full chain with **no** risk signal — risk-based routing conditions evaluate to `false`. The review plan's `auto_approve_reads` approves every `SELECT` when the plan has `requires_ai_review=false` and does not apply when it is `true` (`REVIEW_PLAN` reason `workflow.decision.plan.requires_ai_review`); `requires_human_approval=false` approves either way (#1518) |
| `FAILED` | AI analysis errored | Routing, the grant fast path and the review plan are all **`SKIP`** — production sends a failed analysis straight to `PENDING_REVIEW` and never routes it |

`ai_outcome` is optional. Omitted, the trace runs under the outcome production would produce on this
datasource (#1518): `SKIPPED` when `ai_analysis_enabled = false`; `FAILED` when AI is on but no AI
config is bound (the live analyzer fails there); otherwise `COMPLETED`, using the supplied
`risk_level` / `risk_score`, or no risk signal at all (caveat `AI_VERDICT_ABSENT`). A supplied outcome
is always followed, as a what-if, and flagged `AI_OUTCOME_MISMATCH` when the datasource would not
produce it. The outcome the trace actually ran under is echoed as `ai_outcome` in the response.
`risk_score` defaults to `-1`, which is the same "absent" sentinel the live `AiAnalysisCompletedEvent`
uses.

> **Send `risk_level` and `risk_score` together, or neither.** Every risk-based routing condition —
> on the level as well as on the score — requires *both* a level and a score of `0` or more. The
> grant-covered fast path (#582) is the exception: it gates on the level alone. So
> `{"risk_level": "HIGH"}` with no score suppresses the fast path while making every risk policy,
> including a `risk_level in [HIGH, CRITICAL]` one, report `matched: false`. That is the single most
> likely thing to misread in this endpoint.

#### POST /admin/access-simulations — Response 200

```json
{
  "resulting_status": "PENDING_REVIEW",
  "steps": [
    {
      "step": "DATASOURCE_GATES",
      "outcome": "ALLOW",
      "reason": "Datasource is active and visible to the simulated user",
      "details": { "db_type": "POSTGRESQL", "active": true, "ai_analysis_enabled": true, "visible_to_user": true }
    },
    { "step": "QUOTA", "outcome": "ALLOW", "reason": "Organization query quota not exceeded", "details": {} },
    {
      "step": "SQL_PARSE",
      "outcome": "ALLOW",
      "reason": "Statement parsed as UPDATE",
      "details": { "query_type": "UPDATE", "referenced_tables": ["payments"], "transactional": false, "has_where_clause": true, "has_limit_clause": false, "query_shapes": [], "shapes_analyzed": true }
    },
    {
      "step": "EFFECTIVE_PERMISSION",
      "outcome": "ALLOW",
      "reason": "Effective permission grants WRITE and covers every referenced table",
      "details": {
        "query_admin_short_circuit": false,
        "contributing_grants": [
          { "source_kind": "DIRECT", "source_id": "1c9a…", "group_id": null, "group_name": null, "expires_at": null },
          { "source_kind": "GROUP", "source_id": "77b2…", "group_id": "0a41…", "group_name": "payments-oncall", "expires_at": "2026-10-01T00:00:00Z" }
        ],
        "rejected_tables": [],
        "denied_tables": [],
        "rejected_columns": [],
        "expires_at": "2026-10-01T00:00:00Z"
      }
    },
    {
      "step": "CHANGE_LEDGER",
      "outcome": "NO_MATCH",
      "reason": "Nothing in this statement’s text makes the change ledger refuse it",
      "details": {}
    },
    {
      "step": "SQL_REVIEW",
      "outcome": "NO_MATCH",
      "reason": "No blocking SQL review finding",
      "details": {}
    },
    { "step": "BYTES_SCANNED_CAP", "outcome": "NO_MATCH", "reason": "No bytes-scanned cap applies", "details": {} },
    { "step": "DATA_BUDGET", "outcome": "NO_MATCH", "reason": "No data budget applies", "details": {} },
    {
      "step": "ROUTING_POLICIES",
      "outcome": "MATCH",
      "reason": "Policy \"Escalate prod payment writes\" matched at priority 10",
      "details": {
        "matched_policy_id": "b1f0…",
        "matched_policy_name": "Escalate prod payment writes",
        "action": "ESCALATE",
        "policies": [
          { "policy_id": "a0c1…", "name": "Block payroll deletes", "priority": 5, "action": "AUTO_REJECT", "matched": false, "decisive": false },
          { "policy_id": "b1f0…", "name": "Escalate prod payment writes", "priority": 10, "action": "ESCALATE", "required_approvals": 2, "matched": true, "decisive": true },
          { "policy_id": "c2e3…", "name": "Auto-approve low-risk reads", "priority": 20, "action": "AUTO_APPROVE", "matched": false, "decisive": false }
        ],
        "effective_min_approvals": 3
      }
    },
    { "step": "DECISION_HOOK", "outcome": "SKIP", "reason": "An earlier stage decided, so the decision hook was not consulted", "details": {} },
    { "step": "GRANT_FAST_PATH", "outcome": "SKIP", "reason": "A routing policy already decided this request", "details": {} },
    { "step": "REVIEW_PLAN", "outcome": "SKIP", "reason": "A routing policy already decided this request", "details": { "requires_human_approval": true, "auto_approve_reads": false, "min_approvals_required": 1 } },
    {
      "step": "ELIGIBLE_REVIEWERS",
      "outcome": "ALLOW",
      "reason": "Reviewers are assigned to this datasource and could act on the request",
      "details": { "submitter_excluded": true, "reviewers": [ { "user_id": "4d2b…", "email": "dana@example.com", "display_name": "Dana Okonkwo" } ] }
    },
    {
      "step": "ROW_SECURITY",
      "outcome": "MATCH",
      "reason": "Row-security predicates would be injected",
      "details": { "engine_id": "jdbc", "row_security_outcome": "APPLIED", "applied_policy_ids": ["9f31…"], "predicates": [ { "policy_id": "9f31…", "table_ref": "public.payments", "column_name": "tenant_id", "operator": "EQUALS", "value_count": 1 } ] }
    },
    {
      "step": "MASKING",
      "outcome": "MATCH",
      "reason": "1 masking policy resolves for the referenced tables",
      "details": { "policies": [ { "policy_id": "6cab…", "column_ref": "public.payments.card_number", "strategy": "PARTIAL", "bare_column_name": false } ] }
    },
    { "step": "BREAK_GLASS", "outcome": "DENY", "reason": "The simulated user holds no break-glass grant on this datasource", "details": { "can_break_glass": false } }
  ],
  "evaluated_context": {
    "query_type": "UPDATE",
    "referenced_tables": ["payments"],
    "risk_level": "HIGH",
    "risk_score": 82,
    "requester_role_name": "ANALYST",
    "requester_group_ids": ["0a41…"],
    "evaluated_at": "2026-09-10T11:04:00",
    "has_where_clause": true,
    "has_limit_clause": false,
    "transactional": false,
    "requester_ip_address": null,
    "requester_user_agent": null,
    "ci_cd_origin": false,
    "minutes_since_last_approval": 47,
    "anomaly_active": false,
    "estimated_rows": null,
    "scan_type": null,
    "query_shapes": [],
    "shapes_analyzed": true,
    "estimated_bytes_scanned": null,
    "data_budget_used_percent": null
  },
  "caveats": ["CLIENT_CONTEXT_ABSENT", "COST_ESTIMATE_ABSENT"],
  "ai_outcome": "SKIPPED"
}
```

`resulting_status` is **omitted** when the request would be refused before a status is ever
assigned — a datasource that is inactive or not visible to the simulated user, an exceeded quota,
unparseable SQL, a permission denial, or a change the data change ledger cannot record. The step carrying `outcome: "DENY"` says which gate stopped
it. Every later step is still present with `outcome: "SKIP"`.

`evaluated_context` is **omitted** whenever routing never ran: on all of those refusal paths, and on
`ai_outcome=FAILED`, where production sends the query straight to review without building a context at
all. Those are exactly the traces worth reading closely, so treat its absence as information — it means
no routing condition was evaluated, not that the signals were empty.

**`steps` is always all sixteen, in this fixed order**, so a client can render a stable checklist: a step
that did not apply is reported with `outcome: "SKIP"` rather than omitted. `outcome` is one of `ALLOW`,
`DENY`, `MATCH`, `NO_MATCH`, `SKIP`. `reason` is localized to the request's `Accept-Language`.

**`details` keys vary by outcome within a step, and a key with no value is omitted rather than sent as
`null`.** Read an absent key as "not applicable", never as an error. The full set per step:

| Step | Keys | Present when |
|---|---|---|
| `DATASOURCE_GATES` | `db_type`, `active`, `ai_analysis_enabled`, `visible_to_user` | always |
| `QUOTA` | `quota_type`, `limit`, `current` | `DENY` only; `{}` on `ALLOW` |
| `SQL_PARSE` | `query_type`, `referenced_tables`, `transactional`, `has_where_clause` (also `true` for an UPDATE / DELETE that names its records in the engine's own way, such as Redis keys — the value the `has_where` routing condition sees), `has_limit_clause`, `query_shapes` (#940 — the statement's shapes in declaration order), `shapes_analyzed` (`false` for every engine plugin — warehouses included, since only the in-process JSqlParser path reads shapes — and for a statement the walker cannot traverse) | whenever the statement parsed; `{}` when it did not |
| `EFFECTIVE_PERMISSION` | `query_admin_short_circuit`, `contributing_grants[]`, `rejected_tables`, `denied_tables` (#939 — the referenced tables a `denied_schemas` / `denied_tables` entry reaches; checked after the allow-list, a non-empty list denies with `workflow.access_simulation.permission.table_denied`), `rejected_columns` (#935 — the denied entries the query reaches; a non-empty list denies with `workflow.access_simulation.permission.column_denied`), `denied_shapes` (#940 — the grant's denied shapes the query has, in declaration order; checked last, a non-empty list denies with `workflow.access_simulation.permission.shape_denied`), `expires_at`; plus the row cap execution would apply (#946): `effective_row_cap`, `row_cap_source` (`OVERRIDE` / `DATASOURCE_CAP` / `GLOBAL_CEILING`, or `ROW_LIMIT_POLICY` when a per-table row-limit policy on a referenced table is what binds), `row_limit_policy_ids` (sorted ids of the binding policies — only when `row_cap_source` is `ROW_LIMIT_POLICY`, `[]` otherwise; a policy at or above the grant-derived cap is not listed), `datasource_cap`, `global_ceiling` — the merged grant override tightened by those policies and clamped by the executor's own `EffectiveRowCap.of`. Each `contributing_grants[]` entry also carries its `row_limit_override` | always (`expires_at` omitted when the permission is standing or the caller is a `QUERY_ADMIN` holder) |
| `CHANGE_LEDGER` | `reason` (`UNSUPPORTED_STATEMENT` or `UPSERT`) | `DENY` only — the datasource refuses a change its data change ledger cannot record, as `POST /queries` would (#1683); `{}` on `NO_MATCH` |
| `SQL_REVIEW` | `blocking_rule_ids[]`, `blocking_count` | `MATCH` only — a deterministic SQL review rule fired at `BLOCK` (#864); `{}` on `NO_MATCH` |
| `BYTES_SCANNED_CAP` | `bytes_scanned_cap`, `bytes_scanned_cap_source`, `estimated_bytes_scanned`, `bytes_scanned_cap_outcome` | whenever a cap applies (#941); `{}` on `NO_MATCH` (no cap). In a simulation the step is always `SKIP` with no estimate — the cap is named, never compared. On a live trace: `ALLOW` within the cap, `DENY` over it or with no estimate under `REJECT` (the trace then ends `REJECTED` and every later decision stage is `SKIP`), `MATCH` with no estimate under `REQUIRE_REVIEW` — every auto-approve stage below then reports `bytes_cap_suppressed: true` |
| `DATA_BUDGET` | `data_budget_used_percent`, `data_budget_remaining_rows`, `data_budget_remaining_bytes`, `data_budget_action`, `data_budget_id`, `data_budget_name` | whenever a budget applies to the user on a SELECT (#942); `{}` on `NO_MATCH` (no budget, or not a SELECT). Read live in both a simulation and a real decision — usage is a persisted fact about the user. `ALLOW` while allowance remains; `DENY` when an exhausted budget has `breach_action: REJECT` (the trace then ends `REJECTED` and every later decision stage is `SKIP`); `MATCH` when it has `REQUIRE_REVIEW` — every auto-approve stage below then reports `data_budget_suppressed: true`. `data_budget_id` / `_name` name the exhausted budget that decided |
| `ROUTING_POLICIES` | `policies[]` | always (`[]` when the org has none) |
| | `matched_policy_id`, `matched_policy_name`, `action`, `effective_min_approvals`, `sql_review_suppressed`, `bytes_cap_suppressed`, `data_budget_suppressed` | `MATCH` only |
| `DECISION_HOOK` | `decision_hook_id`, `decision_hook_name` | whenever a hook applies (#945). In a simulation the step is always `SKIP` (`workflow.decision.hook.simulation`) — the hook is named, never called, and the rest of the trace proceeds as if it had allowed. `NO_MATCH` when no hook applies; `SKIP` when a routing policy, the cap, the budget or the AI-failure path decided first |
| | `outcome`, `failure`, `requested_approvals`, `effective_min_approvals`, `reason`, `http_status`, `latency_ms` | a live consult only: `ALLOW` on an allow, `DENY` on a reject, `MATCH` on an escalation / required approvals, and `MATCH` on a failure — every auto-approve stage below then reports `decision_hook_suppressed: true` |
| `GRANT_FAST_PATH` | `considered_grant_ids` | whenever grants were looked up |
| | `grant_id`, `approver_email` | `MATCH`, and `NO_MATCH` when a covering grant was suppressed by a `BLOCK` finding |
| `REVIEW_PLAN` | `requires_ai_review`, `requires_human_approval`, `auto_approve_reads` | whenever the plan was looked up: on the `ALLOW` / `DENY` step where the plan decided, and on the `SKIP` left when a routing policy, the decision hook or a covering grant decided first. The `SKIP` left by a bytes-scanned cap refusal, a data-budget refusal or a failed AI analysis carries **no** details — none of the keys in these three rows |
| | `ai_outcome`, `sql_review_suppressed`, `bytes_cap_suppressed`, `data_budget_suppressed`, `decision_hook_suppressed` | only on the `ALLOW` / `DENY` step where the plan decided |
| | `review_plan_id`, `min_approvals_required` | on the same steps as the first row, and only when the datasource has a review plan |
| `ELIGIBLE_REVIEWERS` | `submitter_excluded` | always |
| | `reviewers[]` (`user_id`, `email`, `display_name`) | when the datasource has its own reviewer assignment |
| | `plan_approvers[]` (`user_id`, `role`, `stage`) | **instead of** `reviewers[]` when it does not |
| `ROW_SECURITY` | `engine_id`, `row_security_outcome`, `applied_policy_ids`, `predicates[]` | when at least one policy applies; `{}` otherwise |
| `MASKING` | `policies[]` (`policy_id`, `column_ref`, `strategy`, `bare_column_name`) | always (`[]` when none resolve) |
| `BREAK_GLASS` | `can_break_glass`, `expires_at` | always (`expires_at` omitted for a standing grant or none) |

`SQL_REVIEW` (#864) is the deterministic rule engine's verdict on the hypothetical SQL, evaluated
live against the datasource's resolved ruleset exactly as submission would evaluate it — nothing is
persisted. `MATCH` means at least one rule fired at `BLOCK`, and every auto-approve stage below then
reports the suppression rather than the approval: `ROUTING_POLICIES` stays `MATCH` on an
`AUTO_APPROVE` policy but with `sql_review_suppressed: true` and a reason saying so, `GRANT_FAST_PATH`
reports `NO_MATCH` with the covering `grant_id` it declined, and `REVIEW_PLAN` reports `DENY` with
`sql_review_suppressed: true`. An `AUTO_REJECT` policy is unaffected — the trace still ends
`REJECTED`. `NO_MATCH` covers no ruleset, a clean evaluation, `WARN`-only findings, and an engine the
catalog does not cover. On `ai_outcome=FAILED` the step is still evaluated and reported (the live
listener reads the findings before deciding) even though `ROUTING_POLICIES`, `GRANT_FAST_PATH` and
`REVIEW_PLAN` are `SKIP` on that path, per the `ai_outcome` table above.

`ELIGIBLE_REVIEWERS` is the one to read carefully. It reports the datasource's **reviewer assignment**
minus the submitter, not the full live eligibility test — a decision additionally requires
`QUERY_REVIEW`, approver-rule membership at the current stage, and delegation resolution (#622), none of
which this step re-runs. Treat it as "who is on the hook", not as a guarantee that each of them could
click approve today.

`ROUTING_POLICIES.details.policies` lists **every** enabled policy in ascending priority order with its
`matched` flag — not just the winner. A policy that *nearly* matched is usually the most useful line in
the trace, and `evaluated_context` is echoed for the same reason: half of routing debugging is a signal
that was stale or absent, not a rule that was wrong.

**Caveats.** A hypothetical request is not a submitted one, and the response names each approximation
rather than implying a precision it does not have. These six are the only values this endpoint emits —
`MEMBERSHIP_STATE_CURRENT` and `ANOMALY_STATE_CURRENT` belong to the
[policy simulator](#policy-simulator-af-630)'s historical replay and never appear here, because this
endpoint reads both signals live:

| `caveats` value | Meaning |
|---|---|
| `CLIENT_CONTEXT_ABSENT` | A hypothetical request carries no source IP, user agent or CI/CD origin, so every client-context routing condition (AF-446) evaluates to `false`. A policy keyed on one of those will report `matched: false` here and still fire on the real submission. |
| `COST_ESTIMATE_ABSENT` | The AF-624 pre-flight estimate is computed per submitted query, so `estimated_rows` / `estimated_bytes_scanned` / `scan_type` conditions evaluate to `false`, and a bytes-scanned cap is reported (`BYTES_SCANNED_CAP` → `SKIP`) but not compared. |
| `COLUMN_MATCH_BARE_NAME` | At least one masking policy's `column_ref` is a bare column name, which matches every table. See below. |
| `ENGINE_CLASSIFICATION_UNAVAILABLE` | Row security could not be classified offline — the datasource's engine needs live schema knowledge (Cassandra / ScyllaDB). Reported as `UNKNOWN`, never as "no impact". |
| `AI_OUTCOME_MISMATCH` | The supplied `ai_outcome` is one this datasource would not produce — `SKIPPED` while it runs AI analysis, or `COMPLETED` / `FAILED` while `ai_analysis_enabled = false` (#1518). The trace follows it as a what-if, so a real submission may be decided differently. |
| `AI_VERDICT_ABSENT` | The trace ran under `COMPLETED` with no `risk_level` (#1518). The simulator never calls the provider, so there is no risk signal: risk conditions do not match and `auto_approve_reads` does not fire, where a real LOW or MEDIUM verdict would let it. |

**Masking is reported at policy granularity, not column granularity.** The live resolver keys off the
executing statement's `ResultSetMetaData`, which a simulation has no access to — so the `MASKING` step
reports which masking *policies* resolve for the referenced tables, not which result columns would be
masked. A policy whose `column_ref` is a bare column name matches any table and is reported with the
`COLUMN_MATCH_BARE_NAME` caveat.

**Audit.** Every call writes one `ACCESS_SIMULATION_RUN` audit row against the datasource, carrying the
simulated user, `ai_outcome`, risk level, resulting status and step count. It deliberately does **not**
carry the SQL: `DATASOURCE_PERMISSION_MANAGE` does not otherwise grant read access to query text.

#### GET /admin/effective-access — Query Parameters

| Parameter | Required | Description |
|---|---|---|
| `datasource_id` | yes | Datasource to report on; 404 when missing or in another organization |
| `table` | yes | Table to test, `schema.table` or bare. Normalized exactly as the enforcement gate normalizes an allow-list entry — quotes/brackets stripped, trimmed, lower-cased |
| `capability` | yes | `READ`, `WRITE` or `DDL` — the statement class, mapped to `can_read` / `can_write` / `can_ddl` |
| `page`, `size` | no | 0-indexed; `size` defaults to 20, max 100 |

#### GET /admin/effective-access — Response 200

```json
{
  "content": [
    {
      "user_id": "8f14e45f-ceea-467a-9fb2-6e1f9c1f6a11",
      "email": "dana@example.com",
      "display_name": "Dana Okonkwo",
      "role_name": "ANALYST",
      "granted": true,
      "table_scope": "ALLOW_LISTED",
      "effective_expires_at": "2026-10-01T00:00:00Z",
      "can_break_glass": false,
      "sources": [
        {
          "kind": "GROUP_PERMISSION",
          "source_id": "77b2…",
          "group_id": "0a41…",
          "group_name": "payments-oncall",
          "grants_capability": true,
          "table_scope": "ALLOW_LISTED",
          "covering_allow_list_entry": "public",
          "expires_at": "2026-10-01T00:00:00Z",
          "pre_approve_queries": false
        }
      ]
    },
    {
      "user_id": "c9d0…",
      "email": "root@example.com",
      "display_name": "Ops Root",
      "role_name": "ADMIN",
      "granted": true,
      "table_scope": "ALL_TABLES",
      "effective_expires_at": null,
      "can_break_glass": true,
      "sources": [
        { "kind": "QUERY_ADMIN_BYPASS", "source_id": null, "group_id": null, "group_name": null, "grants_capability": true, "table_scope": "ALL_TABLES", "covering_allow_list_entry": null, "expires_at": null, "pre_approve_queries": false },
        { "kind": "BREAK_GLASS", "source_id": "1c9a…", "group_id": null, "group_name": null, "grants_capability": false, "table_scope": "ALL_TABLES", "covering_allow_list_entry": null, "expires_at": null, "pre_approve_queries": false }
      ]
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 2,
  "total_pages": 1
}
```

One row per user who could submit that statement class against that table, each naming **every** source
that grants it. `sources[].kind` is one of (note the longer spellings: these are the same two origins the
simulator's `EFFECTIVE_PERMISSION` step reports as `source_kind: DIRECT` / `GROUP`, plus three this
endpoint adds):

| `kind` | Meaning |
|---|---|
| `DIRECT_PERMISSION` | An unexpired `datasource_user_permissions` row |
| `GROUP_PERMISSION` | An unexpired group permission inherited through membership (AF-530) |
| `JIT_GRANT` | A direct row materialised from an approved JIT access request — read off `datasource_user_permissions.access_grant_request_id` (#969), never inferred. `pre_approve_queries` is `true` while the user holds an active pre-approving grant on this datasource — the same lookup the submission fast-path runs (#582) — meaning queries under it also skip review; it is `false` on a JIT row once no such grant remains (expired, revoked, or never opted in) |
| `QUERY_ADMIN_BYPASS` | The user holds `QUERY_ADMIN`, which **skips the per-datasource gate entirely**. Such a user appears here with `granted: true` and this single source even when they have **no** permission row at all — the row no other screen shows |
| `BREAK_GLASS` | The user holds `can_break_glass` on this datasource |

**`table_scope`.** `ALL_TABLES` means the contributor imposes no allow-list, so it covers every table on
the datasource — present and future. It is never expanded into a table list: enumerating would need a live
schema read (which this endpoint never performs) and would go stale the moment a table is created.
`ALLOW_LISTED` carries the entry that covered the table in `covering_allow_list_entry` — the schema
(`"public"`) or the qualified table (`"public.payments"`). It is `null`, and therefore absent, on a
source whose own allow-list does not reach the table: `granted` is computed over the **merged** union,
so a source can legitimately contribute the capability while another contributes the coverage. Read the
row's `table_scope` for the verdict and the sources for the provenance. A table any contributing grant
denies through `denied_schemas` / `denied_tables` (#939) is not granted whatever the allow-lists say —
denials union across grants and beat the allow-list — so that user is left out of the list.

**`can_break_glass` does not feed `granted`.** Break-glass is a separate submission mode with its own
compensating controls (instant admin fanout, a prominent audit row, a mandatory retro-review), not a
capability on the ordinary path. Folding it into `granted` would tell an auditor a user can run the
statement normally when they can only run it as a logged emergency. It is reported as a row-level flag and
as its own source.

**Audit.** Every call writes one `ACCESS_SIMULATION_RUN` audit row against the datasource, carrying the
table and capability queried and `row_count` — the total number of matching users, not the size of the
page returned.

#### GET /admin/effective-access/users/{userId}/datasources/{datasourceId} — Effective-permission explorer (#946)

*"What can this user actually do on this datasource right now?"* One read that returns the merged
effective access, and for **every** element the grant or policy it came from. Read-only, and it never
computes a merge of its own: the merged values come from
`DatasourceUserPermissionLookupService.mergeContributions` (the enforcement merge), masking and row
security from their resolution services, and the row cap from the same `EffectiveRowCap.of` clamp the
executor applies — so the explorer cannot disagree with what the proxy enforces.

**Permission.** `DATASOURCE_PERMISSION_MANAGE` only — narrower than the reverse index, because this read
discloses masking and row-security configuration. **404** (`USER_NOT_FOUND` / `DATASOURCE_NOT_FOUND`)
when either is missing or in another organization.

```json
{
  "user": { "id": "8f14…", "email": "dana@example.com", "display_name": "Dana Okonkwo" },
  "datasource": { "id": "3b1c…", "name": "prod-orders", "db_type": "POSTGRESQL" },
  "has_grant": true,
  "query_admin": false,
  "expires_at": null,
  "grants": [
    { "grant_id": "a1…", "source_kind": "DIRECT", "row_limit_override": 5000 },
    { "grant_id": "b2…", "source_kind": "GROUP", "group_id": "0a41…", "group_name": "analysts",
      "expires_at": "2026-10-06T00:00:00Z", "row_limit_override": 50 }
  ],
  "capabilities": [
    { "capability": "READ", "granted": true, "grant_ids": ["a1…", "b2…"] },
    { "capability": "WRITE", "granted": false, "grant_ids": [] },
    { "capability": "DDL", "granted": false, "grant_ids": [] },
    { "capability": "BREAK_GLASS", "granted": false, "grant_ids": [] }
  ],
  "allowed_schemas": { "unrestricted": true, "entries": [] },
  "allowed_tables": { "unrestricted": false,
                      "entries": [{ "value": "public.orders", "grant_ids": ["b2…"] }] },
  "restricted_columns": [],
  "denied_columns": [{ "value": "public.users.ssn", "grant_ids": ["a1…"] }],
  "denied_schemas": [],
  "denied_tables": [],
  "denied_shapes": [{ "value": "CTE", "grant_ids": ["b2…"] }],
  "row_cap": { "value": 50, "source": "OVERRIDE", "override": 50, "datasource_cap": 1000,
               "global_ceiling": 10000, "grant_ids": ["b2…"] },
  "bytes_scanned_limit": null,
  "table_row_limits": [
    { "policy_id": "p1…", "schema_name": "public", "table_name": "orders", "max_rows": 10,
      "matched_by": [{ "kind": "EVERYONE" }] }
  ],
  "masked_columns": [
    { "policy_id": "m1…", "column_ref": "public.users.email", "strategy": "PARTIAL", "params": {} }
  ],
  "revealed_masks": [
    { "policy_id": "m2…", "column_ref": "public.users.phone", "strategy": "FULL",
      "revealed_by": [{ "kind": "ROLE", "ref": "ADMIN" }] }
  ],
  "row_security": [
    { "policy_id": "r1…", "table_ref": "orders", "column_name": "region", "operator": "EQUALS",
      "values": ["EU"], "value_type": "VARIABLE", "value_expression": "user.region",
      "matched_by": [{ "kind": "GROUP", "ref": "0a41…", "name": "analysts" }] }
  ],
  "retention_masks": [
    { "policy_id": "l1…", "column_ref": "public.users.ssn", "strategy": "HASH" }
  ],
  "soft_delete_filters": [
    { "policy_id": "l2…", "table_ref": "public.orders", "column_name": "deleted_at" }
  ]
}
```

- **`grants`** lists each active contribution once (expired grants are excluded, as at enforcement);
  every attributed element names contributions by `grant_id`. `has_grant: false` with an empty list is
  an answer, not an error — the row cap, masking and row security that *would* apply are still returned.
- **`query_admin: true`** means the user bypasses the per-datasource grant gate entirely (the
  `QUERY_ADMIN_BYPASS` source above); the capabilities and scopes then describe grants that are not
  consulted.
- **Scopes.** `unrestricted: true` means the merged allow-list is empty — some contributing grant leaves
  it open, so every schema/table is allowed. Denied lists are unions (#939); `restricted_columns` is the
  intersection, so every surviving column is attributed to every grant.
- **`row_cap`** is the cap for a query that touches no row-limit-policy table: `value` =
  `min(smallest override, datasource max_rows_per_query, ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS)`.
  `source` is `OVERRIDE` (then `grant_ids` names the grant(s) holding the smallest override),
  `DATASOURCE_CAP` or `GLOBAL_CEILING`; `override` keeps the configured value even when it was clamped
  (an override of 5000 under a 1000 datasource cap reports `value: 1000`, `source: DATASOURCE_CAP`,
  `override: 5000`). On a tie the most specific bound is named. A per-user data budget (#942) can cut
  a result shorter still at execution time; that allowance is dynamic and is not part of `row_cap`. `table_row_limits` lists the per-table
  policies (#934) that target the user — each lowers the cap further for a query that references its
  table.
- **`matched_by` / `revealed_by`** give every reason a policy targets (or, for masking, reveals to) the
  user: `EVERYONE` (the policy's scope lists are empty), `ROLE` (`ref` = the role name), `GROUP`
  (`ref` = the group id, `name` = its name) or `USER`. Row-security `values` are the resolved bind
  values; an empty list on a `VARIABLE` is the fail-closed signal (the predicate matches no rows).
- **`retention_masks` / `soft_delete_filters`** are the lifecycle directives (AF-499) enforcement
  applies to **every** user of the datasource alongside the per-user policies: `PSEUDONYMIZE`
  retention masks and the `IS NULL` filter each `SOFT_DELETE` policy adds on its marker column. They
  come from `LifecycleDirectiveResolutionService`, the same calls the execution path makes.

**Audit.** Every 200 writes one `EFFECTIVE_PERMISSION_VIEWED` row against the datasource, metadata
`target_user_id`; an audit-write failure is logged and never denies the read.

#### Access-explainer Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure on the body, an unparseable enum query parameter, or a `table` that normalizes to empty |
| 403 | `FORBIDDEN` | Caller holds neither required permission |
| 404 | `DATASOURCE_NOT_FOUND` | Datasource missing or in another organization |
| 404 | `USER_NOT_FOUND` | `user_id` missing or in another organization |


### Privileged-access report (#968)

The standing, org-wide answer to the question an auditor opens the product to ask: **who can reach data
without appearing in any permission table?** Two paths qualify, and neither shows up on any permission
screen:

- **`QUERY_ADMIN`** — the submission service skips the per-datasource permission gate for a holder
  entirely, so they submit any statement against any datasource in the organization with **zero**
  `datasource_user_permissions` rows. The permission arrives through the system `ADMIN` role or through
  any custom role that carries it (AF-522); both resolve identically here.
- **Break-glass** — a `can_break_glass` grant (a direct row, or a group row inherited through membership,
  AF-530) is a second path with its own compensating controls (AF-385), visible until now only as a
  column on an individual grant.

[`/admin/effective-access`](#get-admineffective-access--query-parameters) reports the same two origins
**per table** (`QUERY_ADMIN_BYPASS` / `BREAK_GLASS` sources). This endpoint answers the whole
organization at once, **one row per identity** — never per grant. The over-provisioned report (#625)
cannot see either path by construction: it reports standing grants and their usage, and a bypass has no
grant to report.

| Method | Path | Permission |
|--------|------|------------|
| `GET` | `/admin/privileged-access` | `DATASOURCE_PERMISSION_MANAGE` **or** `ACCESS_USAGE_REPORT_VIEW` |

No new `Permission` value: the gate is the one `effective-access` already uses, so auditors read it
alongside the over-provisioned report. **Advisory only.** No field carries a recommendation, nothing
revokes anything on the strength of this report, and no decision path reads it — the same posture #625
takes. Revocation happens through an attestation campaign, a role change, or an explicit permission edit.

#### GET /admin/privileged-access — Query Parameters

| Parameter | Required | Description |
|---|---|---|
| `kind` | no | `QUERY_ADMIN` or `BREAK_GLASS`. Keeps only identities whose `bypass_kinds` contains it; a kept row still lists **all** of that identity's kinds — the filter selects rows, it does not trim fields |
| `user_id` | no | Restrict to one identity. A user in another organization, an inactive user, or one holding no bypass yields an empty page — never 404, the report is a set, not a resource |
| `page`, `size` | no | 0-indexed; `size` defaults to 20, max 100. Rows are sorted by `email` ascending |

#### GET /admin/privileged-access — Response 200

```json
{
  "content": [
    {
      "user_id": "c9d0…",
      "email": "root@example.com",
      "display_name": "Ops Root",
      "role_id": "c0000000-0000-0000-0000-000000000001",
      "role_name": "ADMIN",
      "system_role": true,
      "bypass_kinds": ["QUERY_ADMIN", "BREAK_GLASS"],
      "query_admin": { "role_id": "c0000000-0000-0000-0000-000000000001", "role_name": "ADMIN", "system_role": true },
      "break_glass_grants": [
        { "datasource_id": "…", "datasource_name": "payments-prod", "source_kind": "DIRECT", "source_id": "1c9a…", "group_id": null, "group_name": null, "expires_at": null },
        { "datasource_id": "…", "datasource_name": "analytics", "source_kind": "GROUP", "source_id": "77b2…", "group_id": "0a41…", "group_name": "payments-oncall", "expires_at": "2026-10-01T00:00:00Z" }
      ],
      "evidence": {
        "submitted_query_count": 143,
        "last_submitted_at": "2026-09-10T14:02:11Z",
        "break_glass_execution_count": 2,
        "last_break_glass_at": "2026-08-30T03:14:00Z"
      }
    },
    {
      "user_id": "8f14…",
      "email": "dana@example.com",
      "display_name": "Dana Okonkwo",
      "role_id": "3a1f…",
      "role_name": "Data steward",
      "system_role": false,
      "bypass_kinds": ["QUERY_ADMIN"],
      "query_admin": { "role_id": "3a1f…", "role_name": "Data steward", "system_role": false },
      "break_glass_grants": [],
      "evidence": { "submitted_query_count": 0, "last_submitted_at": null, "break_glass_execution_count": 0, "last_break_glass_at": null }
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 2,
  "total_pages": 1
}
```

Only **active** users of the caller's organization appear, and a user appears **only** when at least one
bypass applies — a user whose only access is an ordinary grant is never a row here, however broad that
grant is. Nulls are serialized explicitly.

| Field | Meaning |
|---|---|
| `role_id`, `role_name`, `system_role` | The user's effective role. `system_role` is `true` for one of the five immutable system roles, `false` for an org-scoped custom role (AF-522) |
| `bypass_kinds` | The non-empty set of paths that apply — `QUERY_ADMIN` and/or `BREAK_GLASS`, in that order |
| `query_admin` | Non-null iff the effective role grants `QUERY_ADMIN`. It repeats the role trio by design: it names the role that *carries* the bypass, so a client can label the row without re-deriving it. A custom role with the permission resolves exactly like the system `ADMIN` role |
| `break_glass_grants[]` | Every **unexpired** `can_break_glass` contribution on an **active** datasource. `source_kind` `DIRECT` is a `datasource_user_permissions` row (`source_id` = that row); `GROUP` is a `datasource_group_permissions` row (`source_id` = that row) reached through the named group. `expires_at: null` means the grant never expires. Sorted by `datasource_name`, then `DIRECT` before `GROUP`. Grants on an inactive datasource are omitted because the datasource gate fails closed before the grant is consulted — reactivating the datasource re-arms them |
| `evidence` | Every `query_requests` row the user submitted in this organization — `submitted_query_count` and `last_submitted_at` (`max(created_at)`) — plus the `submission_reason = EMERGENCY_ACCESS` subset as `break_glass_execution_count` / `last_break_glass_at`. Counts cover every status (a rejected submission still exercised the bypass) and recurring occurrence rows (attributed to the series submitter). Zero / `null` when the user has never submitted |

**Why the evidence is not the #625 usage summary.** `grant_usage_summary` is keyed per *grant*, reconciled
from live permission rows, and its fold drops any executed-query event that matches no live grant — which
is precisely every query a `QUERY_ADMIN` holder submits with no permission row. Every submission by such a
holder passes through the bypass, so "queries submitted" *is* the bypass usage, and it is read straight
from `query_requests` at request time (one grouped aggregate over the candidate identities, served by
`idx_query_requests_submitter`). A break-glass holder's ordinary grants, if any, still appear in the
over-provisioned report with their own usage.

**Audit.** Every 200 writes one `PRIVILEGED_ACCESS_REPORT_VIEWED` audit row against the organization,
carrying `row_count` — the total number of matching identities, not the page size — and the `kind` /
`user_id` filters when supplied. It never carries emails or role names. An audit-write failure is logged
and does not deny the read.

#### Privileged-access Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | `kind` outside the enum, or `user_id` not a UUID |
| 403 | `FORBIDDEN` | Caller holds neither required permission |


### Decision traces for API calls and deployments (AF-967)

Two more **read-only** admin endpoints, one per remaining governed request kind, answering the same
question [Access explainer (AF-859)](#access-explainer-af-859) answers for queries: *why would this
request be decided this way*. Same guarantee, same shape, same reason for existing — each drives the
evaluator production drives, so the explanation cannot drift from enforcement.

| Method | Path | Permission |
|--------|------|------------|
| `POST` | `/admin/api-call-simulations` | `API_CONNECTOR_MANAGE` |
| `POST` | `/admin/deployment-simulations` | `DEPLOYMENT_PIPELINE_MANAGE` |

Neither adds a `Permission` value: each reuses the one that already governs its kind.

**The stages are per-kind, not shared.** A deployment has freeze windows and a releasability gate; an
API call has connector gates and response masking; a query has SQL parsing and row security. The three
traces share their *vocabulary* — `outcome` is the same five values, a stage that did not apply is
reported `SKIP` rather than omitted, `reason` is localized to `Accept-Language` — and nothing else. A
client renders each kind against its own fixed checklist.

**Read-only guarantee.** A simulation creates no `api_requests` / `deployment_requests` row, publishes
no event, sends no notification, makes no AI call, and — this is the one specific to API governance —
never contacts the governed third-party API. `risk_level` is the *hypothetical* verdict supplied by the
caller, exactly as in AF-859.

#### POST /admin/api-call-simulations — Request Body

```json
{
  "user_id": "8f14e45f-ceea-467a-9fb2-6e1f9c1f6a11",
  "connector_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "operation_id": "deleteCustomer",
  "verb": "DELETE",
  "ai_outcome": "COMPLETED",
  "risk_level": "HIGH"
}
```

`operation_id` and `verb` are both optional, but not independently useful: `operation_id` is what the
schema catalog and the permission allow-list are checked against, and `verb` is the fallback the live
classifier uses when no schema operation matches. Omitting both models a free-form call on a
protocol-defaulted connector. On a connector that has a schema, a call without an `operation_id`
always ends `PENDING_REVIEW` unless a policy rejects it: an `AUTO_APPROVE` policy that matches is
reported as `MATCH` with the reason that auto-approval does not apply, and `REVIEW_REQUIREMENT` is
`DENY` because the call names no operation of the schema.

There is **no `risk_score`**. API routing conditions gate on risk through `minRiskLevel` only — unlike
query routing, nothing on this kind reads a numeric score, so accepting one would imply a precision
the evaluator does not have. The connector budget conditions (`budgetExhausted`,
`minBudgetUsedPercent` — #973) take no input either: the simulation reads the connector's live
month-to-date spend, exactly as routing does. `ai_outcome` defaults to `SKIPPED` and carries the same three meanings as on
the query endpoint; on `FAILED`, routing and the review-requirement fold are both `SKIP`, because
production sends a failed analysis straight to `PENDING_REVIEW`.

#### POST /admin/api-call-simulations — Response 200

```json
{
  "resulting_status": "PENDING_REVIEW",
  "steps": [
    {
      "step": "CONNECTOR_GATES",
      "outcome": "ALLOW",
      "reason": "The connector is active and visible in this organization",
      "details": { "connector_name": "billing-api", "protocol": "REST", "active": true, "ai_analysis_enabled": true }
    },
    {
      "step": "CALL_CLASSIFICATION",
      "outcome": "ALLOW",
      "reason": "Classified as a write from the schema operation",
      "details": { "write": true, "classified_from": "SCHEMA_OPERATION", "operation_id": "deleteCustomer", "verb": "DELETE" }
    },
    { "step": "SCHEMA_VALIDATION", "outcome": "ALLOW", "reason": "The operation is in the connector schema", "details": { "operation_id": "deleteCustomer", "operation_count": 42 } },
    {
      "step": "OPERATION_PERMISSION",
      "outcome": "ALLOW",
      "reason": "The effective permission grants write and covers this operation",
      "details": {
        "query_admin_short_circuit": false,
        "can_read": true, "can_write": true,
        "allowed_operations": ["deleteCustomer", "getCustomer"],
        "expires_at": "2026-10-01T00:00:00Z"
      }
    },
    {
      "step": "ROUTING_POLICIES",
      "outcome": "MATCH",
      "reason": "Policy \"Escalate destructive billing calls\" matched at priority 10",
      "details": {
        "matched_policy_id": "b1f0…",
        "matched_policy_name": "Escalate destructive billing calls",
        "action": "ESCALATE",
        "policies": [
          { "policy_id": "a0c1…", "name": "Auto-approve reads", "priority": 5, "action": "AUTO_APPROVE", "matched": false, "decisive": false },
          { "policy_id": "b1f0…", "name": "Escalate destructive billing calls", "priority": 10, "action": "ESCALATE", "required_approvals": 1, "matched": true, "decisive": true }
        ],
        "effective_min_approvals": 3
      }
    },
    { "step": "REVIEW_REQUIREMENT", "outcome": "SKIP", "reason": "A routing policy already decided this request", "details": { "require_review_reads": false, "require_review_writes": true, "review_plan_id": "77b2…", "requires_human_approval": true, "min_approvals_required": 2 } },
    {
      "step": "ELIGIBLE_REVIEWERS",
      "outcome": "ALLOW",
      "reason": "Reviewers could act on this request",
      "details": { "submitter_excluded": true, "reviewers": [ { "user_id": "4d2b…", "email": "dana@example.com", "display_name": "Dana Okonkwo" } ] }
    },
    {
      "step": "RESPONSE_MASKING",
      "outcome": "MATCH",
      "reason": "2 masking rules resolve for this connector and caller",
      "details": {
        "masks": [
          { "policy_id": "6cab…", "matcher_type": "JSON_PATH", "field_ref": "customer.iban", "strategy": "PARTIAL", "operation_id": null },
          { "policy_id": null, "matcher_type": "JSON_PATH", "field_ref": "customer.ssn", "strategy": "FULL", "operation_id": null }
        ],
        "restricted_response_field_count": 1
      }
    },
    { "step": "BREAK_GLASS", "outcome": "DENY", "reason": "The simulated user holds no break-glass grant on this connector", "details": { "can_break_glass": false } }
  ],
  "caveats": ["RESPONSE_SHAPE_ABSENT"]
}
```

**`steps` is always all nine, in this fixed order.** As on the query endpoint, `resulting_status` is
**omitted** when the call would be refused before a status is assigned — an inactive connector, an
operation not in the connector's schema, or a permission denial — and every later step is still
present with `outcome: "SKIP"`. A connector in *another* organization is not one of those cases:
it yields no trace at all, only `404 API_CONNECTOR_NOT_FOUND`.

| Step | Keys | Present when |
|---|---|---|
| `CONNECTOR_GATES` | `connector_name`, `protocol`, `active`, `ai_analysis_enabled` | always |
| `CALL_CLASSIFICATION` | `write`, `classified_from` (`SCHEMA_OPERATION` / `REST_VERB` / `PROTOCOL_DEFAULT`), `operation_id`, `verb` | always |
| `SCHEMA_VALIDATION` | `operation_id`, `operation_count` | whenever an `operation_id` was supplied; `SKIP` with `{}` for a free-form call |
| `OPERATION_PERMISSION` | `query_admin_short_circuit` | always |
| | `can_read`, `can_write`, `allowed_operations`, `expires_at` | only once a permission row is resolved — so **absent** on the `QUERY_ADMIN` short-circuit and on the no-permission denial. `expires_at` additionally omitted for a standing grant |
| `ROUTING_POLICIES` | `policies[]` | whenever routing ran (`[]` when the org has none). **Absent on `ai_outcome=FAILED`**, where routing is `SKIP` and nothing was evaluated |
| | `matched_policy_id`, `matched_policy_name`, `action`, `effective_min_approvals` | `MATCH` only |
| `REVIEW_REQUIREMENT` | `require_review_reads`, `require_review_writes`, `review_plan_id`, `requires_human_approval`, `min_approvals_required` | always (the last three carry no value, and are therefore omitted, when the connector has no review plan) |
| | `effective_min_approvals` | only when the call would go to review — the auto-approved and routing-decided paths resolve no count |
| `ELIGIBLE_REVIEWERS` | `submitter_excluded`, `reviewers[]` (`user_id`, `email`, `display_name`) | when the request would reach review |
| | `plan_approvers[]` (`user_id`, `role`, `stage`) | **instead of** `reviewers[]` when the resolved review plan names approvers |
| `RESPONSE_MASKING` | `masks[]` (`policy_id`, `matcher_type`, `field_ref`, `strategy`, `operation_id`), `restricted_response_field_count` | always (`masks: []` when none resolve) |
| `BREAK_GLASS` | `can_break_glass` | always |

**A connector with no ingested schema validates nothing.** `SCHEMA_VALIDATION` reports `ALLOW` with
the reason "no catalog" whenever the connector has no parsed operations, because that is what the
submit path does. Do not read a passing `SCHEMA_VALIDATION` as proof that an operation allow-list was
enforced — read `details.operation_count` first.

**There is no connector-health stage**, because enforcement has none. The only reachability probe is
the admin-triggered `POST /api/v1/api-connectors/{id}/test`; the submit path
gates on `active` and nothing else. A health stage here would report something the pipeline never checks.

**Masking is reported at rule granularity, not field granularity** — hence the mandatory
`RESPONSE_SHAPE_ABSENT` caveat. The live masker walks the actual response body by dot-path, which does
not exist until the call has run, so the step reports which masking policies and legacy
`restricted_response_fields` entries *resolve* for this connector and caller. An **absent** `policy_id`
marks a legacy restricted-field entry rather than an AF-518 policy — absent, not `null`: as everywhere
in `details`, a key with no value is omitted from the response rather than serialized as `null`, so a
client must test for the key's presence and never for `policy_id === null`. The examples above spell
nulls out for readability; the wire does not.

**Audit.** One `ACCESS_SIMULATION_RUN` row against the **connector** (`resource_type=api_connector`),
carrying `simulated_user_id`, `ai_outcome`, `step_count` and optional `risk_level` / `resulting_status`.
It carries no request path, headers or body — `API_CONNECTOR_MANAGE` does not otherwise grant read
access to another user's call content.

#### POST /admin/deployment-simulations — Request Body

```json
{
  "user_id": "8f14e45f-ceea-467a-9fb2-6e1f9c1f6a11",
  "pipeline_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "environment_id": "0a41e9d2-1b77-4a11-9c3d-5e2f8b7a6c40",
  "version": "2.6.0",
  "ai_outcome": "COMPLETED",
  "risk_level": "HIGH",
  "scheduled_for": "2026-09-12T02:00:00Z",
  "at": "2026-09-11T18:30:00Z"
}
```

`user_id`, `pipeline_id`, `environment_id` and `version` are all **required** — a trace is evaluated
against a concrete release, and routing's version globs have nothing to match without one.
`ai_outcome`, `risk_level`, `scheduled_for` and `at` are optional.

`at` is **the instant the whole trace is evaluated at**, defaulting to now. It is the one input the
query endpoint has no equivalent for, and it exists because the two things a deployment admin most needs
to ask are time-shaped: *is Friday evening inside a freeze window*, and *would this policy's maintenance
hour match*. Both the freeze evaluator and the routing engine already take an explicit instant, so `at`
is passed to the real ones rather than modelled. `scheduled_for` is the hypothetical deferred-release
moment and is compared against `at`.

There is no `risk_score`, for the same reason as the API endpoint: deployment routing gates on
`minRiskLevel` alone.

#### POST /admin/deployment-simulations — Response 200

```json
{
  "resulting_status": "PENDING_REVIEW",
  "releasable": false,
  "evaluated_at": "2026-09-11T18:30:00Z",
  "steps": [
    {
      "step": "PIPELINE_GATES",
      "outcome": "ALLOW",
      "reason": "The pipeline is active and the environment belongs to it",
      "details": { "pipeline_name": "checkout-service", "provider": "GITHUB_ACTIONS", "active": true, "environment_name": "production", "ai_analysis_enabled": true }
    },
    { "step": "TRIGGER_PERMISSION", "outcome": "ALLOW", "reason": "The user holds an effective can_trigger grant on this pipeline", "details": { "can_trigger": true, "admin_bypass": false, "expires_at": null } },
    {
      "step": "FREEZE_WINDOW",
      "outcome": "MATCH",
      "reason": "A HOLD freeze window is active",
      "details": { "freeze_window_id": "9f31…", "behavior": "HOLD", "reason_text": "Q3 change freeze", "scope": "PIPELINE" }
    },
    {
      "step": "ROUTING_POLICIES",
      "outcome": "NO_MATCH",
      "reason": "No enabled routing policy matched",
      "details": { "policies": [ { "policy_id": "a0c1…", "name": "Auto-approve staging", "priority": 5, "action": "AUTO_APPROVE", "matched": false, "decisive": false } ] }
    },
    { "step": "ENVIRONMENT_POLICY", "outcome": "DENY", "reason": "The environment requires human review", "details": { "require_review": true, "environment_required_approvals": 2, "review_plan_id": "77b2…", "requires_human_approval": true, "min_approvals_required": 1, "effective_min_approvals": 2, "plan_source": "ENVIRONMENT" } },
    {
      "step": "ELIGIBLE_REVIEWERS",
      "outcome": "ALLOW",
      "reason": "The review plan's approver rules apply",
      "details": { "submitter_excluded": true, "plan_approvers": [ { "user_id": "4d2b…", "role": null, "stage": 1 } ] }
    },
    { "step": "SCHEDULED_RELEASE", "outcome": "DENY", "reason": "The scheduled moment has not passed", "details": { "scheduled_for": "2026-09-12T02:00:00Z", "evaluated_at": "2026-09-11T18:30:00Z" } },
    { "step": "LINKED_QUERIES", "outcome": "SKIP", "reason": "This simulation ships no linked query requests, so none holds the gate", "details": { "linked_query_count": 0, "linked_queries_ready": true } },
    { "step": "GATE_RELEASABILITY", "outcome": "DENY", "reason": "The gate would not release this deployment", "details": { "releasable": false, "status": "PENDING_REVIEW", "frozen": true, "scheduled_for": "2026-09-12T02:00:00Z" } },
    { "step": "BREAK_GLASS", "outcome": "DENY", "reason": "The environment does not allow break-glass deploys", "details": { "can_break_glass": true, "environment_allows_break_glass": false } }
  ],
  "caveats": []
}
```

**`steps` is always all ten, in this fixed order**, with the same omit-`resulting_status`-on-refusal
rule as the other two endpoints.

| Step | Keys | Present when |
|---|---|---|
| `PIPELINE_GATES` | `pipeline_name`, `provider`, `active`, `environment_name`, `ai_analysis_enabled` | always |
| `TRIGGER_PERMISSION` | `can_trigger`, `admin_bypass`, `expires_at` | always (`expires_at` omitted for a standing grant or none). **`admin_bypass` is always `false`** — the trigger endpoint's admin bypass belongs to the API key's caller, not to the simulated user, so a trace reports the grant rather than inventing a bypass the CI key would not have |
| `FREEZE_WINDOW` | `freeze_window_id`, `behavior`, `reason_text`, `scope` (`ORGANIZATION` / `PIPELINE` / `ENVIRONMENT`) | whenever a window is active — on `MATCH` (a `HOLD`) **and** on `DENY` (a `REJECT`). `{}` only when none is |
| `ROUTING_POLICIES` | `policies[]` | whenever routing ran (`[]` when the org has none). **Absent on `ai_outcome=FAILED`**, where routing is `SKIP` and nothing was evaluated |
| | `matched_policy_id`, `matched_policy_name`, `action`, `effective_min_approvals` | `MATCH` only |
| `ENVIRONMENT_POLICY` | `require_review`, `environment_required_approvals`, `review_plan_id`, `requires_human_approval`, `min_approvals_required` | always (all but the first carry no value, and are therefore omitted, when the environment has no override and no plan resolves) |
| | `effective_min_approvals` | only when the deployment would go to review — the auto-approved and routing-decided paths resolve no count |
| `ELIGIBLE_REVIEWERS` | `submitter_excluded`, `reviewers[]` or `plan_approvers[]` | when the request would reach review |
| `SCHEDULED_RELEASE` | `scheduled_for`, `evaluated_at` | always (`scheduled_for` omitted when none was supplied) |
| `LINKED_QUERIES` | `linked_query_count`, `linked_queries_ready` | always — `SKIP`, `0` and `true`: a hypothetical request ships no linked query requests (#1032) |
| `GATE_RELEASABILITY` | `releasable`, `status`, `frozen`, `scheduled_for`, `change_ticket_required` | always |
| `BREAK_GLASS` | `can_break_glass`, `environment_allows_break_glass` | always |

**`FREEZE_WINDOW` reports the submission-time effect; `GATE_RELEASABILITY` reports the release-time
one.** They are genuinely different questions and a deployment can fail either: a `REJECT` window
auto-rejects at submission and denies the first, while a `HOLD` window lets submission through and
withholds releasability at the second. An unevaluable window definition counts as an active `HOLD` —
fail-closed — and is reported as such rather than as "no freeze".

**`GATE_RELEASABILITY` is the real gate function.** The step calls the same
`releasable(status, frozen, scheduled_for, at, change_ticket_required, ticket_approved)` that
`GET /api/v1/deployment-gate` blocks on — not a reimplementation — so the
top-level `releasable` in the response is what the pipeline would actually see at `at`. It is `false`
for any request that has not reached `APPROVED`, which is the common case in a trace and is not an error.
A hypothetical request has no linked change ticket yet, so on an environment with
`change_ticket_required = true` the trace always answers `releasable: false` (#993) — exactly what a
freshly triggered request reads at the gate until its ticket is approved.

**No delegation.** `ELIGIBLE_REVIEWERS` reports the plan's approver rules or the `DEPLOYMENT_REVIEW`
holders, minus the submitter. Review delegation (#622) deliberately does not extend to deployments, so
unlike the query endpoint there is nothing further to caveat here.

**Audit.** One `ACCESS_SIMULATION_RUN` row against the **pipeline**
(`resource_type=deployment_pipeline`), carrying `simulated_user_id`, `environment_id`,
`ai_outcome`, `evaluated_at`, `releasable`, `step_count` and optional `risk_level` /
`resulting_status`.

#### Decision-trace Error Codes

| Status | `error` code | Cause |
|--------|--------------|-------|
| 400 | `VALIDATION_ERROR` | Bean Validation failure on the body, or an unparseable enum value |
| 403 | `FORBIDDEN` | Caller lacks the kind's manage permission |
| 404 | `API_CONNECTOR_NOT_FOUND` | Connector missing or in another organization |
| 404 | `DEPLOYMENT_PIPELINE_NOT_FOUND` | Pipeline missing or in another organization |
| 404 | `DEPLOYMENT_ENVIRONMENT_NOT_FOUND` | Environment missing or not on that pipeline |
| 404 | `USER_NOT_FOUND` | `user_id` missing or in another organization |


### Notification Channels (`/admin/notification-channels`)

All four endpoints require `role=ADMIN` and operate within the caller's organization. Sensitive config fields (`smtp_password`, `secret`) are AES-256-GCM encrypted at rest and replaced with the literal `"********"` on read; sending the masked value back on `PUT` preserves the existing ciphertext.

#### GET /admin/notification-channels

**Response 200:**
```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "channel_type": "WEBHOOK",
    "name": "Eng webhook",
    "config": {
      "url": "https://hooks.example.com/x",
      "secret": "********",
      "timeout_seconds": 10
    },
    "active": true,
    "created_at": "2026-05-06T10:15:00Z"
  }
]
```

#### POST /admin/notification-channels

**Request body:**
```json
{
  "name": "Eng webhook",
  "channel_type": "WEBHOOK",
  "config": {
    "url": "https://hooks.example.com/x",
    "secret": "topsecret",
    "timeout_seconds": 10
  }
}
```

**Response 201:** The created channel (same shape as GET, `secret` replaced with `********`). `Location` header points to `/api/v1/admin/notification-channels/{id}`.
**Response 400:** Validation error (e.g. missing `name`).
**Response 422:** Channel `config` is missing required keys for its type. `error: NOTIFICATION_CHANNEL_CONFIG_INVALID`.

Required `config` keys per channel type:
- `EMAIL`: `smtp_host`, `smtp_port`, `smtp_password`, `from_address` (optional: `smtp_user`, `smtp_tls` (default true), `from_name`).
- `SLACK`: `webhook_url` (optional: `channel`, `mention_users`).
- `WEBHOOK`: `url`, `secret` (optional: `timeout_seconds` default 10).
- `DISCORD`: `webhook_url` (optional: `username`, `avatar_url`).
- `TELEGRAM`: `bot_token`, `chat_id`. The `bot_token` is AES-encrypted at rest and replaced with `********` on read; pass the literal `********` back on `PUT` to preserve the existing ciphertext.
- `MS_TEAMS`: `webhook_url`.
- `SERVICENOW` (AF-453): `instance_url`, `username`, `password`, `triggers` (≥ 1 of `QUERY_REJECTED` | `REVIEW_TIMEOUT` | `QUERY_ESCALATED` | `DEPLOYMENT_SUBMITTED` — the last opens a deployment change ticket on `change_ticket_required` environments, #991) (optional: `assignment_group`, `urgency` 1–3, `bidirectional_sync` default false — when true `webhook_secret` becomes required, `approve_statuses`, `reject_statuses`). `password` and `webhook_secret` are AES-encrypted at rest and masked on read.
- `JIRA` (AF-453): `base_url`, `user_email`, `api_token`, `project_key`, `triggers` (same values) (optional: `issue_type` default `Task`, `bidirectional_sync` — when true `webhook_secret` becomes required, `approve_statuses`, `reject_statuses`). `api_token` and `webhook_secret` are AES-encrypted at rest and masked on read.

#### PUT /admin/notification-channels/{id}

Partial update. Any field omitted is left unchanged. Sending `"smtp_password": "********"` or `"secret": "********"` preserves the existing ciphertext — unless the update moves the channel to another host. A stored secret that is sent to the channel's target is reused only for the target it was saved for: changing `smtp_host` / `smtp_port` (EMAIL), or the scheme, host or port of `instance_url` (SERVICENOW) or `base_url` (JIRA), requires `smtp_password`, `password` or `api_token` in the same request.

**Request body:**
```json
{
  "name": "Eng webhook v2",
  "active": true,
  "config": {
    "secret": "rotated-secret"
  }
}
```

**Response 200:** The updated channel.
**Response 404:** Channel not found in caller's organization. `error: NOTIFICATION_CHANNEL_NOT_FOUND`.
**Response 422:** Resulting config is invalid. `error: NOTIFICATION_CHANNEL_CONFIG_INVALID`. Or the channel's host changed and its secret was not sent again: `error: NOTIFICATION_CHANNEL_SECRET_REQUIRED`, with `field` naming the secret to send (`smtp_password`, `password`, `api_token`).

#### DELETE /admin/notification-channels/{id}

Deletes the notification channel. Hard delete — no soft-delete or in-use guard; webhook retries already scheduled before the delete still complete.

**Response 204:** Deleted (writes a `NOTIFICATION_CHANNEL_DELETED` audit row).
**Response 404:** Channel not found in caller's organization. `error: NOTIFICATION_CHANNEL_NOT_FOUND`.

#### POST /admin/notification-channels/{id}/test

Sends a synthetic message through the channel.

**Request body (optional, EMAIL only):**
```json
{ "email": "ops@example.com" }
```

**Response 200:**
```json
{ "status": "OK", "detail": "Test notification dispatched" }
```

Per-type behavior:
- `EMAIL`: sends a fixed-subject test email to `body.email` if present, else to the configured `from_address`.
- `SLACK`: posts the literal message `AccessFlow notification channel test successful`.
- `WEBHOOK`: POSTs `{"event": "TEST", "timestamp": "..."}` with full HMAC headers (`X-AccessFlow-Event: TEST`, `X-AccessFlow-Signature`, `X-AccessFlow-Delivery`).

**Response 404:** Channel not found in caller's organization.
**Response 502:** Delivery failed. `error: NOTIFICATION_DELIVERY_FAILED`.

### System SMTP (`/admin/system-smtp`)

Per-organization global SMTP configuration. Drives user-invitation emails and acts as the fallback EMAIL channel when an organization has no active EMAIL row in `notification_channels`. ADMIN role required.

#### GET /admin/system-smtp

**Response 200:**
```json
{
  "organization_id": "uuid",
  "host": "smtp.example.com",
  "port": 587,
  "username": "accessflow",
  "smtp_password": "********",
  "tls": true,
  "from_address": "no-reply@example.com",
  "from_name": "AccessFlow",
  "updated_at": "2026-05-13T00:00:00Z"
}
```

`smtp_password` is the masked placeholder when a password is configured, and `null` otherwise (anonymous-bind SMTP).

**Response 404:** No system SMTP configured for the organization.

#### PUT /admin/system-smtp

Upsert. Send the masked placeholder `"********"` (or omit the field) on update to keep the existing password ciphertext.

**Request body:**
```json
{
  "host": "smtp.example.com",
  "port": 587,
  "username": "accessflow",
  "smtp_password": "supersecret",
  "tls": true,
  "from_address": "no-reply@example.com",
  "from_name": "AccessFlow"
}
```

**Response 200:** same shape as `GET`.
**Response 400:** Validation error (`VALIDATION_ERROR`).
**Response 422:** `SYSTEM_SMTP_SECRET_REQUIRED`, with `field: smtp_password` — `host` or `port` differs from the stored one, a `username` is set, and no password was sent. The stored password is kept only for the stored host and port (the host compared ignoring case). When no `username` is set the server does not sign in, so the save is accepted and the stored password is dropped.

#### DELETE /admin/system-smtp

**Response 204.**

#### POST /admin/system-smtp/test

Sends a synthetic test email. Body is optional. When provided, the test runs against the override config without persisting it — useful for verifying a configuration before saving.

**Request body (optional):**
```json
{
  "to": "ops@example.com",
  "host": "smtp.example.com",
  "port": 587,
  "username": "accessflow",
  "smtp_password": "supersecret",
  "tls": true,
  "from_address": "no-reply@example.com",
  "from_name": "AccessFlow"
}
```

If `to` is omitted, the test is sent to the resolved `from_address`. If host/port/from_address are omitted, the persisted system SMTP row is used.

**Response 200:** Empty body on success.
**Response 422:** `SYSTEM_SMTP_NOT_CONFIGURED` when no override is provided and no row exists.
**Response 422:** `SYSTEM_SMTP_SECRET_REQUIRED`, with `field: smtp_password` — the override names a `host` or `port` other than the stored one, sets a `username`, and carries no password. An override without a password signs in with the stored one only at the stored host and port; nothing is sent before the refusal. An override with no `username` does not sign in and carries no password.
**Response 502:** `SYSTEM_SMTP_DELIVERY_FAILED` when the SMTP server rejects the message.

### User Invitations (`/admin/users/invitations`)

Email-based user invitations. The token is delivered via the organization's system SMTP and exchanged for a new local-account user when the recipient sets a password through `POST /auth/invitations/{token}/accept`. Requires the `USER_MANAGE` permission.

#### POST /admin/users/invitations

**Request body:**
```json
{
  "email": "alice@example.com",
  "display_name": "Alice",
  "role": "ANALYST",
  "group_ids": ["uuid"]
}
```

`group_ids` (#1491) is optional and takes at most 20 entries, each a user group of the caller's organization; a repeated id is stored once. A non-empty list needs the `GROUP_MANAGE` permission. The groups are stored on the invitation and applied when it is accepted: the new user becomes a `MANUAL` member of each group that still exists, on top of the [default groups](#default-groups-for-new-users). A group deleted in the meantime is skipped.

The checks run in this order: system SMTP, existing member, groups, pending invitation, seat quota, role. Reissuing an expired invitation skips the quota check, as a resend does. The seat is checked again when the invitation is accepted.

**Response 201:** Invitation record (no token; the plaintext token is only sent in the email).
```json
{
  "id": "uuid",
  "organization_id": "uuid",
  "email": "alice@example.com",
  "display_name": "Alice",
  "role": "ANALYST",
  "groups": [{ "id": "uuid", "name": "Billing Reviewers" }],
  "status": "PENDING",
  "expires_at": "2026-05-20T00:00:00Z",
  "accepted_at": null,
  "revoked_at": null,
  "invited_by_user_id": "uuid",
  "created_at": "2026-05-13T00:00:00Z"
}
```

`groups` is always an array, ordered by name, and lists only the groups that still exist.

`status` is worked out when the invitation is read (#1491): a pending invitation reads `EXPIRED` from the moment of its `expires_at`, without anyone opening its link.

**Inviting an email whose invitation has expired** reissues that invitation: same `id` and `created_at`, with a new token and a new `expires_at`. The submitted email spelling, role, groups and display name replace the old ones, and `invited_by_user_id` becomes the caller. The response is the same `201`.

**Response 400:** `VALIDATION_ERROR` — for example more than 20 `group_ids`.
**Response 403:** `INVITATION_GROUPS_FORBIDDEN` — `group_ids` is not empty and the caller does not hold `GROUP_MANAGE`. Without groups the same caller can still invite.
**Response 404:** `USER_GROUP_NOT_FOUND` — a group is unknown or belongs to another organization.
**Response 404:** `ROLE_NOT_FOUND` — the `role_id` is unknown or belongs to another organization.
**Response 409:** `INVITATION_EMAIL_ALREADY_MEMBER` — a user of the caller's organization already has this email, in any letter case. Deactivated users and service accounts count. An email used only in another organization gets the same `201` as an unknown one, so the answer never shows that it exists there. That person cannot accept the invitation, because an email belongs to one account in the whole deployment.
**Response 409:** `DUPLICATE_PENDING_INVITATION` — an invitation for this email is pending and has not expired.
**Response 409:** `QUOTA_EXCEEDED` — the organization has no free seat. Not checked for a reissue.
**Response 422:** `SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE` — set up the system SMTP first.
**Response 502:** `SYSTEM_SMTP_DELIVERY_FAILED` — the email could not be delivered, and no invitation is created or reissued.

#### GET /admin/users/invitations

Paginated list of invitations for the caller's organization, ordered by `createdAt,desc` with `id,asc` as the tie-breaker by default. `sort` accepts `email`, `displayName`, `status`, `expiresAt`, `createdAt` and `id`; any other property is ignored (see **Sorting** under [General](#general)). Sorting by `status` uses the stored value, so an invitation past its `expires_at` sorts with the pending ones. Same envelope as `/admin/users`.

| Param | Type | Notes |
|-------|------|-------|
| `status` | string | Optional (#1491) — `PENDING`, `ACCEPTED`, `REVOKED` or `EXPIRED`, with the same meaning as in the response: `PENDING` leaves out invitations past their `expires_at`, and `EXPIRED` returns them. An unknown value answers `400 VALIDATION_ERROR`. |
| `q` | string | Optional (#1491) — keeps the invitations whose `email` contains the text (max 255 characters; see **Text filter** under [General](#general)). |

#### POST /admin/users/invitations/{id}/resend

Rotates the token (the previous emailed link stops working) and resends the email. Refreshes `expires_at`. Works on an expired invitation too, and keeps its role and groups.

**Response 200:** Updated invitation record.
**Response 404:** Invitation not found.
**Response 422:** `INVITATION_ALREADY_ACCEPTED`, `INVITATION_REVOKED` or `SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE`.
**Response 502:** `SYSTEM_SMTP_DELIVERY_FAILED` — the email could not be delivered. The invitation is unchanged.

#### DELETE /admin/users/invitations/{id}

**Response 204** on success. Marks the invitation as `REVOKED` — accepting with the existing token returns `INVITATION_REVOKED`.

#### POST /admin/users/invitations/bulk

Invites up to 100 people in one call (#1492). Each row is handled on its own, by the same rules as `POST /admin/users/invitations`: a row that fails leaves nothing behind and does not affect the others.

**Request body:**
```json
{
  "role_id": "uuid",
  "group_ids": ["uuid"],
  "invitations": [
    { "email": "alice@example.com" },
    { "email": "bob@example.com", "display_name": "Bob", "role_id": "uuid", "group_ids": [] }
  ]
}
```

| Field | Notes |
|---|---|
| `role_id` | **Required.** The role of every row that does not name its own. |
| `group_ids` | Optional, at most 20. The user groups of every row that does not send its own list. |
| `invitations` | **Required**, 1–100 rows. |
| `invitations[].email` | The address to invite. Spaces around it are ignored. A missing or malformed address is reported on its row. |
| `invitations[].display_name` | Optional, at most 255 characters. |
| `invitations[].role_id` | Optional. Replaces the batch role. |
| `invitations[].group_ids` | Optional, at most 20. When present it **replaces** the batch list, so `[]` means no groups for this row. |

**Response 200:** one result per row, in request order.
```json
{
  "results": [
    { "email": "alice@example.com", "status": "INVITED", "invitation_id": "uuid" },
    {
      "email": "bob@example.com",
      "status": "ALREADY_MEMBER",
      "error_code": "INVITATION_EMAIL_ALREADY_MEMBER",
      "error": "A user with this email is already a member of your organization"
    }
  ]
}
```

| `status` | When | `error_code` |
|---|---|---|
| `INVITED` | The invitation was created, or an expired one was reissued. Carries `invitation_id`. | — |
| `ALREADY_MEMBER` | A user of the caller's organization has this email. | `INVITATION_EMAIL_ALREADY_MEMBER` |
| `ALREADY_INVITED` | An invitation for this email is pending and has not expired. Carries its `invitation_id`, except when another request created it at the same moment. | `DUPLICATE_PENDING_INVITATION` |
| `INVALID` | The email is missing, malformed or longer than 255 characters; it repeats an earlier row in any letter case; or the role or a group is unknown or belongs to another organization. | `INVALID_EMAIL`, `DUPLICATE_IN_REQUEST`, `ROLE_NOT_FOUND`, `USER_GROUP_NOT_FOUND` |
| `FAILED` | The organization has no free seat (not checked for a reissue), the email could not be delivered, or the database refused a value, such as a NUL character in `display_name`. | `QUOTA_EXCEEDED`, `EMAIL_DELIVERY_FAILED`, `INVITATION_NOT_SAVED` |

`email` is echoed as it was sent and is absent when the row had none, so match rows by position. `error` is in the caller's language. As with a single invitation, an email used only in another organization is `INVITED`.

A pending invitation does not take a seat. With one free seat, all 100 rows can be `INVITED`; the quota is checked again when each person accepts.

**When the mail server cannot be reached, stops answering or refuses the login**, no further email is attempted. That row is `FAILED` with `EMAIL_DELIVERY_FAILED`, and so is every later row whose email is valid and not a repeat. Nothing else is checked for those later rows, so one of them may turn out to be a member, or to name an unknown role, when you send it again. A server that refuses one recipient fails only that row.

Emails are sent one after another before the response, so a large batch can outlast the read timeout of a proxy in front of AccessFlow. The server still finishes the batch. Sending the same request again is safe: a person who was already invited is answered `ALREADY_INVITED` and gets no second email. That is also the way to recover from a `5xx`: an unexpected error ends the call, but the rows handled before it stay invited. If the same request fails again, send the rows that are not invited yet in smaller batches to find the one that causes it.

These problems fail the whole call before any row is handled:

**Response 400:** `VALIDATION_ERROR` — no rows or more than 100, no `role_id`, more than 20 groups in a list, or a `display_name` that is too long.
**Response 403:** `INVITATION_GROUPS_FORBIDDEN` — the batch or any row names a group and the caller does not hold `GROUP_MANAGE`.
**Response 422:** `SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE` — set up the system SMTP first.

#### POST /admin/users/invitations/bulk-action

Resends or revokes up to 100 invitations (#1492), each on its own and by the rules of the single endpoints.

**Request body:**
```json
{
  "invitation_ids": ["uuid", "uuid"],
  "action": "RESEND"
}
```

`invitation_ids` is **required** (1–100 entries). `action` is **required**: `RESEND` or `REVOKE`. A repeated id is handled once and answered once.

**Response 200:** one result per distinct id, in request order.
```json
{
  "results": [
    { "invitation_id": "uuid", "status": "SUCCESS" },
    {
      "invitation_id": "uuid",
      "status": "INVALID_STATE",
      "error_code": "INVITATION_ALREADY_ACCEPTED",
      "error": "Invitation has already been accepted"
    }
  ]
}
```

| `status` | When | `error_code` |
|---|---|---|
| `SUCCESS` | The invitation was resent or revoked. Revoking a revoked invitation also succeeds. | — |
| `NOT_FOUND` | The invitation does not exist or belongs to another organization. | `INVITATION_NOT_FOUND` |
| `INVALID_STATE` | The invitation was accepted, or a revoked one was to be resent. | `INVITATION_ALREADY_ACCEPTED`, `INVITATION_REVOKED` |
| `FAILED` | The email could not be delivered. The invitation is unchanged. | `EMAIL_DELIVERY_FAILED` |

When the mail server cannot be reached, stops answering or refuses the login, that id and every later one is `FAILED` without another attempt. Those later ids are not looked up, so `FAILED` does not say that the invitation exists or can be resent.

A large `RESEND` can outlast the read timeout of a proxy, as a bulk invite can, but **repeating it is not harmless**: everyone gets another email, and the link in the previous one stops working. After a timeout the server still finishes the batch, so wait until the `expires_at` values in the list stop changing. Then repeat the call only for the invitations whose `expires_at` did not move. The same check helps after a `5xx`.

**Response 400:** `VALIDATION_ERROR` — no ids or more than 100, or a missing or unknown `action`.
**Response 422:** `SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE` — for `RESEND` only; a revocation sends no email.

### Setup wizard (`/auth/setup`)

Public endpoint exposed only while no active ADMIN user exists. It is called **once**, from the wizard's governance-domain step — the SPA's first screen only collects the account fields and advances, because this request must carry the domain answer. The access token returned here then lets the SPA chain into the optional governance-preset step ([`POST /admin/governance-presets/{key}/apply`](#post-admingovernance-presetskeyapply), #1437) and the optional system-SMTP step.

#### POST /auth/setup

**Request body:**
```json
{
  "organization_name": "Acme",
  "email": "admin@acme.com",
  "display_name": "Acme Admin",
  "password": "supersecret",
  "governs_apis": true,
  "governs_deployments": false
}
```

`governs_apis` / `governs_deployments` are optional booleans (default `false`) carrying the wizard's governance-domain answer (AF-898). Database access governance is always on and has no flag. Since #926 they are a **visibility** signal as well: besides deciding which steps `GET /admin/setup-progress` reports, they decide which sidebar sub-sections, review-hub tabs and dashboard widgets the SPA offers. They still gate no route, permission or endpoint authorization, so `apigov` and `deploygov` stay fully usable whatever was picked and every deep link keeps working. An org admin changes the answer later through `PUT /admin/governance-domains`; a platform admin can also do it through `PUT /platform/organizations/{id}`.

**Response 201:** A standard `LoginResponse` (same shape as `POST /auth/login`) and a `refresh_token` cookie. The newly created admin is signed in automatically, so the SPA can call the governance-preset endpoints and `PUT /admin/system-smtp` next without a second sign-in.
**Response 409:** `SETUP_ALREADY_COMPLETED` or `EMAIL_ALREADY_EXISTS`.

### Invitation acceptance (`/auth/invitations/...`)

Public endpoints, no auth required. Powered by the same `user_invitations` token as the admin-side flow.

#### GET /auth/invitations/{token}

Preview an invitation before accepting it. The invited groups are not part of the preview, because the caller is not signed in.

**Response 200:**
```json
{
  "email": "alice@example.com",
  "display_name": "Alice",
  "role": "ANALYST",
  "organization_name": "Acme",
  "expires_at": "2026-05-20T00:00:00Z"
}
```

**Response 404:** `INVITATION_NOT_FOUND`.
**Response 422:** `INVITATION_EXPIRED`, `INVITATION_ALREADY_ACCEPTED` or `INVITATION_REVOKED`.

#### POST /auth/invitations/{token}/accept

**Request body:**
```json
{
  "password": "supersecret",
  "display_name": "Alice"
}
```

`display_name` is optional; if omitted the invitation's stored value (or null) is used. Password must be 8–128 characters.

**Response 201:** Empty body; the new user is created with the role and groups from the invitation, plus the [default groups](#default-groups-for-new-users), and the user can immediately sign in via `POST /auth/login`.
**Response 404:** `INVITATION_NOT_FOUND`.
**Response 409:** `EMAIL_ALREADY_EXISTS` — an account with this email already exists, in this or another organization.
**Response 422:** `INVITATION_EXPIRED`, `INVITATION_ALREADY_ACCEPTED`, or `INVITATION_REVOKED`.

### Password reset (`/auth/password/...`)

Public endpoints, no auth required. The flow is enumeration-safe: the request endpoint always succeeds and only sends an email when the address matches an active LOCAL account with a password hash. SSO-only accounts, inactive accounts and service accounts (`principal_type = SERVICE_ACCOUNT`, #869 — they can never sign in with a password) are silently skipped, as are requests for an organization with no system SMTP configured.

#### POST /auth/password/forgot

**Request body:**
```json
{ "email": "alice@example.com" }
```

**Response 202:** Empty body — request accepted. An email is sent only when the address resolves to a real LOCAL account.

#### GET /auth/password/reset/{token}

Preview a reset token before showing the new-password form.

**Response 200:**
```json
{
  "email": "alice@example.com",
  "expiresAt": "2026-05-14T11:30:00Z"
}
```

**Response 404:** `PASSWORD_RESET_NOT_FOUND` — token not found or malformed.
**Response 422:** `PASSWORD_RESET_EXPIRED`, `PASSWORD_RESET_ALREADY_USED`, or `PASSWORD_RESET_REVOKED`.

#### POST /auth/password/reset/{token}

**Request body:**
```json
{ "password": "supersecret" }
```

Password must be 8–128 characters. On success the user's password hash is rotated and **all active refresh tokens for that user are revoked** via `SessionRevocationService`; the requester must sign in again with the new password.

**Response 204:** Empty body.
**Response 400:** Validation error (password length).
**Response 404:** `PASSWORD_RESET_NOT_FOUND`.
**Response 422:** `PASSWORD_RESET_EXPIRED`, `PASSWORD_RESET_ALREADY_USED`, or `PASSWORD_RESET_REVOKED`.

### Audit Sinks (`/admin/audit-sinks`) — SIEM & WORM streaming (#628)

External audit sinks stream `audit_log` rows to SIEM / WORM destinations. All five endpoints require the `AUDIT_SINK_MANAGE` permission (`@PreAuthorize("hasAuthority('PERM_AUDIT_SINK_MANAGE')")`) and operate within the caller's organization. Sensitive `config` fields (`token`, `secret`, `secret_access_key`) are AES-256-GCM encrypted at rest and replaced with the literal `"********"` on read; sending the masked value back on `PUT` preserves the existing ciphertext — the same contract as notification channels.

Delivery is **at-least-once**: a durable per-sink `(created_at, id)` keyset cursor over the append-only `audit_log` advances only after a successful delivery, so receivers must dedupe on the immutable event `id`. The clustered-safe `AuditSinkDrainJob` drains batches strictly downstream of the synchronous audit write path — a dead sink never blocks audit writes, and one failing sink never blocks another. On failure the sink records `last_error` (truncated to 500 chars), increments `consecutive_failures`, and retries with backoff 30 s → 2 min → 10 min, then every 10 min forever — no exhaustion; the durable cursor makes retry-forever safe.

**Canonical audit event JSON** — identical for every sink type:

```json
{
  "id": "uuid",
  "organization_id": "uuid",
  "actor_id": "uuid",
  "action": "QUERY_EXECUTED",
  "resource_type": "query_request",
  "resource_id": "uuid",
  "metadata": {"datasource_id": "uuid"},
  "ip_address": "10.0.0.1",
  "user_agent": "Mozilla/5.0",
  "created_at": "2026-08-19T09:00:00.123456Z",
  "previous_hash": "9f2c…",
  "current_hash": "b41a…",
  "application_name": "reporting-service",
  "application_name_source": "api_key"
}
```

`application_name` / `application_name_source` (#938) are lifted out of `metadata` as first-class fields for Splunk / HTTPS-batch / S3 consumers (`null` when the row names no calling application); the syslog-CEF frame carries them as `cs5` (`cs5Label=application_name`) and `cs6` (`cs6Label=application_name_source`), omitted when absent. `metadata` is embedded as a JSON object, `created_at` is ISO-8601 with microsecond precision, and `previous_hash` / `current_hash` are the lowercase-hex HMAC chain bytes (as in the audit CSV export) — so any exported window is independently chain-verifiable.

#### GET /admin/audit-sinks

**Response 200:**
```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "name": "SOC Splunk",
    "type": "SPLUNK_HEC",
    "config": {
      "url": "https://splunk.example.com:8088/services/collector/event",
      "token": "********",
      "index": "accessflow",
      "source": "accessflow"
    },
    "enabled": true,
    "cursor_created_at": "2026-08-19T09:00:00.000000Z",
    "last_success_at": "2026-08-19T09:05:00Z",
    "last_error": null,
    "consecutive_failures": 0,
    "next_attempt_at": null,
    "behind_count": 0,
    "behind_count_capped": false,
    "created_at": "2026-08-19T08:00:00Z",
    "updated_at": "2026-08-19T09:05:00Z"
  }
]
```

Per-sink delivery health is embedded in the list response: `cursor_created_at` (cursor position), `last_success_at`, `last_error`, `consecutive_failures`, and `next_attempt_at`. `behind_count` is the number of audit rows past the cursor, computed with a capped keyset count (cap 1000); `behind_count_capped: true` means "1000+".

#### POST /admin/audit-sinks

**Request body:**
```json
{
  "name": "SOC Splunk",
  "type": "SPLUNK_HEC",
  "config": {
    "url": "https://splunk.example.com:8088/services/collector/event",
    "token": "hec-token",
    "index": "accessflow"
  }
}
```

**Response 201:** The created sink (same shape as GET, secrets replaced with `********`). `Location` header points to `/api/v1/admin/audit-sinks/{id}`.
**Response 400:** Validation error (missing `name`, `type`, or `config`).
**Response 409:** Another sink in the organization already uses that name. `error: AUDIT_SINK_NAME_EXISTS`.
**Response 422:** Sink `config` is missing or invalid required keys for its type. `error: AUDIT_SINK_CONFIG_INVALID`.

Required `config` keys per sink type (secrets marked † are write-only/masked):
- `SPLUNK_HEC`: `url` (full HEC endpoint), `token`† (optional: `index`, `source` default `accessflow`). Events are sent newline-stacked as HEC envelopes `{"time": <epoch seconds>, "sourcetype": "accessflow:audit", "source", "index"?, "event": <audit event JSON>}` with `Authorization: Splunk <token>`.
- `SYSLOG_CEF`: `host`, `port`, `protocol` (`TCP` | `TLS`; TLS validates against the system truststore — no skip-verify option). Messages are RFC 5424 syslog frames carrying CEF:0 (`CEF:0|AccessFlow|AccessFlow|<version>|<action>|<action>|<severity>|<extensions>`), sent with RFC 6587 octet-counting framing. Severity mapping is a v1 heuristic: 7 for actions containing `BREAK_GLASS`/`DELETED`/`REJECTED`, else 5.
- `HTTPS_BATCH`: `url`, `secret`†. Body is a JSON array of audit events; headers `X-AccessFlow-Signature: sha256=<lowercase hex HMAC-SHA256 of the exact body bytes>`, `X-AccessFlow-Event: audit.batch`, `X-AccessFlow-Delivery: <UUID>` — the same signature contract as webhook notifications.
- `S3_OBJECT_LOCK`: `bucket`, `region`, `access_key_id`, `secret_access_key`†, `retention_days` (integer ≥ 1) (optional: `prefix` default `audit/`, `endpoint` (S3-compatible endpoint override), `retention_mode` (`COMPLIANCE` | `GOVERNANCE`, default `COMPLIANCE`), `segment_max_age` (ISO-8601 duration, default `PT15M`)). A segment flushes when the batch is full (batch-size rows) or the oldest pending row is older than `segment_max_age`. Object key: `<prefix><yyyy/MM/dd>/audit-<orgId>-<fromCreatedAt>-<toCreatedAt>-<lastRowId>.jsonl` (one canonical audit event JSON per line), uploaded with the Object Lock retention; a sibling `<key>.sig` object holds the base64 SHA256withRSA signature of the segment bytes, signed with the deployment's JWT RSA key — verify against [`GET /admin/compliance/signing-certificate`](#get-admincompliancesigning-certificate--response-200), the same key as compliance exports. The segment's last line carries the org chain head (`current_hash`), so the signature covers the chain head; combined with the in-DB HMAC chain this yields an externally verifiable WORM copy.

#### PUT /admin/audit-sinks/{id}

Partial update. Any field omitted is left unchanged; `config` is merged key-wise onto the stored config. `type` is immutable — it is not updatable. Sending a masked secret value (`"********"`) preserves the existing ciphertext — except that a `SPLUNK_HEC` sink whose `url` changes scheme, host or port needs `token` in the same request: the stored token is sent only to the host it was saved for.

**Request body:**
```json
{
  "name": "SOC Splunk v2",
  "enabled": false,
  "config": {
    "token": "rotated-token"
  }
}
```

**Response 200:** The updated sink.
**Response 404:** Sink not found in caller's organization. `error: AUDIT_SINK_NOT_FOUND`.
**Response 409:** Another sink in the organization already uses the new name. `error: AUDIT_SINK_NAME_EXISTS`.
**Response 422:** Resulting config is invalid. `error: AUDIT_SINK_CONFIG_INVALID`. Or the sink's host changed and its secret was not sent again: `error: AUDIT_SINK_SECRET_REQUIRED`, with `field: token`.

#### DELETE /admin/audit-sinks/{id}

**Response 204:** Deleted (writes an `AUDIT_SINK_DELETED` audit row).
**Response 404:** Sink not found in caller's organization. `error: AUDIT_SINK_NOT_FOUND`.

#### POST /admin/audit-sinks/{id}/test

Synchronously delivers a single synthetic test event through the sink's deliverer. For `S3_OBJECT_LOCK` it uploads a small test segment **without** a retention lock, named `<prefix>test/…`, so the test never creates an immutable object.

**Response 200:**
```json
{ "status": "OK", "detail": "Test event delivered" }
```

**Response 404:** Sink not found in caller's organization.
**Response 502:** The destination rejected the delivery or is unreachable. `error: AUDIT_SINK_TEST_FAILED`.

Admin CRUD on sinks is audited best-effort as `AUDIT_SINK_CREATED` / `AUDIT_SINK_UPDATED` / `AUDIT_SINK_DELETED` (resource `audit_sink`; metadata carries the sink name + type, never secrets). There are **no** per-batch delivery audit rows — they would feed back into the stream being drained.

### GET /admin/audit-log — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `actorId` | UUID | Filter by user who performed the action |
| `action` | string | Filter by action type (e.g. `QUERY_SUBMITTED`) |
| `resourceType` | string | Filter by resource type, snake_case (e.g. `query_request`, `datasource`, `user`, `permission`, `notification_channel`) |
| `resourceId` | UUID | Filter by specific resource |
| `from` | ISO datetime | Inclusive lower bound on `created_at` |
| `to` | ISO datetime | Exclusive upper bound on `created_at` |
| `onBehalfOfUserId` | UUID | Filter to rows whose `metadata.on_behalf_of_user_id` names this person — the requests an API-key caller made *for* them (#874, #875). Matches inside the JSONB metadata; nothing else on the row changes. |
| `applicationName` | string | Filter to rows whose `metadata.application_name` equals this value exactly (#938, trimmed; blank = no filter) — the calling application recorded from the API key or the `X-AccessFlow-Application` header. `metadata.application_name_source` says which (`api_key` trusted, `header` untrusted). |
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 500). Requests over the cap get `400 BAD_AUDIT_QUERY` |
| `sort` | string | Spring Data sort syntax; default `createdAt,DESC`. Allowed properties: `createdAt`, `action`, `resourceType`. Other values return 400 `BAD_AUDIT_QUERY`. Rows that tie on the requested sort are ordered by `id`. |

Returns rows scoped to the caller's organization only. ADMIN role required (otherwise 403).

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "organization_id": "uuid",
      "actor_id": "uuid",
      "actor_email": "alice@company.com",
      "actor_display_name": "Alice",
      "on_behalf_of_email": "bob@company.com",
      "action": "QUERY_SUBMITTED",
      "resource_type": "query_request",
      "resource_id": "uuid",
      "metadata": {"datasource_id": "uuid", "on_behalf_of_user_id": "uuid", "api_key_id": "uuid", "service_account": true},
      "ip_address": "10.0.0.1",
      "user_agent": "Mozilla/5.0",
      "created_at": "2026-05-06T10:30:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`actor_id`, `actor_email`, `actor_display_name`, `ip_address`, and `user_agent` may be `null` for system-driven rows (e.g. AI analysis completion). `actor_email`/`actor_display_name` are server-side joins on the `users` table within the caller's organization; if the actor was hard-deleted (or originated outside the org), only `actor_id` is returned. `on_behalf_of_email` (#875) is the same join for `metadata.on_behalf_of_user_id` (#874), resolved in the same lookup as the actors; omitted when the row carries no attribution, the value is not a UUID, or the person is gone — the raw metadata key is always still there.

### GET /admin/audit-log/verify — Tamper-Evidence Check

Verifies the audit-log HMAC-SHA256 hash chain for the caller's organization. Walks rows in `(created_at ASC, id ASC)` order and stops at the first row whose recorded hashes do not match. Rows written before V26 have NULL hashes and are skipped (they do not count toward `rows_checked`).

| Param | Type | Description |
|-------|------|-------------|
| `from` | ISO datetime | Optional inclusive lower bound on `created_at` |
| `to` | ISO datetime | Optional exclusive upper bound on `created_at` |

ADMIN role required (otherwise 403).

**Response 200 — chain intact:**
```json
{
  "ok": true,
  "rows_checked": 247,
  "first_bad_row_id": null,
  "first_bad_created_at": null,
  "first_bad_reason": null
}
```

**Response 200 — tamper detected:**
```json
{
  "ok": false,
  "rows_checked": 142,
  "first_bad_row_id": "9b6c9e0a-...-...",
  "first_bad_created_at": "2026-05-06T10:32:14Z",
  "first_bad_reason": "current_hash_mismatch"
}
```

`first_bad_reason` is a stable, machine-readable string. Possible values:

| Reason | Meaning |
|--------|---------|
| `current_hash_mismatch` | The row's `current_hash` does not equal HMAC(key, canonical(row) ‖ previous_hash). Most often means a column value was edited in place. Also reported when only the netmask of the row's `ip_address` was changed (`10.0.0.1` to `10.0.0.1/8`): the hash does not cover a netmask, and no row is written with one. A row written before audit addresses were normalised reports the same when its `ip_address` arrived as text the verifier does not read back: a spelling PostgreSQL rewrites (`2001:DB8::1`, stored as `2001:db8::1`) or an address with a prefix length (`10.0.0.1/8`). One such spelling is accepted, so those rows verify: all eight groups with no `::` (`0:0:0:0:0:0:0:1`, stored as `::1`), which is how an IPv6 client connected directly arrived — see [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity). |
| `previous_hash_mismatch` | The row's `previous_hash` does not equal the prior row's `current_hash`. Most often means rows were reordered or a row was deleted from the middle of the chain. |
| `anchor_has_previous` | The first chained row in the window has a non-null `previous_hash`. The anchor must always be NULL-prev. |
| `null_hash_in_chain` | A row inside the chain has a NULL `current_hash` or `previous_hash`. Most often means a row was truncated or the application bypassed the chain-aware service. |
| `not_the_audit_table` | The name `audit_log` led the verifier's read to another relation than the table the audit writer writes, so the rows it read are not the audit log's. It checks none: `rows_checked` is 0, and `first_bad_row_id` and `first_bad_created_at` are null — see [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity). |
| `row_security_enabled` | Row-level security is switched on for `audit_log`. A policy could then show the verifier other rows than the rest of the application sees, so it checks none: `rows_checked` is 0, and `first_bad_row_id` and `first_bad_created_at` are null. AccessFlow never switches it on for this table — see [07-security.md → Audit Log Integrity](07-security.md#audit-log-integrity). |

**Response 400:** `from` is after `to`. `error: BAD_AUDIT_QUERY`.

### GET /admin/audit-log/export.csv — CSV export

Streams a CSV of audit-log rows matching the same filter set as `GET /admin/audit-log`, minus pagination (`page`, `size`, `sort` are not bound on this endpoint). Rows are emitted in `createdAt DESC` order, then by `id`. ADMIN role required (otherwise 403).

**Query parameters** (all optional): `actorId`, `action`, `resourceType`, `resourceId`, `from`, `to`, `onBehalfOfUserId`, `applicationName` — same semantics as `GET /admin/audit-log`. The CSV columns are unchanged: the attribution rides in `metadata_json`.

**Response**:
- `200 OK`
- `Content-Type: text/csv; charset=utf-8`
- `Content-Disposition: attachment; filename="audit-log-YYYYMMDD-HHmmss.csv"` (UTC timestamp).
- `X-AccessFlow-Export-Truncated: true` is set when the filter matches more than 50,000 rows; the body stops at 50,000 and the client should advise the user to apply tighter filters.

**Body** — RFC 4180 CSV with the header row:

```
timestamp,organization_id,actor_email,action,resource_type,resource_id,ip_address,user_agent,current_hash,previous_hash,metadata_json
```

- `timestamp` — `created_at` as ISO-8601 UTC.
- `actor_email` — denormalised email from a per-page lookup in the caller's organization. Empty for system rows (`actor_id` is null) and for actors that have been hard-deleted.
- `current_hash` / `previous_hash` — lowercase hex of the HMAC-SHA256 chain bytes. Empty for pre-V26 rows that have NULL hashes.
- `metadata_json` — the row's JSONB metadata as a single string, quoted as RFC 4180 requires.
- `actor_email`, `ip_address`, `user_agent` and `metadata_json` are text cells: see **CSV responses** under [General](#general). `user_agent` is whatever the caller sent, on a failed sign-in for a known email address too.

**Audit of the export action** — every successful call writes a new `AUDIT_LOG_EXPORTED` row whose `metadata` captures the filter (`action`, `resource_type`, `actor_id`, `resource_id`, `from`, `to`, and `filter_on_behalf_of_user_id` for `onBehalfOfUserId` — deliberately *not* the `on_behalf_of_user_id` attribution key, which would make the export row read as done on that person's behalf; likewise `filter_application_name` for `applicationName`, never `application_name`, which names the application that made the export request) and the row counts (`matched_rows`, `truncated`). The export is therefore part of the same tamper-evident chain it is exporting.

**Response 400:** unknown `resourceType`. `error: BAD_AUDIT_QUERY`.

The body is streamed via `StreamingResponseBody` — the backend reads the result in 500-row pages and flushes each page to the wire so very large exports do not buffer in memory.

### Compliance Reporting (`/admin/compliance`) *(AUDITOR or ADMIN)* — AF-459

Pre-built compliance reports computed over a period — the query reports from the immutable `query_snapshots` forensic record, the deployment-metrics report (#986) at read time from live `deployment_requests` rows. All endpoints require the `COMPLIANCE_REPORT_VIEW` permission — held by the `AUDITOR` and `ADMIN` system roles — (otherwise 403). Reports are read-only.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/compliance/reports/classified-access` | Executed queries that touched classified (PII/PCI/PHI/GDPR/FINANCIAL/SENSITIVE) objects over a period |
| `GET` | `/admin/compliance/reports/regulatory-audit-trail` | Executed DDL/DELETE operations with approver names over a period |
| `GET` | `/admin/compliance/reports/retention-adherence` | Retention + erasure lifecycle runs over a period (see "Retention-adherence compliance report") |
| `GET` | `/admin/compliance/reports/deployment-metrics` | DORA + approval-SLA metrics per pipeline × environment over a period (#986) |
| `GET` | `/admin/compliance/reports/export` | Render a report as a digitally-signed PDF or CSV |
| `GET` | `/admin/compliance/signing-certificate` | Public key + algorithm to verify a signed export offline |

**Common query parameters** for the report and export endpoints:
- `from` (required) — inclusive ISO-8601 lower bound on `executed_at`.
- `to` (required) — exclusive ISO-8601 upper bound on `executed_at`.
- `datasourceId` (optional) — scope the report to a single datasource.

The period is validated: `from`/`to` are required, `from` must be on or before `to`, and the window may not exceed `accessflow.compliance.max-report-period` (default one year). Violations return `400` with `error: INVALID_REPORT_PERIOD`.

#### GET /admin/compliance/reports/classified-access — Response 200

```json
{
  "type": "CLASSIFIED_ACCESS",
  "organization_id": "…",
  "period_from": "2026-01-01T00:00:00Z",
  "period_to": "2026-04-01T00:00:00Z",
  "generated_at": "2026-04-02T09:00:00Z",
  "datasource_id": null,
  "classified_access": [
    {
      "query_request_id": "…",
      "datasource_id": "…",
      "datasource_name": "ProdDb",
      "submitted_by": "…",
      "submitter_email": "alice@example.com",
      "query_type": "SELECT",
      "referenced_tables": ["public.customers"],
      "matched": [{ "table_name": "customers", "column_name": "ssn", "classification": "PII" }],
      "rows_affected": 5,
      "executed_at": "2026-02-01T10:00:00Z"
    }
  ],
  "audit_trail": [],
  "row_count": 1,
  "truncated": false
}
```

`GET /admin/compliance/reports/regulatory-audit-trail` has the same envelope but populates `audit_trail` (rows carry `sql_text`, `effective_sql` — the redacted statement as executed, #937, omitted when no rewrite occurred — and an `approvers` array of `{email, display_name, decision, decided_at}`) and leaves `classified_access` empty. A row is an executed query whose type is `DDL` or `DELETE`, or that made a statement of one of those kinds beside its own: a `BEGIN … COMMIT` batch that inserts and then deletes is listed with `query_type: "INSERT"`, a `MERGE` with a `DELETE` branch with `"OTHER"` (`"UPDATE"` on a warehouse). Queries executed before this was recorded are listed by `query_type` alone. `truncated` is `true` when the snapshot scan hit `accessflow.compliance.max-rows` (default 50,000).

#### GET /admin/compliance/reports/export — Signed export

**Query parameters**: `type` (`CLASSIFIED_ACCESS` | `REGULATORY_AUDIT_TRAIL` | `RETENTION_ADHERENCE` | `DEPLOYMENT_METRICS`), `format` (`PDF` | `CSV`), plus `from` / `to` / `datasourceId` (`datasourceId` is ignored for `DEPLOYMENT_METRICS`).

**Response**:
- `200 OK`; `Content-Type: application/pdf` or `text/csv; charset=utf-8`.
- `Content-Disposition: attachment; filename="compliance-<type>-YYYYMMDDTHHmmssZ.<ext>"`.
- `X-AccessFlow-Signature` — Base64 detached RSA signature over the exact response bytes.
- `X-AccessFlow-Signature-Algorithm` — `SHA256withRSA`.
- `X-AccessFlow-Content-SHA256` — lowercase hex SHA-256 of the bytes.
- `X-AccessFlow-Export-Truncated: true` when the report hit the row cap.

The `REGULATORY_AUDIT_TRAIL` export carries the effective executed statement (#937) next to the submitted one: the CSV has an `effective_sql` column right after `sql_text` (empty when no rewrite occurred), and the PDF an **Effective SQL** column. Bound values are always `?`.

**Tamper-evidence** — every export writes a `COMPLIANCE_REPORT_EXPORTED` audit row (`resource_type=compliance_report`) whose `metadata` carries `report_type`, `format`, `period_from`, `period_to`, `datasource_id`, `row_count`, `truncated`, `content_sha256`, `signature`, and `signature_algorithm`, chaining the export's hash into the tamper-evident audit log. The audit write is integrity-critical — if it fails, the export fails.

#### GET /admin/compliance/reports/deployment-metrics — Response 200 (#986, epic #983)

The DORA numbers from "Deployment metrics" as signed audit evidence. **One row per
(pipeline, environment)** in the organization — every pipeline, active or not, with its
environments in ladder order, pipelines sorted by name — each computed by
`deploygov.api.DeploymentMetricsService.organizationMetrics` narrowed to that pipeline and
environment over `[from, to)`. The compliance module never re-derives a metric, so every value
(time axis per metric, `null` percentile on an empty sample, `null` rate on a zero denominator)
means exactly what the deployment-metrics endpoints document.

**Query parameters**: `from`, `to` (both required). There is no `datasourceId` — a deployment
pipeline is not scoped to a datasource — and the export endpoint ignores one for this type, so the
`COMPLIANCE_REPORT_EXPORTED` row never records a datasource scope. Requires
`COMPLIANCE_REPORT_VIEW` (otherwise `403`).

**Response 400** `INVALID_REPORT_PERIOD`: a missing bound, `from` not strictly before `to` (the
metrics window cannot be empty), a window over `accessflow.compliance.max-report-period`, or a
window over the metrics service's own 366-day cap.

```json
{
  "type": "DEPLOYMENT_METRICS",
  "organization_id": "…",
  "period_from": "2026-07-01T00:00:00Z",
  "period_to": "2026-10-01T00:00:00Z",
  "generated_at": "2026-10-02T09:00:00Z",
  "classified_access": [],
  "audit_trail": [],
  "retention_adherence": [],
  "deployment_metrics": [
    {
      "pipeline_id": "…",
      "pipeline_name": "payments-api",
      "environment_id": "…",
      "environment_name": "production",
      "deployments": 48,
      "lead_time_p50_seconds": 5400,
      "lead_time_p95_seconds": 86400,
      "lead_time_source": "MIXED",
      "change_failure_rate": 0.125,
      "failed": 4,
      "rolled_back": 2,
      "unreported": 3,
      "time_to_restore_p50_seconds": 1800,
      "time_to_restore_p95_seconds": 7200,
      "open_incidents": 1,
      "approval_latency_p50_seconds": 900,
      "approval_latency_p95_seconds": 14400,
      "timeout_rate": 0.02,
      "timed_out": 1,
      "break_glass_count": 0
    }
  ],
  "row_count": 1,
  "truncated": false
}
```

Null fields are omitted on the wire (`lead_time_source` too, when the pair had no deployment).
`truncated` is `true` when the organization has more (pipeline, environment) pairs than
`accessflow.compliance.max-rows`; pairs past the cap are not computed.

**CSV export** (`GET /admin/compliance/reports/export?type=DEPLOYMENT_METRICS&format=CSV`) — the
same signed export as every other type, with this header, in this order:

```
pipeline_id,pipeline_name,environment_id,environment_name,deployments,lead_time_p50_seconds,lead_time_p95_seconds,lead_time_source,change_failure_rate,failed,rolled_back,unreported,time_to_restore_p50_seconds,time_to_restore_p95_seconds,open_incidents,approval_latency_p50_seconds,approval_latency_p95_seconds,timeout_rate,timed_out,break_glass_count
```

A `null` percentile, rate or `lead_time_source` is an empty cell; rates are plain decimals
(`0.125`), never percent strings or scientific notation. The PDF (`format=PDF`) is a plain table
of the same rows (no charts) titled *Compliance Report - Deployment Metrics (DORA)*.

#### GET /admin/compliance/signing-certificate — Response 200

```json
{ "algorithm": "SHA256withRSA", "public_key_pem": "-----BEGIN PUBLIC KEY-----\n…\n-----END PUBLIC KEY-----\n" }
```

An auditor verifies a downloaded export offline with the public key: `openssl dgst -sha256 -verify key.pem -signature sig.bin report.pdf`.

### Personalized Dashboard (`/dashboard`) *(any authenticated user)* — AF-498

Self-scoped aggregations for the current user's personalized home. Every endpoint is bound to the
caller's own data (`isAuthenticated()`); no admin role is required.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/dashboard/summary` | Headline counts (pending approvals as reviewer, open queries by status, open anomalies, open suggestions, **open API requests, pending API approvals** — AF-500, **open deployments, pending deployment approvals** — #926) + short recent lists (incl. `recent_api_requests` / `recent_pending_api_approvals` and `recent_deployments` / `recent_pending_deployment_approvals`) |
| `GET` | `/dashboard/my-query-trends?from&to` | Day-bucketed status- and risk-level trend series over the caller's own queries (defaults to `now-30d … now`) |
| `GET` | `/dashboard/my-api-request-trends?from&to` | Day-bucketed status- and risk-level trend series over the caller's own governed API requests (AF-500; defaults to `now-30d … now`) |
| `GET` | `/dashboard/suggestions` | The caller's OPEN AI optimization-suggestion backlog (derived from their analyses' `optimizations[]`) |
| `POST` | `/dashboard/suggestions/{id}/dismiss` | Dismiss a suggestion (`id` = `{aiAnalysisId}:{index}`); `204`, or `404 DASHBOARD_SUGGESTION_NOT_FOUND` for an unknown/unowned id |
| `GET` | `/dashboard/digest-subscription` | The caller's weekly-digest opt-in state (`{ enabled, last_sent_at }`) |
| `PUT` | `/dashboard/digest-subscription` | Enable/disable the weekly email digest (`{ enabled: bool }`) |
| `GET` | `/dashboard/summary/export?week&format` | Digitally-signed PDF/CSV of the week's summary; sets `X-AccessFlow-Signature` / `-Signature-Algorithm` / `-Content-SHA256`, audited `DASHBOARD_SUMMARY_EXPORTED` |

`format` is `PDF` or `CSV`; `week` is any date in the target ISO week (defaults to the current week).
Both export formats carry the two deployment metrics (#926) alongside the existing four —
`open_deployments` and `pending_deployment_approvals` rows in the CSV `metrics` section, and two
extra lines under "Headline metrics" in the PDF. The scheduled email digest is unchanged.

#### GET /dashboard/summary — deployment governance fields (#926)

Four fields join the existing envelope. They are always present and always **self-scoped**: the
recent list is the caller's own deployment requests, never the organization-wide feed a
`DEPLOYMENT_REVIEW` holder could otherwise list, and for an organization that runs no governed
pipelines every count is `0` and every list empty.

```json
{
  "open_deployments_count": 2,
  "pending_deployment_approvals_count": 1,
  "recent_deployments": [
    {
      "id": "uuid",
      "pipeline_id": "uuid",
      "pipeline_name": "Checkout",
      "environment_id": "uuid",
      "environment_name": "prod",
      "version": "1.4.2",
      "status": "EXECUTED",
      "ai_risk_level": "LOW",
      "ai_risk_score": 12,
      "outcome": "SUCCEEDED",
      "created_at": "2026-06-20T14:00:00Z"
    }
  ],
  "recent_pending_deployment_approvals": [
    {
      "deployment_request_id": "uuid",
      "pipeline_id": "uuid",
      "pipeline_name": "Checkout",
      "environment_id": "uuid",
      "environment_name": "prod",
      "submitted_by_user_id": "uuid",
      "version": "1.4.3",
      "ai_risk_level": "HIGH",
      "ai_risk_score": 88,
      "current_stage": 1,
      "created_at": "2026-06-20T15:00:00Z"
    }
  ]
}
```

`open_deployments_count` sums the caller's requests in the three non-terminal statuses
(`PENDING_AI`, `PENDING_REVIEW`, `APPROVED`) — the same definition `open_queries_count` and
`open_api_requests_count` use. `outcome` is `null` until CI reports back. The endpoint's
authorization is unchanged: it is `isAuthenticated()`, and the organization's
`governs_deployments` flag never affects the response — the SPA decides whether to *render* the
deployment widgets, the server always computes them.

The current user's **own** anomalies (self-scoped, distinct from the admin `/admin/anomalies` surface):

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/anomalies/mine?status&page&size` | The caller's own behavioural anomalies (optionally filtered by status) |
| `POST` | `/anomalies/mine/{id}/acknowledge` | Acknowledge one of the caller's own OPEN anomalies (`404` if not owned, `409` if not OPEN) |
| `POST` | `/anomalies/mine/{id}/dismiss` | Dismiss one of the caller's own anomalies (`404` if not owned, `409` if already dismissed) |

### Behavioural Anomaly Detection (UBA) — AF-383

User-behaviour-analytics anomalies flagged by the `ai` module's `BehaviorAnomalyDetectionJob` from
`audit_log` metadata (never query result data). The list / detail reads allow `hasAnyRole('AUDITOR','ADMIN')`;
the acknowledge / dismiss mutations are **ADMIN only**. See
[docs/05-backend.md → "Behavioural anomaly detection (UBA)"](05-backend.md#behavioural-anomaly-detection-uba-af-383).

| Method | Path | Auth | Description |
|--------|------|------|-------------|
| `GET` | `/admin/anomalies` | AUDITOR / ADMIN | List anomalies (paged, filterable) |
| `GET` | `/admin/anomalies/{id}` | AUDITOR / ADMIN | Get one anomaly |
| `POST` | `/admin/anomalies/{id}/acknowledge` | ADMIN | Mark an OPEN anomaly as ACKNOWLEDGED |
| `POST` | `/admin/anomalies/{id}/dismiss` | ADMIN | Mark an anomaly DISMISSED (false positive) |
| `GET` | `/anomalies/badge` | Any authenticated user | The caller's own open-anomaly badge for a datasource |

#### GET /admin/anomalies — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 100) |
| `status` | enum | Filter by `OPEN` / `ACKNOWLEDGED` / `DISMISSED` |
| `userId` | uuid | Filter by the flagged principal |
| `datasourceId` | uuid | Filter by the targeted datasource |
| `feature` | string | Filter by tracked feature (`query_count`, `active_hour`, `distinct_tables`, `query_types`, `new_tables`, `rows_returned`, `error_rate`) |
| `from` | ISO-8601 | Inclusive lower bound on `detected_at` |
| `to` | ISO-8601 | Exclusive upper bound on `detected_at` |

**Response 200:** A paged envelope (`content`, `page`, `size`, `total_elements`, `total_pages`). Each element:

```json
{
  "id": "uuid",
  "user_id": "uuid",
  "user_display_name": "Alice Analyst",
  "user_email": "alice@example.com",
  "datasource_id": "uuid",
  "datasource_name": "Production PostgreSQL",
  "feature": "query_count",
  "score": 4.7,
  "observed_value": 312.0,
  "baseline_mean": 48.0,
  "baseline_stddev": 11.2,
  "detail": { "window_count": 312, "baseline_samples": 30 },
  "ai_summary": "Alice ran 312 queries against Production PostgreSQL in the last hour, ~6.5× her typical hourly volume.",
  "status": "OPEN",
  "detected_at": "2026-06-20T03:14:00Z",
  "acknowledged_by": null,
  "acknowledged_at": null,
  "window_start": "2026-06-20T02:00:00Z",
  "window_end": "2026-06-20T03:00:00Z"
}
```

`ai_summary` is `null` when AI summaries are disabled (`accessflow.ai.anomaly.summary-enabled=false`) or the
summary call failed (the detector is fully fail-safe — a missing summary never blocks a detection).

#### GET /admin/anomalies/{id} — Response 200

Single anomaly object (same shape as a `content[]` element above). **Response 404:** `ANOMALY_NOT_FOUND`
when the anomaly is absent or belongs to a different organization.

#### POST /admin/anomalies/{id}/acknowledge — *(ADMIN only)*

Transitions an `OPEN` anomaly to `ACKNOWLEDGED`, stamping `acknowledged_by` / `acknowledged_at`. An
acknowledged anomaly no longer raises the `anomalyActive` routing signal or the badge count.

**Response 200:** the updated anomaly object.
**Response 404:** `ANOMALY_NOT_FOUND`.
**Response 409:** `ANOMALY_INVALID_STATE` — the anomaly is already `ACKNOWLEDGED` or `DISMISSED`.

#### POST /admin/anomalies/{id}/dismiss — *(ADMIN only)*

Transitions an anomaly to `DISMISSED` (false positive). Same response codes as `acknowledge`
(`200` / `404 ANOMALY_NOT_FOUND` / `409 ANOMALY_INVALID_STATE`).

#### GET /anomalies/badge — Response 200

Any authenticated user. Returns the caller's **own** open-anomaly summary for the supplied datasource —
powers the in-editor `AnomalyBadge`. No admin role required (a user only ever sees their own counts).

**Query parameters:** `datasourceId` (required, uuid).

```json
{ "openCount": 2, "maxScore": 4.7 }
```

`openCount` is `0` and `maxScore` `null` when the caller has no open anomaly on that datasource.

### AI Configurations (`/admin/ai-configs`) *(ADMIN only)*

Per-organization AI provider configurations. An org can have many; each datasource binds to one via `datasources.ai_config_id`. The `api_key` field is replaced with the literal `"********"` whenever a non-empty key is stored, and is omitted otherwise.

#### GET /admin/ai-configs

Returns all AI configurations for the caller's organization, sorted by name. `in_use_count` is the number of datasources of the caller's organization that currently reference each row, here and on every other response that carries it. A datasource of another organization is never counted — see `DELETE` below.

**Response 200:**
```json
[
  {
    "id": "uuid",
    "organization_id": "uuid",
    "name": "ClaudeProd",
    "provider": "ANTHROPIC",
    "model": "claude-sonnet-4-20250514",
    "endpoint": "https://api.anthropic.com/v1",
    "api_key": "********",
    "timeout_ms": 30000,
    "max_prompt_tokens": 8000,
    "max_completion_tokens": 2000,
    "system_prompt_template": null,
    "langfuse_prompt_name": null,
    "langfuse_prompt_label": null,
    "orchestration_enabled": false,
    "voting_strategy": "WEIGHTED_AVERAGE",
    "voting_weight": 1.0,
    "guardrail_patterns": [],
    "models": [],
    "fallback_priority": null,
    "in_use_count": 2,
    "created_at": "2026-05-06T10:00:00Z",
    "updated_at": "2026-05-06T10:00:00Z"
  }
]
```

`system_prompt_template` is the admin's custom analyzer prompt for this configuration, or `null` when the built-in default is used. `langfuse_prompt_name` / `langfuse_prompt_label` opt this configuration into Langfuse-managed prompts: when set **and** the org's Langfuse config has `prompt_management_enabled`, the analyzer fetches its system prompt from Langfuse by that name+label at render time (falling back to `system_prompt_template` / the built-in default on miss). Both are `null` when Langfuse prompts are not used; setting a name with no label defaults the label to `production`.

#### GET /admin/ai-configs/{id}

Returns a single configuration. **404** if the id does not belong to the caller's organization.

#### GET /admin/ai-configs/prompt-default

Returns the built-in analyzer system-prompt template, so the admin UI can pre-fill or reset a configuration's custom prompt. The template contains the `{{sql}}`, `{{schema_context}}`, `{{db_type}}` and `{{language}}` placeholders.

**Response 200:**
```json
{ "template": "You are a database security and performance expert ... SQL to analyze:\n{{sql}}\n..." }
```

#### POST /admin/ai-configs

Creates a new AI configuration.

**Request body:**
```json
{
  "name": "OpenAI prod",
  "provider": "OPENAI",
  "model": "gpt-4o",
  "api_key": "sk-...",
  "timeout_ms": 30000,
  "max_prompt_tokens": 8000,
  "max_completion_tokens": 2000,
  "system_prompt_template": "Custom analyzer rules ... {{sql}} ..."
}
```

Validation: `name` non-blank ≤ 255; `provider` ∈ {OPENAI, ANTHROPIC, OLLAMA, OPENAI_COMPATIBLE, HUGGING_FACE} — `VOYAGE` is an embeddings-only provider and returns **400** `AI_CONFIG_PROVIDER_INVALID` here (AF-918); `model` non-blank ≤ 100; `endpoint` ≤ 500 (**required** when `provider = OPENAI_COMPATIBLE`); `api_key` ≤ 4096 (optional for OLLAMA, OPENAI_COMPATIBLE, and HUGGING_FACE); `timeout_ms` ∈ [1000, 600000]; `max_prompt_tokens` and `max_completion_tokens` ∈ [100, 200000]; `system_prompt_template` ≤ 20000 and — when non-blank — **must contain the `{{sql}}` placeholder** (else **400** `AI_CONFIG_INVALID_PROMPT`). Omit it (or send blank) to use the built-in default; fetch the default via `GET /admin/ai-configs/prompt-default`. `langfuse_prompt_name` and `langfuse_prompt_label` ≤ 255 each (both optional).

**RAG fields (AF-336, all optional):** `rag_enabled` (boolean), `rag_store_type` (`PGVECTOR` | `QDRANT`), `rag_top_k` ∈ [1, 20], `rag_similarity_threshold` ∈ [0, 1], `rag_endpoint` ≤ 500, `rag_collection` ≤ 255, `rag_api_key` ≤ 4096, `embedding_provider` (`ai_provider`, **not** `ANTHROPIC`; `VOYAGE` is valid here and nowhere else), `embedding_model` ≤ 100, `embedding_endpoint` ≤ 500, `embedding_api_key` ≤ 4096, `embedding_dimensions` ∈ [0, 4096]. When `rag_enabled = true` the resulting row must have a `rag_store_type`, an `embedding_provider` (≠ `ANTHROPIC`) and an `embedding_model`; `QDRANT` additionally requires `rag_endpoint` + `rag_collection`. A violation returns **400** `RAG_CONFIG_INVALID`.

`embedding_dimensions` (AF-918) requests a vector length; omit it — or send `0`, which means "no override" on create and "clear the stored one" on update — to use the provider's default. Three rules, each a **400** `RAG_CONFIG_INVALID`:

- The provider must be able to honour a requested length at all. `OPENAI` / `OPENAI_COMPATIBLE` / `HUGGING_FACE` send it as OpenAI's `dimensions` parameter and `VOYAGE` as `output_dimension`; `OLLAMA` returns whatever its model natively emits and so rejects the field outright, because accepting it would let a row satisfy the width check below on paper and still fail at ingest.
- It must be a length the provider can emit. `VOYAGE` allows only **256 / 512 / 1024 / 2048**; the others accept any positive value up to 4096.
- On the `PGVECTOR` store it must match the deployment's `ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS`, which is frozen into the `vector(N)` column at the first migration. Both widths appear in the `detail`. A `VOYAGE` row is checked even when the field is blank, against Voyage's pinned 1024 default — so on a default (1536) deployment Voyage needs an external `QDRANT` store, or a database provisioned at one of Voyage's widths before its first migration. `rag_api_key` / `embedding_api_key` follow the same masking semantics as `api_key`; the keys are never returned (a stored key surfaces as `********`).

**Fallback pool field (AF-458, optional):** `fallback_priority` (integer 0–100) marks the configuration as an organization-wide fallback — when the configuration handling a request fails, fallbacks are retried once each in ascending priority order (lower = first). On **create**, `null`/absent (or any negative value) means "not a fallback". On **update**, `null`/absent leaves the stored value unchanged and `-1` clears it (values outside `-1..100` return **400**). The response carries `fallback_priority` (`null` when the configuration is not a fallback).

**Orchestration + guardrail fields (AF-450, all optional):** `orchestration_enabled` (boolean), `voting_strategy` (`WEIGHTED_AVERAGE` | `MAX_RISK` | `MAJORITY`), `voting_weight` (> 0, the primary model's weight), `guardrail_patterns` (array of ≤ 50 case-insensitive regex strings, each ≤ 500 chars), and `models` (≤ 20 orchestration members). Each member is `{ id?, provider, model, endpoint?, api_key?, weight, enabled }`: `provider` required, `model` ≤ 100 required, `endpoint` ≤ 500 (**required** for an `OPENAI_COMPATIBLE` member), `api_key` ≤ 4096 (same masking as the primary — `********` keeps a member's stored key), `weight` > 0. On update, `models` **replaces** the member set (members carrying a known `id` are updated in place, preserving a masked key; members without a matching `id` are inserted; existing members absent from the list are deleted). A guardrail pattern that is not a valid regex, a non-positive weight, a member missing its provider/model, a `VOYAGE` member (embeddings only — it cannot vote), or an `OPENAI_COMPATIBLE` member with no endpoint returns **400** `AI_CONFIG_ORCHESTRATION_INVALID`. When orchestration is enabled, the bound configuration runs the primary model plus the enabled members in parallel and aggregates per `voting_strategy`. Guardrail patterns are matched against the submitted SQL (analysis) and NL prompt (text-to-SQL) before any model call — a match returns **422** `AI_GUARDRAIL_BLOCKED` on the preview / text-to-SQL endpoints and records a sentinel `CRITICAL` analysis on the async submitted-query path.

`endpoint` is accepted for all providers (for back-compat), but honored at runtime only when `provider = OLLAMA`, `OPENAI_COMPATIBLE`, or `HUGGING_FACE`. The `OPENAI_COMPATIBLE` provider reuses the OpenAI client against the supplied base URL (vLLM, LM Studio, Together, Groq, OpenRouter, …) and may run keyless. `HUGGING_FACE` likewise reuses the OpenAI client and is keyless-capable; a blank `endpoint` defaults to the Hugging Face Inference Providers router (`https://router.huggingface.co/v1`), and a custom base URL targets a local / self-hosted TGI server or a Dedicated Inference Endpoint. For OpenAI and Anthropic, Spring AI's built-in default endpoints are used; any stored value is round-tripped through GET but has no effect on outbound calls.

**Response 201:** Created configuration (same shape as GET). `Location` header points at the new resource.
**Response 400:** Validation error; `provider = OPENAI_COMPATIBLE` with a blank `endpoint` (`error: AI_CONFIG_ENDPOINT_REQUIRED`); `provider = VOYAGE`, or a `VOYAGE` orchestration member, because Voyage has no chat API (`error: AI_CONFIG_PROVIDER_INVALID` / `AI_CONFIG_ORCHESTRATION_INVALID`); or a custom `system_prompt_template` missing the `{{sql}}` placeholder (`error: AI_CONFIG_INVALID_PROMPT`).
**Response 409:** Another configuration in this organization already uses that name (`error: AI_CONFIG_NAME_ALREADY_EXISTS`).

Writes an `AI_CONFIG_CREATED` audit row.

#### PUT /admin/ai-configs/{id}

Partial update. Any field omitted is left unchanged. Sending `"api_key": "********"` preserves the existing ciphertext; sending an empty string clears it; any other value is encrypted with `ENCRYPTION_KEY` (AES-256-GCM) before persistence. A stored key is reused only for the host it was saved for: an update that changes the scheme, host or port the key is sent to — a different `endpoint`, or a different `provider` while `endpoint` is empty — must carry `api_key` again. The same holds for `rag_api_key` with `rag_endpoint`, `embedding_api_key` with `embedding_endpoint` / `embedding_provider`, and each existing `models[]` entry's `api_key` with its `endpoint` / `provider`. `system_prompt_template` follows the same null/blank pattern: omitting it leaves the stored prompt unchanged, sending a blank string resets it to the built-in default, and any other value is persisted (and must contain `{{sql}}`). `langfuse_prompt_name` / `langfuse_prompt_label` follow the same pattern (omit = unchanged, blank = clear); clearing the name clears the label, and setting a name with a blank label defaults it to `production`.

A successful PUT triggers a runtime refresh of the cached `AiAnalyzerStrategy` delegate for that `ai_config` row — the next call uses the new provider / model / key / prompt without an application restart. An `AI_CONFIG_UPDATED` audit row is written when any of `name`, `provider`, `model`, the API key, or the system prompt changes; the `metadata` JSONB carries only the fields that actually changed (`prompt_changed: true` when the prompt was altered).

**Request body:** Same shape as POST, all fields optional.

**Response 200:** Updated configuration.
**Response 400:** Resulting `provider = OPENAI_COMPATIBLE` with a blank `endpoint` (`error: AI_CONFIG_ENDPOINT_REQUIRED`); a resulting `provider = VOYAGE`, or a `VOYAGE` orchestration member, because Voyage has no chat API (`error: AI_CONFIG_PROVIDER_INVALID` / `AI_CONFIG_ORCHESTRATION_INVALID`); inconsistent RAG settings, including an unusable `embedding_dimensions` (`error: RAG_CONFIG_INVALID`); or a custom `system_prompt_template` missing the `{{sql}}` placeholder (`error: AI_CONFIG_INVALID_PROMPT`).
**Response 404:** Configuration not found in this organization.
**Response 409:** Another configuration in this organization already uses the new name.
**Response 422:** A key's target host changed and the key was not sent again (`error: AI_CONFIG_SECRET_REQUIRED`, with `field` naming it: `api_key`, `rag_api_key`, `embedding_api_key` or `models[n].api_key`).

#### DELETE /admin/ai-configs/{id}

Deletes the configuration if no datasource of the caller's organization references it.

**Response 204:** Deleted (writes an `AI_CONFIG_DELETED` audit row).
**Response 404:** Not found.
**Response 409:** Configuration is still bound to one or more datasources of the caller's organization (`error: AI_CONFIG_IN_USE`). The body's `boundDatasources` field lists the references:
```json
{
  "error": "AI_CONFIG_IN_USE",
  "detail": "This AI configuration is bound to one or more datasources and cannot be deleted",
  "boundDatasources": [
    { "id": "ds-uuid", "name": "primary-db" }
  ]
}
```
Unbind first (switch the datasource to a different config or disable `ai_analysis_enabled`) before retrying.

Only datasources of the caller's organization count, in this check and in `in_use_count`. A datasource of another organization can carry the id only if it was saved before such a binding was refused (`422 ILLEGAL_AI_CONFIG_BINDING`). It is not counted, never appears in `boundDatasources`, and does not block the delete; the delete clears the id on it (`datasources.ai_config_id` is `ON DELETE SET NULL`). What that leaves the other datasource with is described in [05-backend.md → An AI configuration is used only by its own organization](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization).

#### POST /admin/ai-configs/{id}/test

Sends a synthetic prompt (`SELECT 1`, dialect = POSTGRESQL) through the named configuration and reports back.

**Response 200:**
```json
{ "status": "OK", "detail": "AI provider responded with risk_level=LOW" }
```
**Response 200 (failure):**
```json
{ "status": "ERROR", "detail": "<provider error message>" }
```

#### POST /admin/ai-configs/{id}/rag/test

Verifies the configuration's RAG embedding model and vector store are reachable: embeds a probe and runs a similarity search. For `PGVECTOR`, the detected embedding dimension is checked against the configured pgvector column dimension.

**Response 200:**
```json
{ "status": "OK", "detail": "Embedding model and vector store are reachable", "embedding_dimensions": 1536 }
```
**Response 200 (failure):** `{ "status": "ERROR", "detail": "<message>", "embedding_dimensions": null }`
**Response 400:** RAG is not enabled / fully configured, or the store is `PGVECTOR` and the in-app pgvector store is unavailable on this deployment (`error: RAG_CONFIG_INVALID`).
**Response 404:** Configuration not found in this organization.

#### GET /admin/ai-configs/rag/capabilities

Reports deployment-level RAG capabilities so the admin UI can warn when the in-app pgvector store is unavailable (the `vector` extension is not installed, or `ACCESSFLOW_RAG_PGVECTOR_ENABLED=false`) and steer admins toward an external Qdrant store. When unavailable, PGVECTOR ingestion / connection tests return `400 RAG_CONFIG_INVALID`.

**Response 200:**
```json
{ "pgvector_available": true }
```

### Help Agent Configuration (`/admin/help-agent`) *(ADMIN only)*

Per-organization settings for the in-app documentation help chat agent (AF-899) — a singleton row
per organization binding the agent to an `ai_config`. All four endpoints require `AI_MANAGE`
(`PERM_AI_MANAGE`); every other caller gets **403**.

The agent answers from AccessFlow's own bundled documentation corpus and has no data access. Enabling
it makes the corpus indexer (AF-902) embed the bundled documentation for the organization, and is what
lets the [Help Chat Endpoints](#help-chat-endpoints-af-905) actually *answer* — those endpoints are
reachable by every signed-in user either way, and it is asking a question that returns **409
`HELP_AGENT_DISABLED`** while the agent is off. The chat panel that drives them is AF-906.

It can be enabled **before** RAG is configured: with `retrieval_enabled = false` the agent answers
from a generated quick-reference orientation block instead of retrieved sections, so an install whose
AI provider cannot embed (Anthropic ships no embeddings API) is still supported, and nothing is
indexed.

#### GET /admin/help-agent

Reads the caller organization's help-agent configuration. An organization that has never saved one
gets the **defaults** (`enabled: false`, and no `id` — null fields are omitted from the response)
with **200** — never a 404 — so the admin UI renders a fresh form without a pre-flight create.

**Response 200:**
```json
{
  "id": "cfg-uuid", "organization_id": "org-uuid", "enabled": true,
  "ai_config_id": "ai-cfg-uuid", "retrieval_enabled": true,
  "top_k": 6, "similarity_threshold": 0.4, "max_history_turns": 8,
  "max_question_chars": 2000, "send_user_context": true, "retention_days": 90,
  "per_user_requests_per_minute": 6,
  "indexed_corpus_version": "c0ac599ef7fc", "indexed_at": "2026-09-07T09:49:29Z",
  "created_at": "2026-09-07T09:00:00Z", "updated_at": "2026-09-07T09:49:29Z"
}
```
`indexed_corpus_version` / `indexed_at` / `index_error` are read-only ingestion state written by the
indexer; they are ignored on write.

#### PUT /admin/help-agent

Creates the row on first write, updates it afterwards. Every field is optional; `null` leaves the
stored value unchanged (partial update).

**Request body:**
```json
{
  "enabled": true, "ai_config_id": "ai-cfg-uuid", "clear_ai_config": false,
  "retrieval_enabled": true,
  "top_k": 6, "similarity_threshold": 0.4, "max_history_turns": 8,
  "max_question_chars": 2000, "send_user_context": true, "retention_days": 90,
  "per_user_requests_per_minute": 6
}
```

To **clear** the binding, send `clear_ai_config: true` — since `null` means "unchanged", it is the
only way to unbind, and it wins over an `ai_config_id` sent in the same body. Omitting it (or sending
`false`) leaves the binding alone.

Validation (always): `top_k` ∈ [1, 20]; `similarity_threshold` ∈ [0, 1]; `max_history_turns` ∈
[1, 50]; `max_question_chars` ∈ [100, 10000]; `retention_days` ∈ [1, 3650];
`per_user_requests_per_minute` ∈ [1, 120]. A value out of range in the **body** is rejected by Bean
Validation → **400** `VALIDATION_ERROR` with the usual per-field `fields` map; the service re-checks
the same bounds against the merged row (so a stored value the request did not carry is caught too)
and reports those as **400** `HELP_AGENT_CONFIG_INVALID`.

Validation when `enabled = true` — the configuration must be one that can actually answer:

| Condition | Failure |
|---|---|
| `ai_config_id` is null | **400** `HELP_AGENT_CONFIG_INVALID` |
| `ai_config_id` is not an AI config of the caller's organization | **404** `AI_CONFIG_NOT_FOUND` |
| `retrieval_enabled` and the bound config has RAG off / no store type | **400** `HELP_AGENT_CONFIG_INVALID` |
| `retrieval_enabled` and the bound config has no embedding provider | **400** `HELP_AGENT_CONFIG_INVALID` |
| `retrieval_enabled` and the embedding provider is `ANTHROPIC` (no embeddings API) | **400** `HELP_AGENT_CONFIG_INVALID` |
| `retrieval_enabled`, store is `PGVECTOR`, and pgvector is off via `ACCESSFLOW_RAG_PGVECTOR_ENABLED=false` (the `vector_store` migration was skipped) | **400** `HELP_AGENT_CONFIG_INVALID` |
| `retrieval_enabled`, store is `PGVECTOR`, and the `vector` extension is not installed | **400** `HELP_AGENT_CONFIG_INVALID` |
| `retrieval_enabled`, store is `PGVECTOR`, and the embedding model's dimension ≠ `ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS` | **400** `HELP_AGENT_CONFIG_INVALID` |
| `retrieval_enabled`, store is `PGVECTOR`, and the dimension probe itself fails (provider down, bad embedding key) | **400** `HELP_AGENT_CONFIG_INVALID` |
| The bundled documentation corpus could not be loaded from the classpath (missing, empty, checksum mismatch, or a bundle format newer than this build reads) | **400** `HELP_CORPUS_MISSING` |

The three pgvector states are reported as distinct localized `detail` messages, so an admin is told
which one to fix rather than a generic "unavailable".

`HELP_CORPUS_MISSING` is deliberately its own code rather than another `HELP_AGENT_CONFIG_INVALID`:
nothing an admin can change on the form fixes a corpus the build did not ship. Loading the corpus is
fail-soft at startup — an install that never enables the help agent is not refused a boot over a
resource it will never read — so the enable path is where that failure has to surface.

**Response 200:** The saved configuration. Writes a `HELP_AGENT_CONFIG_UPDATED` audit row.
**Response 400:** A body value out of range (`error: VALIDATION_ERROR`), or a configuration that
cannot answer (`error: HELP_AGENT_CONFIG_INVALID`).
**Response 404:** `ai_config_id` not found in this organization (`error: AI_CONFIG_NOT_FOUND`).

> Deleting the bound `ai_config` sets `ai_config_id` to `NULL` (`ON DELETE SET NULL`) and disables
> help chat — it never blocks the delete, so `AI_CONFIG_IN_USE` is not raised for a help binding.

#### POST /admin/help-agent/test

Verifies that the bound configuration can actually retrieve: embeds a probe with the bound config's
embedding model and runs a similarity search against its vector store. For `PGVECTOR` the detected
dimension is checked against the configured column dimension. Always returns **200**; the outcome is
in the body.

It short-circuits without calling the provider when there is nothing to test: no saved row, no bound
`ai_config` (or one that has since been deleted), or a bound configuration that fails the same checks
`PUT` applies — all `ERROR`. `retrieval_enabled = false` also short-circuits but reports **`OK`**: that
is the supported retrieval-off mode rather than a fault, there is nothing to reach, and nothing else on
the page is wrong.

**Response 200:** `{ "status": "OK", "detail": "Embedding model and vector store are reachable", "embedding_dimensions": 1536 }`
**Response 200 (failure):** `{ "status": "ERROR", "detail": "<message>", "embedding_dimensions": null }`

#### POST /admin/help-agent/reindex

Requests a re-ingestion of the bundled documentation corpus for this organization.

The pass runs asynchronously on a virtual thread, under a cluster-wide lock, and is **forced** — it
ignores the "this organization already holds this corpus version" check that the automatic passes
apply, since an admin pressing re-index has a reason that check cannot see (a store truncated out of
band, a suspected partial pass). It is a no-op for an organization that has never saved a
configuration.

The outcome — never the progress — lands on the configuration row's read-only
`indexed_corpus_version` / `indexed_at` / `index_error` fields, written once when the pass ends and
readable through `GET /admin/help-agent`. There is no progress signal to poll for.

The indexing lock is per organization, so a re-index never waits on another tenant. Pressing it twice
in quick succession is the one case that contends: the second request is accepted and then **dropped
rather than queued**, since the pass already running is doing the same work.

**Response 202:** Accepted, no body. The response says the request was accepted, never that indexing
succeeded or even started — embedding the corpus takes minutes on a CPU-only backend.

### RAG Knowledge Base (`/admin/ai-configs/{id}/knowledge-documents`) *(ADMIN only)*

Manages the knowledge documents attached to a RAG-enabled AI configuration (AF-336). On ingestion a document is chunked, embedded with the config's embedding model, and upserted into the configured vector store.

#### GET /admin/ai-configs/{id}/knowledge-documents

Lists the documents for the configuration (raw `content` excluded).

**Response 200:**
```json
[
  { "id": "doc-uuid", "ai_config_id": "cfg-uuid", "title": "Data policy", "char_count": 412,
    "chunk_count": 2, "status": "INDEXED", "error_message": null,
    "created_at": "2026-06-05T10:00:00Z", "updated_at": "2026-06-05T10:00:00Z" }
]
```
**Response 404:** Configuration not found in this organization.

#### POST /admin/ai-configs/{id}/knowledge-documents

Adds a document. Synchronous: the request chunks → embeds → stores before returning.

**Request body:** `{ "title": "Data policy", "content": "Never expose customer PII columns ..." }`
Validation: `title` non-blank ≤ 255; `content` non-blank ≤ 100,000 (and ≤ `ACCESSFLOW_RAG_MAX_DOCUMENT_CHARS`).

**Response 201:** Created document (incl. `chunk_count`). Writes a `KNOWLEDGE_DOCUMENT_CREATED` audit row.
**Response 400:** Validation error, or RAG not enabled on the config (`error: RAG_CONFIG_INVALID`).
**Response 404:** Configuration not found.
**Response 502:** Embedding provider or vector store unreachable (`error: RAG_INGEST_FAILED`).

#### DELETE /admin/ai-configs/{id}/knowledge-documents/{documentId}

Removes the document and its stored chunks.

**Response 204:** Deleted (writes a `KNOWLEDGE_DOCUMENT_DELETED` audit row).
**Response 404:** Configuration or document not found (`error: KNOWLEDGE_DOCUMENT_NOT_FOUND`).

### AI Analysis Statistics (`/admin/ai-analyses`) *(ADMIN only)*

Aggregate stats over the AI analysis history, used by the **/admin/ai-analyses** dashboard.

#### GET /admin/ai-analyses/stats

Returns four series, all scoped to the caller's organization (joined through `query_requests` → `datasources.organization_id`):

- `risk_score_over_time` — daily buckets (UTC days). `success_avg_risk_score` is the average over rows with `failed=false` only; `total_count` and `success_count` include failures. Sorted by `date` ASC.
- `top_issue_categories` — `LOWER(TRIM(category))` grouped from the `issues` JSONB array, top 10 by count.
- `top_submitters` — top 10 users by analyzed-query count, with email and display name.
- `per_model_stats` (AF-450) — per-model cost / latency from `ai_analysis_model_result`, grouped by `(provider, model)`: `analysis_count`, summed `total_prompt_tokens` / `total_completion_tokens`, `avg_latency_ms`, and `avg_risk_score` (averaged over non-failed members only). Written for every analysis, so single-model orgs see one row per model too.

**Query parameters:**
| Name | Type | Required | Default |
|---|---|---|---|
| `from` | ISO-8601 timestamp | no | `now() - 30d` |
| `to` | ISO-8601 timestamp | no | `now()` |
| `datasourceId` | UUID | no | unfiltered |

**Response 200:**
```json
{
  "risk_score_over_time": [
    { "date": "2026-05-10", "success_avg_risk_score": 47.5, "total_count": 4, "success_count": 3 }
  ],
  "top_issue_categories": [
    { "category": "performance", "count": 12 }
  ],
  "top_submitters": [
    { "user_id": "uuid", "email": "alice@x", "display_name": "Alice", "count": 9 }
  ],
  "per_model_stats": [
    { "provider": "ANTHROPIC", "model": "claude-sonnet-4", "analysis_count": 6,
      "total_prompt_tokens": 1200, "total_completion_tokens": 400,
      "avg_latency_ms": 850.0, "avg_risk_score": 62.5 }
  ]
}
```

**Errors:**
| Code | Status | Cause |
|---|---|---|
| `BAD_AI_ANALYSIS_STATS_QUERY` | 400 | `from` is after `to` |

### Localization Config (`/admin/localization-config`) *(ADMIN only)*

Per-organization language settings: the user-facing allow-list, the default language for new accounts, and the language the AI analyzer responds in. Every code is BCP-47 (`en`, `es`, `de`, `fr`, `zh-CN`, `ru`, `hy`, `ko`).

#### GET /admin/localization-config

Returns the current configuration. When the org has never set one explicitly, returns a transient default with English as the sole available, default, and AI-review language.

**Response 200:**
```json
{
  "organization_id": "uuid",
  "available_languages": ["en", "es", "fr"],
  "default_language": "en",
  "ai_review_language": "es"
}
```

#### PUT /admin/localization-config

Atomic upsert. Validation:
- `available_languages` must be non-empty and every entry must be a supported BCP-47 code.
- `default_language` must be a supported code **and** a member of `available_languages`.
- `ai_review_language` must be a supported code (independent of the user-facing allow-list).

**Request:**
```json
{
  "available_languages": ["en", "es", "fr"],
  "default_language": "en",
  "ai_review_language": "es"
}
```

**Errors:**
| Code | Status | Cause |
|---|---|---|
| `UNSUPPORTED_LANGUAGE` | 400 | An entry is not a recognised BCP-47 code |
| `ILLEGAL_LOCALIZATION_CONFIG` | 400 | Empty allow-list or `default_language` not in `available_languages` |

### Me Localization (`/me/localization`)

Available to any authenticated user. Returns the org allow-list plus the caller's current preferred language; lets the user change their preference.

#### GET /me/localization

**Response 200:**
```json
{
  "available_languages": ["en", "es"],
  "default_language": "en",
  "current_language": "en"
}
```

`current_language` is the user's `preferred_language` when set, otherwise the org's `default_language`.

#### PUT /me/localization

**Request:**
```json
{ "language": "es" }
```

**Response 200** has the same shape as GET. Errors:
| Code | Status | Cause |
|---|---|---|
| `UNSUPPORTED_LANGUAGE` | 400 | Not a recognised BCP-47 code |
| `LANGUAGE_NOT_IN_ALLOWED_LIST` | 400 | Code is not in the org's `available_languages` |

### Me Preferences (`/me/preferences`)

A small JSON document of UI preferences that follows the user across browsers (#1503). Available to
any authenticated user, and only for their own document: the user is the caller, there is no user id
in the path or the body, and there is no admin endpoint. Writes are not audited.

The document is a flat map from key to JSON value. The server checks keys and sizes, and never
interprets a value. No other endpoint reads the document. Never store a credential, a token, SQL
text or result data in it.

| Rule | Value |
|---|---|
| Key format | `^[a-z][a-z0-9_]{0,31}(\.[a-z][a-zA-Z0-9_]{0,31}){1,2}$` — two or three segments, e.g. `ui.theme`, `lists.audit_log` |
| Namespace (first segment) | `ui`, `nav`, `dashboard`, `onboarding`, `editor`, `lists`, `search`, `datasources` |
| Refused key | `ui.language` — the language belongs to [`/me/localization`](#me-localization-melocalization) |
| Size of one value | at most 16 KiB |
| Size of the document | at most 64 keys and 64 KiB |

Sizes are the UTF-8 bytes of the serialized JSON, with numbers written out in full (`1e21` counts as
22 digits). The caps are fixed; there is no setting for them.

#### GET /me/preferences

**Response 200:**
```json
{
  "preferences": {
    "ui.theme": "dark",
    "dashboard.layout": { "hidden": ["trends"], "order": ["summary", "backlog"] }
  },
  "updated_at": "2026-12-29T12:00:00Z"
}
```

For a user who has never written a preference the response is `{ "preferences": {} }`, with no
`updated_at`. A `null` inside a value is kept and returned. Object members may come back in a
different order.

#### PUT /me/preferences

Replaces the whole document. An empty map resets the user to the defaults. An entry whose
value is `null` is ignored, whatever its key.

**Request:**
```json
{ "preferences": { "ui.theme": "dark" } }
```

**Response 200** has the same shape as GET.

#### PATCH /me/preferences

Changes only the keys that are named. Each value replaces the stored value of that key as a whole
(there is no deep merge), `null` removes the key, and every other key stays as it is. The last write
wins for each key: there is no version and no 409, and two concurrent requests that name different
keys both take effect.

**Request:**
```json
{ "preferences": { "ui.theme": "dark", "nav.sidebar": null } }
```

**Response 200** has the same shape as GET and holds the resulting document. The document caps apply
to that result. A request that only removes keys is never refused for its keys or for the size of the
document.

**Errors** for `PUT` and `PATCH`. A refused request changes nothing.

| Code | Status | Cause |
|---|---|---|
| `VALIDATION_ERROR` | 400 | `preferences` is missing, `null` or not an object, or the body is not readable JSON |
| `USER_PREFERENCE_INVALID` | 400 | A key, a value or the resulting document was refused; see `reason` |
| `USER_NOT_FOUND` | 404 | The caller's `users` row no longer exists. Deactivating an account does not delete the row |

`USER_PREFERENCE_INVALID` carries a `reason`, and the refused `key` when a single key is at fault
(cut to 100 characters):

| `reason` | Cause | `key` |
|---|---|---|
| `key_invalid` | The key does not match the format, or is `ui.language` | yes |
| `namespace_unknown` | The first segment is not a known namespace | yes |
| `value_invalid` | The value cannot be stored: it contains the character U+0000, an unpaired surrogate, or a number out of range | yes |
| `value_too_large` | The value is over 16 KiB | yes |
| `document_too_large` | The resulting document would be over 64 KiB or 64 keys | no |

### Me Saved Views (`/me/saved-views`)

Named views of a list — a filter set, a sort and the hidden columns — that a user can return to
(#1505). Available to any authenticated user, and only for their own views: the user is the caller,
there is no user id in the path or the body, and views cannot be shared. There is no admin endpoint.
Writes are not audited.

`state` is JSON that the frontend owns. The server checks that it is an object it can store and that
it is not too large, and never interprets it. A view is not an input to any list endpoint: the client
turns it into ordinary request parameters, and those endpoints authorize the request as they always
do. Never store a credential, a token, SQL text or result data in it.

| Method | Path | Result |
|---|---|---|
| `GET` | `/me/saved-views?list=<key>` | 200 — the caller's views of that list |
| `POST` | `/me/saved-views` | 201 — the created view |
| `PUT` | `/me/saved-views/{id}` | 200 — the replaced view |
| `DELETE` | `/me/saved-views/{id}` | 204 |

| Rule | Value |
|---|---|
| `list` | `queries` (the queries list), `audit_log` (the audit log) or `reviews_queries` (the query review queue) |
| `name` | 1–80 characters as sent, counted in UTF-16 units; surrounding whitespace is then removed; unique per user and list, ignoring case |
| `state` | a JSON object of at most 8 KiB, with objects and arrays nested at most 32 levels deep, the state itself included |
| Views | at most 20 per user and list |
| Default (`is_default`) | at most one per user and list: the view the client opens the list with. The server only stores the flag |

The size of `state` is the UTF-8 bytes of the serialized JSON, with numbers written out in full. The
caps are fixed; there is no setting for them.

#### GET /me/saved-views

`list` is required. The result is a plain array ordered by `name`, ignoring case. It is not paged,
because the number of views is capped.

**Response 200:**
```json
[
  {
    "id": "0b8e6f0e-6f0c-4c55-9f0e-3d1b1f6f2a10",
    "list": "queries",
    "name": "Failed this week",
    "is_default": false,
    "state": { "v": 1, "filters": { "status": "FAILED" }, "hidden_columns": ["risk"] },
    "created_at": "2026-12-30T12:00:00Z",
    "updated_at": "2026-12-30T12:00:00Z"
  }
]
```

A `null` inside `state` is kept and returned. Object members may come back in a different order.

#### POST /me/saved-views

**Request** — every field is required:
```json
{
  "list": "queries",
  "name": "Failed this week",
  "is_default": false,
  "state": { "v": 1, "filters": { "status": "FAILED" } }
}
```

**Response 201** is the created view, in the shape shown above. With `is_default: true` the view
becomes the default of its list, and the previous default stops being one.

#### PUT /me/saved-views/{id}

Replaces `name`, `state` and `is_default`; all three are required. `is_default` works as in `POST`,
and `false` on the current default leaves the list without one. A view stays on the list it was
created for: a `list` in the body is ignored.

**Response 200** is the stored view.

#### DELETE /me/saved-views/{id}

**Response 204.** Deleting the default leaves the list without one.

**Errors.** A refused request changes nothing.

| Code | Status | Cause |
|---|---|---|
| `VALIDATION_ERROR` | 400 | A required field is missing or `null`, `list` in the body or `name` is blank, `name` is over 80 characters, `state` is not an object, `{id}` is not a UUID, the `list` parameter of a `GET` is missing, or the body cannot be read |
| `SAVED_VIEW_INVALID` | 400 | The list, the name or the state was refused; see `reason` |
| `SAVED_VIEW_NOT_FOUND` | 404 | `PUT` / `DELETE`: the caller has no view with this id. A view of another user gets the same answer |
| `USER_NOT_FOUND` | 404 | `POST`: the caller's `users` row no longer exists |
| `SAVED_VIEW_NAME_CONFLICT` | 409 | The caller already has a view with this name on the list |
| `SAVED_VIEW_LIMIT_REACHED` | 409 | `POST`: the caller already has 20 views of the list. The body includes `limit` |

`SAVED_VIEW_INVALID` carries a `reason`:

| `reason` | Cause |
|---|---|
| `list_unknown` | `list` is not one of the known keys, or is empty in a `GET` |
| `name_invalid` | The name cannot be stored: it contains the character U+0000 or an unpaired surrogate |
| `state_invalid` | The state is nested more than 32 levels deep, or cannot be stored: it contains the character U+0000, an unpaired surrogate, or a number out of range |
| `state_too_large` | The state is over 8 KiB |

### Me Profile (`/me`, `/me/profile`, `/me/password`, `/me/totp/*`)

Self-service profile, password, and TOTP endpoints. Available to any authenticated user — no role check.

Out-of-office review delegation is also self-service and lives under the same prefix — see
[Review Delegation Endpoints](#review-delegation-endpoints-622) for `/me/review-delegations`.

#### GET /me

Returns the caller's profile.

**Response 200:**
```json
{
  "id": "uuid",
  "email": "alice@company.com",
  "display_name": "Alice",
  "role": "ANALYST",
  "auth_provider": "LOCAL",
  "totp_enabled": false,
  "preferred_language": "es"
}
```

#### PUT /me/profile

Updates the caller's display name. SAML and LOCAL users may both rename themselves here.

**Request:**
```json
{ "display_name": "Alice Smith" }
```

Validation: `display_name` is required and at most 255 characters.

**Response 200:** Same shape as `GET /me`.

#### POST /me/password

Changes the caller's password after verifying the current one. **LOCAL accounts only** — SAML users authenticate via their IdP and receive `PASSWORD_CHANGE_NOT_ALLOWED`. On success the server revokes **all** refresh tokens for the user (other sessions are signed out).

**Request:**
```json
{ "current_password": "OldPassword1!", "new_password": "NewPassword2!" }
```

Both fields are required; `new_password` must be 8–128 characters.

**Response 204:** No content.

**Errors:**
| Code | Status | Cause |
|---|---|---|
| `PASSWORD_INCORRECT` | 422 | `current_password` does not match the stored hash |
| `PASSWORD_CHANGE_NOT_ALLOWED` | 422 | Account is SAML-provisioned (no local password) |

#### POST /me/totp/enroll

Begins TOTP enrolment. Generates a new secret (overwrites any prior unconfirmed secret), stores it encrypted on the user row, and returns the otpauth URL plus a base64-PNG QR data URI so the SPA can show the scan widget without an extra round trip. `totp_enabled` is **not** flipped until `/me/totp/confirm` succeeds.

**Response 200:**
```json
{
  "secret": "JBSWY3DPEHPK3PXP",
  "otpauth_url": "otpauth://totp/AccessFlow:alice@company.com?secret=...&issuer=AccessFlow",
  "qr_data_uri": "data:image/png;base64,iVBOR..."
}
```

**Errors:**
| Code | Status | Cause |
|---|---|---|
| `TOTP_ALREADY_ENABLED` | 422 | 2FA is already enabled — disable it first to re-enrol |
| `PASSWORD_CHANGE_NOT_ALLOWED` | 422 | Account is SAML-provisioned (no local 2FA path) |

#### POST /me/totp/confirm

Confirms enrolment by verifying a 6-digit TOTP. On success the server flips `totp_enabled` to `true`, generates 10 single-use recovery codes, returns them once in plaintext, and stores them as bcrypt hashes in an encrypted JSON blob.

**Request:**
```json
{ "code": "123456" }
```

`code` must match `^\d{6}$`.

**Response 200:**
```json
{
  "backup_codes": ["1a2b-3c4d", "5e6f-7g8h", "..."]
}
```

Backup codes are never returned again — the client must persist them now (download/copy to a password manager). At login time the user may present a backup code in place of the TOTP; each code is consumed on first successful use.

**Errors:**
| Code | Status | Cause |
|---|---|---|
| `TOTP_INVALID_CODE` | 422 | The 6-digit code did not verify against the stored secret |
| `TOTP_ALREADY_ENABLED` | 422 | 2FA is already enabled |
| `TOTP_NOT_ENABLED` | 422 | No enrolment in progress — call `/me/totp/enroll` first |

#### POST /me/totp/disable

Disables 2FA after confirming the caller's password. Clears `totp_secret_encrypted`, `totp_enabled`, and `totp_backup_codes_encrypted`, then revokes all refresh tokens.

**Request:**
```json
{ "current_password": "OldPassword1!" }
```

**Response 204:** No content.

**Errors:**
| Code | Status | Cause |
|---|---|---|
| `TOTP_NOT_ENABLED` | 422 | 2FA is not currently enabled |
| `PASSWORD_INCORRECT` | 422 | `current_password` does not match the stored hash |
| `PASSWORD_CHANGE_NOT_ALLOWED` | 422 | Account is SAML-provisioned |

### API Keys (`/me/api-keys`)

User-managed API keys for the AccessFlow MCP server and other programmatic clients. Keys inherit
the owning user's role and datasource permissions exactly. The plaintext key is shown **once** on
creation — `key_hash` (SHA-256) and `key_prefix` are persisted; the raw key cannot be recovered
later. See `docs/13-mcp.md` for end-to-end usage. Every request a key authenticates is rate-limited
per identity (#873, *Rate limits* under General) — a personal key gets the deployment defaults; a
service account's key its own `rate_limit_*` when set.

#### GET /me/api-keys

Lists the calling user's API keys (newest first). The raw key is never included. `bootstrap_declared` (#871) marks the key the bootstrap reconciler declared for a service account — the one key an admin cannot revoke or rotate here. `application_name` (#938) is the calling application the key identifies; absent when it names none.

**Response 200:**
```json
[
  {
    "id": "uuid",
    "name": "claude-mcp",
    "key_prefix": "af_kQ7abcde",
    "bootstrap_declared": false,
    "application_name": "reporting-service",
    "created_at": "2026-05-10T12:34:56Z",
    "last_used_at": "2026-05-12T08:11:02Z",
    "expires_at": null,
    "revoked_at": null
  }
]
```

#### POST /me/api-keys

Creates a new API key. The plaintext `raw_key` is the only chance to capture the secret.

**Request Body:**
```json
{
  "name": "claude-mcp",
  "expires_at": null,
  "application_name": "reporting-service"
}
```

| Field | Constraints |
|-------|-------------|
| `name` | `@NotBlank`, `@Size(min=1, max=100)` — UNIQUE per user |
| `expires_at` | Optional ISO-8601 timestamp; null for non-expiring |
| `application_name` | Optional, `@Size(max=100)` (#938). The calling application this key identifies; stored stripped, blank = none. Recorded on every request the key authenticates as the trusted `API_KEY` source (see *Calling application* under the query submission endpoint). Set here only — there is no update path |

**Response 201:**
```json
{
  "api_key": {
    "id": "uuid",
    "name": "claude-mcp",
    "key_prefix": "af_kQ7abcde",
    "bootstrap_declared": false,
    "created_at": "2026-05-10T12:34:56Z",
    "last_used_at": null,
    "expires_at": null,
    "revoked_at": null
  },
  "raw_key": "af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX"
}
```

**Errors:**
| Code | Status | Cause |
|------|--------|-------|
| `VALIDATION_ERROR` | 400 | Missing or oversize `name`, or oversize `application_name` |
| `API_KEY_DUPLICATE_NAME` | 409 | Caller already has an API key with this name |

#### DELETE /me/api-keys/{id}

Revokes the API key. Idempotent — revoking an already-revoked key returns 204.

**Response 204:** No content.

**Errors:**
| Code | Status | Cause |
|------|--------|-------|
| `API_KEY_NOT_FOUND` | 404 | Unknown id, or the key is owned by another user |
| `API_KEY_BOOTSTRAP_DECLARED` | 409 | The key is a service account's bootstrap-declared key (#871): the next changed reconcile would reactivate it, so the revoke is refused — rotate the secret in the bootstrap source and restart |

#### Using an API key

Either header authenticates any AccessFlow REST endpoint and the MCP `/mcp/**` paths:

```
X-API-Key: af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX
Authorization: ApiKey af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX
```

The filter populates a security context identical to the JWT path — downstream code (controllers,
MCP tools) sees the same `JwtClaims` principal.

An API-key request may add `X-AccessFlow-On-Behalf-Of` (#874) to name the human it acts for:

```
X-API-Key: af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX
X-AccessFlow-On-Behalf-Of: alice@example.com        # or her user uuid
```

The value is resolved by the same filter that rate-limits API-key traffic and parked in a request attribute — never on the security principal — so nothing on the authorization path can read it and the permission set stays the key owner's. Requirements, error codes and the surfaces that refuse it are in [General](#general); the grants it is checked against are managed under [`/admin/service-accounts/{id}/delegated-principals`](#service-accounts-adminservice-accounts-service_account_manage-871) and [`/me/service-account-delegations`](#me-service-account-delegations-874).

### GET /admin/saml-config

Returns the current SAML configuration for the caller's organization. The `signing_cert_pem` field is replaced with `"********"` whenever a certificate is stored, and is omitted otherwise.

**Response 200:**
```json
{
  "id": "uuid",
  "organization_id": "uuid",
  "idp_metadata_url": "https://idp.example.com/metadata",
  "idp_entity_id": "idp",
  "sp_entity_id": "sp",
  "acs_url": "https://app.example.com/saml/acs",
  "slo_url": null,
  "signing_cert_pem": "********",
  "attr_email": "email",
  "attr_display_name": "displayName",
  "attr_role": "role",
  "default_role": "ANALYST",
  "active": false,
  "created_at": "2026-05-06T10:00:00Z",
  "updated_at": "2026-05-06T10:00:00Z"
}
```

### PUT /admin/saml-config

Partial update. Any omitted field is left unchanged. Sending `"signing_cert_pem": "********"` preserves the existing ciphertext; sending an empty string clears it; any other value is encrypted with `ENCRYPTION_KEY` before persistence.

**Request body:**
```json
{
  "idp_metadata_url": "https://idp.example.com/metadata",
  "idp_entity_id": "idp",
  "sp_entity_id": "sp",
  "acs_url": "https://app.example.com/saml/acs",
  "slo_url": "https://app.example.com/saml/slo",
  "signing_cert_pem": "-----BEGIN CERTIFICATE-----\n...\n-----END CERTIFICATE-----",
  "attr_email": "email",
  "attr_display_name": "displayName",
  "attr_role": "role",
  "default_role": "ANALYST",
  "active": true
}
```

Validation: free-text fields ≤ 1024 chars (idp/sp/acs/slo URLs and entity IDs), attribute names ≤ 255 chars. `signing_cert_pem` must be a PEM-encoded X.509 certificate (`-----BEGIN CERTIFICATE-----…-----END CERTIFICATE-----`), the mask sentinel `"********"` (preserves the existing ciphertext), or an empty string (clears the cert) — anything else is rejected with `400 VALIDATION_ERROR`. `idp_metadata_url` must be an `http` or `https` URL with a host (an empty string clears it); a `file:` or `classpath:` location, or a bare path, is rejected with `422 SAML_CONFIG_INVALID`.

**Response 200:** Updated configuration (same shape as GET, `signing_cert_pem` replaced with `"********"` if set).
**Response 400:** Validation error.
**Response 422:** `SAML_CONFIG_INVALID` — `idp_metadata_url` is not an `http(s)` URL with a host.

### SCIM Configuration (`/admin/scim-config`, `/admin/scim/tokens`) *(ADMIN only)* (#621)

Per-organization SCIM 2.0 provisioning settings (singleton row) plus the long-lived bearer tokens
identity providers use against the [SCIM provisioning endpoints](#scim-20-provisioning-endpoints-621).
Gated by `SSO_CONFIGURE`.

#### GET /admin/scim-config

Returns the org's configuration, or an all-default view (disabled, default mappings) when none exists.

**Response 200:**
```json
{
  "id": "uuid",
  "organization_id": "uuid",
  "enabled": false,
  "attr_email": "userName",
  "attr_display_name": "displayName",
  "default_role": "ANALYST",
  "created_at": "2026-08-13T10:00:00Z",
  "updated_at": "2026-08-13T10:00:00Z"
}
```

`attr_email` is the SCIM attribute the user's email is read from (`userName` or `emails.primary`);
`attr_display_name` is the SCIM attribute the display name is read from (`displayName`,
`name.formatted`, or `userName`). `default_role` is the system role assigned to SCIM-provisioned
users (mirrors `saml_config.default_role` / `oauth2_config.default_role`).

#### PUT /admin/scim-config

Partial update / upsert. Any omitted field is left unchanged.

**Request body:** `{ "enabled": true, "attr_email": "userName", "attr_display_name": "displayName", "default_role": "ANALYST" }`

Validation: `attr_email` ∈ {`userName`, `emails.primary`}; `attr_display_name` ∈ {`displayName`,
`name.formatted`, `userName`}; `default_role` a system-role enum name.

**Response 200:** Updated configuration (same shape as GET). Emits a `SCIM_CONFIG_UPDATED` audit row.
**Response 400:** Validation error.

#### GET /admin/scim/tokens

Lists the org's SCIM bearer tokens, newest first. Only the `token_prefix` is ever returned — the
raw token is not recoverable after creation.

**Response 200:**
```json
[
  {
    "id": "uuid",
    "name": "okta-prod",
    "token_prefix": "af_scim_AbCd",
    "created_at": "2026-08-13T10:00:00Z",
    "last_used_at": "2026-08-13T11:30:00Z",
    "revoked_at": null
  }
]
```

#### POST /admin/scim/tokens

Creates a named bearer token. The response is the **only** time the raw token is returned; only a
SHA-256 hash is persisted.

**Request body:** `{ "name": "okta-prod" }` — 1–100 chars, unique per organization.

**Response 201:**
```json
{
  "token": { "id": "uuid", "name": "okta-prod", "token_prefix": "af_scim_AbCd", "created_at": "…", "last_used_at": null, "revoked_at": null },
  "raw_token": "af_scim_AbCd…"
}
```

**Response 409:** A token with this name already exists. `error: SCIM_TOKEN_NAME_CONFLICT`.

Emits a `SCIM_TOKEN_CREATED` audit row.

#### DELETE /admin/scim/tokens/{id}

Revokes the token (idempotent; revoked tokens fail SCIM authentication immediately).

**Response 204.** **Response 404:** unknown token id (`error: SCIM_TOKEN_NOT_FOUND`). Emits a
`SCIM_TOKEN_REVOKED` audit row.

### Langfuse Configuration (`/admin/langfuse-config`) *(ADMIN only)*

Per-organization Langfuse integration settings (singleton row). Drives analyzer **tracing** and **prompt management** — see [docs/05-backend.md → "Langfuse integration"](05-backend.md#langfuse-integration).

#### GET /admin/langfuse-config

Returns the org's configuration, or an all-default view (disabled, no credentials) when none exists. The secret key is never returned in clear text.

**Response 200:**
```json
{
  "id": "uuid",
  "organization_id": "uuid",
  "enabled": true,
  "host": "https://cloud.langfuse.com",
  "public_key": "pk-lf-...",
  "secret_key": "********",
  "tracing_enabled": true,
  "prompt_management_enabled": false,
  "created_at": "2026-06-04T10:00:00Z",
  "updated_at": "2026-06-04T10:00:00Z"
}
```

`secret_key` is `"********"` when a secret is stored, `null` otherwise.

#### PUT /admin/langfuse-config

Partial update / upsert. Any omitted field is left unchanged. `secret_key` follows the mask pattern: `"********"` preserves the existing ciphertext, an empty string clears it, any other value is encrypted with `ENCRYPTION_KEY` (AES-256-GCM) before persistence. `host` blank falls back to `ACCESSFLOW_LANGFUSE_DEFAULT_HOST`.

**Request body:** `{ "enabled": true, "host": "https://cloud.langfuse.com", "public_key": "pk-lf-...", "secret_key": "sk-lf-...", "tracing_enabled": true, "prompt_management_enabled": true }`

Validation: `host` ≤ 500; `public_key` ≤ 255; `secret_key` ≤ 512.

**Response 200:** Updated configuration (same shape as GET, `secret_key` masked). Emits an `LANGFUSE_CONFIG_UPDATED` audit row.

#### POST /admin/langfuse-config/test

Verifies the org's **saved** credentials by calling an authenticated Langfuse endpoint. Always returns **200**; the outcome is in the body.

**Response 200:** `{ "status": "OK" | "ERROR", "message": "Successfully connected to Langfuse" }`

### GET /auth/oauth2/providers

Public — returns the list of OAuth2 providers an admin has enabled for this deployment. The login page calls this on mount to decide which "Continue with …" buttons to render. No secrets, no authentication required.

**Response 200:**
```json
[
  { "provider": "GOOGLE", "display_name": "Google" },
  { "provider": "GITHUB", "display_name": "GitHub" },
  { "provider": "OIDC", "display_name": "Keycloak" }
]
```

### GET /auth/oauth2/authorize/{provider}

Handled by Spring Security's `OAuth2AuthorizationRequestRedirectFilter`. The browser is redirected to the provider's authorization endpoint with the configured `client_id`, scopes, and redirect URI. `{provider}` is one of `google`, `github`, `microsoft`, `gitlab` (lowercase).

**Response 302:** Redirect to the provider's authorization endpoint.

### GET /auth/oauth2/callback/{provider}

Provider redirect target. Spring Security exchanges the authorization code for tokens, then invokes the success / failure handler. On success the user is redirected to `${ACCESSFLOW_OAUTH2_FRONTEND_CALLBACK_URL}?code=<one-time-exchange-code>`; on failure to the same URL with `?error=<code>`.

Possible error codes:

| Code | Cause |
|---|---|
| `OAUTH2_LOGIN_FAILED` | Generic Spring Security OAuth2 failure (state mismatch, token error, etc.) |
| `OAUTH2_EMAIL_MISSING` | Provider returned no email claim |
| `OAUTH2_EMAIL_UNVERIFIED` | Provider says the email is not verified |
| `OAUTH2_LOCAL_EMAIL_CONFLICT` | An existing AccessFlow account with the same email uses local password auth — admin must intervene |
| `OAUTH2_UNKNOWN_PROVIDER` | The `{provider}` segment did not match a known registration id |
| `OAUTH2_EMAIL_DOMAIN_NOT_ALLOWED` | The provider's email domain is not in the config's `allowed_email_domains` allowlist |
| `OAUTH2_ORG_NOT_ALLOWED` | The provider-side membership (GitHub orgs, GitLab/Microsoft groups) did not intersect the config's `allowed_organizations` allowlist |
| `ACCOUNT_DISABLED` | The matched user is inactive |
| `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` | The matched user is a service account (#869) — API-key-only; no exchange code is issued |

### POST /auth/oauth2/exchange

Trade the one-time `code` emitted by the success handler for an access token + refresh cookie. Codes are single-use and short-lived (default 60s in Redis). Public — no JWT required.

**Request:**
```json
{ "code": "rAnD0m-BaSe64-UrL" }
```

**Response 200:** identical shape to `POST /auth/login` (access token, token type, expires-in, user summary). Sets the same `refresh_token` HttpOnly cookie.

**Errors:**

| Code | Status | Cause |
|---|---|---|
| `VALIDATION_ERROR` | 400 | `code` is missing or empty |
| `UNAUTHORIZED` | 401 | Code is invalid, expired, or already consumed |
| `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` | 401 | The code's user is a service account (#869) — no session is ever minted for one |

### GET /auth/saml/init/{registrationId}

Handled by Spring Security's SAML2 `Saml2WebSsoAuthenticationRequestFilter`. Builds a signed `AuthnRequest` using the SP keypair (env-var override or auto-generated and persisted in `saml_config`), then 302s the browser to the IdP's SSO endpoint. `{registrationId}` is `default` — AccessFlow exposes a single registration per deployment.

**Response 302:** Redirect to the configured IdP SSO endpoint with the `SAMLRequest` parameter set.

The button on `LoginPage` calls this endpoint via a full-document navigation (`window.location.assign`) because the redirect chain crosses to the IdP and back; it cannot be performed as a fetch.

### GET /auth/saml/metadata/{registrationId}

Returns the AccessFlow SP metadata XML for the named registration. The metadata embeds the SP signing certificate (so the IdP can verify AccessFlow-signed requests), the ACS URL, the SP entity ID, and the configured `NameID` formats. Public — no JWT required. Typically consumed by the IdP at trust-bootstrap time.

**Response 200:** `application/samlmetadata+xml` document.

### POST /auth/saml/acs

Assertion Consumer Service. The IdP POSTs the signed `SAMLResponse` (form-encoded, `SAMLResponse` and optional `RelayState` parameters) to this endpoint. Spring Security validates the signature against the IdP cert stored in `saml_config.signing_cert_pem`, then invokes the success / failure handler.

On success the handler extracts the email / display name / role attributes per `saml_config.attr_*` mappings, JIT-provisions the AccessFlow user with `auth_provider=SAML`, mints a one-time exchange code, and 302s the browser to `${ACCESSFLOW_SAML_FRONTEND_CALLBACK_URL}?code=<one-time-exchange-code>`. On failure the browser is redirected to the same URL with `?error=<code>`.

Possible error codes:

| Code | Cause |
|---|---|
| `SAML_LOGIN_FAILED` | Generic Spring Security SAML2 failure that did not map to a more specific code |
| `SAML_SIGNATURE_INVALID` | The IdP-signed assertion did not validate against the configured IdP certificate |
| `SAML_ASSERTION_INVALID` | Malformed XML, wrong destination/issuer, missing subject, or replay window violated |
| `SAML_EMAIL_MISSING` | The assertion did not include the configured `attr_email` attribute |
| `SAML_LOCAL_EMAIL_CONFLICT` | An existing AccessFlow account with the same email uses local password auth — admin must intervene |
| `SAML_NOT_CONFIGURED` | No active SAML registration exists for this deployment |
| `SAML_UNEXPECTED_AUTH` | Spring Security did not pass back a `Saml2Authentication` (should not happen in practice) |
| `ACCOUNT_DISABLED` | The matched user is inactive |
| `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` | The matched user is a service account (#869) — API-key-only; no exchange code is issued |

Tokens never appear in the redirect URL — only the one-time `code`, which the frontend trades via `POST /auth/saml/exchange` for the standard JWT envelope.

### POST /auth/saml/exchange

Trade the one-time `code` emitted by the SAML success handler for an access token + refresh cookie. Codes are single-use and short-lived (default 60s in Redis, configurable via `ACCESSFLOW_SAML_EXCHANGE_CODE_TTL`). The Redis key namespace (`saml:exchange:`) is distinct from the OAuth2 store so codes cannot be cross-replayed. Public — no JWT required.

**Request:**
```json
{ "code": "rAnD0m-BaSe64-UrL" }
```

**Response 200:** identical shape to `POST /auth/login`. The returned `user.auth_provider` is `SAML`. Sets the same `refresh_token` HttpOnly cookie.

**Errors:**

| Code | Status | Cause |
|---|---|---|
| `VALIDATION_ERROR` | 400 | `code` is missing or empty |
| `UNAUTHORIZED` | 401 | Code is invalid, expired, or already consumed |
| `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` | 401 | The code's user is a service account (#869) — no session is ever minted for one |

### GET /admin/oauth2-config

Returns one entry per supported OAuth2 provider (always seven rows: `GOOGLE`, `GITHUB`, `MICROSOFT`, `GITLAB`, `OIDC`, `GITHUB_ENTERPRISE`, `GITLAB_ENTERPRISE`). Rows the admin has not yet configured are returned with `id: null`, `client_id: null`, and `active: false` so the UI can render an empty form. The `client_secret` field is `"********"` when a secret is stored, `null` otherwise. The `display_name`, URL, and attribute-name fields are populated only for `OIDC` rows (they are persisted only for the generic OIDC provider; the four built-in cloud providers ignore them and supply their templates from `OAuth2ProviderTemplate`). The `base_url` field is populated only for `GITHUB_ENTERPRISE` and `GITLAB_ENTERPRISE` rows.

**Response 200:**
```json
[
  {
    "id": "uuid-or-null",
    "organization_id": "uuid",
    "provider": "GOOGLE",
    "client_id": "1234.apps.googleusercontent.com",
    "client_secret": "********",
    "scopes_override": null,
    "tenant_id": null,
    "display_name": null,
    "authorization_uri": null,
    "token_uri": null,
    "user_info_uri": null,
    "jwk_set_uri": null,
    "issuer_uri": null,
    "user_name_attribute": null,
    "email_attribute": null,
    "email_verified_attribute": null,
    "display_name_attribute": null,
    "groups_attribute": null,
    "base_url": null,
    "allowed_organizations": [],
    "allowed_email_domains": ["example.com"],
    "default_role": "ANALYST",
    "active": true,
    "created_at": "2026-05-06T10:00:00Z",
    "updated_at": "2026-05-06T10:00:00Z"
  }
]
```

### GET /admin/oauth2-config/{provider}

Single-provider variant of the list. `{provider}` is one of `GOOGLE`, `GITHUB`, `MICROSOFT`, `GITLAB`, `OIDC`, `GITHUB_ENTERPRISE`, `GITLAB_ENTERPRISE`.

### PUT /admin/oauth2-config/{provider}

Upsert. Sending `"client_secret": "********"` preserves the existing ciphertext; sending an empty string clears it (and forces `active=false`); any other value is encrypted with `ENCRYPTION_KEY` before persistence.

**Request body:**
```json
{
  "client_id": "1234.apps.googleusercontent.com",
  "client_secret": "the-new-secret-or-********",
  "scopes_override": "openid email profile",
  "tenant_id": null,
  "display_name": null,
  "authorization_uri": null,
  "token_uri": null,
  "user_info_uri": null,
  "jwk_set_uri": null,
  "issuer_uri": null,
  "user_name_attribute": null,
  "email_attribute": null,
  "email_verified_attribute": null,
  "display_name_attribute": null,
  "groups_attribute": null,
  "base_url": null,
  "allowed_organizations": ["bablsoft"],
  "allowed_email_domains": ["example.com"],
  "default_role": "ANALYST",
  "active": true
}
```

For an `OIDC` row, `display_name`, `authorization_uri`, `token_uri`, `user_info_uri`, `jwk_set_uri`, and `issuer_uri` are required to activate; attribute-name fields are optional and fall back to the standard OIDC claim names (`sub`, `email`, `email_verified`, `name`). `groups_attribute` is the claim used by `OAuth2MembershipResolver` when an OIDC `allowed_organizations` list is configured.

For a `GITHUB_ENTERPRISE` or `GITLAB_ENTERPRISE` row, `base_url` is required to activate and must be a `https://` origin with no path / query / fragment (e.g. `https://github.acme.corp`). AccessFlow appends the well-known sub-paths (`/login/oauth/authorize`, `/api/v3/*` for GitHub Enterprise; `/oauth/authorize`, `/oauth/userinfo`, `/oauth/discovery/keys` for self-managed GitLab) compiled into `OAuth2ProviderTemplate` — only the origin is operator-editable. `display_name` is an optional override for the login-page button label; when unset it falls back to "GitHub Enterprise" / "GitLab (self-managed)".

Validation: `client_id` ≤ 512 chars (required), `client_secret` ≤ 2048 chars, `scopes_override` ≤ 1024, `tenant_id` ≤ 255 (required when `provider=MICROSOFT` **and** `active=true`), `display_name` ≤ 255, URL fields ≤ 2048, attribute fields ≤ 255, `base_url` ≤ 2048, `allowed_organizations` / `allowed_email_domains` each ≤ 100 non-blank entries of ≤ 255 chars. Both allowlists are tri-state on update: omit / send `null` to leave them unchanged, send `[]` to clear, send a non-empty array to replace. URL fields must parse as valid http(s) URLs when persisted (server-side check); `base_url` must be `https://`.

**Response 200:** Updated configuration (same shape as GET, `client_secret` replaced with `"********"` if set).
**Response 400:** Validation error.
**Response 422:** `OAUTH2_CONFIG_INVALID` — activation attempted without a `client_id`, without a `client_secret`, without a `tenant_id` for Microsoft, for `provider=GITHUB` or `provider=GITHUB_ENTERPRISE` with a non-empty `allowed_organizations` while `scopes_override` does not contain `read:org`, for `provider=OIDC` without `display_name` / any of the five required URLs (or with a URL that is not a valid http(s) URL), or for `provider=GITHUB_ENTERPRISE` / `provider=GITLAB_ENTERPRISE` without `base_url`, with an `http://` base URL, or with a base URL that has a path / query / fragment.

### DELETE /admin/oauth2-config/{provider}

Removes the configuration row for a provider and evicts the cached `ClientRegistration` so subsequent authorize requests return 404. **Response 204.**

### GET /admin/setup-progress

Reports which onboarding steps the caller's organization has completed. The frontend's setup-completion widget polls this on every admin route until `complete` flips to `true`, then hides itself permanently. Requires the caller to be an `ADMIN`.

**Step semantics:**

- `datasources_configured`: at least one row exists in `datasources` for the caller's organization.
- `review_plans_configured`: at least one row exists in `review_plans` for the caller's organization.
- `ai_provider_configured`: at least one `ai_config` row for the organization is usable — its provider can drive a chat model, and either has a stored API key **or** may run keyless (`OLLAMA`, `OPENAI_COMPATIBLE`, `HUGGING_FACE`, all self-hosted endpoints). An embedding-only provider never counts (AF-918).
- `api_connectors_configured`: at least one row exists in `api_connectors` for the caller's organization, active or not. Always `false` when `governs_apis` is `false` — the step is not tracked at all.
- `deployment_pipelines_configured`: the same against `deployment_pipelines`, gated on `governs_deployments`.

`governs_apis` and `governs_deployments` echo `organizations.governs_apis` / `.governs_deployments` (AF-898) so the frontend builds the same step list rather than inferring it. The three database-governance steps are always tracked; each governed domain adds one more, so `total_steps` is `3 + (governs_apis ? 1 : 0) + (governs_deployments ? 1 : 0)` — between `3` and `5`. `complete` is `completed_steps == total_steps`.

The frontend additionally hides a governed domain's step from an admin who lacks the permission for its surface (`API_CONNECTOR_MANAGE`, `DEPLOYMENT_PIPELINE_MANAGE`) — a step that links to a 403 is worse than no step. That gate is client-side only; the payload is identical for every `SETUP_PROGRESS_VIEW` holder.

**Response 200:**
```json
{
  "datasources_configured": false,
  "review_plans_configured": true,
  "ai_provider_configured": false,
  "governs_apis": true,
  "api_connectors_configured": false,
  "governs_deployments": false,
  "deployment_pipelines_configured": false,
  "completed_steps": 1,
  "total_steps": 4,
  "complete": false
}
```

**Response 401:** Not authenticated.
**Response 403:** Caller is not an `ADMIN`.

### GET /admin/configuration-checkup

Runs every configuration check on demand and reports what is broken or risky (#1462, epic #1461).
Gated on `SETUP_PROGRESS_VIEW`; no new permission was minted. The organization comes from the JWT.

The call is read-only. It stores nothing, writes no audit row, sends no notification, and never opens
a connection to a governed database. The response carries codes and arguments, never rendered text:
the frontend owns the wording.

**Response 200** (abridged to four of the checks and two of the areas):
```json
{
  "evaluated_at": "2026-12-29T09:14:00Z",
  "summary": { "critical": 2, "warning": 0, "info": 1 },
  "areas": [
    { "area": "DATASOURCES", "configured": true },
    { "area": "REVIEW_PLANS", "configured": true }
  ],
  "checks": [
    {
      "code": "ENCRYPTION_KEY_DEMO",
      "area": "SYSTEM",
      "severity": "CRITICAL",
      "status": "FAILED",
      "finding_count": 1,
      "findings": [{ "args": {} }]
    },
    {
      "code": "JWT_KEY_DEMO",
      "area": "SYSTEM",
      "severity": "CRITICAL",
      "status": "PASSED",
      "finding_count": 0,
      "findings": []
    },
    {
      "code": "REVIEW_STAGE_APPROVER_SHORTFALL",
      "area": "REVIEW_PLANS",
      "severity": "CRITICAL",
      "status": "FAILED",
      "finding_count": 1,
      "findings": [
        {
          "subject_id": "uuid",
          "subject_name": "Production changes",
          "args": { "stage": "2", "required": "2", "eligible": "1", "datasource_name": "orders-prod" }
        }
      ]
    },
    {
      "code": "UPDATE_AVAILABLE",
      "area": "SYSTEM",
      "severity": "INFO",
      "status": "FAILED",
      "finding_count": 1,
      "findings": [
        {
          "args": {
            "current_version": "2.10.0",
            "latest_version": "2.11.0",
            "changelog_url": "https://accessflow.io/changelog/#v2-11-0"
          }
        }
      ]
    }
  ]
}
```

| Field | Meaning |
|-------|---------|
| `evaluated_at` | When this response was computed. The server does not cache the response, but two checks (`DATASOURCE_HIGH_ERROR_RATE`, `DATASOURCE_REPLICA_DOWN`) read the datasource health data, which is cached for 30 seconds by default. |
| `summary` | Number of findings per severity, over checks whose `status` is `FAILED`. Counts the uncapped totals. |
| `areas[]` | `{ "area", "configured" }` for each configuration area a check owner reports on, in the order of the `area` values below. `configured` means that at least one row exists, active or not; for `CONNECTORS`, that at least one connector that is not built in is installed on the node that answers. Every area except `SYSTEM` is reported. An absent area is *unknown*, not unconfigured: no check owner reports on it, or its owner failed. |
| `checks[]` | Every check exactly once, ordered by severity (`CRITICAL`, `WARNING`, `INFO`) and then by a fixed order within it. |
| `checks[].status` | `PASSED` (no finding), `FAILED` (at least one finding) or `ERROR` (the check could not be evaluated; see below). |
| `checks[].finding_count` | The true number of findings. `0` on an `ERROR` check means unknown. |
| `checks[].findings[]` | At most 25 findings. `subject_id` and `subject_name` name the affected object and are omitted for a finding about the installation or the organization as a whole. `args` is a map of strings, `{}` when there are none. |

`area` is one of `SYSTEM`, `DATASOURCES`, `CONNECTORS`, `REVIEW_PLANS`, `AI_CONFIGS`,
`NOTIFICATION_CHANNELS`, `AUDIT_SINKS`, `SAML`, `SCIM`.

| `code` | Severity | Fails when | `args` |
|--------|----------|------------|--------|
| `ENCRYPTION_KEY_DEMO` | `CRITICAL` | `ENCRYPTION_KEY` is the demo key published in the root `docker-compose.yml` | — |
| `JWT_KEY_DEMO` | `CRITICAL` | `JWT_PRIVATE_KEY` is the demo key published there | — |
| `DATASOURCE_FOREIGN_REVIEW_PLAN` | `CRITICAL` | An active datasource is still bound to a review plan of another organization, which an earlier release allowed: no reviewer is accepted, so a query that needs approval waits until it times out or is cancelled. The finding names the datasource, never the plan or its organization | — |
| `REVIEW_PLAN_NO_APPROVER_RULES` | `CRITICAL` | A review plan in use names no approver, so nobody can approve its queries | — |
| `REVIEW_STAGE_APPROVER_SHORTFALL` | `CRITICAL` | A stage of a review plan in use has fewer eligible approvers than `min_approvals_required`, so a request held to the plan's own approval count cannot pass it | `stage`, `required`, `eligible`, `datasource_name` (optional, see below) |
| `DATASOURCE_ENGINE_UNAVAILABLE` | `CRITICAL` | An active datasource needs a driver or engine plugin that is neither installed nor downloadable: offline mode is on, the driver cache cannot be written, or the connector is no longer in the catalog. A connector that would be downloaded on first use passes, and a datasource whose queries run on an uploaded driver is not checked. The area is `CONNECTORS` | `connector` (its display name, or its id when the catalog no longer has it) |
| `SAML_ACTIVE_WITHOUT_CERTIFICATE` | `CRITICAL` | SAML is active and no IdP signing certificate is stored, so SAML sign-in is unavailable | — |
| `SAML_IDP_CERTIFICATE_EXPIRED` | `CRITICAL` | SAML is active and the IdP signing certificate has expired or cannot be read | `expires_at` (omitted when it cannot be read) |
| `SAML_SP_CERTIFICATE_EXPIRED` | `CRITICAL` | The same for the certificate AccessFlow signs its SAML requests with | `expires_at` (omitted when it cannot be read) |
| `DATASOURCE_NO_REVIEW_PLAN` | `WARNING` | An active datasource has no review plan: only a `REVIEW_OVERRIDE` holder can decide its queries | — |
| `REVIEW_STAGE_SELF_APPROVAL_GAP` | `WARNING` | A stage has exactly as many eligible approvers as it requires, so a request that one of them submits cannot collect enough | `stage`, `required`, `eligible`, `datasource_name` (optional, see below) |
| `REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY` | `WARNING` | A stage has enough eligible approvers, but all of them are service accounts | `stage`, `required`, `eligible`, `datasource_name` (optional, see below) |
| `DATASOURCE_HIGH_ERROR_RATE` | `WARNING` | An active datasource had at least 10 query requests in the last 24 hours, in any status, and at least half of them are `FAILED` | `queries`, `errors` |
| `DATASOURCE_REPLICA_DOWN` | `WARNING` | The node that answers has taken a read replica of an active datasource out of rotation. One finding per replica | `replica` (host and port where the JDBC URL has them, as in `GET /admin/datasource-health`; never a password) |
| `NOTIFICATION_NO_ACTIVE_CHANNEL` | `WARNING` | No notification channel is active and no system SMTP is configured, so nothing is delivered to email or chat. In-app and browser push notifications are not affected | — |
| `NOTIFICATION_DELIVERY_FAILING` | `WARNING` | An active channel gave up on at least one delivery in the last 24 hours. Webhook, PagerDuty, ServiceNow and Jira channels only: no other type records it | `failures` |
| `AUDIT_SINK_FAILING` | `WARNING` | An enabled audit sink has failed at least 3 times in a row | `consecutive_failures` |
| `SAML_IDP_CERTIFICATE_EXPIRING` | `WARNING` | SAML is active and the IdP signing certificate expires within 30 days | `expires_at` |
| `SAML_SP_CERTIFICATE_EXPIRING` | `WARNING` | The same for the certificate AccessFlow signs its SAML requests with | `expires_at` |
| `SCIM_ENABLED_WITHOUT_TOKEN` | `WARNING` | SCIM is enabled and every token is revoked, or there is none, so the IdP cannot authenticate | — |
| `AI_CONFIG_UNUSABLE` | `WARNING` | An AI configuration cannot run an analysis: its provider needs an API key and none is stored, or the provider has no chat model | — |
| `AI_ANALYSIS_FAILING` | `WARNING` | At least 5 AI query analyses ran in the last 24 hours and at least half of them failed | `analyses`, `failures` |
| `UPDATE_AVAILABLE` | `INFO` | [`GET /system/update-status`](#get-systemupdate-status) answers `update_available: true` | `current_version`, `latest_version`, `changelog_url` (omitted when the release manifest has none) |

The subject of a `DATASOURCE_*` finding is the datasource, that of a `REVIEW_*` finding the plan. A
`NOTIFICATION_DELIVERY_FAILING`, `AUDIT_SINK_FAILING` or `AI_CONFIG_UNUSABLE` finding names the channel,
sink or configuration; the other notification, SAML, SCIM and AI findings have no subject. `expires_at`
is an ISO-8601 instant. `DATASOURCE_ENGINE_UNAVAILABLE`, `DATASOURCE_HIGH_ERROR_RATE` and
`DATASOURCE_REPLICA_DOWN` cover only the datasources the caller's [network zone](07-security.md#network-zones-1423)
reaches, so for a caller bound by a zone they can be `PASSED` although another datasource has the
problem. How each check decides, and what it cannot see:
[docs/05-backend.md → Module checks](05-backend.md#module-checks-1464).

A plan is *in use* when it requires human approval and at least one active datasource is bound to it.
`datasource_name` is present only when the problem exists inside that datasource's assigned reviewers
and not for the plan as a whole. One stage can appear under both warnings, and one plan can have
several findings under the same check (one per stage and datasource), so `subject_id` does not identify
a finding. A routing policy can set another approval count for a single query; the checks use the
plan's. Who counts as eligible:
[docs/05-backend.md → Review coverage](05-backend.md#review-coverage-1463).

`UPDATE_AVAILABLE` reads the cached update status and never waits for it. It is therefore also `PASSED`
whenever that status is not a clear yes: the update check is switched off, has not finished yet or
failed, the build metadata is missing, or the running build is a pre-release. Like any other read of
that status, the call may start its background refresh.

One failing check owner never fails the response. Its checks are reported as `ERROR` with no findings,
its areas are left out, the reason goes to the server log, and every other check still reports.

**Response 401:** Not authenticated. **Response 403:** Caller lacks `SETUP_PROGRESS_VIEW`.

### GET /admin/governance-domains

Returns the governance domains the **caller's own** organization has opted into (#926), and the
self-service surfaces it offers. Scoped from
the JWT — there is no id in the path, so it can never read another tenant. Gated on
`SETUP_PROGRESS_VIEW`, the permission that already exposes the two `governs_*` flags through
`GET /admin/setup-progress`; no new permission was minted.

**Response 200:**
```json
{
  "governs_apis": true,
  "governs_deployments": false,
  "offers_access_requests": true,
  "offers_erasure_requests": true
}
```

`offers_access_requests` / `offers_erasure_requests` are the self-service surface flags (default
`true`) — whether the SPA offers the **Request access** and **Request erasure** entries.

**Response 401:** Not authenticated. **Response 403:** Caller lacks `SETUP_PROGRESS_VIEW`.

### PUT /admin/governance-domains

Replaces the caller's own organization's governance-domain and self-service flags — the in-app way back for an admin who
declined a domain in the first-run wizard, which before #926 needed a platform admin on
`PUT /platform/organizations/{id}`. The two `governs_*` booleans are required and always replaced.
The two `offers_*` booleans are optional: an omitted (or `null`) one leaves the stored value
unchanged, so a client that predates them cannot reset them. Internally this reuses
`UpdateOrganizationCommand` with every name/quota field left null, so this path can only ever move
these four flags.

Turning a domain off is a **visibility** change: it stops the SPA offering that domain's sidebar
sub-sections, review-hub tabs and dashboard widgets. It revokes no permission, unregisters no
route, and changes no endpoint's authorization — `apigov` and `deploygov` stay fully usable, and a
deep link into either keeps working. Turning a self-service surface off is the same kind of
change: the SPA stops offering **Request access** / **Request erasure** — a reviewer queue comes
back into the navigation while it holds pending work — while access and erasure requests stay fully
usable through the API and every deep link. Both paths that change these flags, this one and
`PUT /platform/organizations/{id}`, record the four resulting values in the `ORGANIZATION_UPDATED`
audit metadata.

**Request:**
```json
{
  "governs_apis": true,
  "governs_deployments": true,
  "offers_access_requests": false,
  "offers_erasure_requests": true
}
```

Validation: `governs_apis` and `governs_deployments` are required (`400` when either is missing);
`offers_access_requests` and `offers_erasure_requests` are optional.

Audited as `ORGANIZATION_UPDATED` against the caller's own organization, with the four resulting
values (`governs_apis`, `governs_deployments`, `offers_access_requests`, `offers_erasure_requests`) in
the metadata — the same action the platform-admin path records for the same column write, so
neither surface is a silent way to change what the organization sees. The `GET` is not audited.

**Response 200:** the persisted flags (same shape as `GET`).
**Response 400:** Validation error. **Response 401:** Not authenticated.
**Response 403:** Caller lacks `SETUP_PROGRESS_VIEW`.

### GET /admin/governance-presets

Lists the three quick-start governance presets (#1433) — `SMALL_TEAM`, `REGULATED` and `DEV_ONLY` —
and, for every object a preset consists of, whether applying it to the **caller's own** organization
would create the object or skip it. Read-only: it writes nothing, not even an audit row. The
organization comes from the JWT. To create the objects, call
[`POST /admin/governance-presets/{key}/apply`](#post-admingovernance-presetskeyapply). Presets are not
the review plan templates of `GET /review-plans/templates`, which only pre-fill one plan.

The caller needs **all three** of `REVIEW_PLAN_MANAGE`, `ROUTING_POLICY_MANAGE` and
`SQL_REVIEW_MANAGE`; missing any one of them is a 403.

**Response 200** (one preset, shortened):
```json
{
  "has_datasources": true,
  "presets": [
    {
      "key": "SMALL_TEAM",
      "items": [
        {
          "item_key": "plan",
          "kind": "REVIEW_PLAN",
          "name": "Quick start — small team",
          "status": "SKIPPED",
          "skip_reason": "NAME_EXISTS",
          "existing_id": "8b0f6a0e-4f0e-4a55-9f0b-3d1a3a0c2f11",
          "review_plan": {
            "requires_ai_review": true,
            "requires_human_approval": true,
            "min_approvals_required": 1,
            "approval_timeout_hours": 24,
            "auto_approve_reads": true,
            "approvers": [
              { "role": "REVIEWER", "stage": 1 },
              { "role": "ADMIN", "stage": 1 }
            ]
          }
        },
        {
          "item_key": "policy_auto_approve_reads",
          "kind": "ROUTING_POLICY",
          "name": "Quick start — auto-approve reads",
          "status": "WILL_CREATE",
          "routing_policy": {
            "action": "AUTO_APPROVE",
            "reason": "Read-only query that was not rated high or critical risk."
          }
        },
        {
          "item_key": "ruleset",
          "kind": "SQL_REVIEW_RULESET",
          "name": "Quick start — small team",
          "status": "WILL_CREATE",
          "sql_review_ruleset": {
            "rules": [
              { "rule_id": "select_star", "severity": "OFF" },
              { "rule_id": "order_by_without_limit", "severity": "OFF" }
            ]
          }
        }
      ]
    }
  ]
}
```

| Field | Meaning |
|---|---|
| `has_datasources` | The organization already has a datasource. The routing policies are organization-wide and the ruleset is the organization default, so the ones a preset creates affect existing datasources at once. A new review plan has no effect until a datasource is assigned to it |
| `items[]` | The review plan, then the routing policies in priority order, then the ruleset |
| `item_key` | Stable identifier: `plan`, `policy_reject_unfiltered_writes`, `policy_auto_approve_reads`, `policy_reject_critical_risk`, `ruleset`. Unique within a preset; the same policy can appear in two presets |
| `kind` | `REVIEW_PLAN`, `ROUTING_POLICY` or `SQL_REVIEW_RULESET` |
| `name` | The name the object gets. Fixed English text, not localized; the same goes for `routing_policy.reason` |
| `status` | `WILL_CREATE` or `SKIPPED` |
| `skip_reason` | Only when skipped. `NAME_EXISTS`: a review plan (ignoring case) or a routing policy (ignoring case and surrounding spaces) already has this name. `DEFAULT_RULESET_EXISTS`: the organization already has a ruleset that is not bound to an environment, enabled or not |
| `existing_id` | Only when skipped: the object that is in the way |
| `review_plan` / `routing_policy` / `sql_review_ruleset` | Exactly one is present, matching `kind`. It always describes what the **preset** would create, also on a skipped item; read the object behind `existing_id` for its own settings. `min_approvals_required` applies to each stage |

Fields without a value are left out of the response rather than sent as `null` — `skip_reason` and
`existing_id` on an item that will be created, or `escalation_after_hours` and
`nudge_interval_hours` on a plan that does not escalate. A routing policy's condition is not
returned; see [Governance presets](05-backend.md#governance-presets-1434-1435) for what each one matches. A
SQL review rule the ruleset does not list keeps its default severity.

**Response 401:** Not authenticated. **Response 403:** Caller lacks one of the three permissions.

### POST /admin/governance-presets/{key}/apply

Applies one preset to the **caller's own** organization: creates every object the preview above
reports as `WILL_CREATE` and skips the rest. `key` is `SMALL_TEAM`, `REGULATED` or `DEV_ONLY`, in
exactly that spelling. There is no request body. The server decides again what to create when the call
arrives, so a preview that has gone stale does no harm. The caller needs the same three permissions as
for the preview.

- **It only adds.** No existing review plan, routing policy, ruleset or datasource is changed, moved
  or deleted. Applying the same preset again is a 200 in which every item is `SKIPPED`, unless one of
  its objects was renamed or deleted in between.
- **Existing routing policies still win.** Policies run in ascending `priority` and the first match
  decides. New policies get the numbers after the organization's largest one, in the order the preset
  lists them, or start at 1 when there are none, so they run last. A skipped policy uses no number.
- **All or nothing.** Everything is created in one transaction. On an error nothing is created.
- **Existing datasources are affected at once**, and governance can get looser as well as stricter. The
  routing policies apply to every datasource and are decided before its review plan: after
  `SMALL_TEAM`, a read that was not rated high or critical risk is approved automatically even where
  the datasource's own plan asks for a reviewer, unless an existing policy or another guard decides
  first. The default ruleset applies to every datasource whose environment has no ruleset of its own.
- **The new plan is not assigned to any datasource.** It has no effect until an admin assigns it.

**Response 200:**
```json
{
  "key": "SMALL_TEAM",
  "items": [
    {
      "item_key": "plan",
      "kind": "REVIEW_PLAN",
      "name": "Quick start — small team",
      "status": "SKIPPED",
      "skip_reason": "NAME_EXISTS",
      "id": "8b0f6a0e-4f0e-4a55-9f0b-3d1a3a0c2f11"
    },
    {
      "item_key": "policy_reject_unfiltered_writes",
      "kind": "ROUTING_POLICY",
      "name": "Quick start — reject UPDATE / DELETE without WHERE",
      "status": "CREATED",
      "id": "5a7a1c52-7f0c-4b8e-9a55-0f6b8f1f8a02"
    },
    {
      "item_key": "policy_auto_approve_reads",
      "kind": "ROUTING_POLICY",
      "name": "Quick start — auto-approve reads",
      "status": "CREATED",
      "id": "f0e6b0f3-51a7-4f0e-8f55-6d8e2f0b7c13"
    },
    {
      "item_key": "ruleset",
      "kind": "SQL_REVIEW_RULESET",
      "name": "Quick start — small team",
      "status": "CREATED",
      "id": "c2d9e7a4-0b1d-4c3a-8e55-7a9f3e1c5d24"
    }
  ]
}
```

`items` has the same order, `item_key`, `kind`, `name` and `skip_reason` values as the preview.

| Field | Meaning |
|---|---|
| `status` | `CREATED` or `SKIPPED` |
| `skip_reason` | Only when skipped: `NAME_EXISTS` or `DEFAULT_RULESET_EXISTS` |
| `id` | The created object, or the existing object that caused the skip |

Each created object is audited like one created by hand — `REVIEW_PLAN_CREATED`,
`ROUTING_POLICY_CREATED` or `SQL_REVIEW_RULESET_CREATED` — with `source` = `governance_preset` and
`preset` = the key added to the metadata. Skipped items write no audit row.

**Response 401:** Not authenticated. **Response 403:** Caller lacks one of the three permissions.
**Response 404:** `GOVERNANCE_PRESET_NOT_FOUND` — there is no preset with this key.
**Response 409:** Another admin created a conflicting object while the preset was being applied:
`REVIEW_PLAN_NAME_ALREADY_EXISTS`, `ROUTING_POLICY_PRIORITY_CONFLICT` or
`SQL_REVIEW_RULESET_DEFAULT_CONFLICT`. Nothing was created; call again. `ROUTING_POLICY_PRIORITY_CONFLICT`
is also returned when a policy has to be created but an existing one already has the largest possible
priority number (2147483647). Renumber the policies with `PUT /admin/routing-policies/reorder` first.
Two calls that overlap are not always caught: when the review plan is the only object missing, both can
succeed and leave two plans with the same name.

### GET /admin/datasource-health

Per-datasource operational health for the caller's organization, powering the `/admin/datasource-health` dashboard. Read-only; requires the caller to be an `ADMIN`. Each row combines live HikariCP pool gauges with a trailing 24-hour aggregate over `query_requests` (counted by `created_at`).

The snapshot is cached ~30 s per `(organization_id, datasource_id)` (Spring cache abstraction, Caffeine-backed; TTL configurable via `ACCESSFLOW_PROXY_HEALTH_CACHE_TTL`), so the dashboard's 30 s auto-refresh does not re-run the aggregate on every poll. Pool gauges are `null` when no live pool is currently cached for the datasource (it has not been queried since the last restart or pool eviction — pools are created lazily). Latency percentiles are `null` when no executed query carried an execution duration in the window.

**Query parameters:** `page` (0-indexed, default `0`), `size` (default `50`, clamped to `100`), `sort` (the properties and default order of [`GET /datasources`](#get-datasources--query-parameters)).

**Response 200:**
```json
{
  "content": [
    {
      "datasource_id": "0c1f…",
      "datasource_name": "prod-analytics",
      "db_type": "POSTGRESQL",
      "active": true,
      "pool_active": 2,
      "pool_idle": 8,
      "pool_waiting": 0,
      "pool_total": 10,
      "pool_max": 20,
      "queries_last_24h": 142,
      "execution_ms_p50": 12.5,
      "execution_ms_p95": 88.0,
      "errors_last_24h": 3,
      "replicas": [
        { "endpoint_id": "9a2b…", "label": "replica-a.company.com:5432", "healthy": true, "pool_active": 1, "pool_total": 4 },
        { "endpoint_id": "b41c…", "label": "replica-b.company.com:5432", "healthy": false, "pool_active": null, "pool_total": null }
      ]
    }
  ],
  "page": 0,
  "size": 50,
  "total_elements": 1,
  "total_pages": 1
}
```

`replicas` (AF-457) carries per-endpoint read-replica health on the serving node: `label` is the redacted host:port of the endpoint's JDBC URL, `healthy` reflects the node's circuit-breaker state (an unhealthy endpoint is being skipped by the read load-balancer until its cooldown elapses), and the pool gauges are `null` when the endpoint's pool has not been created on that node yet. Empty for datasources without replicas.

**Response 401:** Not authenticated.
**Response 403:** Caller is not an `ADMIN`.

### GET /system/update-status

Whether a newer **stable** AccessFlow release exists than the one this install is running. Read-only; **any authenticated user** may call it — being behind the latest release is an operational fact, not a secret, and the sidebar version chip renders for every signed-in user. Not scoped to an organization: the answer is install-level.

The backend resolves it lazily. The first call after startup returns `status: "UNKNOWN"` and kicks off a background fetch (on a virtual thread, never on the request path) of the JSON manifest at `ACCESSFLOW_UPDATES_URL` (default `https://accessflow.io/version.json`). Later calls serve the cached snapshot until it is older than `ACCESSFLOW_UPDATES_TTL` (default `PT24H`), then refresh in the background again. The outbound call is a single unauthenticated `GET` for a static file — no install identifier, no telemetry, no request body. Any failure (unreachable host, non-2xx, unparseable or oversized body) yields `UNKNOWN` for one TTL; the endpoint never errors because of the network. With `ACCESSFLOW_UPDATES_ENABLED=false` it answers `UNKNOWN` without making any request at all.

`update_available` is `true` only when both versions parse as semver, the running build is a stable release (a `-SNAPSHOT` or `-beta.N` build never nags), the published version is stable, and the published version is strictly newer by numeric component comparison (`2.10.0` > `2.9.0`, never a string compare).

**Response 200:**
```json
{
  "current_version": "2.4.0",
  "latest_version": "2.5.0",
  "update_available": true,
  "changelog_url": "https://accessflow.io/changelog/#v2-5-0",
  "checked_at": "2026-09-20T08:00:00Z",
  "status": "UPDATE_AVAILABLE"
}
```

`status` is one of `UNKNOWN` (no successful check yet, the check is disabled, the build metadata is missing, or the last check failed), `UP_TO_DATE`, or `UPDATE_AVAILABLE`. Null fields are **omitted** (the API serializes with `non_null` inclusion): `latest_version` and `changelog_url` are present only after a successful check; `checked_at` is the time of the last attempt (success or failure) and absent before the first one; `current_version` is absent only when `META-INF/build-info.properties` is missing (a non-packaged dev run).

**Response 401:** Not authenticated.

---

### Network Zones (`/admin/network-zones`, `/network-zone/me`) (#1423)

Classify each request by the client's network and limit which datasource environments it may
reach. The client IP is the TCP peer, or — when the peer is a trusted proxy — the right-most
`X-Forwarded-For` hop that is not itself a trusted proxy; a hop's port (`1.2.3.4:5678`,
`[2001:db8::1]:443`) and IPv6 zone id (`fe80::1%eth0`) are dropped. A trusted proxy is never
itself the client: when it sends no `X-Forwarded-For`, when every hop is a trusted proxy, or when
the hop is not an IP address, the client is unknown and nothing is reachable (not even the
unmatched environments). The longest matching zone
CIDR wins. Settings are off by default. A change applies on the replica that saved it once the
write commits, and on every other replica once its 30-second cache of the compiled settings
expires. The peer and the header are read as the connection delivered them, ahead of Tomcat's
`RemoteIpValve`, so `server.forward-headers-strategy` keeps handling `X-Forwarded-Proto` /
`-Host` for URLs built from the request without ever choosing the zone. When the backend cannot
read the socket peer (a server other than Tomcat with forwarded headers applied), every
zone-restricted request is denied (see `docs/09-deployment.md`).

#### GET /admin/network-zones *(`NETWORK_ZONE_MANAGE`)*

**Response 200:** the stored settings, or the defaults when never saved (`updated_at` and
`version` absent).
```json
{
  "enabled": true,
  "restrict_admins": true,
  "trusted_proxies": ["10.0.0.5"],
  "zones": [
    { "name": "dev",  "cidrs": ["172.20.0.0/16"], "environments": ["DEVELOPMENT", "TEST"] },
    { "name": "prod", "cidrs": ["172.30.0.0/16"], "environments": ["PRODUCTION"] }
  ],
  "unmatched_environments": [],
  "updated_at": "2026-12-16T09:00:00Z",
  "version": 3,
  "warnings": []
}
```

`warnings` lists accepted settings that deserve the admin's attention (#1539), each
`{ "code", "value" }`; today the only code is `TRUSTED_PROXY_BROAD` — a trusted-proxy entry (the
`value`) wider than IPv4 `/8` or IPv6 `/32`, which lets any host in it choose a client address.
The client localises the text from `code`. Always present (empty when there is nothing to warn
about).

#### PUT /admin/network-zones *(`NETWORK_ZONE_MANAGE`)*

Replaces the settings (upsert). Body has the shape of the GET response without `updated_at` and `warnings` (both response-only;
sent back, they are ignored).
`version` must be the value last read, and omitted (or null) when the GET returned the defaults;
anything else — including a first save that lost a race with another — is
`409 NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE`, and the caller re-reads before saving again.
`enabled` and `restrict_admins` are required; the lists default to empty. Entries are trimmed,
de-duplicated and environments upper-cased. Environments are `datasource_environment` values or
`UNSET` (a datasource with no environment).

Validation (400): ≤ 50 trusted proxies, ≤ 50 zones, ≤ 100 CIDRs per zone, ≤ 5 environments per
list, entries ≤ 64 chars (environment names ≤ 32), zone name 1–64 chars.

**Response 200:** the saved settings with the new `version` and their `warnings` (shape as in the
GET; e.g. `[{ "code": "TRUSTED_PROXY_BROAD", "value": "10.0.0.0/7" }]`). The
`NETWORK_ZONE_SETTINGS_UPDATED` audit row, carrying the whole configuration before and after, is
written before the save commits: if it cannot be written, nothing is saved. The audit log commits
on its own connection, so a save that is then rolled back is followed by a
`NETWORK_ZONE_SETTINGS_UPDATE_REVERTED` row carrying the attempted settings (a commit reported as
unknown writes no row and is logged at ERROR). The limits are in
[07-security.md → Network zones](07-security.md#network-zones-1423).
**Response 409:** `error = NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE`.
**Response 422:** `error = NETWORK_ZONE_SETTINGS_INVALID` with `reason` ∈ {`INVALID_CIDR`,
`UNKNOWN_ENVIRONMENT`, `INVALID_ZONE_NAME`, `DUPLICATE_ZONE_NAME`, `DUPLICATE_CIDR`,
`TRUSTED_PROXY_TOO_BROAD`} and the offending `value`. Addresses are parsed as numeric literals
only — dotted-quad IPv4 or RFC 4291 IPv6; a host name, a short form such as `10.0.0`, a
zero-padded prefix (`/008`) and a block with host bits set below the prefix (`10.1.2.3/8`) are all
`INVALID_CIDR`, and nothing is ever resolved. `::ffff:a.b.c.d` is read as the IPv4 address.
`DUPLICATE_CIDR` is the same block listed in two zones. `TRUSTED_PROXY_TOO_BROAD` is a set of
trusted proxies that together cover every IPv4 or every IPv6 address — `0.0.0.0/0`, `::/0`, or a
split such as `0.0.0.0/1` plus `128.0.0.0/1` — which would let any client choose its own zone
(#1539); `value` is then the covering entries joined by `", "`. IPv4 blocks wider than `/8` and
IPv6 wider than `/32` are accepted and returned in `warnings`.

#### GET /network-zone/me *(any signed-in user)*

How the server classified this request — lets an admin check the trusted-proxy setup and a user
see why a datasource is not visible.

**Response 200** for a `NETWORK_ZONE_MANAGE` holder — the whole classification, also while zones
are off, so a configuration can be checked before it is switched on:
```json
{
  "enabled": true,
  "restricted": true,
  "remote_address": "10.0.0.5",
  "client_ip": "172.20.0.7",
  "zone": "dev",
  "allowed_environments": ["DEVELOPMENT", "TEST"],
  "forwarded_for_ignored": false
}
```

`restricted` is false when the settings are off, or the caller is an admin and `restrict_admins`
is false. `zone` is absent for an unmatched address (then `allowed_environments` are the
`unmatched_environments`). `remote_address` is the TCP peer, usually the reverse proxy;
`forwarded_for_ignored` is `true` when the request carried `X-Forwarded-For` from a peer that is
not a trusted proxy, so the header was not used — the sign of a reverse proxy that still needs to
be trusted. When the peer cannot be read, `remote_address` and `client_ip` are absent and nothing
is reachable.

Anyone else gets no addresses: only `enabled` and `restricted`, plus — while `restricted` is true
— `zone` and `allowed_environments`. A caller the zones do not bind sees no classification at
all. A caller with no organization gets `enabled: false`.

**Effect on other endpoints.** While a request is restricted, a datasource, query, request group,
retention policy, erasure request, access request, discovery finding or break-glass event outside
the zone answers like one that does not exist (`404`, or an empty list or page) on the endpoints
the zone covers; a few reads are not covered (see the list in 07-security.md). Creating a datasource with, or moving one to, an environment the zone cannot reach answers:

```json
{
  "status": 403,
  "error": "NETWORK_ZONE_ENVIRONMENT_NOT_REACHABLE",
  "environment": "PRODUCTION",
  "detail": "The datasource environment PRODUCTION cannot be reached from your network zone."
}
```

A report or export over a period that is not scoped to a datasource (the compliance reports and
`GET /queries/export.csv`) runs only when the zone reaches every datasource of the organization;
otherwise it answers the following, and the caller scopes it to a reachable datasource:

```json
{
  "status": 403,
  "error": "NETWORK_ZONE_INCOMPLETE_SCOPE",
  "detail": "This report or export covers datasources your network zone cannot reach. Narrow it to reachable datasources, or run it from a network that reaches them all."
}
```

A list the zone has to filter after the fact (the datasource list, the review queues of groups,
erasure and access requests, the break-glass log, discovery findings) is rebuilt from at most
5,000 rows. A longer one is refused rather than cut, with the same `error` and a `reason`:

```json
{
  "status": 403,
  "error": "NETWORK_ZONE_INCOMPLETE_SCOPE",
  "reason": "LIST_TOO_LONG",
  "detail": "This list is too long to filter by your network zone. Narrow it with a filter, or open it from a network that reaches every datasource."
}
```

What is and is not covered: [07-security.md → Network zones](07-security.md#network-zones-1423).

## Platform Organizations

Cross-organization tenant management (AF-456). Unlike every other endpoint — which derives
`organizationId` from the JWT principal and can only touch the caller's own org — these endpoints
take a foreign org id by path and operate across the whole cluster. They are reachable **only** with
the `PLATFORM_ADMIN` Spring Security authority (`@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")`),
granted to users whose `users.platform_admin` flag is set (see [03-data-model.md → users](03-data-model.md#users)
and [07-security.md → Multi-tenant isolation](07-security.md#multi-tenant-isolation-af-456)). A
caller without the authority gets `403`. Every mutation is audited against the target org
(`ORGANIZATION_CREATED` / `ORGANIZATION_UPDATED` / `ORGANIZATION_DISABLED` / `ORGANIZATION_ENABLED`).

| Method | Path | Auth Required | Description |
|--------|------|---------------|-------------|
| `GET` | `/platform/organizations` | PLATFORM_ADMIN | List all organizations in the cluster (paginated) |
| `POST` | `/platform/organizations` | PLATFORM_ADMIN | Create an organization |
| `GET` | `/platform/organizations/{id}` | PLATFORM_ADMIN | Get a single organization |
| `PUT` | `/platform/organizations/{id}` | PLATFORM_ADMIN | Update name + quotas |
| `POST` | `/platform/organizations/{id}/disable` | PLATFORM_ADMIN | Disable (kill-switch) a tenant |
| `POST` | `/platform/organizations/{id}/enable` | PLATFORM_ADMIN | Re-enable a tenant |
| `GET` | `/platform/organizations/{id}/usage` | PLATFORM_ADMIN | Current usage vs. quota |

**Organization response object** (returned by the list/get/create/update endpoints):

```json
{
  "id": "uuid",
  "name": "Acme",
  "slug": "acme",
  "disabled": false,
  "max_datasources": 25,
  "max_users": 100,
  "max_queries_per_day": 5000,
  "governs_apis": true,
  "governs_deployments": false,
  "offers_access_requests": true,
  "offers_erasure_requests": true,
  "created_at": "2026-06-18T10:30:00Z",
  "updated_at": "2026-06-18T10:30:00Z"
}
```

A `max_*` value of `null` or `0` means unlimited. `governs_apis` / `governs_deployments` are the
governance-domain flags (AF-898) first set by the setup wizard — see
[`POST /auth/setup`](#post-authsetup). Since #926 they decide which sidebar sub-sections,
review-hub tabs and dashboard widgets the SPA offers, on top of the onboarding checklist steps.
`offers_access_requests` / `offers_erasure_requests` are the self-service surface flags (default
`true`, visibility only) — see [`PUT /admin/governance-domains`](#put-admingovernance-domains).

### GET /platform/organizations — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20, max 100) |
| `sort` | string | e.g. `name,asc` (Spring Data sort syntax, JPA property names). When omitted, defaults to `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. |

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "name": "Acme",
      "slug": "acme",
      "disabled": false,
      "max_datasources": 25,
      "max_users": 100,
      "max_queries_per_day": 5000,
      "governs_apis": true,
      "governs_deployments": false,
      "offers_access_requests": true,
      "offers_erasure_requests": true,
      "created_at": "2026-06-18T10:30:00Z",
      "updated_at": "2026-06-18T10:30:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

### POST /platform/organizations — Request Body

```json
{
  "name": "Acme",
  "slug": "acme",
  "max_datasources": 25,
  "max_users": 100,
  "max_queries_per_day": 5000
}
```

`name` is required (1–255 chars). `slug` is optional (≤ 100 chars); when blank it is derived from
`name`. The slug is made unique automatically — on collision a numeric suffix is appended — so create
never fails on a slug clash. The three `max_*` quotas are optional (≥ 0; null/0 = unlimited).

**Response 201:** The organization response object, with a `Location: /api/v1/platform/organizations/{id}` header.
**Response 400:** Validation error (blank name, name/slug too long, negative quota).

### GET /platform/organizations/{id} — Response 200

The organization response object.

**Response 404:** `ORGANIZATION_NOT_FOUND` — no organization with that id.

### PUT /platform/organizations/{id} — Request Body

```json
{
  "name": "Acme Corp",
  "max_datasources": 50,
  "max_users": 200,
  "max_queries_per_day": 10000,
  "governs_apis": true,
  "governs_deployments": true,
  "offers_access_requests": true,
  "offers_erasure_requests": false
}
```

Updates the name, quotas, governance-domain flags and self-service surface flags. A `null` field
is left unchanged; a quota of `0` sets the limit to unlimited. This is the **cross-org** way to
change the answer given in the first-run wizard; an org admin changes it for their own tenant at
[`PUT /admin/governance-domains`](#put-admingovernance-domains), and both paths write the same four
columns. The flags decide what the SPA *offers* — onboarding checklist steps, sidebar sub-sections,
review-hub tabs, dashboard widgets and the **Request access** / **Request erasure** entries — and
never what anyone may access (#926). The `ORGANIZATION_UPDATED` audit row of this path lists the
four resulting flags on every update, including a name-only or quota-only one.

**Response 200:** The updated organization response object.
**Response 404:** `ORGANIZATION_NOT_FOUND`.

### POST /platform/organizations/{id}/disable — Response 204

Kill-switches the tenant: its users are blocked at login (local + SSO) and every authenticated
request from them is rejected immediately by the per-request org-status check. Idempotent.

**Response 404:** `ORGANIZATION_NOT_FOUND`.

### POST /platform/organizations/{id}/enable — Response 204

Re-enables a disabled tenant. Idempotent.

**Response 404:** `ORGANIZATION_NOT_FOUND`.

### GET /platform/organizations/{id}/usage — Response 200

Current consumption against each quota (each `max_*` is `null` when unlimited).

```json
{
  "organization_id": "uuid",
  "datasource_count": 12,
  "max_datasources": 25,
  "user_count": 47,
  "max_users": 100,
  "queries_last_24h": 1320,
  "max_queries_per_day": 5000
}
```

**Response 404:** `ORGANIZATION_NOT_FOUND`.

### Quota enforcement — `409 QUOTA_EXCEEDED`

Quotas are enforced at the service layer on the **tenant-scoped** endpoints (not on this management
plane): datasource creation checks `max_datasources`; user creation and invitation issuance check
`max_users` (active-user count); query submission checks `max_queries_per_day` (rolling trailing-24h
count). A breach is rejected with `409 Conflict` and a localized `detail` naming the limit:

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "Your organization has reached its limit of 25 datasources",
  "error": "QUOTA_EXCEEDED"
}
```

---

## Platform Jobs (#923)

Read-only monitoring of the `@Scheduled` jobs of the backend process: the job registry, each job's
health rollup, and a paginated execution history. **Platform-scoped, not org-scoped** — jobs run per
process and several sweep every organization in one pass — so, like
[Platform Organizations](#platform-organizations), both endpoints require the `PLATFORM_ADMIN`
authority (`403` otherwise; no `Permission` catalog value is involved). Monitoring only: nothing
here triggers, pauses or reschedules a job.

| Method | Path | Auth Required | Description |
|--------|------|---------------|-------------|
| `GET` | `/platform/jobs` | PLATFORM_ADMIN | Job registry with a health rollup per job |
| `GET` | `/platform/jobs/{jobName}/executions` | PLATFORM_ADMIN | Paginated execution history of one job, newest first |

### GET /platform/jobs — Response 200

The registry is derived at runtime from the scheduler (Spring's `ScheduledTaskHolder`), not from a
hand-maintained list. Each job reports its **configured cadence and last run**, never a predicted
next run: every job uses a fixed delay, so the next fire time depends on when the last run
finished and is not knowable cluster-wide. Durations are ISO-8601 strings.

```json
{
  "scheduling_enabled": true,
  "recording_enabled": true,
  "summary_window": "PT24H",
  "jobs": [
    {
      "job_name": "QueryTimeoutJob",
      "declaring_class": "com.bablsoft.accessflow.workflow.internal.scheduled.QueryTimeoutJob",
      "method_name": "run",
      "module": "workflow",
      "cadence_type": "FIXED_DELAY",
      "cadence": "PT5M",
      "lock_name": "queryTimeoutJob",
      "lock_at_most_for": "PT10M",
      "registered": true,
      "health": {
        "last_status": "FAILED",
        "last_abandoned": false,
        "last_started_at": "2026-09-23T10:00:00Z",
        "last_finished_at": "2026-09-23T10:00:01.250Z",
        "last_duration_ms": 1250,
        "last_error_message": "Connection refused",
        "consecutive_failures": 2,
        "window_success_count": 280,
        "window_failure_count": 2,
        "window_mean_duration_ms": 90
      }
    }
  ]
}
```

- `scheduling_enabled` reports the `accessflow.scheduling.enabled` switch. When it is `false` and
  nothing is scheduled, `jobs` is empty — the UI says "scheduler disabled" rather than "no jobs".
- `recording_enabled` is `false` when `ACCESSFLOW_SCHEDULING_EXECUTIONS_ENABLED=false`; the
  registry still lists jobs, but no new history is written.
- `cadence_type` is `FIXED_DELAY`, `FIXED_RATE`, `CRON` or `ONE_TIME`; `cadence` is an ISO-8601
  duration, or the cron text for `CRON`.
- `registered: false` marks a job that has recorded history but is not registered in this process
  (renamed or removed since); its class, cadence and lock ceiling are omitted (like every null
  field in this API, they are left out of the JSON rather than sent as `null`).
- For a job with no recorded run the `health.last_*` fields are omitted and the counters are zero. `last_status` is `RUNNING`,
  `SUCCESS` or `FAILED`. `last_abandoned` is `true` when the newest row is still `RUNNING` but
  older than the job's `lock_at_most_for` — the replica that ran it died before closing the row.
  `consecutive_failures` counts `FAILED` runs since the job's last `SUCCESS`. The `window_*` fields
  cover `summary_window` only.
- `FAILED` means the job **method** threw. Most jobs isolate per-row failures (one bad row must not
  abort the batch), so a run whose individual items failed still records `SUCCESS` — per-item
  health lives with the item (e.g. an audit sink's own `consecutive_failures`).

### GET /platform/jobs/{jobName}/executions — Query Parameters

| Param | Type | Description |
|-------|------|-------------|
| `status` | `RUNNING` \| `SUCCESS` \| `FAILED` | Optional status filter |
| `from` | ISO-8601 instant | Optional; runs started at or after |
| `to` | ISO-8601 instant | Optional; runs started before |
| `page` | int | Page number (default 0) |
| `size` | int | Page size (default 20) |

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "job_name": "QueryTimeoutJob",
      "lock_name": "queryTimeoutJob",
      "instance_id": "accessflow-backend-7c9f-2xk4",
      "started_at": "2026-09-23T10:00:00Z",
      "finished_at": "2026-09-23T10:00:01.250Z",
      "duration_ms": 1250,
      "status": "FAILED",
      "error_class": "org.springframework.dao.DataAccessResourceFailureException",
      "error_message": "Connection refused",
      "abandoned": false
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`instance_id` is the replica that ran the job (the `HOSTNAME` env var — the pod name on
Kubernetes — falling back to the host name). `error_message` is truncated to 2,000 characters.

**Response 404:** `JOB_NOT_FOUND` — the job is neither registered in this process nor has any
recorded run.

---

## SCIM 2.0 Provisioning Endpoints (#621)

The SCIM 2.0 service-provider surface identity providers (Okta, Microsoft Entra ID, Keycloak,
OneLogin) call to drive user and group lifecycle. **Not under `/api/v1`** — SCIM mandates its own
base path and PascalCase resource names (RFC 7644), a deliberate exception to the kebab-case rule.

- **Base path:** `/scim/v2`
- **Authentication:** `Authorization: Bearer <token>` with a per-organization SCIM token created via
  [`POST /admin/scim/tokens`](#post-adminscimtokens). Never a JWT. The org is derived from the
  token; requests are rejected with 401 when the token is unknown/revoked, when the org's SCIM
  config is disabled, or when the organization itself is disabled.
- **Media types:** `application/scim+json` and `application/json` are both accepted and produced.
- **Errors:** the SCIM error envelope — **not** RFC 9457 `ProblemDetail`:

```json
{
  "schemas": ["urn:ietf:params:scim:api:messages:2.0:Error"],
  "status": "400",
  "scimType": "invalidFilter",
  "detail": "Unsupported filter expression"
}
```

`scimType` values used: `invalidFilter`, `uniqueness`, `invalidPath`, `invalidValue`. SCIM error
`detail` strings are intentionally not localized (the consumer is an IdP provisioning engine).

**Service accounts are excluded (#867).** Users with `principal_type = SERVICE_ACCOUNT` never
appear in `/scim/v2/Users` listings, filters or `totalResults`. `GET`/`PUT`/`PATCH`/`DELETE` on one
returns `404` and changes nothing. Group `members` entries naming one are skipped, and group reads
omit service-account members. Emails stay globally unique, so a `POST` reusing a service account's
email still returns `409 uniqueness`.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/scim/v2/ServiceProviderConfig` | Capability discovery (patch supported, filter max 200, no bulk/sort/etag) |
| `GET` | `/scim/v2/ResourceTypes` | Resource-type discovery (User, Group) |
| `GET` | `/scim/v2/Schemas` | Schema discovery |
| `GET` | `/scim/v2/Users` | List/filter users — `filter=userName eq "…"`, `externalId eq "…"`, `emails eq "…"`; `startIndex` (1-based), `count` (max 200) |
| `POST` | `/scim/v2/Users` | Provision a user (201; 409 `uniqueness` when the email exists; 403 when the org user quota is exceeded). `active: false` creates the user deactivated |
| `GET` | `/scim/v2/Users/{id}` | Fetch a user (404 when unknown in this org) |
| `PUT` | `/scim/v2/Users/{id}` | Replace SCIM-owned attributes (mapped email, display name, `externalId`, `active`) |
| `PATCH` | `/scim/v2/Users/{id}` | PatchOp — `replace`/`add` on `active`, `displayName`, `name.formatted`, `externalId`, the mapped email attribute (`userName`, or the `emails` forms below). Other paths are ignored; an email value that is not a non-empty string is 400 `invalidValue` |
| `DELETE` | `/scim/v2/Users/{id}` | Deactivates the user (AccessFlow never hard-deletes users) — 204 |
| `GET` | `/scim/v2/Groups` | List/filter groups — `filter=displayName eq "…"`, `externalId eq "…"` |
| `POST` | `/scim/v2/Groups` | Create a group (409 `uniqueness` on duplicate name/externalId) |
| `GET` | `/scim/v2/Groups/{id}` | Fetch a group with members |
| `PUT` | `/scim/v2/Groups/{id}` | Replace `displayName`, `externalId`, and SCIM-sourced members |
| `PATCH` | `/scim/v2/Groups/{id}` | `add`/`remove`/`replace` on `members` (including the `members[value eq "…"]` path form Entra sends) and `replace` on `displayName` |
| `DELETE` | `/scim/v2/Groups/{id}` | Delete the group — cascades memberships **and group-based grants** — 204 |

Semantics worth knowing (full detail in [docs/07-security.md → SCIM 2.0 provisioning](07-security.md)):

- **List responses** use the `urn:ietf:params:scim:api:messages:2.0:ListResponse` envelope with
  `totalResults`, `startIndex`, `itemsPerPage`, `Resources`.
- **`userName`** echoes the configured email-source attribute (default: the user's email). `id` is
  the AccessFlow user UUID. `meta.created`/`meta.lastModified` map to `created_at`/`updated_at`;
  `meta.location` is the absolute resource URL.
- **User responses never contain password data**, and SCIM can never write `role`, `platform_admin`,
  TOTP settings, or row-security `attributes` — only the mapped email, display name, `externalId`,
  `active`, and group memberships.
- **`active: false`** (via PUT, PATCH, or DELETE) deactivates the user: login is disabled, refresh
  tokens are revoked, and active JIT access grants are revoked. Deactivating an already-inactive
  user is an idempotent no-op.
- **A user created with `active: false` is created deactivated.** Some identity providers
  provision an account that is disabled at the source (Entra ID with `accountEnabled` mapped to
  `active`). It is stored inactive, the response says `"active": false`, and it takes no seat of
  the user quota until it is activated.
- **Attribute names are read as SCIM writes them.** A PatchOp path, and a key of a path-less
  value object, may carry the resource's core schema URN
  (`urn:ietf:params:scim:schemas:core:2.0:User:active`) and is compared without regard to case.
  A name under any other schema URN is another schema's attribute and is not read: an extension
  attribute called `active` never changes the user's `active`.
- **Which `emails` path sets the email** (only with the `emails.primary` mapping). AccessFlow keeps
  one address per user and returns it as the primary `work` entry, so a PatchOp writes it only
  through a path that names that entry: `emails[type eq "work"].value`,
  `emails[primary eq true].value`, `emails[value eq "<the current address>"].value`,
  `emails.value`, or `emails` with a list (its primary entry, else its first — the rule a `POST` /
  `PUT` uses) — also as an `emails` key of a path-less value. A path into another entry
  (`emails[type eq "home"].value`) or another sub-attribute (`.primary`, `.type`, `.display`) is
  ignored and leaves the email as it was.
- **Group memberships written by SCIM are tracked with `source=SCIM`** — they coexist with
  memberships an admin created manually (`MANUAL`) and with SSO-login group mapping (`IDP`); SCIM
  member ops never touch the other two sources, and vice versa.
- **Provisioned users** are created with `auth_provider=SCIM`, no password, and the configured
  `default_role`; they sign in through the org's SAML/OIDC SSO.

## Slack Integration Endpoints (AF-362)

Upgrades the one-way `SLACK` notification channel to a Slack **app** with interactive Approve / Reject buttons. See [docs/08-notifications.md → Slack app](08-notifications.md#slack-app-interactive-approve--reject--af-362) and [docs/07-security.md → Slack request verification](07-security.md#slack-request-verification-af-362).

### PUT /admin/slack-app-config — Request Body *(ADMIN only)*

```json
{
  "app_id": "A0123456789",
  "default_channel_id": "C0123456789",
  "bot_token": "xoxb-…",
  "signing_secret": "…",
  "active": true
}
```

`bot_token` / `signing_secret` are write-only. Omit them (or send the `********` placeholder) to keep the stored value; both are **required on first create**. **Response 200** returns the saved config with secrets masked to booleans:

```json
{
  "id": "uuid", "organization_id": "uuid",
  "app_id": "A0123456789", "default_channel_id": "C0123456789",
  "active": true, "has_bot_token": true, "has_signing_secret": true,
  "created_at": "…", "updated_at": "…"
}
```

**Response 422** `SLACK_APP_CONFIG_INVALID` — missing required field (e.g. bot token on create). **GET** returns the same shape, or **404** `SLACK_APP_CONFIG_NOT_FOUND` when unconfigured. **DELETE** → `204`. **POST `/test`** posts a message to `default_channel_id` via the bot token and returns `{ "status": "OK" | "ERROR", "detail": "…" }`.

### POST /api/v1/integrations/slack/link-codes *(authenticated)*

Issues a one-time code the caller pastes into Slack via `/accessflow link <code>`. **Response 201:** `{ "code": "…", "expires_at": "…" }`.

### GET /api/v1/integrations/slack/link *(authenticated)*

`{ "linked": boolean, "slack_user_id": string | null }`. **DELETE** unlinks the caller's Slack account → `204`.

### POST /api/v1/integrations/slack/actions *(JWT-exempt — HMAC-signed)*

Receives Slack `block_actions` callbacks (`application/x-www-form-urlencoded`, body `payload=<json>`). Verifies `X-Slack-Signature` / `X-Slack-Request-Timestamp`; resolves the Slack user → AccessFlow user; routes `action_id=approve|reject` (button `value` = query request id) through `ReviewService` with the same self-approval / RBAC guards as REST. Returns `200` (result delivered to the Slack `response_url`) or `401` on a missing/stale/invalid/replayed signature.

### POST /api/v1/integrations/slack/commands *(JWT-exempt — HMAC-signed)*

Receives the `/accessflow link <code>` slash command (same signature verification). On success persists the `user_slack_mapping` row and returns a `200` with an ephemeral `{ "response_type": "ephemeral", "text": "…" }` reply; `401` on signature failure.

---

## Ticketing Integration Endpoints (ServiceNow / Jira, AF-453)

Inbound ticket-status callbacks for the `SERVICENOW` / `JIRA` notification channels. The webhook URL embeds the channel id; the payload is the generic contract below (assembled by a ServiceNow Business Rule or Jira Automation rule — AccessFlow does not parse native webhook shapes).

### POST /api/v1/integrations/servicenow/webhook/{channelId} *(JWT-exempt — HMAC-signed)*
### POST /api/v1/integrations/jira/webhook/{channelId} *(JWT-exempt — HMAC-signed)*

**Headers:** `X-AccessFlow-Timestamp` (Unix seconds) and `X-AccessFlow-Signature: sha256=<hex>` where hex = `HMAC-SHA256(webhook_secret, "v1:{timestamp}:{rawBody}")`. The channel's `webhook_secret` config field keys the HMAC; timestamps outside `accessflow.notifications.ticketing.signature-tolerance` (default `PT5M`) and replayed signatures are rejected.

**Body** (`application/json`):

```json
{ "external_id": "abc123", "status": "Resolved", "resolution": "Done", "actor": "jdoe" }
```

`external_id` (ServiceNow sys_id / Jira issue id) and `status` are required; `resolution` and `actor` are optional. The `external_id` is matched against query tickets first, then deployment change tickets (#992); a deployment ticket's mapped `decision` is stamped on every verified callback, and the still-`PENDING_REVIEW` deployment is decided only with `bidirectional_sync`.

**Responses:** `200` `{ "result": "ignored" | "synced" | "decision_applied" }` — `ignored` when no linked ticket matches `external_id`; `synced` when the ticket row was updated (and no query or deployment decision applied); `decision_applied` when `bidirectional_sync` mapped the status/resolution onto an approve/reject of the still-`PENDING_REVIEW` query or deployment. `400` unparseable payload or missing required fields; `401` missing/stale/invalid/replayed signature; `404` unknown, inactive, or type-mismatched channel. See [docs/08-notifications.md → Ticketing inbound webhooks](08-notifications.md#ticketing-inbound-webhooks--bi-directional-sync-af-453).

---

## Query Template Endpoints

Saved SQL snippets analysts can load into `/editor`. Templates are owned by a user, scoped to an organisation, optionally pinned to a datasource, and visible either `PRIVATE` (owner only) or `TEAM` (every user in the org). Only the owner may mutate or delete a template. `:identifier` placeholders in the body are stored verbatim; substitution happens on the client before submission, and submission still flows through `POST /api/v1/queries` unchanged.

All endpoints require a valid JWT; no role is required — every authenticated user can manage their own templates and read team templates.

| Method | Path | Status |
|--------|------|--------|
| `GET` | `/query-templates` | Paginated list of templates the caller may read, most recently updated first, then by `id` |
| `POST` | `/query-templates` | Create a new template owned by the caller |
| `GET` | `/query-templates/{id}` | Read a single template (subject to visibility) |
| `PUT` | `/query-templates/{id}` | Update a template (owner only) |
| `DELETE` | `/query-templates/{id}` | Delete a template (owner only) |

### GET /query-templates — Query Parameters

`page` (default 0), `size` (default 20, max 100), plus optional filters:

- `datasource_id` — only return templates pinned to that datasource (`datasourceId` is accepted
  as a deprecated alias; `datasource_id` wins when both are sent)
- `tag` — exact, case-sensitive match against the `tags` array
- `visibility` — `PRIVATE` or `TEAM`
- `q` — free-text substring on `name` and `description`, with the matching rules of the shared
  [text filter](#general) (trimmed, case-insensitive, `%`, `_` and `\` literal) but no length limit

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "organization_id": "uuid",
      "owner_id": "uuid",
      "owner_display_name": "Alice",
      "datasource_id": "uuid",
      "name": "Top users",
      "body": "SELECT * FROM users WHERE country = :country LIMIT :limit",
      "description": "Recent signups by country.",
      "tags": ["billing", "weekly"],
      "visibility": "TEAM",
      "editable": true,
      "created_at": "2026-05-01T10:00:00Z",
      "updated_at": "2026-05-02T11:30:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1
}
```

`editable` is `true` when the caller is the template's owner; the SPA uses it to enable Edit / Delete row actions in the drawer.

### POST /query-templates

**Request:**
```json
{
  "name": "Top users",
  "body": "SELECT * FROM users WHERE country = :country LIMIT :limit",
  "description": "Recent signups by country.",
  "tags": ["billing", "weekly"],
  "datasource_id": "uuid",
  "visibility": "PRIVATE"
}
```

Validation: `name` 1–128 chars; `body` 1–100 000 chars; `description` ≤ 1000 chars; `tags` ≤ 10 entries, each ≤ 32 chars; `visibility` required.

**Response 201:** Single template object (same shape as the list `content` entry). `Location` header points to the new resource.

**Response 409 (`QUERY_TEMPLATE_NAME_CONFLICT`):** Caller already owns a template with that name (case-insensitive).

### PUT /query-templates/{id}

Same request and response shape as `POST`. Caller must be the owner; non-owners with TEAM read access get **403** rather than 404 so the UI can render the row as read-only.

### DELETE /query-templates/{id}

**Response 204:** Deleted.

### Error Codes

- `QUERY_TEMPLATE_NOT_FOUND` (404) — id does not exist in the caller's org, **or** the template is `PRIVATE` and the caller is not its owner. Existence is intentionally not leaked.
- `QUERY_TEMPLATE_FORBIDDEN` (403) — caller can see the template (TEAM visibility) but is not its owner, on mutate / delete.
- `QUERY_TEMPLATE_NAME_CONFLICT` (409) — duplicate name on create / rename.
- Standard `VALIDATION_ERROR` (400) for Bean Validation failures.

### Version History (AF-442)

Every content-changing save (create, or an update that actually changes the body / name / description / tags / visibility / pinned datasource) records an **immutable snapshot** in `query_template_versions`; identical re-saves are a no-op. Versions are numbered per template starting at 1 and are never mutated retroactively. The same visibility rules as the parent template apply (a `PRIVATE` template's history is owner-only); access control always uses the template's **current** visibility, never a snapshot's point-in-time value.

| Method | Path | Status |
|--------|------|--------|
| `GET` | `/query-templates/{id}/versions` | Paginated version history (newest first) |
| `GET` | `/query-templates/{id}/versions/{versionId}` | A single version snapshot |
| `POST` | `/query-templates/{id}/versions/{versionId}/restore` | Restore the template to a prior version (owner only) |

**GET /query-templates/{id}/versions** — `page` (default 0), `size` (default 20, max 100). Ordered by `version_number` descending.

**Response 200:**
```json
{
  "content": [
    {
      "id": "uuid",
      "template_id": "uuid",
      "version_number": 2,
      "datasource_id": "uuid",
      "name": "Top users",
      "body": "SELECT * FROM users WHERE country = :country LIMIT :limit",
      "description": "Recent signups by country.",
      "tags": ["billing", "weekly"],
      "visibility": "TEAM",
      "change_type": "UPDATED",
      "author_id": "uuid",
      "author_display_name": "Alice",
      "created_at": "2026-05-02T11:30:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 2,
  "total_pages": 1
}
```

`change_type` is one of `CREATED`, `UPDATED`, `RESTORED`. The body of each version lets the SPA render a side-by-side diff between any two without further round-trips.

**POST /query-templates/{id}/versions/{versionId}/restore** — applies the snapshot's fields to the template and records a **new** version (`change_type = RESTORED`); history is preserved, never destroyed. Owner only.

**Response 200:** the updated template object (same shape as `GET /query-templates/{id}`).

- `QUERY_TEMPLATE_VERSION_NOT_FOUND` (404) — no version with that id exists under the template (or the template is not visible to the caller).
- Restore also surfaces `QUERY_TEMPLATE_FORBIDDEN` (403, non-owner), `QUERY_TEMPLATE_NOT_FOUND` (404), and `QUERY_TEMPLATE_NAME_CONFLICT` (409, when the restored name now collides with another of the caller's templates).

---

## Notification Endpoints

In-app notification inbox for the authenticated caller. All endpoints require a valid JWT;
no role is required — every authenticated user can read and manage their own inbox. The caller's
delivery settings are under [Notification preferences](#notification-preferences).

| Method | Path | Status |
|--------|------|--------|
| `GET` | `/notifications` | Paginated list of the caller's notifications, newest first |
| `GET` | `/notifications/unread-count` | Unread count for the bell badge |
| `POST` | `/notifications/{id}/read` | Mark a single notification as read (404 if not the caller's) |
| `POST` | `/notifications/read-all` | Mark every unread notification as read |
| `DELETE` | `/notifications/{id}` | Delete a notification (404 if not the caller's) |
| `DELETE` | `/notifications` | Delete every notification in the caller's inbox |

### GET /notifications — Query Parameters

`page` (default 0), `size` (default 20, max 100).

### GET /notifications — Response 200

```json
{
  "content": [
    {
      "id": "uuid",
      "event_type": "QUERY_APPROVED",
      "query_request_id": "uuid",
      "api_request_id": null,
      "deployment_request_id": null,
      "schema_change_promotion_id": null,
      "payload": {
        "query_id": "uuid",
        "datasource": "orders-prod",
        "submitter": "alice@acme.com",
        "submitter_name": "Alice",
        "risk_level": "LOW",
        "reviewer": "Bob",
        "reviewer_comment": "looks good"
      },
      "read": false,
      "created_at": "2026-05-08T10:00:00Z",
      "read_at": null
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1,
  "last": true
}
```

`event_type` is any backend `NotificationEventType` value — the query events
(`QUERY_SUBMITTED` \| `QUERY_APPROVED` \| `QUERY_REJECTED` \| `QUERY_ESCALATED` \|
`QUERY_EXECUTED` \| `REVIEW_TIMEOUT` \| `REVIEW_ESCALATED` \| `REVIEW_NUDGE` \|
`REVIEW_STAGE_ADVANCED` \|
`AI_HIGH_RISK` \| `BREAK_GLASS_EXECUTED` \| `SENSITIVE_RESULT_EXPORTED`), the access
events (`ACCESS_REQUEST_*`, `ACCESS_GRANT_*`, `GRANT_STALE`), `ANOMALY_DETECTED`,
`WEEKLY_DIGEST`, `ATTESTATION_CAMPAIGN_OPENED`, `ERASURE_APPROVED`, the API-request
events (`API_REQUEST_*`, `API_CONNECTOR_OAUTH2_TOKEN_FAILED` — AF-500), the connector
events (`API_CONNECTOR_DRIFT` \| `API_CONNECTOR_UNHEALTHY` — #895 \|
`API_CONNECTOR_BUDGET_EXCEEDED` — #973 \|
`API_CONNECTOR_SECRET_STALE` — #1019), and the
deployment events (`DEPLOYMENT_SUBMITTED` \| `DEPLOYMENT_APPROVED` \|
`DEPLOYMENT_REJECTED` \| `DEPLOYMENT_OUTCOME_FAILED` \|
`DEPLOYMENT_BREAK_GLASS_EXECUTED` — #695 \| `DEPLOYMENT_VERIFICATION_FAILED` — #1026), and the schema-change events
(`SCHEMA_CHANGE_PROMOTION_SUBMITTED` \| `SCHEMA_CHANGE_PROMOTION_APPLIED` \|
`SCHEMA_CHANGE_PROMOTION_FAILED` \| `SCHEMA_DRIFT_DETECTED` — #882), and the data-budget
events (`DATA_BUDGET_THRESHOLD_REACHED` \| `DATA_BUDGET_EXHAUSTED` — #942). At most one of
`query_request_id` \| `api_request_id` \| `deployment_request_id` \|
`schema_change_promotion_id` is set, naming the row's target (a drift or data-budget row names
none). The
`payload` keys are best-effort context for the client to render a human-readable message
and link — UIs must treat individual keys as optional; deployment rows add
`deployment_id`, `environment`, `version`, and `outcome`, with the pipeline name riding
the `datasource` key; schema-change rows add `schema_change_promotion_id`, `change_set`,
`environment` and `promotion_status` (`FAILED` or `PARTIALLY_APPLIED` on a failure), and a
drift row adds `new_finding_count` — again with the pipeline name in `datasource`. Data-budget
rows add `datasource_id`, `budget` and `used_percent`, with the budget's user in `submitter` /
`submitter_name`. The four `API_CONNECTOR_*` rows (#895, #973) add `connector_id` and, when there is one,
`detail` (the drift finding count, the last health-probe error, or `<spend> / <budget>`), with the connector name in
`datasource`; they set no target id. An `ATTESTATION_CAMPAIGN_OPENED` row adds `campaign` (the
campaign's name) and `due_at` (its due instant, ISO-8601), and a `WEEKLY_DIGEST` row adds the
digest's counts: `total_queries`, `pending_approvals`, `open_anomalies` and `open_suggestions`.
Neither sets a target id, and a row written before these keys existed has none of them. An
`ERASURE_APPROVED` row sets no target id either; it carries the name of the datasource the request
was filed on in `datasource`, or no key at all when that name cannot be resolved. An
`ACCESS_GRANT_EXPIRED` or `ACCESS_GRANT_REVOKED` row adds `permission_retained: true` when the
requester still has direct access to the resource, and omits the key otherwise.

### GET /notifications/unread-count — Response 200

```json
{ "count": 3 }
```

### POST /notifications/{id}/read, POST /notifications/read-all, DELETE /notifications/{id}

All return 204 on success. `404 USER_NOTIFICATION_NOT_FOUND` if the id does not belong to
the caller.

### DELETE /notifications

Clears the caller's entire inbox in a single statement — the bulk counterpart to
`DELETE /notifications/{id}`, for a bell dropdown's "Delete all" action.

Returns 204 on success. The scope is always the caller's own rows: the endpoint takes no
body and no id list, and ownership is enforced by a `user_id` predicate on the delete, so
another user's notifications can never be reached. Deleting an empty inbox is a success,
not a 404 — the endpoint is idempotent.

### Notification preferences

The caller's own delivery settings (#1483, epic #1481). Available to any authenticated user, and only
for their own settings: the user is the caller, there is no user id in the path or the body, and there
is no admin endpoint. Writes are not audited.

| Method | Path | Status |
|--------|------|--------|
| `GET` | `/me/notification-preferences` | 200, always. Defaults when nothing is stored |
| `PUT` | `/me/notification-preferences` | 200. Replaces every setting; 409 on a stale `version` |

The settings apply to the inbox, email, web push (#1484) and the personal Slack direct message (#1486); the
rules are in
[docs/08-notifications.md](08-notifications.md#personal-preferences). Emails in `DAILY_DIGEST` mode arrive
as one summary at `digest_hour`, or when quiet hours end if that hour falls inside them. Emails held during
quiet hours arrive as one summary when those end (#1485). A new setting does not affect emails that are
already held, even when it turns the category's email off. A preference never changes who may review a
request, and it does not affect shared channels, webhooks, PagerDuty or ticketing.

#### GET /me/notification-preferences — Response 200

`categories` always holds all six categories, in this order. The example is what a user who never saved
anything gets:

```json
{
  "digest_hour": 8,
  "version": 0,
  "slack_dm_available": false,
  "categories": [
    { "category": "REVIEW_REQUESTS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": false, "locked": false, "digestible": false, "push_supported": true },
    { "category": "REVIEW_REMINDERS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": false, "locked": false, "digestible": true, "push_supported": false },
    { "category": "MY_REQUESTS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": false, "locked": false, "digestible": true, "push_supported": false },
    { "category": "ACCESS_AND_LIMITS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": false, "locked": false, "digestible": true, "push_supported": false },
    { "category": "OPERATIONAL_ALERTS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": false, "locked": false, "digestible": true, "push_supported": false },
    { "category": "SECURITY_ALERTS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": false, "locked": true, "digestible": false, "push_supported": false }
  ]
}
```

| Field | Notes |
|---|---|
| `timezone` | IANA zone id for `quiet_hours` and `digest_hour`. Left out of the response when not set, which means UTC |
| `quiet_hours` | `{ "start": "22:00", "end": "07:00" }`, local times to the minute. The window may wrap midnight. Left out of the response when not set |
| `digest_hour` | Local hour the daily digest is sent, 0–23 |
| `version` | `0` when nothing is stored, and higher after every save. Send it back in the `PUT` |
| `slack_dm_available` | Read-only. Whether a personal Slack direct message can be delivered: the organization has an active Slack app and the caller has linked their Slack account. `slack_dm` can be stored while this is `false`; nothing is sent until it is `true` |
| `categories[].in_app` | The bell |
| `categories[].email_mode` | `IMMEDIATE`, `DAILY_DIGEST` or `OFF` |
| `categories[].push` | Web push |
| `categories[].slack_dm` | A personal Slack direct message, off by default. In `ACCESS_AND_LIMITS` it covers the data-budget events only: access requests and grants are never sent to Slack |
| `categories[].locked` | Read-only. `true` for `SECURITY_ALERTS`: the bell, email and web push cannot be changed |
| `categories[].digestible` | Read-only. Whether `DAILY_DIGEST` is allowed |
| `categories[].push_supported` | Read-only. Whether any event of the category sends a web push today |

Which events belong to which category is listed in
[03-data-model.md → user_notification_category_preferences](03-data-model.md#user_notification_category_preferences).

#### PUT /me/notification-preferences

Replaces all settings.

- **Required:** `digest_hour`, `version` and `categories`, and every field of a listed category. A missing
  one is a 400; it does not fall back to a default.
- **Optional:** `timezone` and `quiet_hours`. Leaving one out, or sending `null`, clears it.
- **A category that is not listed goes back to its default.** An empty `categories` resets all six.
- **Unknown fields are ignored.** A client can send back the response it read, read-only fields included.
  A misspelled optional field is ignored too, so the setting it was meant for is cleared.

**Request:**
```json
{
  "timezone": "Europe/Berlin",
  "quiet_hours": { "start": "22:00", "end": "07:00" },
  "digest_hour": 17,
  "version": 0,
  "categories": [
    { "category": "MY_REQUESTS", "in_app": true, "email_mode": "DAILY_DIGEST", "push": false, "slack_dm": false },
    { "category": "SECURITY_ALERTS", "in_app": true, "email_mode": "IMMEDIATE", "push": true, "slack_dm": true }
  ]
}
```

**Response 200** has the same shape as GET and holds the stored settings with the new `version`.

**Errors.** A refused request changes nothing.

| Code | Status | Cause |
|---|---|---|
| `VALIDATION_ERROR` | 400 | A required field is missing, `digest_hour` is not 0–23, `timezone` is over 64 characters, `quiet_hours` has only one bound or a time that is not `HH:mm`, there are more than six categories, or the body is not readable JSON (including an unknown category or email mode) |
| `NOTIFICATION_PREFERENCES_INVALID` | 422 | The settings break a rule; see `reason` |
| `NOTIFICATION_PREFERENCES_CONCURRENT_UPDATE` | 409 | The settings were saved since `version` was read. Read them again before saving |

The rules are checked before the version. `NOTIFICATION_PREFERENCES_INVALID` carries one `reason`, the first
rule that failed; for `SECURITY_ALERTS` that is `locked_category` before the two rules below it:

| `reason` | Cause |
|---|---|
| `unknown_timezone` | `timezone` is not a known zone id. Ids are case-sensitive. A fixed offset such as `+02:00` is accepted |
| `quiet_hours_incomplete` | Quiet hours have a start or an end, but not both. This endpoint answers that with the 400 above |
| `quiet_hours_empty` | Quiet hours start and end at the same time |
| `duplicate_category` | A category is listed more than once |
| `locked_category` | The bell, email or web push of `SECURITY_ALERTS` differs from the default. Its `slack_dm` can be changed |
| `digest_not_allowed` | `DAILY_DIGEST` for a category that is not `digestible` |
| `no_delivery_path` | The bell and email of a category are both off |

---

## WebSocket Events

**Endpoint:** `ws://host/ws`  
**Auth:** Pass JWT as query param `?token=<JWT>` on connect.

Clients receive real-time updates for their own queries and (for reviewers) the queries in their review queue. A query detail page additionally *watches* the query it shows — see [Query watch](#query-watch-1366) — so a reader who is neither the submitter nor a reviewer still sees it change.

**Network zones (#1423, #1536).** When the organization enforces network zones, each push is decided
per socket by the network the socket was opened from. `query.*`, `review.*`, `ai.analysis_complete`,
`collab.*`, `access_request.*`, `request_group.*` and `schema_change_promotion.status_changed` reach
only the sockets whose zone reaches every datasource the record touches; another socket of the same
user opened inside the zone still receives them. `notification.created`, `anomaly.detected`,
`attestation.campaign_opened` and `deployment.status_changed` are not filtered. A collaboration room
re-checks a member's zone, at most every 30 seconds per member, whenever a frame is relayed to or
from it; a member whose zone no longer reaches the query (the settings changed) is then removed with
`collab.denied` (`reason` `NOT_PERMITTED`, as for any refused join) and is never relayed another
frame. Its query watches are kept but receive nothing while out of zone.

| Event | Description | Payload Fields |
|-------|-------------|----------------|
| `query.status_changed` | Query request changes status. Sent to the submitter on every transition, and to every session watching the query. A transition into or out of `PENDING_REVIEW` also goes to every active reviewer the review plan names at any stage and to the delegates covering them (#1366), so a review queue drops a query that was cancelled, timed out or resolved by a ticket | `query_id`, `old_status`, `new_status` |
| `review.new_request` | A query needs the recipient's approval — sent to the lowest-stage reviewers when it enters review, and to the next stage's reviewers each time a stage completes (#1365) | `query_id`, `risk_level`, `submitter`, `datasource` |
| `review.decision_made` | A reviewer recorded a decision on a query — sent on **every** decision, not only the final one, to the submitter, to every active reviewer the review plan names at any stage (#1312), to the delegates covering those reviewers on the query's datasource, and to every session watching the query (#1366). Everyone but the submitter receives a bare refetch trigger; `reviewer` and `comment` are sent to the submitter only, because being named by a plan or covering a reviewer is not the right to read the query | `query_id`, `decision`; submitter only: `reviewer`, `comment` |
| `query.executed` | Execution completed | `query_id`, `rows_affected`, `duration_ms` |
| `ai.analysis_complete` | AI analysis finished | `query_id`, `risk_level`, `risk_score` |
| `query.estimate_complete` | The automatic pre-flight cost estimate finished (AF-624) — detail views refetch to render the cost-estimate panel | `query_id`, `supported` |
| `query.prediction_complete` | The advisory approval-outcome prediction finished (AF-645) — pushed to the review plan's **first-stage** approvers only (the set `review.new_request` targets at submission), so the review queue and detail view refetch. The submitter is deliberately excluded: `GET /queries/{id}` withholds the block from them, so a refetch trigger would fetch nothing. `probability` is `null` on the skipped / failed sentinel rows | `query_id`, `probability` |
| `notification.created` | A new in-app notification was persisted for the caller | `notification_id`, `event_type`, `query_id`, `created_at` |
| `access_request.created` | New JIT access request needs a reviewer's decision | `access_request_id`, `requester_id` |
| `access_request.status_changed` | Access request changed status (approved/rejected/expired/revoked/cancelled) — pushed to the requester | `access_request_id`, `old_status`, `new_status` |
| `collab.joined` | Acknowledges this session's `collab.join`; only the joiner receives it. `seed=true` for the first joiner of a fresh room (it seeds the shared document from the query's SQL). | `query_id`, `seed`, `self{user_id,display_name,color}`, `participants[]` |
| `collab.presence` | A query's collaboration room roster changed (someone joined/left) — sent to the other members | `query_id`, `participants[]` |
| `collab.sync` | Relayed, opaque Yjs document update (base64) from a co-author | `query_id`, `from_user_id`, `update` |
| `collab.awareness` | Relayed, opaque Yjs awareness update (base64) — remote cursors/selections | `query_id`, `from_user_id`, `update` |
| `collab.denied` | A `collab.join` was rejected (not an authorized co-author, the query is not in a co-authorable state, or the socket's network zone does not reach its datasource), or a member was removed from the room because its network zone no longer reaches it (#1536) | `query_id`, `reason` |
| `collab.comment` | An inline comment thread on a query changed (created/replied/resolved/reopened) — clients refetch | `query_id`, `comment_id`, `change_type`, `actor_id` |
| `anomaly.detected` | A behavioural anomaly was flagged (UBA, AF-383) — pushed to org admins and the subject user | `anomaly_id`, `user_id`, `datasource_id`, `feature`, `score` |
| `attestation.campaign_opened` | An access-recertification campaign opened (AF-384) — pushed to its eligible reviewers and org admins | `campaign_id`, `name`, `due_at` |
| `request_group.status_changed` | A grouped request (AF-501) changed status — pushed to the submitter | `request_group_id`, `old_status`, `new_status` |
| `request_group.item_executed` | A member of a grouped request finished executing (AF-501) — drives the live ordered-progress view | `request_group_id`, `item_id`, `sequence_order`, `status` |
| `schema_change_promotion.status_changed` | A schema change promotion (#882, epic #870) changed status — pushed to the promoter on every transition, including submission (`old_status` is `null` then). Reviewers learn of it through `notification.created` (`SCHEMA_CHANGE_PROMOTION_SUBMITTED`). | `promotion_id`, `change_set_id`, `environment_id`, `old_status`, `new_status` |
| `deployment.status_changed` | A deployment request (epic AF-682) changed status — pushed to the submitter on every transition, including `EXECUTED` and the `EXECUTED → FAILED` outcome flip. Reviewer queues refresh via `notification.created` (`DEPLOYMENT_SUBMITTED`). | `deployment_request_id`, `old_status`, `new_status` |

### Collaboration protocol (bidirectional — AF-441)

For real-time collaborative editing of a query that is in review, the `/ws` channel is **bidirectional**:
the client also sends frames. The backend is an **opaque relay** — it never parses the Yjs payload; it
authorizes the join (submitter, an eligible reviewer, or admin, while the query is co-authorable) and
forwards document/awareness updates to the other members of that query's room. Co-editing convergence
(conflict-free merge) is a client-side Yjs CRDT; the keystroke stream is **not persisted**. Committing the
co-authored SQL goes through the existing `POST /api/v1/queries` submit path (re-entering the workflow),
never a silent mutation of the query under review.

**Inbound client frames** (JSON, keyed by `type`):

| Frame | Fields | Meaning |
|-------|--------|---------|
| `collab.join` | `query_id` | Join the query's collaboration room (authorized server-side). |
| `collab.leave` | `query_id` | Leave the room. |
| `collab.sync` | `query_id`, `update` | A base64 Yjs document update to relay to peers. |
| `collab.awareness` | `query_id`, `update` | A base64 Yjs awareness update (cursor/selection) to relay. |

> Rooms are per-node (in-memory), matching the existing realtime fan-out model — see
> [docs/05-backend.md → "Real-time collaboration relay"](05-backend.md).

### Query watch (#1366)

A page showing one query tells the server so, and receives that query's `review.decision_made` and
`query.status_changed` triggers for as long as it stays open. This is how a holder of
`QUERY_VIEW_ALL` who is neither the submitter nor named by the review plan sees a decision land
without a reload — and why a decision is never broadcast to every such holder.

**Inbound client frames** (JSON, keyed by `type`):

| Frame | Fields | Meaning |
|-------|--------|---------|
| `query.watch` | `query_id` | Start receiving this query's triggers on this session. |
| `query.unwatch` | `query_id` | Stop. Closing the socket ends every watch it held. |

- A watch is admitted under the same rule as `GET /queries/{id}`: same organization, and the
  submitter or a `QUERY_VIEW_ALL` holder. The permissions are those of the access token the socket
  was opened with, and are not re-read afterwards; each push only re-checks that the user is
  still active.
- **There is no reply frame.** A refused watch, a watch on an unknown query and an admitted one
  are indistinguishable to the client, so the socket reveals no more about a query's existence
  than the REST endpoint does.
- A watcher receives the same bare payloads as a plan reviewer — never `reviewer` or `comment`.
  A user already reached by id (the submitter, a plan reviewer, a delegate) gets one copy, not two.
- A session may hold at most 50 watches; further `query.watch` frames are ignored.
- Watches are per-node and in-memory, and are not restored by the server after a reconnect: the
  client re-sends `query.watch` for each open page when the socket reopens.

### WebSocket Message Format

```json
{
  "event": "query.status_changed",
  "timestamp": "2025-01-15T10:31:00Z",
  "data": {
    "query_id": "uuid",
    "old_status": "PENDING_AI",
    "new_status": "PENDING_REVIEW"
  }
}
```

---

## Common HTTP Status Codes

| Code | Meaning |
|------|---------|
| `200` | OK |
| `201` | Created |
| `202` | Accepted (async operation started) |
| `204` | No Content (successful DELETE) |
| `400` | Bad Request — validation error |
| `401` | Unauthorized — missing or invalid JWT |
| `403` | Forbidden — insufficient role or no datasource permission |
| `404` | Not Found |
| `409` | Conflict — e.g. duplicate datasource name |
| `422` | Unprocessable Entity — SQL parse error, query execution failure, datasource unavailable |
| `429` | Too Many Requests — `SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` on an API-key request over its per-identity window (honour `Retry-After`), or a feature-specific limit such as `AI_RATE_LIMIT_EXCEEDED`, or `API_CONNECTOR_QUOTA_EXCEEDED` when an API connector's rate limit defers an execution (no `Retry-After`: the request is already queued and retries on its own) |
| `500` | Internal Server Error |
| `503` | Service Unavailable — connection pool initialization failed |
| `504` | Gateway Timeout — query exceeded `accessflow.proxy.execution.statement-timeout` |

## API Access Governance (AF-500)

Governs outbound API targets (REST / SOAP / GraphQL / gRPC) with the same review/approval/audit
machinery as a database query. This section covers the **connector + schema + permission**
foundation and the governed-call pipeline built on it: `/api/v1/api-requests/**` submit → AI risk →
routing → review → execute, text-to-API, break-glass, replay of a finished request (#886) and the
structural diff of two stored responses (#887). Design: [docs/17-api-governance.md](17-api-governance.md).

Request and response bodies are snake_case on the wire, like every body in this spec. The extra
properties an error `ProblemDetail` carries (`limitKind`, `retryAfterSeconds`, `maxDays`, …) are
camelCase.

### Connectors

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api-connectors` | List connectors. Admins see all org connectors; other roles see only connectors they hold an active permission on, all in one page and unsorted. The admin list is paginated; `sort` accepts `name`, `createdAt` and `id` and ignores any other property; the default is `createdAt,desc` (newest first), and `id,asc` breaks ties. `q` filters by `name` (max 100 characters; see **Text filter** under [General](#general), #1476), for admins and for other roles alike. |
| `GET` | `/api-connectors/secret-providers` | **Admin** (`API_CONNECTOR_MANAGE`). External secret-store providers enabled in this deployment (#1018) — see the response section below. A literal path, never routed as `/{id}`. |
| `GET` | `/api-connectors/{id}` | Get one connector (admin: any; others: must be granted). Secrets never returned — only `auth_method` + `has_credentials`, the `oauth2_*_configured` booleans, the mTLS summary (`mtls_configured`, `mtls_cert_subject`, `mtls_cert_fingerprint_sha256`, `mtls_cert_not_after`) and the age fields `credentials_rotated_at` / `credentials_stale`. |
| `POST` | `/api-connectors` | **Admin.** Create a connector (`201`). Auth secret (if any) is AES-256-GCM encrypted at rest, or stored as a secret reference (#1018). |
| `PUT` | `/api-connectors/{id}` | **Admin.** Update a connector. Omitting `credentials` leaves the stored secret unchanged — except when the request moves `base_url` or `oauth2_token_uri` to another origin (scheme, host or port): then every stored secret that would be sent there (`credentials` and the OAuth2 secrets for `base_url`; the OAuth2 secrets for `oauth2_token_uri`) must be supplied again or cleared in the same request, else `422 API_CONNECTOR_SECRET_REQUIRED` with `field` naming the URL ([docs/17 §1](17-api-governance.md#a-stored-secret-stays-with-its-host)). `pagination_defaults` (#980) sets the connector's default [pagination config](#paginated-fetch-980): omitted = unchanged, `{}` = cleared. `422 API_PAGINATION_CONFIG_INVALID` when it is invalid, `400` for an unknown field in it or an unreadable body. |
| `DELETE` | `/api-connectors/{id}` | **Admin.** Delete a connector (`204`), cascading its schemas and permissions. |
| `POST` | `/api-connectors/{id}/test` | **Admin.** Probe connectivity to the base URL (HTTP for REST/SOAP/GraphQL, TCP for gRPC). For `OAUTH2_CLIENT_CREDENTIALS` connectors it also performs a live token fetch and reports a misconfiguration. Ad hoc only — it never writes health history or touches the scheduled failure streak (#894). A base URL that is, or resolves to, a loopback, link-local or cloud metadata address is reported as a failed test, and a redirect is not followed — a `3xx` is reported as the answer (#1332). |
| `POST` | `/api-connectors/{id}/rotate-credentials` | **Admin** (`API_CONNECTOR_MANAGE`, #1019). Replace a connector's secrets without touching anything else. Body: any of `credentials` (replaces the whole map, as on `PUT`), `oauth2_client_secret`, `oauth2_refresh_token`, `oauth2_password`, and the `mtls_client_cert_pem` + `mtls_client_key` pair — same size limits as `PUT`. Every secret value may be a secret reference (#1018); the certificate may not (it is parsed at write time). `credentials` is ignored on an `auth_method = NONE` connector. Blank or omitted fields are ignored (clearing a secret stays on `PUT`). `200` with the updated connector. Stamps `credentials_rotated_at`, re-arms the stale warning, and drops the cached OAuth2 token and mTLS context. `422 API_CONNECTOR_ROTATION_EMPTY` when no secret field is supplied; `422 API_CONNECTOR_MTLS_INVALID` for a half or non-matching mTLS pair; `400 INVALID_SECRET_REFERENCE` / `400 SECRET_PROVIDER_DISABLED` for a bad reference, as on `PUT`; `404 API_CONNECTOR_NOT_FOUND`. Audited `API_CONNECTOR_CREDENTIALS_ROTATED` with `rotated_fields` — field names, never values. |
| `GET` | `/api-connectors/{id}/health` | **Admin** (`API_CONNECTOR_MANAGE` — probe messages can name internal hosts). Scheduled health of the connector (#894): `{ status, last_probe_at, consecutive_failures, health_check_interval_minutes, recent_checks[] }`, where `recent_checks` holds the 20 newest scheduled probes, newest first, each `{ checked_at, success, message, duration_ms }`. `404 API_CONNECTOR_NOT_FOUND` for a connector outside the caller's organization. |
| `GET` | `/api-connectors/{id}/usage` | Usage and spend of a connector (#973). Query: optional `from` / `to` — ISO dates, UTC, inclusive; default the current UTC month up to today; at most **92** days, and `from` must not be after `to`, otherwise **`422 API_USAGE_RANGE_INVALID`** (problem property `maxDays`). Response `{ connector_id, month_start, month_to_date_spend_micros, monthly_budget_micros, budget_used_percent, cost_per_call_micros, days[] }`, each day `{ date, calls, failed_calls, throttled_calls, spend_micros }` — **every** date in the range, zeros included. `calls` counts every attempted upstream call (executed and failed), `failed_calls` is a subset of it (no HTTP response — a transport, auth or configuration failure; an upstream `4xx` / `5xx` counts as executed), and `throttled_calls` counts rate-limit deferrals — one per refused attempt, so a request re-throttled on retry counts each time — and is not in `calls`. Same visibility as `GET /api-connectors/{id}`: an admin (`QUERY_ADMIN`, as for `GET /api-connectors/{id}`) reads the whole connector; a granted user reads only **their own** daily rows; an ungranted user gets `404 API_CONNECTOR_NOT_FOUND`, never a 403. `month_to_date_spend_micros` and `budget_used_percent` (floored, may exceed 100; `null` when the connector has no budget or no price) are connector-wide for every caller, because the budget is. Spend is micros of one unlabelled accounting unit. Read-only: a budget never blocks an execution, except that a used-up one halts a [recurring series](#recurring-api-requests-979) (#979). |

`CreateApiConnectorRequest` fields: `name` (3–255, required), `protocol`
(`REST`/`SOAP`/`GRAPHQL`/`GRPC`, required), `base_url` (≤2048, required), `default_headers` (map),
`trace_header_mapping` (map — header keys carrying the W3C trace context, #517; default
`{"traceparent":"traceparent","tracestate":"tracestate"}`), `timeout_ms` (≥1), `tls_verify`,
`auth_method` (`NONE`/`API_KEY`/`BEARER_TOKEN`/`BASIC`/`OAUTH2_CLIENT_CREDENTIALS`/`CUSTOM_HEADER`/`MTLS`),
`credentials` (map, write-only), `review_plan_id`, `ai_analysis_enabled`, `ai_config_id`,
`text_to_api_enabled`, `require_review_reads`, `require_review_writes`, `max_response_bytes` (≥1),
`health_check_interval_minutes` (≥1, optional — see **Connector health** below),
`calls_per_minute`, `calls_per_day`, `per_user_share_percent` (≤100), `cost_per_call_micros`,
`monthly_budget_micros` (each ≥0, optional — see **Rate limits and budgets** below). The read view
also returns `default_headers` + `trace_header_mapping`.

`default_headers` is plain configuration: stored unencrypted and returned, with its values, to
everyone who can read the connector, so that the request editor can show what goes out with a call.
A header that carries a credential is therefore refused on create and update with
`422 API_CONNECTOR_HEADER_NOT_ALLOWED` (`header` names it, never a value): `Authorization`,
`Proxy-Authorization`, `Cookie`, `X-API-Key`, `Api-Key`, `ApiKey`, `X-Auth`, `X-Auth-Token`,
`X-Access-Token`, `X-Amz-Security-Token`, `X-Goog-Api-Key`, `Ocp-Apim-Subscription-Key`,
`Private-Token` and `X-Vault-Token`, in any case. Put the credential in `auth_method` +
`credentials` instead (`CUSTOM_HEADER` sends any header), or in a secret connector variable. A
connector saved before this check may still hold such a header; its value is returned only to
`API_CONNECTOR_MANAGE` holders and reads `***` for everyone else, and the connector cannot be saved
again until the header is removed.

**Review plan assignment (AF-579).** `review_plan_id` must reference a review plan belonging to the
caller's organization — a non-existent or cross-org id is rejected with `404 REVIEW_PLAN_NOT_FOUND`
(on both create and update). The assigned plan's `min_approvals_required` governs API requests
routed to review on this connector; without a plan the default is a single approval. On update,
`review_plan_id = null` (or omitted) leaves the assignment unchanged; pass `clear_review_plan: true` to
unassign the plan (persists `review_plan_id = NULL`) — the flag wins over any `review_plan_id` sent in
the same request.

**AI configuration binding.** `ai_config_id` must name an AI configuration of the caller's
organization. Any other id is refused on create and update with `422 ILLEGAL_AI_CONFIG_BINDING` —
the same answer for an id that does not exist and for a configuration of another organization. On
update, `ai_config_id = null` (or omitted) leaves the binding unchanged and is not checked, and
neither is the id already stored. The column has no foreign key, so a configuration deleted later
leaves its id behind: the connector's analyses then fail and its requests go to human review (see
`POST /api-requests/analyze` below), and sending that id back — as the settings form does with
every save — does not fail the update.

**Outbound OAuth2 token sourcing (#506).** When `auth_method = OAUTH2_CLIENT_CREDENTIALS`, the
create/update requests also accept (no new endpoints): `oauth2_token_uri` (≤2048), `oauth2_client_id`
(≤512), `oauth2_client_secret` (≤1024, **write-only**), `oauth2_scopes` (≤1024), `oauth2_audience`
(≤512), `oauth2_refresh_token` (≤4096, **write-only**), `oauth2_username` (≤255), `oauth2_password`
(≤1024, **write-only**), `oauth2_grant_type` (`CLIENT_CREDENTIALS`/`REFRESH_TOKEN`/`PASSWORD`, default
`CLIENT_CREDENTIALS`), `oauth2_client_auth` (`CLIENT_SECRET_BASIC`/`CLIENT_SECRET_POST`, default
`CLIENT_SECRET_BASIC`). On update, omitting a `*_secret`/`*_refresh_token`/`*_password` field leaves the
stored value unchanged. The read view returns the non-secret config plus the booleans
`oauth2_client_secret_configured`, `oauth2_refresh_token_configured`, `oauth2_password_configured` — the
secrets themselves are never returned.

**Client-certificate auth (mTLS, #1017).** The create/update requests also accept (no new endpoints;
validated and stored for any `auth_method`, but presented only when `auth_method = MTLS`) `mtls_client_cert_pem` (≤65536; PEM, the leaf certificate first followed by
any chain) and `mtls_client_key` (≤16384, **write-only**; a PEM PKCS#8 RSA or EC key, or a PKCS#1
`RSA PRIVATE KEY`). The two are supplied together: one without the other, an unparseable certificate,
an unsupported key (SEC1 `EC PRIVATE KEY`, encrypted PKCS#8) or a key that does not match the leaf
certificate is `422 API_CONNECTOR_MTLS_INVALID` with a `reason`. On update, omitting both leaves the
stored material unchanged and sending both as empty strings clears it. The read view returns
`mtls_configured` and, when a certificate is stored, `mtls_cert_subject`,
`mtls_cert_fingerprint_sha256` (lowercase hex over the leaf's DER) and `mtls_cert_not_after` — the key
is never returned. An `MTLS` connector without material **fails closed**: execution marks the request
`FAILED` and test connection reports failure; nothing is sent without the certificate. mTLS applies to
the upstream HTTP call (REST / SOAP / GraphQL) and to a schema `source_url` fetch (upload, filter
preview, refresh) whose URL has the connector `base_url`'s scheme, host and port (#1406) — such a fetch
without material is `422 API_SCHEMA_FETCH_ERROR`; a schema URL on another origin is fetched without the
certificate. It does not apply to the OAuth2 token endpoint or the gRPC TCP probe. `tls_verify = false` is honoured for every HTTP connector (REST / SOAP / GraphQL): the server certificate and hostname
are not verified on the upstream call (the OAuth2 token endpoint is always verified).

**Connector health (#891, #894).** The connector read view also returns
`health_check_interval_minutes` (`null` = not monitored), `last_probe_status`
(`UNKNOWN`/`HEALTHY`/`UNHEALTHY`, `UNKNOWN` until a probe has run) and `last_probe_at`. Create and
update accept `health_check_interval_minutes` (≥ 1 minute; `0` or less is `400`) to opt the connector
into the scheduled probe. On update it follows the null-means-unchanged rule, so turning monitoring
off is `clear_health_check: true`. That flag wins over any `health_check_interval_minutes` sent in the
same request, and it also resets `last_probe_status` to `UNKNOWN`, `last_probe_at` to `null` and the
failure streak to `0`. `last_probe_status`, `last_probe_at` and the failure streak are written only by
the scheduled probe — a connector update never changes them.

**Credential age and rotation (#1019).** The read view also returns `credentials_rotated_at`
(when the connector's secrets were last set — on create when any secret is supplied, on `PUT` when a
non-blank secret is sent, on `POST /api-connectors/{id}/rotate-credentials`; `null` for a connector created without secrets; connectors that
existed before V212 with an auth method were backfilled from `created_at`, whether or not they hold a
secret) and
`credentials_stale`, computed at read time: `true` when the auth method is not `NONE`, the connector
holds at least one secret stored by AccessFlow (not a secret reference), and `credentials_rotated_at`
is older than `ACCESSFLOW_APIGOV_SECRET_MAX_AGE` (default 90 days). A connector whose secrets are all
references is never stale — the secret store owns their rotation. The scheduled
`ApiConnectorSecretAgeJob` sends one `API_CONNECTOR_SECRET_STALE` notification per stale episode; the
next secret change re-arms it.

**Secret-store references (#1018).** Every write-only connector secret — each value of the
`credentials` map, `oauth2_client_secret`, `oauth2_refresh_token`, `oauth2_password` and
`mtls_client_key` — may be a secret reference with the datasource grammar (AF-448):
`vault:<mount>/<path>#<field>`, `aws:<name-or-arn>[#jsonField]` or `azure:<secret-name>`. A value
with one of those lowercase prefixes is validated on create/update and stored **as the reference**
(a malformed one is `400 INVALID_SECRET_REFERENCE`, a provider not enabled in the deployment
`400 SECRET_PROVIDER_DISABLED`); any other value is AES-256-GCM ciphertext as before. The
`credentials` map stays one encrypted blob whose values may each be references.

- **When a reference is resolved.** `credentials` values on every execution and on test connection;
  the OAuth2 secrets on every token fetch (execution on a cache miss or after an upstream `401`, and
  test connection); `mtls_client_key` whenever the mTLS `SSLContext` is built (execution, test
  connection, the scheduled health probe), which is then reused for
  `ACCESSFLOW_APIGOV_MTLS_CONTEXT_TTL`. Nothing resolved is cached by the connector; the OAuth2 access
  token stays cached in Redis. Test connection reports an unresolvable `credentials` reference as a
  failed result naming the provider, without probing. The scheduled health probe resolves only the
  mTLS key.
- **Failure.** A `credentials` or OAuth2 reference that cannot be resolved marks the request `FAILED`
  with `The connector secret could not be resolved from the <provider> secret store; the call was not
  sent`; an unresolvable mTLS key surfaces as the existing unusable-mTLS-material message. The secret
  value never appears.
- **Audit.** Each resolve writes `API_CONNECTOR_SECRET_RESOLVED` or
  `API_CONNECTOR_SECRET_RESOLUTION_FAILED` on the connector.
- **mTLS write path.** For a referenced `mtls_client_key` only the certificate is parsed at write
  time — the key/certificate match is checked when the key is first resolved, and a mismatch fails
  closed like any other unusable mTLS material.

### GET /api-connectors/secret-providers — Response 200

External secret-store providers enabled in this deployment (#1018), stable order `vault`, `aws`,
`azure`; empty array when none is configured. Requires `PERM_API_CONNECTOR_MANAGE`. Intended for the
connector form's secret-reference hints (#1020); no UI consumes it yet.

```json
{
  "providers": ["vault", "aws"]
}
```

**Rate limits and budgets (#971, epic #970).** Create, update and the read view carry five optional
fields: `calls_per_minute`, `calls_per_day`, `per_user_share_percent`, `cost_per_call_micros` and
`monthly_budget_micros` — cost is an integer number of micros of one unlabelled accounting unit, with
no currency. A field absent from the read view (responses omit nulls) means unlimited. Each field is
`≥ 0` and the share is at most `100` (a negative value, or a share above `100`, is `400`). On
create, `0` or an omitted field stores no limit; on update, an omitted field is unchanged and `0`
clears the limit — there is no `clear_*` flag. A price
of `0` is stored as no price, so the connector contributes no spend and has no budget percentage. The
rate limits are enforced when an approved request executes (`429 API_CONNECTOR_QUOTA_EXCEEDED` on
`POST /api-requests/{id}/execute`, #972); the price and budget feed `GET /api-connectors/{id}/usage`
and the budget routing conditions, and **a budget never blocks a call** (#973), except that a used-up
one halts a [recurring series](#recurring-api-requests-979) (#979). See
[docs/17 §10](17-api-governance.md#10-rate-limits-quotas--call-budgets-epic-970).

### Schemas & operations

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/api-connectors/{id}/schemas` | **Admin.** Upload + parse a schema (`schema_type` ∈ `OPENAPI`/`WSDL`/`GRAPHQL_SDL`/`GRPC_PROTO`/`POSTMAN_COLLECTION`). Three ingestion modes (#517): paste `raw_content`, upload a file (frontend reads it into `raw_content`), or set `source_url` (server fetches it, http(s), bounded size/timeout, with the connector's mTLS certificate and `tls_verify` when the URL is on the `base_url` origin — `422 API_SCHEMA_FETCH_ERROR` on failure, including a same-origin fetch on an `MTLS` connector without material). Parses immediately into a normalized operation catalog; `422 API_SCHEMA_PARSE_ERROR` on parse failure. Optional `filter` object (AF-614) narrows the governed catalog at import — see **Operation import filter** below. Optional `refresh_interval_minutes` (≥ 1, #893) opts a `source_url` schema into the scheduled refresh; sending it without a `source_url` is `422 API_SCHEMA_NOT_REFRESHABLE`. At least one of `raw_content` / `source_url` is required (`400` otherwise). See **Postman collection import** below for the `POSTMAN_COLLECTION` specifics (#612). |
| `POST` | `/api-connectors/{id}/schemas/preview` | **Admin** (AF-614). Dry-runs the same body's `filter` against the parsed document **without persisting**. Returns `{ total_count, kept_count, excluded[] }` so the admin sees what a pattern drops before committing. |
| `GET` | `/api-connectors/{id}/schemas` | List a connector's uploaded schemas (raw content not echoed). Same visibility as `/operations`: a caller without `QUERY_ADMIN` or `API_CONNECTOR_MANAGE` must hold an active permission on the connector, else `404`. `source_url` and `last_refresh_error` are returned only to `API_CONNECTOR_MANAGE` holders (the URL may carry a token, and the error quotes it); other callers get them omitted. Each row carries `operation_count` (post-filter), `total_operation_count` (pre-filter), `operation_filter` (null when unset), `detected_auth_method` (the auth type the document itself declared — Postman collections carry one; `null` for every other schema type), and the read-only refresh fields (#891) `refresh_interval_minutes` (`null` = never refreshed), `current_revision_id`, `last_refresh_at`, `last_refresh_error` (#893 — see **Schema refresh & drift** below). |
| `PUT` | `/api-connectors/{id}/schemas/{schemaId}/filter` | **Admin** (AF-614). Replaces a schema's operation filter **without re-uploading the document** and recomputes `operation_count` from the stored full catalog. Body is the filter object. |
| `DELETE` | `/api-connectors/{id}/schemas/{schemaId}` | **Admin.** Delete a schema (`204`). |
| `GET` | `/api-connectors/{id}/operations` | The **governed** operation catalog from the connector's latest schema (post-filter) — `operation_id`, `verb`, `path`, `summary`, `write` (read/write classification), plus `tags` / `deprecated` (OpenAPI-only, null elsewhere), and `pagination` / `pagination_source` (#980, the resolved config; `pagination` is absent when the source is `NONE`). Filtered-out operations are unreachable here, and therefore also from `/api-editor`, text-to-API, and the `allowed_operations` grant picker. |
| `GET` | `/api-connectors/{id}/operations/pagination?operation_id=…` | The pagination config that applies to one operation and where it comes from (#980, see [Paginated fetch](#paginated-fetch-980)). Same visibility as `/operations`. An operation with no config, an unknown one included, answers `200` with `source: NONE`. |
| `PUT` | `/api-connectors/{id}/operations/pagination?operation_id=…` | **Admin** (`API_CONNECTOR_MANAGE`, #980). Create or replace the operation's own config. `200` with the stored override. `422 API_PAGINATION_CONFIG_INVALID` when the config is incomplete or out of range, or the connector has a schema and the operation is not in its catalog; `400` for an unknown field or an unreadable value. Audited `API_CONNECTOR_PAGINATION_UPDATED`. |
| `DELETE` | `/api-connectors/{id}/operations/pagination?operation_id=…` | **Admin** (#980). Remove the operation's own config, so the connector default applies again (`204`, also when there was none). Audited `API_CONNECTOR_PAGINATION_DELETED` when a config was removed. |
| `GET` | `/api-connectors/{id}/operations/pagination-overrides` | **Admin** (#980). Every per-operation config on the connector: `id`, `operation_id`, `config`, `orphaned`, `created_at`, `updated_at`. `orphaned` is `true` when the operation is not in the governed catalog, which includes a connector with no schema; the config is kept, and still applies to a request that names the operation. |
| `POST` | `/api-connectors/{id}/schemas/{schemaId}/refresh` | **Admin** (#893). Re-fetches the schema's `source_url` now and records drift — never changes the governed catalog, except through the schema's `auto_accept_additions` opt-in (#1329). `200` with `{ revision_id, finding_count, unchanged, auto_accepted }` (`auto_accepted` is `true` when the opt-in made the revision the governed catalog) (`revision_id` is `null` and `unchanged` is `true` when the fetched catalog equals the current catalog, or matches a known revision with nothing new to report — it still has an open finding, or an admin dismissed every finding it would raise). `422 API_SCHEMA_NOT_REFRESHABLE` when the schema has no `source_url`; `422 API_SCHEMA_FETCH_ERROR` / `API_SCHEMA_PARSE_ERROR` when the upstream cannot be read — the failure is also stored on `last_refresh_error`, and produces no revision and no finding. |
| `PUT` | `/api-connectors/{id}/schemas/{schemaId}/refresh-policy` | **Admin** (#893). Body `{ refresh_interval_minutes, auto_accept_additions }` (`refresh_interval_minutes` ≥ 1, `null` disables the scheduled refresh; `auto_accept_additions` boolean, #1329 — the PUT is total, so an omitted or `null` value turns it **off**). `200` with the schema view, which carries `auto_accept_additions`. `422 API_SCHEMA_NOT_REFRESHABLE` when the schema has no `source_url`. Audited as `API_SCHEMA_UPLOADED` with `action=refresh_policy_updated` and `auto_accept_additions` in the metadata. |
| `GET` | `/api-connectors/{id}/schemas/{schemaId}/revisions` | **Admin** (#893). The schema's fetched revisions, newest first: `id`, `schema_id`, `content_hash`, `operation_count` (full catalog), `fetched_at`, `last_seen_at`, `accepted_at`, `accepted_by`, `auto_accepted` (`true` when the schema's auto-accept opt-in accepted it — `accepted_at` set, `accepted_by` `null`; #1329). Raw content is not echoed. |
| `POST` | `/api-connectors/{id}/schemas/{schemaId}/revisions/{revisionId}/accept` | **Admin** (#893). The **only** way a fetched revision becomes the governed catalog: overwrites the schema row in place (same schema id, operation filter kept, `operation_count` recomputed through it), stamps `current_revision_id`, and marks every `OPEN` finding of the schema `ACCEPTED`. `200` with the updated schema view. `404 API_SCHEMA_REVISION_NOT_FOUND` when the revision is unknown or belongs to another schema; `409 API_SCHEMA_REVISION_ALREADY_ACCEPTED` when the revision already **is** the governed catalog (an earlier revision may be accepted again, e.g. after an upstream rollback). Audited `API_SCHEMA_REVISION_ACCEPTED`. |
| `GET` | `/api-connectors/{id}/drift-findings` | **Admin** (#893). Drift findings across every schema of the connector, newest first; optional `?status=OPEN\|ACCEPTED\|DISMISSED`. Each finding: `id`, `schema_id`, `revision_id`, `kind` (`OPERATION_ADDED`/`OPERATION_REMOVED`/`SHAPE_CHANGED`/`DEPRECATED`/`CLASSIFICATION_FLIPPED`), `operation_id`, `before` / `after` (the operation on each side, `null` where absent), `affected_grant_count` and `affected_user_grant_ids` / `affected_group_grant_ids` (`OPERATION_REMOVED` only: the user and group grants whose `allowed_operations` names the removed id — read-only, never modified), `status`, `created_at`, `resolved_at`, `resolved_by`. |
| `POST` | `/api-connectors/{id}/drift-findings/{findingId}/dismiss` | **Admin** (#893). Marks an `OPEN` finding `DISMISSED` (`204`; a finding that is no longer `OPEN` is left as is) and records the caller as `resolved_by`. The dismissal sticks: a later refresh that sees the same revision again does not raise the same kind of finding on the same operation until a revision is accepted (#1309). `404 API_SCHEMA_DRIFT_FINDING_NOT_FOUND`. Audited `API_SCHEMA_DRIFT_DISMISSED` only when the finding was still `OPEN`. |

#### Paginated fetch (#980)

An operation with a pagination config is fetched page by page when an approved request runs, and the
pages are merged into **one** response snapshot. The behaviour is described in
[docs/17 → "Paginated fetch"](17-api-governance.md#paginated-fetch-980); this is the config.

The operation is a query parameter, not a path segment, because an operation id may contain slashes
(`GET /users/{id}` for an OpenAPI operation without an `operationId`).

```json
PUT /api-connectors/{id}/operations/pagination?operation_id=listInvoices
{
  "strategy": "CURSOR",
  "cursor_path": "meta.next_cursor",
  "cursor_param": "cursor",
  "items_path": "data",
  "max_pages": 20
}
```

| Field | Strategy | Rule |
|---|---|---|
| `strategy` | all | Required: `CURSOR`, `OFFSET` or `LINK_HEADER`. |
| `cursor_path` | `CURSOR` | Required. Dot-path of the next cursor in the response body. |
| `cursor_param` | `CURSOR` | Required. Query parameter that carries the cursor on the next call. |
| `offset_param` / `limit_param` | `OFFSET` | Required. Query parameters for the offset and the page size. They must differ. |
| `page_size` | `OFFSET` | Required, 1–1000. Not above the API's own maximum: a page shorter than this ends the fetch as complete. |
| `items_path` | all | Optional. Dot-path of the item array; the pages' arrays are joined. Without it, pages that are arrays are joined and object pages become an array of page bodies. |
| `max_pages` | all | Optional, 1 up to `ACCESSFLOW_APIGOV_PAGINATION_MAX_PAGES` (default 50). Omitted = that ceiling. |

A dot-path is plain field names joined by dots (`meta.next_cursor`), not a JSONPath expression. Text
fields hold at most 255 characters. A field the strategy does not use is ignored and not stored.
`pagination_defaults` on `PUT /api-connectors/{id}` takes the same object under the same rules, and the
connector read view returns it.

`source` / `pagination_source` says which config applies: `OPERATION` (the operation's own), else
`CONNECTOR` (the default), else `NONE`. **The connector default applies only on a REST connector, to
operations the catalog classifies as reads**, and at execution only to a request that sends a `GET`, so a
write is never repeated because of a default. A write is paginated only by a config of its own.

```json
GET /api-connectors/{id}/operations/pagination?operation_id=listInvoices
{
  "operation_id": "listInvoices",
  "source": "OPERATION",
  "config": { "strategy": "CURSOR", "cursor_path": "meta.next_cursor", "cursor_param": "cursor", "items_path": "data", "max_pages": 20 }
}
```

#### Schema refresh & drift (#893)

A schema uploaded by `source_url` can opt into a scheduled refresh with `refresh_interval_minutes`.
`ApiSchemaRefreshJob` re-fetches each due schema (same http(s)-only, 15 s, 5 MiB bounds as upload),
parses it, and hashes the full parsed catalog. A catalog equal to the current one stores nothing and resolves any drift finding still open (the upstream has come back). A catalog seen before reuses its revision (its `last_seen_at` is bumped) and is diffed again unless it still has an open finding. So a steady drifted upstream is reported once, and an upstream that comes back to the governed document and drifts again is reported again each time — whether or not an admin accepted a revision in between (#1309). Findings an admin dismissed on that revision since the last accept are not raised again; findings the system closed when the upstream came back are. The schema's `last_refresh_at` moves on every attempt, which is how to tell the job ran. A new hash is
stored as a revision, and the schema's operation filter is applied to **both** the current catalog
and the revision before they are diffed — so an operation the filter hides never produces a finding.
The governed catalog, `GET /operations`, and every grant stay exactly as they were until an admin
accepts the revision — or, on a schema with `auto_accept_additions` (#1329), until a refresh whose full,
unfiltered diff is only added read operations accepts it with no admin. A failed fetch or parse records `last_refresh_error` and produces nothing else:
an upstream outage is not drift.

The six #893 endpoints (refresh, refresh-policy, revisions, accept, drift-findings, dismiss) require `API_CONNECTOR_MANAGE` and are scoped to the caller's organization
(a connector in another organization is `404 API_CONNECTOR_NOT_FOUND`).

#### Operation import filter (AF-614)

Real-world OpenAPI documents carry operations nobody should reach through AccessFlow
(`/internal/**`, `/actuator/**`, deprecated endpoints). The filter is declared per schema and
evaluated per operation as: **keep when every non-empty include dimension matches AND no exclude
dimension matches — exclude wins.**

```json
{
  "schema_type": "OPENAPI",
  "raw_content": "openapi: 3.0.0\n...",
  "filter": {
    "exclude_paths": ["/internal/**", "/actuator/**"],
    "include_paths": [],
    "exclude_verbs": ["DELETE"],
    "exclude_operation_ids": ["internal_*"],
    "exclude_tags": ["internal"],
    "exclude_deprecated": true
  }
}
```

- `*_paths` / `*_operation_ids` are **globs** (`*` matches any run of characters, including `/`).
- `*_verbs` / `*_tags` are exact, case-insensitive matches.
- `exclude_deprecated` honours the OpenAPI `deprecated: true` flag.
- Tags and `deprecated` are OpenAPI-only; for GraphQL SDL / WSDL / gRPC proto the operation-id glob
  is the load-bearing dimension (`path` is synthesized).
- Each list is capped at 100 entries and each pattern at 200 characters (`400` otherwise).
- An absent or empty filter is exactly the pre-AF-614 behaviour.

The document itself is always stored complete in `parsed_operations`, so the filter is re-editable
via `PUT .../filter` without re-fetching a remote `source_url`. `API_SCHEMA_UPLOADED` audit metadata
records the filter, `total_operation_count`, and `excluded_count` for both upload and filter edits.

#### Postman collection import (#612)

`schema_type=POSTMAN_COLLECTION` accepts a **Postman Collection v2.x export** (v2.0 and v2.1; a v1
export is rejected `422` with a reason pointing at Postman's Collection v2.1 export). A public
collection link is a natural `source_url`.

| Postman v2.x | `ApiOperation` |
|---|---|
| folder path + `item[].name`, slugified and `/`-joined | `operationId` — e.g. `billing/invoices/create-invoice` |
| `item[].request.method` | `verb` |
| `url.path[]` (else `url.raw` with scheme+host stripped) | `path` |
| `item[].request.description` | `summary` |
| verb ∈ `GET`/`HEAD`/`OPTIONS` | `write=false`, else `true` |
| `item[].request.body` (raw JSON / urlencoded / formdata) | `requestSchema` — **inferred** |
| first `item[].response[].body` | `responseSchema` — **inferred**, null when no example is saved |

- **Fidelity gap.** Postman carries *examples, not schemas*, so `requestSchema`/`responseSchema` are
  inferred from the example payloads (JSON shape → types) rather than declared. They are less
  precise than an OpenAPI document; the upload UI states this.
- **Folders flatten** into the `operationId`; `ApiOperation` is unchanged. Colliding names get a
  deterministic `-2`/`-3` suffix so ids are stable across re-imports.
- **Variables.** Collection-level `variable[]` values are substituted; every remaining `{{var}}`
  normalizes to a `{var}` path template, as does Postman's `:id` path-param form. The connector's
  own `base_url` is the admin's to set — an Environment export is not consumed.
- **Auth.** The collection's declared auth *type* maps onto `ApiAuthMethod` (`apikey`→`API_KEY`,
  `bearer`/`jwt`→`BEARER_TOKEN`, `basic`→`BASIC`, `oauth2`→`OAUTH2_CLIENT_CREDENTIALS`,
  `noauth`→`NONE`) and is surfaced as `detected_auth_method`. **No credential value is ever read or
  stored** — exports frequently contain live tokens, and the admin re-enters credentials through the
  connector's own authentication settings.
- **`event` blocks** (arbitrary pre-request/test JavaScript) are ignored entirely: never stored,
  never evaluated, never fed to the AI analyzer. The document persisted as the schema's raw content
  is a **redacted** copy with every `event` block and every auth credential array removed.
- **Bounds.** A collection over 5 MiB or defining more than 2000 requests is rejected `422`.
- Read/write classification drives the existing `require_review_reads` / `require_review_writes`
  connector gates unchanged, and the import filter applies exactly as it does to other formats
  (`tags`/`deprecated` are OpenAPI-only, so the operation-id glob is the load-bearing dimension).

### Permissions ("share with team")

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api-connectors/{id}/permissions` | **Admin.** List per-user grants on the connector. |
| `POST` | `/api-connectors/{id}/permissions` | **Admin.** Grant/update a user's access (`201`): `user_id`, `can_read`, `can_write`, `can_break_glass`, `expires_at` (JIT), `allowed_operations` (subset), `restricted_response_fields` (dot-paths masked in responses). Over the permission of an active access request, a grant with no `expires_at` or a later one than the request's stays when the request ends; one that ends no later is removed when the request is revoked. |
| `PUT` | `/api-connectors/{id}/permissions/{permissionId}` | **Admin.** Update an existing grant in place (`200`): same body as `POST` **minus** `user_id` (the target user is fixed by the permission id, so `created_by`/`created_at` provenance is preserved). Removing or extending `expires_at` keeps the permission when the access request it came from ends, as for `POST`. `404 API_CONNECTOR_PERMISSION_NOT_FOUND` when the permission is missing or belongs to a different connector. |
| `DELETE` | `/api-connectors/{id}/permissions/{permissionId}` | **Admin.** Revoke a grant (`204`). |
| `GET` | `/api-connectors/{id}/permissions/groups` | **Admin.** List group-based access grants on the connector (AF-530). Each row carries `group_id`, `group_name`, `member_count`. |
| `POST` | `/api-connectors/{id}/permissions/groups` | **Admin.** Grant/update a user group's access (`201`, upsert by `(connector, group)`): same body as the per-user grant with `group_id` in place of `user_id`. `404 USER_GROUP_NOT_FOUND` when the group is missing or in another org. Members inherit the grant; effective access is the most-permissive union of a user's direct grant and every unexpired group grant (`allowed_operations` unioned, `restricted_response_fields` intersected). |
| `PUT` | `/api-connectors/{id}/permissions/groups/{permissionId}` | **Admin.** Update an existing group grant in place (`200`): same body as the group `POST` **minus** `group_id` (the target group is fixed by the permission id, so `created_by`/`created_at` provenance is preserved). `404 API_CONNECTOR_PERMISSION_NOT_FOUND` when the permission is missing or belongs to a different connector. |
| `DELETE` | `/api-connectors/{id}/permissions/groups/{permissionId}` | **Admin.** Revoke a group grant (`204`). |

### Connector response masking & classification (AF-518)

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api-connectors/{connectorId}/masking-policies` | **Admin.** List connector-level response-masking policies. Returns `{ content: [...] }`. |
| `POST` | `/api-connectors/{connectorId}/masking-policies` | **Admin.** Create a masking policy (`201`): `matcher_type` (`SCHEMA_FIELD`/`JSON_PATH`/`XML_PATH`/`REGEX`), `operation_id` (required for `SCHEMA_FIELD`), `field_ref`, `strategy` (`masking_strategy`), `strategy_params`, `reveal_to_roles`/`reveal_to_group_ids`/`reveal_to_user_ids`, `enabled`. `422 ILLEGAL_API_MASKING_POLICY` on a bad matcher / params / reveal target, and on a `field_ref` whose syntax the masker cannot evaluate (#1110): an `XML_PATH` that is not an XPath 1.0 expression selecting a node-set (e.g. `//user[`, `count(//ssn)`, a namespace prefix such as `//ns:ssn`, or a `$variable`), or a `REGEX` that `java.util.regex.Pattern` cannot compile. A `SCHEMA_FIELD`/`JSON_PATH` ref must be a dot-path of field names (`customer.ssn`, arrays are descended automatically): a leading `$`, `[ ]`, `*`, an empty part or a part padded with whitespace is refused, since such a ref would match nothing. The `detail` names the offending expression. |
| `PUT` | `/api-connectors/{connectorId}/masking-policies/{policyId}` | **Admin.** Update a masking policy. Same validation and `422 ILLEGAL_API_MASKING_POLICY` cases as create. |
| `DELETE` | `/api-connectors/{connectorId}/masking-policies/{policyId}` | **Admin.** Delete a masking policy (`204`). |
| `GET` | `/api-connectors/{connectorId}/classification-tags` | **Admin.** List data-classification tags. Returns `{ content: [...] }`. |
| `POST` | `/api-connectors/{connectorId}/classification-tags` | **Admin.** Tag a response field (`201`): `matcher_type`, `operation_id`, `field_ref`, `classifications` (≥1 of PII/PCI/PHI/GDPR/FINANCIAL/SENSITIVE), `note`, `apply_masking`. One tag per classification; `apply_masking` idempotently derives a masking policy. Returns `{ content: [...] }`. |
| `DELETE` | `/api-connectors/{connectorId}/classification-tags/{tagId}` | **Admin.** Remove a classification tag (`204`; keeps the derived masking policy). |
| `GET` | `/api-connectors/{connectorId}/classification-tags/derivation-preview` | **Admin.** Preview the aggregated review posture + masking suggestions implied by the connector's tags (suggested, never auto-applied). |

### API routing policies (#1330)

Base path `/api/v1/admin/api-routing-policies`, **`API_CONNECTOR_MANAGE`**, org-scoped. Ordered rules
evaluated after AI analysis: the **first enabled policy by ascending `priority` whose conditions all
match** decides how the call is routed (equal priorities are ordered by `created_at`, then `id`). A
policy with a `connector_id` applies to that connector only; one without applies to every connector
in the organization.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/api-routing-policies` | List the org's policies in evaluation order (not paginated). With `?connector_id=` it returns that connector's policies **plus** the org-wide ones — the set routing actually evaluates for the connector. `404 API_CONNECTOR_NOT_FOUND` for an unknown or foreign connector. |
| `GET` | `/admin/api-routing-policies/{id}` | Get one policy. `404 API_ROUTING_POLICY_NOT_FOUND`. |
| `POST` | `/admin/api-routing-policies` | Create (`201`, `Location` header). `422 ILLEGAL_API_ROUTING_POLICY` (an approval count that contradicts the action), `404 API_CONNECTOR_NOT_FOUND`. |
| `PUT` | `/admin/api-routing-policies/{id}` | **Replace** the policy: every field is taken from the body, so a null `connector_id` makes it org-wide and an omitted `conditions` clears them. Requires the `version` last read; a stale one is `409 API_ROUTING_POLICY_CONCURRENT_UPDATE`. Same `422 ILLEGAL_API_ROUTING_POLICY` and `404 API_CONNECTOR_NOT_FOUND` cases as create, plus `404 API_ROUTING_POLICY_NOT_FOUND`. |
| `DELETE` | `/admin/api-routing-policies/{id}` | Delete (`204`). `404 API_ROUTING_POLICY_NOT_FOUND`; `409 API_ROUTING_POLICY_CONCURRENT_UPDATE` when it loses a race with a concurrent save. |

Body:

```json
{
  "connector_id": "9d1f…",
  "name": "Stop calls once the budget is spent",
  "action": "AUTO_REJECT",
  "required_approvals": null,
  "priority": 10,
  "enabled": true,
  "conditions": {
    "write": true,
    "verbs": ["POST", "DELETE"],
    "operations": ["createInvoice"],
    "min_risk_level": "HIGH",
    "budget_exhausted": true,
    "min_budget_used_percent": 80
  },
  "version": 3
}
```

| Field | Rule |
|---|---|
| `name` | Required, 1–255. |
| `connector_id` | Optional. Must be a connector of the caller's organization, else `404 API_CONNECTOR_NOT_FOUND` (never `403`). |
| `action` | Required: `AUTO_APPROVE` / `AUTO_REJECT` / `REQUIRE_APPROVALS` / `ESCALATE`. |
| `required_approvals` | ≥ 1 (a `0` is a `400`). Required for `REQUIRE_APPROVALS` (the approver count, replacing the plan's) and `ESCALATE` (added to the plan's minimum) — missing is `422 ILLEGAL_API_ROUTING_POLICY`. Ignored and stored as null for `AUTO_APPROVE` / `AUTO_REJECT`. |
| `priority` | ≥ 0, default `100` on create, required on update. Not unique. |
| `enabled` | Default `true` on create, required on update. |
| `version` | `PUT` only, required. |

`conditions` is a flat object; **every present key is AND-ed, an absent key is unconstrained**, and
`{}` (or no `conditions`) matches every call:

| Key | Meaning |
|---|---|
| `write` | `true` matches mutating calls, `false` read-only ones. |
| `verbs` | Any-of, compared case-insensitively against the verb the call carries: an HTTP verb for REST, `query` / `mutation` for GraphQL, the method or operation name for gRPC and SOAP. ≤ 50 entries, each ≤ 255 characters (`400` past either). HTTP verbs are stored upper-case, any other verb as sent. The value is not checked against a list, so a verb no call carries is accepted and never matches — the decision trace shows that. |
| `operations` | Any-of schema operation ids, case-insensitive. ≤ 100 entries, each ≤ 255 characters. Not checked against the connector's catalog — an org-wide policy has none. |
| `min_risk_level` | Inclusive floor (`LOW`/`MEDIUM`/`HIGH`/`CRITICAL`). Never matches a call with no AI risk level. |
| `budget_exhausted` | `true` matches a connector at or past 100 % of its monthly budget; `false` one under it, or with no budget or price. |
| `min_budget_used_percent` | ≥ 1. Matches only a budgeted, priced connector at or past that percentage. |

The keys are typed, and an unrecognized field anywhere in the body — a misspelled condition key, a
misspelled `connector_id` — is `400` rather than ignored, because an ignored key would leave a
policy that silently matches every call, or every connector. A body that cannot be bound at all (an
unknown `action` or `min_risk_level`, a non-UUID `connector_id`) is `400 VALIDATION_ERROR`.
Responses echo the body plus `id`, `created_at`, `updated_at`, `version` and
`unknown_condition_keys`: the stored condition keys of a row written outside this API that the typed
fields cannot carry — a key routing does not know, or a known key with a value of the wrong type.
It is `["conditions"]` when the stored value is not a JSON object at all (`[]`, `null`, a string).
**Such a policy matches every call**: routing finds no condition in it, exactly as it finds none in
an unknown key, so treat a flagged `AUTO_APPROVE` or `AUTO_REJECT` row as live, not inert. The keys
are reported, not preserved — saving the policy rewrites `conditions` from the typed fields.

Every write is audited (`API_ROUTING_POLICY_CREATED` / `_UPDATED` / `_DELETED`, resource
`api_routing_policy`). Use [`POST /admin/api-call-simulations`](#decision-traces-for-api-calls-and-deployments-af-967) to
check what a policy does before relying on it.

### API call templates (#978)

Base path `/api/v1/api-call-templates`. Saved API calls a user can load back into the API editor. A
template belongs to its creator, may be pinned to one connector, and is `PRIVATE` (only the owner sees
it) or `TEAM` (every user in the organization can read it). Only the owner may change, restore or
delete one. Loading a template submits nothing: the call still goes through `POST /api-requests` and
its review.

A template stores the **composition only**. Variable overrides, a justification, a schedule and a
recurrence are never stored, and a body that carries one of them, or any other unrecognized top-level
field, is refused with `400`. An unrecognized key inside a `form_fields` entry is ignored, as it is on
`POST /api-requests`.

Creating a template requires **`QUERY_SUBMIT_DML`**, the permission that opens the API editor. The
other endpoints need only a signed-in user; the visibility and ownership rules decide the rest.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api-call-templates` | Page of the templates the caller may read: their own plus every `TEAM` template in the organization, most recently updated first. |
| `POST` | `/api-call-templates` | Create a template owned by the caller (`201`, `Location` header). |
| `GET` | `/api-call-templates/{id}` | Get one template. |
| `PUT` | `/api-call-templates/{id}` | **Replace** the template (owner only): an omitted optional field is cleared, so omitting `connector_id` removes the pin. |
| `DELETE` | `/api-call-templates/{id}` | Delete the template and its version history (`204`, owner only). |
| `GET` | `/api-call-templates/{id}/versions` | Page of version snapshots, newest first. |
| `GET` | `/api-call-templates/{id}/versions/{versionId}` | Get one snapshot. |
| `POST` | `/api-call-templates/{id}/versions/{versionId}/restore` | Restore the template to an earlier version (`200` with the updated template, owner only). |

**List query parameters:** `q` (text in the name or description; see **Text filter** under [General](#general)), `visibility`
(`PRIVATE` or `TEAM`), `connector_id` (the pinned connector), `tag` (exact, case-sensitive), `page`
(default 0) and `size` (default 20, max 100; a larger value is lowered to 100). The order is fixed, so
`sort` is ignored here and on the version list.

Body of `POST` and `PUT`:

```json
{
  "name": "Weekly open orders",
  "description": "Every order still open on Monday.",
  "tags": ["finance", "weekly"],
  "visibility": "TEAM",
  "connector_id": "9d1f…",
  "operation_id": "listOrders",
  "verb": "GET",
  "request_path": "/orders",
  "request_headers": { "Accept": "application/json" },
  "query_params": { "status": "open" },
  "body_type": "NONE",
  "request_content_type": null,
  "request_body": null,
  "form_fields": [],
  "binary_filename": null
}
```

| Field | Rule |
|---|---|
| `name` | Required, at most 128 characters. Trimmed. Unique per owner, ignoring case. |
| `description` | At most 1000 characters. |
| `tags` | At most 10, each at most 32 characters. Trimmed; blanks and duplicates are dropped. |
| `visibility` | Required: `PRIVATE` or `TEAM`. |
| `connector_id` | Optional. Must be a connector of the caller's organization. |
| `operation_id` | Optional. When a connector is pinned and has an operation catalog, the operation must be in it. |
| `verb` | Required, at most 16 characters. |
| `request_path` | Required. |
| `body_type` | Default `RAW`. The remaining composition fields are those of `POST /api-requests`, with the same body limit, `ACCESSFLOW_APIGOV_MAX_REQUEST_BODY_BYTES`. A body field the type does not use is stored too, and held to the same limit. |

The template is checked against the connector, not against the caller's grant on it. Permission, the
operation allow-list and the request path's origin are checked when the call is submitted.

A template response echoes the body plus `id`, `organization_id`, `owner_id`, `owner_display_name`,
`version_number` (the latest recorded version), `editable` (`true` for the owner), `created_at` and
`updated_at`. Null fields are omitted. Remove those extra fields before sending a fetched template back
in a `PUT`, which refuses them like any other unrecognized field.

**Versions.** Creating a template records version 1. An update records the next version only when
something changed. Saving identical content adds no version, but it still moves `updated_at` and is
audited. Restoring applies the snapshot and records
a new version, so history is never removed. A snapshot carries the same fields as the template, with
`template_id`, `version_number`, `change_type` (`CREATED`, `UPDATED` or `RESTORED`), `author_id`,
`author_display_name` and `created_at`. Access always follows the template's **current** visibility,
never the snapshot's. Restoring applies the snapshot's visibility too, so restoring a `TEAM` version of
a now-`PRIVATE` template shares it again. If the snapshot's connector has since been deleted, the
template is restored without a pinned connector. The operation and the body limit are not checked again
on a restore, so a restored template can name an operation that has since left the catalog; submitting
it is then refused.

| Error | Status | When |
|---|---|---|
| `API_CALL_TEMPLATE_NOT_FOUND` | 404 | No such template in the organization, **or** it is another user's `PRIVATE` template. The two are not told apart. |
| `API_CALL_TEMPLATE_VERSION_NOT_FOUND` | 404 | The template has no such version. |
| `FORBIDDEN` | 403 | The caller lacks `QUERY_SUBMIT_DML`, on create. |
| `API_CALL_TEMPLATE_FORBIDDEN` | 403 | The caller can read the template but does not own it, on update, delete or restore. |
| `API_CALL_TEMPLATE_NAME_CONFLICT` | 409 | The owner already has a template with that name, on create, rename or restore. |
| `API_CONNECTOR_NOT_FOUND` | 404 | The pinned connector is not in the organization. |
| `API_REQUEST_VALIDATION_ERROR` | 422 | On create or update: the operation is not in the connector's catalog, the body is over the limit, or a file or binary body is not valid base64 (`reason`). |
| `VALIDATION_ERROR` | 400 | A field rule above is broken, a field is not recognized, or the body cannot be read. |

Every write is audited as `API_CALL_TEMPLATE_CREATED` / `_UPDATED` / `_DELETED` / `_RESTORED` on
resource `api_call_template`, with metadata `visibility`, `version_number`, `connector_id` when pinned,
and `restored_version_id` on a restore.

### Connector variables (AF-613)

Named per-connector expressions evaluated at execution time and substituted into headers, path, query
and body via `{{name}}` placeholders — request signing, nonces, timestamps, idempotency keys. They
resolve **after** connector auth (including a freshly minted OAuth2 token), so an expression may sign
the finished `Authorization` header. Expression evaluation is template substitution plus a fixed
function set only: no scripting engine, no user-supplied code.

Reference forms inside an expression or at a substitution site: `{{name}}` (lenient — an unknown name
stays literal, so unrelated `{{…}}` templating in a body survives), `{{var.name}}` (strict — an
unknown name is an error), and, inside an expression only, `{{request.method}}`, `{{request.path}}`,
`{{request.query}}`, `{{request.body}}` and `{{request.headers.<Name>}}`. Every `request.*` value
describes the request **before** substitution — the motivating vendor scheme signs a body that still
contains its own `{{signature}}` placeholder. Substitution is single-pass: a resolved value is never
re-scanned.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api-connectors/{connectorId}/variables` | **Admin.** List the connector's variables in evaluation order. Returns `{ content: [...] }`. The stored secret is never returned — only `has_secret`. |
| `POST` | `/api-connectors/{connectorId}/variables` | **Admin.** Create a variable (`201`): `name` (`^[A-Za-z][A-Za-z0-9_]{0,63}$`, unique per connector), `kind` (`CONSTANT`/`UUID`/`TIMESTAMP`/`EPOCH_MILLIS`/`RANDOM_HEX`/`HASH`/`HMAC`/`ENCODE`), `expression?`, `algorithm?` (`HMAC_SHA256`/`HMAC_SHA512` for `HMAC`; `SHA256`/`MD5` for `HASH`), `encoding?` (`HEX`/`BASE64`/`BASE64URL` — unpadded), `secret?` (write-only, required for `HMAC`, AES-256-GCM at rest), `target?` (`header:<Name>` or `query:<name>`), `overridable?`, `description?`, `sort_order?`. `422 ILLEGAL_API_CONNECTOR_VARIABLE` on a bad name, a field the kind forbids or requires, a malformed or duplicate target, a reference to an unknown variable, or a dependency cycle. |
| `PUT` | `/api-connectors/{connectorId}/variables/{variableId}` | **Admin.** Update a variable. `secret` is tri-state: omit to keep the stored value, send a value to replace it, or send `clear_secret: true` to remove it. A rename is rejected while another variable references the old name. |
| `DELETE` | `/api-connectors/{connectorId}/variables/{variableId}` | **Admin.** Delete a variable (`204`). `422` when another variable still references it. |
| `PUT` | `/api-connectors/{connectorId}/variables/order` | **Admin.** Reassign evaluation order: `variable_ids` must list the connector's complete set exactly once (`422` otherwise). Order is observable for the time- and randomness-dependent kinds. |
| `GET` | `/api-connectors/{id}/variables/summary` | Submitter-visible projection — `name`, `kind`, `description`, `overridable` only. Carries no expression, algorithm or secret: a submitter may reference `{{signature}}` but must never learn how it is computed. Same visibility guard as `GET /api-connectors/{id}`. |

**Per-request overrides.** A variable marked `overridable` may be given a value per request via
`variable_overrides` on the submit endpoint. Supplying any override requires `can_override_variables` on
the connector grant. A secret-bearing variable can never be overridable (enforced by the service
*and* a database CHECK constraint), and an override value is inserted as an opaque literal that is
never itself expanded as a template. Overrides are persisted and shown to reviewers, so an approval
covers exactly what will execute.

### Governed API requests

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/api-requests` | Submit a governed API call (`202`): `connector_id`, `operation_id?`, `verb`, `request_path`, `request_headers?`, `query_params?` (#517), `body_type?` (`NONE`/`RAW`/`FORM_DATA`/`FORM_URLENCODED`/`BINARY`, default `RAW`; #517), `request_content_type?` (for `RAW`), `request_body?` (raw text or base64 for `BINARY`), `form_fields?` (`[{key,type,value,filename,content_type}]` for form bodies; file parts base64), `binary_filename?`, `variable_overrides?` (AF-613; per-request values for connector variables marked `overridable` — requires `can_override_variables` on the connector grant, max 32 entries, each bounded by `ACCESSFLOW_APIGOV_MAX_VARIABLE_VALUE_BYTES` and rejected if it contains CR/LF/NUL; a name outside the connector's overridable set is `422` with a uniform message so the set cannot be enumerated), `justification?`, `scheduled_for?`, `recurrence_rule?` + `recurrence_until?` (a recurring series, #979 — [see below](#recurring-api-requests-979)), `resubmission_of?` (#1456; the id of the caller's own declined API request that this one replaces, with the rule, the errors and the audit metadata of [`POST /queries`](#resubmission); on a break-glass call it is refused with `422 RESUBMISSION_SOURCE_INVALID`, `reason` = `EMERGENCY_ACCESS`), `submission_reason?` (`EMERGENCY_ACCESS` = break-glass; `RECURRING` is reserved for occurrences and answers `403`). The total encoded body is capped by `ACCESSFLOW_APIGOV_MAX_REQUEST_BODY_BYTES` (`422` when exceeded). `request_path` is normally relative to the connector's `base_url`; an absolute one (`http://` / `https://`) must keep the base URL's scheme, host and port, or the call is refused with `422 API_REQUEST_PATH_NOT_ALLOWED` (#1523) — the connector's credentials, mTLS client certificate and TLS settings go wherever the call goes. An absolute path whose authority does not parse or contains a `{{…}}` placeholder is refused the same way. A W3C `trace_id`/`span_id` is generated. Runs AI → routing → review. On a connector that has a schema, a call without an `operation_id` always goes to review: the connector's review flags, a review plan that waives approval and an `AUTO_APPROVE` routing policy do not approve it ([docs/17 §4](17-api-governance.md#4-governed-call-pipeline)). |
| `GET` | `/api-requests` | List requests (admins see all; others their own), newest first, then by `id`. Paginated. The occurrences of a recurring series are left out; read them through `/api-requests/{id}/occurrences`, or filter by `trace_id` / `span_id` (#979). Optional filters: `status`, `connector_id`, `verb`, `submitted_by` (admin-only, #517), `trace_id`, `span_id` (#517), `from`, `to` (ISO-8601 instants; `from` inclusive, `to` exclusive). The response carries `submitted_by_email`, `body_type`, `trace_id`, `span_id`, `response_content_type`, and — on a resubmission — `resubmission_of_id` (#1456). |
| `GET` | `/api-requests/{id}` | Get a request with its (masked) response snapshot + review decisions — each naming its reviewer — and, while `PENDING_REVIEW`, a `review_progress` block (#1360, [see below](#get-api-requestsid--review-decisions-and-progress)). Readable by the **submitter, a REVIEWER, or an ADMIN** in the org (parity with query detail / "View all query history"); anyone else gets `404`. The view also returns three read-only fields (#971): `throttled_until` (when a rate-limited `APPROVED` request may next run; absent when not throttled), `throttle_count` and `cost_micros` (the charge recorded on execution; absent when not charged), and the five recurrence fields of [a recurring series](#recurring-api-requests-979) (#979; absent when not recurring). A paginated request also carries `pages_fetched` and `pagination_stop_reason` (#980): `END`, `MAX_PAGES`, `BYTE_CAP`, `RATE_LIMIT`, `UPSTREAM_ERROR` or `TIME_LIMIT`. Both are absent when the request ran as a single call. `resubmission_of` and `resubmitted_as_id` link a resubmission with its original, as on [`GET /queries/{id}`](#get-queriesid--response) (#1456). |
| `GET` | `/api-requests/{id}/composition` | **Submitter only, signed in** (an API key is refused). What the caller sent, with exact values, so an editor can be prefilled (#1456) — [see below](#get-api-requestsidcomposition--response-200). |
| `GET` | `/api-requests/{id}/occurrences` | The occurrences of a recurring series (#979), newest first, paginated. Readable by whoever may read the series; anyone else gets `404`. [See below](#recurring-api-requests-979). |
| `GET` | `/api-requests/{id}/response` | Download the full stored (masked, size-capped) response snapshot as an attachment in its captured `Content-Type` (#517). Same access guard as the detail endpoint (submitter / REVIEWER / ADMIN); `409` if no response is stored. |
| `POST` | `/api-requests/{id}/cancel` | Submitter cancels a pending, scheduled-and-approved, or throttled-and-approved (`throttled_until` set, #972) request (`204`). An `APPROVED` recurring series can be stopped by its submitter **or any `API_REQUEST_REVIEW` holder** (#979); every other request stays submitter-only (`403`). The audit row names whoever cancelled, with `cancelled_by_reviewer: true` when that is not the submitter. `409 API_REQUEST_EXECUTION_IN_PROGRESS` once a run has started sending the request. |
| `POST` | `/api-requests/{id}/nudge` | Remind the reviewers of your own API request in review (`204`, #1455). Same rules, `409 REVIEW_NUDGE_NOT_PENDING` and `429 REVIEW_NUDGE_TOO_SOON` as [`POST /queries/{id}/nudge`](#post-queriesidnudge--response-204). A caller who may read the request but did not submit it gets `403 API_REQUEST_PERMISSION_DENIED`; anyone else `404`. Audited as `API_REQUEST_REVIEW_NUDGED`. The detail read carries `nudge_available_at`. |
| `POST` | `/api-requests/{id}/execute` | Submitter executes an APPROVED request against the upstream target. When the connector has been deactivated since approval, or the submitter's account has (an admin running it for them), nothing is sent: the answer is `200` with the request `FAILED` and an `error_message` saying which. `409 API_REQUEST_EXECUTION_IN_PROGRESS` when another run (a second call, or a job) already sent it or is sending it: nothing is sent and no rate-limit slot is used. A request whose run died answers the same until it moves to `FAILED` on its own. A recurring series and its occurrences are run by the job only and answer `409` (#979). **`429 API_CONNECTOR_QUOTA_EXCEEDED`** (#972) when the connector's `calls_per_minute` / `calls_per_day` (or the submitter's `per_user_share_percent` slice of them) is used up: the request stays `APPROVED`, `throttled_until` is stamped and `ApiRequestRunJob` runs it automatically once the limit allows. Problem properties: `limitKind` (`MINUTE`, `DAY`, `USER_MINUTE`, `USER_DAY`), `retryAfterSeconds`, `throttledUntil` (ISO-8601, the same instant as the request's `throttled_until`) and `queuedForRetry: true`. No `Retry-After` header is set, and the client should **not** re-call execute: the request is already queued, and a later call after the job has run it answers `409`. Break-glass executions are never throttled. The final URL — after dynamic-variable substitution — is re-checked against the connector's base URL origin: a call that would leave it is never sent, and the request ends `FAILED` with the reason in `error_message` (#1523). |
| `POST` | `/api-requests/analyze` | Debounced AI risk preview of a draft call. AI failures answer with the same codes as `POST /queries/analyze` (#1313): `409 AI_ANALYSIS_DISABLED` (the connector has AI analysis off) and `409 AI_NOT_CONFIGURED` (no usable AI configuration is bound — none, a deleted one, or one of another organization); neither takes a rate-limit slot, unless the bound configuration lacks its API key (#580), `429 AI_RATE_LIMIT_EXCEEDED` (per-minute request cap; `limit`, `retryAfterSeconds`), `429 AI_BUDGET_EXCEEDED` (monthly token budget used up), `503 AI_PROVIDER_UNAVAILABLE` (the provider call failed; the underlying message is never returned), `422 AI_RESPONSE_INVALID` (unparseable model response; `reason`) and `422 AI_GUARDRAIL_BLOCKED` (a guardrail pattern matched before the model call). |
| `POST` | `/api-requests/generate` | Text-to-API: plain English → draft call (schema connectors with `text_to_api_enabled` only; otherwise `422 API_REQUEST_VALIDATION_ERROR`). AI failures answer with the same codes as `/api-requests/analyze`, except `409 AI_ANALYSIS_DISABLED`: text-to-API has its own switch. |
| `POST` | `/api-requests/{id}/replay` | **Submitter only.** Clone a **terminal** request into a new governed submission (`202`, #886); the response adds `dropped_variable_override_count` — see below. |
| `GET` | `/api-requests/{id}/diff` | Structural JSON / XML diff of this request's stored (masked) response snapshot against the previous run of the same connector + operation, or against `?against=<id>` (#887). Same visibility guard as the detail endpoint — see below. |

### Recurring API requests (#979)

`recurrence_rule` + `recurrence_until` on `POST /api-requests` turn the request into a **recurring
series**. The call, its cadence and its end are reviewed once; `RecurringApiRequestRunJob` then runs one
occurrence per slot.

```json
{
  "connector_id": "…",
  "verb": "GET",
  "request_path": "/v1/exports/weekly",
  "justification": "Weekly finance export",
  "recurrence_rule": "0 0 8 * * MON",
  "recurrence_until": "2027-06-30T00:00:00Z"
}
```

- `recurrence_rule` (max 255 characters) is a **6-field cron expression in UTC**, or an **ISO-8601
  duration** (`"PT6H"`) counted from submission and then from each run. A series approved after its
  first slot runs on the next job tick.
- `recurrence_until` is required with a rule, is refused without one, and must be in the future. Set it a
  few minutes after the last run you want: the job completes a series it finds past its end, even if the
  last slot has not run.
- Occurrences must be at least `ACCESSFLOW_APIGOV_RECURRENCE_MIN_INTERVAL` apart (default 5 minutes).
- A series cannot also have `scheduled_for` and cannot be break-glass.

A violation of these rules answers `400` with `error: API_RECURRENCE_INVALID`. A rule over the length
limit, or an end that is not in the future, fails request validation first with the usual `400`.

The series **stays `APPROVED`**. Each slot adds a child request with `submission_reason: RECURRING` and
`recurring_parent_id`, which ends `EXECUTED` or `FAILED`, or `CANCELLED` if it was rate-limited and no
longer passed the recheck before its retry. After downtime one overdue slot runs; the others are not made
up, and slots due while an occurrence waits on a rate limit are skipped. Routing policies are **not**
evaluated again for an occurrence, but the organization, the submitter, their permission, the connector,
the operation and the monthly budget are: see
[docs/17 → "Recurring requests"](17-api-governance.md#recurring-requests-979).

Fields on the request view, each absent when it does not apply:

| Field | On | Meaning |
|---|---|---|
| `recurrence_rule` / `recurrence_until` | series | As submitted. Also on its `GET /api-reviews` queue row. |
| `recurrence_next_run_at` | series | The next slot. Absent once the series has completed, halted or been cancelled. |
| `recurrence_halted_reason` | series | Why it was halted, as a stable code: `ORGANIZATION_DISABLED`, `SUBMITTER_INACTIVE`, `CONNECTOR_INACTIVE`, `PERMISSION_LOST`, `PERMISSION_EXPIRED`, `OPERATION_REMOVED`, `OPERATION_MISMATCH` (the stored call is no longer the operation it names), `BUDGET_EXHAUSTED`, `RULE_INVALID`. A halt is final: submit the request again. |
| `recurring_parent_id` | occurrence | The series it belongs to. |

`APPROVED` without `recurrence_next_run_at` and without a halt reason means the series has completed.

`GET /api-requests/{id}/occurrences` answers the standard page (`content`, `page`, `size`,
`total_elements`, `total_pages`) of list-view request rows, newest first. It is empty for a request that
is not recurring or has not run yet.

### GET /api-requests/{id} — Review decisions and progress

Each entry of `decisions` names who decided (#1360), and a request in review reports how far its approval has come:

```json
"decisions": [
  {
    "id": "uuid",
    "reviewer_id": "uuid",
    "reviewer": { "id": "uuid", "email": "bob@company.com", "display_name": "Bob", "role": "REVIEWER" },
    "on_behalf_of": { "id": "uuid", "email": "dana@company.com", "display_name": "Dana", "role": "ADMIN" },
    "decision": "APPROVED",
    "comment": "ok",
    "stage": 1,
    "decided_at": "2026-12-11T10:00:00Z"
  }
],
"review_progress": {
  "current_stage": 1,
  "required_approvals": 2,
  "stages": [
    {
      "stage": 1,
      "approvals_granted": 1,
      "state": "CURRENT",
      "pending_approvers": [
        { "user": { "id": "uuid", "email": "carol@company.com", "display_name": "Carol", "role": "ADMIN" } },
        { "role": "REVIEWER" }
      ]
    }
  ]
}
```

- `decisions[].reviewer` is the human who acted; `on_behalf_of` is the delegator whose authority they borrowed (#622) and is **omitted** for a decision cast in the reviewer's own right. The reviewer's `role` is the role held when deciding — a system role or a custom role's name — stored in `api_review_decisions.reviewer_role_name` (#1368); a decision older than that column shows the reviewer's current role, and `on_behalf_of.role` is always the delegator's current role. `reviewer_id` is always present; `reviewer` is omitted only when the user no longer resolves. `decisions` is empty on the list endpoint.
- `review_progress` is present only on this detail endpoint and only while the request is `PENDING_REVIEW`; otherwise the key is **omitted**. It has the shape of the query detail's `review_progress` ([`GET /queries/{id}`](#get-queriesid--response)), and because API review is single-stage, `stages` always holds exactly one entry (`stage: 1`, `current_stage: 1`).
- `required_approvals` is the count fixed when the request was routed to review: a routing policy's `REQUIRE_APPROVALS` count, or for `ESCALATE` the plan's minimum plus the policy's delta; with no matching policy the connector review plan's minimum; 1 when there is no plan. `stages[0].state` is `CURRENT`, or `COMPLETED` in the narrow window where the approvals are in but the status has not moved yet.
- `pending_approvers` is **rule-level**, taken from the stage-1 approver rules of the connector's review plan: a rule naming a user yields that `user`; a role rule yields the `role` name only — a role is never expanded into its members, and it stays listed until `required_approvals` is reached, at which point the stage is `COMPLETED` and the whole list — named users included — is empty. A named user is omitted when inactive, when they are the submitter (or the human the request was submitted on behalf of), or when their vote is already used — their own or one cast under their delegated authority, of any decision type. A rule carrying both a user and a role lists both, as two entries, so the role stays listed after its named user drops out.
- **Unlike queries**, the block is still returned when the plan yields no stage-1 rule; `pending_approvers` is then empty. That covers two cases the block does not tell apart: no review plan (or a plan with no approver rules at all), where any `API_REQUEST_REVIEW` holder may decide, and a plan whose rules all sit at stage 2 or later, where API review — which only ever decides at stage 1 — matches nobody and only `REVIEW_OVERRIDE` holders can decide.
- It is display data. Who may actually decide is determined by the review service alone, so a row here is not a guarantee of eligibility.

### GET /api-requests/{id}/composition — Response 200

Returns the stored call of the caller's **own** API request, in any status (#1456). It is the only read
that shows the stored headers, parameters and body, and it exists so that a declined request can be
edited and [resubmitted](#resubmission).

```json
{
  "connector_id": "uuid",
  "operation_id": "createCharge",
  "verb": "POST",
  "request_path": "/v1/charges",
  "request_headers": { "Idempotency-Key": "abc" },
  "query_params": { "expand": "customer" },
  "body_type": "RAW",
  "request_content_type": "application/json",
  "request_body": "{\"amount\": 100}",
  "form_fields": [],
  "variable_overrides": {},
  "justification": "Refund for ticket #8821"
}
```

The fields are those of `POST /api-requests`. One that was not sent is omitted, except `body_type`,
which is then `RAW`, and the maps and `form_fields`, which are then empty. Values are returned exactly
as they were typed, so a header may hold a credential: treat the response as sensitive. Connector credentials and resolved dynamic
variables are not part of it.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `403 API_REQUEST_COMPOSITION_SESSION_REQUIRED` — the request was authenticated with an API key. Only a signed-in session can read a composition. Decided before the lookup, so the answer is the same for any id.
- `404 API_REQUEST_NOT_FOUND` — no such request in the caller's organization, or the caller is not its submitter. Unlike `GET /api-requests/{id}`, no permission widens this: reviewers, `QUERY_VIEW_ALL` holders and admins get the same `404`.

### POST /api-requests/{id}/replay — Response 202

Clones a recorded API request that has reached a **terminal** status (`EXECUTED`, `FAILED`, `REJECTED`, `TIMED_OUT`, `CANCELLED`) into a **new governed submission** (#886). The request body is empty.

```
POST /api/v1/api-requests/{id}/replay  → 202 Accepted
```

A replay is a new submission, never a re-execution: the stored connector, operation, verb, path, headers, query params, body composition (`body_type`, `request_content_type`, `request_body`, `form_fields`, `binary_filename`) and variable overrides are re-submitted through the ordinary `POST /api-requests` pipeline (AI → routing → review). Once approved, the new request executes like any other — through `POST /api-requests/{id}/execute` or at its schedule. The source row is never modified. The **caller** becomes the submitter (so the self-approval guard applies), `scheduled_for` is `null`, and `submission_reason` is `USER_SUBMITTED` even when the source was break-glass. The justification is not copied: the server sets a localized one ("Replay of API request {id}"). Connector credentials and resolved dynamic variables are never copied — they are resolved at execution time. Only the original submitter may replay, because headers and body the submitter typed are copied as they are.

Everything is re-checked against the present: the caller's connector permission (read/write/`allowed_operations`), the connector being active, and — when the source names an operation and the connector has a parsed schema — the operation still being in the connector's **current, filtered** catalog. Stored variable overrides are carried only when the caller's grant has `can_override_variables`, the name is still overridable, and the value still passes the length and control-character checks; any other override is **dropped** (never a failure), and the count is reported.

The response is the `GET /api-requests/{id}` envelope of the **new** request plus `dropped_variable_override_count`:

```json
{ "id": "…", "status": "PENDING_AI", "connector_id": "…", "submitted_by": "<caller>", "…": "…",
  "dropped_variable_override_count": 1 }
```

The replay writes exactly one audit row — the new request's `API_REQUEST_SUBMITTED` — with metadata `{ "trigger": "replay", "original_api_request_id": "<source id>", "dropped_variable_override_count": 1, … }`. There is no separate `AuditAction`.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `404 API_REQUEST_NOT_FOUND` — the source does not exist in the caller's organization, or the caller is not its submitter. Unlike `GET /api-requests/{id}`, `QUERY_VIEW_ALL` does not widen this: only the submitter can read the stored headers, body or form files ([composition](#get-api-requestsidcomposition--response-200)), so replaying another user's request would resend input — a typed API key, say — the caller never saw, under the caller's name.
- `409 API_REQUEST_INVALID_STATE` — the source is not terminal (`currentStatus`).
- `422 API_REPLAY_OPERATION_UNAVAILABLE` — the source's operation is no longer in the connector's catalog (`operationId`).
- Anything `POST /api-requests` raises for the new submission: `403 API_REQUEST_PERMISSION_DENIED`, `422 API_REQUEST_VALIDATION_ERROR`, `422 API_REQUEST_PATH_NOT_ALLOWED` (a source row stored before #1523 with an absolute path off the connector's origin), `404 API_CONNECTOR_NOT_FOUND`.

### GET /api-requests/{id}/diff — Response 200

Compares the **stored, masked** response snapshot of an API request with another run of the same connector and operation (#887). Backend for the "Compare to previous run" card on the API request detail page.

```
GET /api/v1/api-requests/{id}/diff?against=previous   → 200 OK   (default)
GET /api/v1/api-requests/{id}/diff?against=<uuid>     → 200 OK
```

- `against=previous` (the default) — the server picks the **previous run**: the newest `EXECUTED` request in the organization with the same `connector_id` and the same operation key (`operation_id` when set; for a free-form call, `operation_id IS NULL` with the same `verb` and `request_path`), created before this one and with a stored response snapshot. It is derived at read time; nothing is stamped at execution. A caller without `QUERY_VIEW_ALL` (ANALYST, READONLY) only ever gets one of their **own** earlier runs as "previous"; REVIEWER and ADMIN match across the organization.
- `against=<uuid>` — compare with a specific request. It must be visible to the caller and satisfy the same rule (same connector + operation key, `EXECUTED`, created earlier, snapshot present), otherwise `422 API_RESPONSE_DIFF_INCOMPATIBLE`. A malformed value is `400`.

Authorization mirrors `GET /api-requests/{id}` on **both** sides: the submitter, or a holder of `QUERY_VIEW_ALL` (REVIEWER, ADMIN). A side the caller may not see reads as `404 API_REQUEST_NOT_FOUND`, never `403`.

```json
{
  "current_id": "uuid",
  "previous_id": "uuid",
  "format": "JSON",
  "status_code_current": 200,
  "status_code_previous": 200,
  "duration_ms_delta": -35,
  "bytes_delta": 12,
  "added_count": 1,
  "removed_count": 0,
  "changed_count": 2,
  "truncated": false,
  "either_response_truncated": false,
  "entries": [
    { "path": "data.items[2]", "kind": "ADDED", "before": null, "after": "{\"id\":7}" },
    { "path": "data.total", "kind": "CHANGED", "before": "2", "after": "3" },
    { "path": "data.status", "kind": "CHANGED", "before": "\"open\"", "after": "\"closed\"" }
  ]
}
```

- `format` — `JSON` or `XML`, chosen from the current side's `response_content_type` (contains `json` / `xml`), falling back to the body's shape. Any other content type is `422 API_RESPONSE_DIFF_UNSUPPORTED`, as is a body on either side that does not parse in that format — its `contentType` is that of the side that failed. When the automatically chosen previous run is the one that does not parse (say an HTML error page from an upstream outage), pick a different run with `against=<id>`.
- `entries[]` — `kind` is `ADDED`, `REMOVED` or `CHANGED`. An added or removed subtree is **one** entry at its root, and a change of JSON type (`1` → `"1"`) is `CHANGED`. `before` / `after` are `null` on the side where the path does not exist and are clipped to 1024 characters:
  - **JSON** — the value as compact JSON, so a string keeps its quotes (`"\"a\""`) and a subtree is its whole JSON text.
  - **XML** — the attribute value, the element's own text, or, for an added or removed element, its full text content.
- `path` — **JSON:** object keys joined with `.`, array elements as `name[i]` (arrays compare by index), a root array as `[i]`, and `$` when the root itself changed (a root scalar, or object ↔ array). **XML:** one `name[i]` segment per element including the root (the index counts same-named siblings), `@attr` for attributes and `#text` for an element's own text, e.g. `order[0].total[0].#text`. These paths are not masking-policy field refs: a `JSON_PATH` policy has no array indexes (`data.items.email`, not `data.items[2].email`), so drop the `[i]` segments before reusing a path in a policy.
- `truncated` — `true` when more than `ACCESSFLOW_APIGOV_MAX_DIFF_ENTRIES` (default `500`) entries differ; only the first ones are returned and the three counts describe the returned entries.
- `either_response_truncated` — `true` when either stored body was cut at the response storage cap (`response_truncated`). Such a body usually fails to parse, which is why a diff of it is often `422 API_RESPONSE_DIFF_UNSUPPORTED`.
- `status_code_current` / `status_code_previous` — the upstream HTTP status of each run. `duration_ms_delta` and `bytes_delta` are `current - previous`, `null` when either side lacks the number. Every key is always present, with `null` where not applicable.

The diff reads the stored snapshots only — it never calls the upstream API, never re-masks and never unmasks. A masking-policy change between the two runs therefore shows up as `CHANGED` entries on the masked paths (for example a value on one side and its masked form on the other). A snapshot that masking replaced entirely because a policy could not be applied (fail-closed redaction) is not JSON or XML, so diffing it is `422 API_RESPONSE_DIFF_UNSUPPORTED`. No audit row is written.

**Errors:**
- `401 UNAUTHORIZED` — missing or invalid JWT.
- `400 VALIDATION_ERROR` — `against` is neither `previous` nor a UUID.
- `404 API_REQUEST_NOT_FOUND` — either side does not exist in the caller's organization or is not visible to the caller.
- `404 API_RESPONSE_DIFF_NOT_AVAILABLE` — this request has no stored response snapshot, or (`against=previous`) there is no previous run to compare with. Carries `apiRequestId`.
- `422 API_RESPONSE_DIFF_INCOMPATIBLE` — the explicit `against` request is not a comparable earlier run (different connector or operation, not `EXECUTED`, not earlier, or no snapshot).
- `422 API_RESPONSE_DIFF_UNSUPPORTED` — the response is neither JSON nor XML, or a side does not parse. Carries `contentType`.

### API reviews

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api-reviews` | **Reviewer/Admin.** List API requests awaiting review, newest first, then by `id`. Paginated. Optional filters: `connector_id`, `verb`. Excludes the caller's own submissions (self-approval is forbidden). A row for a recurring series carries `recurrence_rule` and `recurrence_until` (#979): approving it approves every occurrence. |
| `POST` | `/api-reviews/{id}/approve` | **Reviewer/Admin.** Approve (`{comment?}`). The submitter can never self-approve. |
| `POST` | `/api-reviews/{id}/reject` | **Reviewer/Admin.** Reject (`{comment?}`). |

## Request chaining & grouping (AF-501)

Base path `/api/v1/request-groups`. Bundles several **query** members (across possibly different
datasources) and **API-call** members (AF-500 connectors) into one **grouped request** that is
reviewed, approved, and executed as a single element — then run as an **ordered sequence** with **no
distributed rollback** (an APPROVED group is *not* atomic; already-applied members stay). Org-scoped;
all request DTOs use Bean Validation. Group items are self-contained (inline SQL / inline API call) and
do not create `query_requests` / `api_requests` rows. A member whose API connector has since been
deleted keeps its `api_connector_id`; its `api_connector_name` is **omitted**.

### Grouped requests

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/request-groups` | Create a `DRAFT` group (`201`): `name` (3–255, required), `description?`, `continueOnError?` (default false), `items[]` (ordered members, ≥1). Each item: `targetKind` (`QUERY`/`API_CALL`); for `QUERY` → `datasourceId`, `sqlText`, `transactional?`; for `API_CALL` → `connectorId`, `operationId?`, `verb`, `requestPath`, `requestHeaders?`, `queryParams?`, `bodyType?`, `requestContentType?`, `requestBody?`, `formFields?`, `binaryFilename?`. A grouped member does **not** accept `variableOverrides` — the connector's dynamic variables (AF-613) still resolve normally at execution, but per-request overrides are out of scope for grouped requests. `formFields` items use the same shape as the `/api-requests` submit body (#559): `key`, `type` (`TEXT`/`FILE`), `value` (literal or base64 for `FILE`), `filename?`, `contentType?`. Each member is validated against the submitter's permission for its target — `403` when the submitter can't use a referenced datasource/connector. An `API_CALL` member is held to the rules of `POST /api-requests`, on create, on update and again on submit: it is classified read or write from the catalog operation it names (else from its verb), the submitter's `allowed_operations` apply (a member naming no operation is refused under a non-empty list), and a miss is `403 REQUEST_GROUP_PERMISSION_DENIED`; an inactive connector, an `operationId` the connector's catalog does not hold, a refused verb and a member that does not send the operation it names are `422 REQUEST_GROUP_VALIDATION_ERROR`; a connector outside the organization is `404 API_CONNECTOR_NOT_FOUND`, for admins too. Its `requestPath` follows the same origin rule: an absolute path off the connector's base URL origin is `422 API_REQUEST_PATH_NOT_ALLOWED` (#1523). |
| `GET` | `/request-groups` | List the caller's groups (admins see all org groups), newest first, then by `id`. Paginated (`page`, `size`). Optional filter: `status`. |
| `GET` | `/request-groups/{id}` | Get a group with its ordered items (per-member status and risk; a member's stored result is not returned), its review `decisions` and, while `PENDING_REVIEW`, `review_progress` — see [Review decisions and progress](#get-request-groupsid--review-decisions-and-progress) (#1362). Readable by the submitter, a `QUERY_ADMIN` holder, anyone who already decided on the group and, while it is `PENDING_REVIEW`, its eligible reviewers; anyone else in the organization gets `403 REQUEST_GROUP_PERMISSION_DENIED` (`404` outside it). Each item embeds its full **`aiAnalysis`** object (AF-531) when one was persisted — same shape as the query-detail `aiAnalysis`: `summary`, raw `issues`/`optimizations` JSON arrays, `missingIndexesDetected`, `affectsRowEstimate`, `aiProvider`/`aiModel`, token counts, `failed`/`errorMessage`. Both `QUERY` and `API_CALL` members are analyzed and persisted at submission. Each `API_CALL` item also embeds its full saved **request composition** (#559) — `requestHeaders`, `queryParams`, `bodyType`, `requestContentType`, `requestBody`, `formFields` (same `key`/`type` shape as create), `binaryFilename` — so a `DRAFT` can be re-opened for editing without losing the composed request. Note that `FILE`/`BINARY` payloads ride back as the originally uploaded base64. Each `QUERY` item also carries **`sql_review_findings`** (#864) — the deterministic SQL review findings recorded for that member when the group was submitted, in the rendered per-finding shape of [`GET /queries/{id}`](#get-queriesid--response); empty for `API_CALL` members and for a clean / not-applicable evaluation. A `BLOCK` on any member forced the whole group to `PENDING_REVIEW` (audited once as `SQL_REVIEW_BLOCKED` against the group when it changed the outcome). The **list** endpoint does *not* embed `aiAnalysis`, the composition, or the findings (risk scalars + call shape only). Every item, on the list too, carries `response_truncated`: `true` when an `API_CALL` member's stored response is incomplete, because it was cut at the response size cap or a [paginated fetch](#paginated-fetch-980) stopped early; always `false` for a `QUERY` member. A paginated member also carries `pages_fetched` and `pagination_stop_reason`, with the meaning they have on `GET /api-requests/{id}`; both are absent when the member ran as a single call. |
| `PUT` | `/request-groups/{id}` | **Submitter only.** Replace a `DRAFT` group's editable fields + items (same body as create). `409` when the group is no longer `DRAFT`. |
| `DELETE` | `/request-groups/{id}` | **Submitter only.** Delete a `DRAFT` group (`204`). |
| `POST` | `/request-groups/{id}/submit` | Submit the bundle for governance (`202`): `{breakGlass?, scheduledFor?}`. Transitions `DRAFT → PENDING_AI`; per-member AI runs async + rate-limited + fail-safe; the aggregate group risk = **max** of members. Every `QUERY` member is also evaluated by the deterministic SQL review engine synchronously at submit (#864) and its findings persisted; a member `BLOCK` forces the group to human review even when no member plan requires it (never rejects). `422 DATA_CHANGE_UNRECORDABLE` when a `QUERY` member changes rows on a datasource whose data change ledger refuses what it cannot record (#1683): group members are not recorded yet, so every `UPDATE` and `DELETE` is refused. `reason` is `REQUEST_GROUP`, or what would stop it outside a group as well: `UNSUPPORTED_STATEMENT` (a join, `WITH`, `LIMIT`, …) or `UPSERT` (also `MERGE` and `REPLACE`). The group stays a `DRAFT`. A break-glass group skips this check, and such a member fails when it runs; it requires `can_break_glass` on **every** member target and records the findings without being gated by them. `scheduledFor` defers the ordered run until after approval. |
| `POST` | `/request-groups/{id}/execute` | **Submitter, or a `QUERY_ADMIN` holder.** Run an `APPROVED` group's ordered sequence (`202`). On the first member failure with `continueOnError=false`, the run stops, remaining members are `SKIPPED`, and the group becomes `PARTIALLY_EXECUTED` (or `FAILED` if the first member fails); with `continueOnError=true` all members run and the group becomes `EXECUTED` with mixed item statuses. |
| `POST` | `/request-groups/{id}/cancel` | **Submitter only.** Cancel a `PENDING_REVIEW` group, or an `APPROVED` group whose deferred (`scheduledFor`) run has not yet fired (`204`). |

### `GET /request-groups/{id}` — Review decisions and progress

The detail response names who decided and who the group is still waiting on (#1362):

```json
"decisions": [
  {
    "id": "uuid",
    "reviewer_id": "uuid",
    "reviewer": { "id": "uuid", "email": "bob@company.com", "display_name": "Bob", "role": "REVIEWER" },
    "on_behalf_of": { "id": "uuid", "email": "dana@company.com", "display_name": "Dana", "role": "ADMIN" },
    "decision": "APPROVED",
    "comment": "ok",
    "stage": 1,
    "decided_at": "2026-12-11T10:00:00Z"
  }
],
"review_progress": {
  "current_stage": 1,
  "required_approvals": 2,
  "stages": [
    {
      "stage": 1,
      "approvals_granted": 1,
      "state": "CURRENT",
      "pending_approvers": [
        { "user": { "id": "uuid", "email": "carol@company.com", "display_name": "Carol", "role": "ADMIN" } },
        { "role": "REVIEWER" }
      ]
    }
  ]
}
```

- `decisions` lists every recorded decision in the order it was made, in every status — it is how a finished group still shows who approved or rejected it. `reviewer` is the human who acted; `on_behalf_of` is the delegator whose authority they borrowed (#622) and is **omitted** for a decision cast in the reviewer's own right. The reviewer's `role` is the role held when deciding — a system role or a custom role's name — stored in `group_review_decisions.reviewer_role_name` (#1368); a decision older than that column shows the reviewer's current role, and `on_behalf_of.role` is always the delegator's current role. `reviewer_id` is always present; `reviewer` is omitted only when the user no longer resolves. `decisions` is empty on the list endpoint and on the create / update / submit / execute / cancel responses.
- `review_progress` is present only on this endpoint and only while the group is `PENDING_REVIEW`; otherwise the key is **omitted**. It has the shape of the query detail's `review_progress` ([`GET /queries/{id}`](#get-queriesid--response)), and because a group is reviewed in a single stage, `stages` always holds exactly one entry.
- `required_approvals` is the count fixed when the group was routed to review: the **maximum** `min_approvals_required` across those of its members' review plans that require human approval, at least 1. `stages[0].state` is `CURRENT`, or `COMPLETED` in the narrow window where the approvals are in but the status has not moved yet.
- `pending_approvers` is **rule-level**, taken from the approver rules of **every member's review plan** — the union the group is reviewed against — in member order, each plan counted once. Rules count whatever their `stage`, because the group's single stage pools them all. A rule naming a user yields that `user`; a role rule yields the `role` name only — a role is never expanded into its members, and it stays listed until `required_approvals` is reached, at which point the stage is `COMPLETED` and the whole list is empty. A named user is omitted when inactive, when they are the submitter (or the human the group was submitted on behalf of), or when their vote is already used — their own or one cast under their delegated authority, of any decision type. A rule carrying both a user and a role lists both, as two entries. A user or role named by more than one plan is listed once.
- Reviewers assigned to a member's **datasource** rather than named by a plan rule can decide on the group but are not listed.
- It is display data. Who may actually decide is determined by the review service alone, so a row here is not a guarantee of eligibility.
- An approval that leaves the group in `PENDING_REVIEW` pushes no WebSocket event; a client sees it on its next read.

### Group reviews

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/request-groups/reviews` | **Reviewer/Admin.** List groups awaiting the caller's review, newest first, then by `id`. Paginated. Excludes the caller's own submissions (self-approval is forbidden). Eligible reviewers = the **union** of every member plan's approvers. |
| `POST` | `/request-groups/{id}/approve` | **Reviewer/Admin.** Approve the whole group at the current stage (`{comment?}`). The group advances to `APPROVED` only when **every** member plan's per-stage `min_approvals_required` is satisfied; **the submitter can never approve their own group**. |
| `POST` | `/request-groups/{id}/reject` | **Reviewer/Admin.** Reject the group (`{comment?}`) → `REJECTED`. |

All three require the **`QUERY_REVIEW`** permission (`REVIEW_OVERRIDE` also satisfies it), enforced
both by `@PreAuthorize` on the controller and in `DefaultGroupReviewService` — a caller without it
gets HTTP 403 on the decision endpoints and an empty page from the queue. The queue is additionally
filtered to groups the caller is actually an eligible approver for, using the same predicate as the
decision guard, so it never lists a group whose approval would be rejected. Because approver
eligibility is a union over each member's review plan and cannot be expressed as a SQL predicate,
that filtering happens after paging: **`total_elements` is an upper bound**, matching the behaviour
of `GET /reviews/pending`.

State machine: `DRAFT → PENDING_AI → PENDING_REVIEW → APPROVED → EXECUTING → EXECUTED`, plus `REJECTED`,
`TIMED_OUT` (review timeout), `PARTIALLY_EXECUTED` (stopped mid-sequence), `FAILED`, and `CANCELLED`
(submitter, pre-execution). Illegal transitions return `409`. See
[docs/05-backend.md → "Request chaining & grouping"](05-backend.md).

## Deployment Governance (#688–#742, epic #682; #984–#987, epic #983)

Governs CI/CD deployments with the same review/approval/audit machinery as queries and API calls.
This section covers the **pipeline + environment + permission + freeze-window administration**
surface (#688), the **deployment request pipeline** — trigger → AI risk → routing → review (#691)
— the **admin routing-policy CRUD** (#691), the **reviewer decision endpoints, break-glass
deploys and scheduled-deploy semantics** (#692), the **deployment gate, execution
confirmation, outcome reporting and rollback follow-up reviews** (#693), and the read-only
**version inventory & drift** surface over the #741 tracking foundation (#742), and the read-only
**DORA metrics** surface — deployment frequency, lead time, change failure rate, time to restore,
approval latency, timeout rate and break-glass count, computed at read time (#984, #987; epic #983).

Everything under `/deployment-pipelines`, `/deployment-freeze-windows` and
`/admin/deployment-routing-policies` requires the **`DEPLOYMENT_PIPELINE_MANAGE`** permission.
`/deployment-requests` is gated by the **per-pipeline `can_trigger` grant** instead — there is no
functional trigger permission. Every endpoint is org-scoped: a resource in another organization
reads as `404`, never as `403`.

The feature narrative these endpoints implement is
[18-deployment-governance.md](18-deployment-governance.md).

### Pipelines

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-pipelines` | **Admin.** List the org's deployment pipelines. Paginated (`page`, `size`). `sort` accepts `name`, `createdAt` and `id` and ignores any other property; the default is `createdAt,desc` (newest first), and `id,asc` breaks ties. `q` filters by `name` (max 100 characters; see **Text filter** under [General](#general), #1476). |
| `GET` | `/deployment-pipelines/{id}` | **Admin.** Get one pipeline. `404 DEPLOYMENT_PIPELINE_NOT_FOUND`. |
| `POST` | `/deployment-pipelines` | **Admin.** Create a pipeline (`201`). `409 DEPLOYMENT_PIPELINE_DUPLICATE_NAME` when the org already has a pipeline with that name. |
| `PUT` | `/deployment-pipelines/{id}` | **Admin.** Update a pipeline. Omitted/null fields stay unchanged; renaming re-checks the duplicate-name guard. |
| `DELETE` | `/deployment-pipelines/{id}` | **Admin.** Delete a pipeline (`204`), cascading its environments, freeze windows, and permission grants. |

`CreateDeploymentPipelineRequest` fields: `name` (3–255, required), `provider`
(`GITHUB_ACTIONS`/`GITLAB_CI`/`AZURE_PIPELINES`/`JENKINS`/`CIRCLECI`/`BITBUCKET_PIPELINES`/`GENERIC`,
required), `repositoryUrl` (≤2048), `projectRef` (≤512 — the provider-side project/repo identifier),
`reviewPlanId`, `aiAnalysisEnabled` (default `true`), `aiConfigId`. A new pipeline is always
created `active`; `active` is a boolean on the **update** body only.

**Review plan assignment.** `reviewPlanId` (on the pipeline and on the per-environment override)
must reference a review plan belonging to the caller's organization — a non-existent or cross-org
id is rejected with `404 REVIEW_PLAN_NOT_FOUND` (create and update). On update, `reviewPlanId =
null` (or omitted) leaves the assignment unchanged; pass `clearReviewPlan: true` to unassign
(persists `review_plan_id = NULL`) — the flag wins over any `reviewPlanId` sent in the same
request. `clearAiConfig: true` unassigns `aiConfigId` the same way.

**AI configuration binding.** `aiConfigId` must name an AI configuration of the caller's
organization. Any other id is refused on create and update with `422 ILLEGAL_AI_CONFIG_BINDING` —
the same answer for an id that does not exist and for a configuration of another organization. On
update, an omitted or `null` `aiConfigId` leaves the binding unchanged and is not checked, and
neither is the id already stored: the column has no foreign key, so a deleted configuration leaves
its id behind, and sending it back does not fail the update.

### Environments

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-pipelines/{id}/environments` | **Admin.** List the pipeline's environments, ordered by `sortOrder` then name. |
| `POST` | `/deployment-pipelines/{id}/environments` | **Admin.** Create an environment (`201`). `409 DEPLOYMENT_ENVIRONMENT_DUPLICATE_NAME` when the pipeline already has an environment with that name; `409 DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT` when another environment of the pipeline already holds the requested `sortOrder` (#877); `404 DATASOURCE_NOT_FOUND` when `datasourceId` does not resolve inside the caller's organization; `422 DEPLOYMENT_VERIFICATION_INVALID` when the `verification` config breaks a semantic rule (#1024). |
| `PUT` | `/deployment-pipelines/{id}/environments/{envId}` | **Admin.** Update an environment. `404 DEPLOYMENT_ENVIRONMENT_NOT_FOUND` when the environment is missing or belongs to a different pipeline; the same `409` / `404` / `422` codes as `POST` for `sortOrder`, `datasourceId` and `verification`. |
| `DELETE` | `/deployment-pipelines/{id}/environments/{envId}` | **Admin.** Delete an environment (`204`). |

`CreateDeploymentEnvironmentRequest` fields: `name` (1–255, required), `sortOrder` (position in
the pipeline's promotion ladder, `≥ 0`, **unique per pipeline** — omitted or `null` appends the
environment one past the pipeline's current last position, `0` on an empty pipeline; an explicit
value already held by a sibling is `409 DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT`, whose
`ProblemDetail` carries `sortOrder` — #877), `requireReview` (default `true`), `requiredApprovals`
(≥1, nullable — overrides the pipeline plan's approval count for this environment), `reviewPlanId`
(nullable per-environment plan override, validated like the pipeline's), `allowBreakGlass`
(default `false`), `datasourceId` (nullable — the datasource this environment's schema changes
land on, validated through the org-scoped datasource lookup so a missing or cross-org id is `404
DATASOURCE_NOT_FOUND`; `null` = deploy-only — #877), and — #741 — `tags` (string array, ≤10 tags
of ≤32 chars each; free-form labels with no fixed semantics — customer, region, tier. The service
trims, drops blanks and de-duplicates), and — #990 — `changeTicketRequired` (default `false`;
marks an environment whose deployments must carry an approved external change ticket — since
#993 the gate refuses to release until one is linked; see "Deployment gate" below). Environment responses include `tags`,
`datasourceId` and `changeTicketRequired`; on the update body `changeTicketRequired = null` (or
omitted) leaves it unchanged.
On the **update** body `tags = null` (or omitted) leaves the tag list unchanged; an explicit `[]`
clears it — tags are replaced as a whole list, so there is no `clearTags` flag. `datasourceId`
follows the `clearReviewPlan` shape instead: omitted or `null` leaves the binding unchanged, and
`clearDatasource: true` unbinds (wins over any `datasourceId` sent in the same request). Resending
the environment's current `sortOrder` is never a conflict.

**Post-deployment verification config (#1023, epic #1022).** Create and update bodies accept an
optional `verification` object, and environment responses return it (omitted when `null`, which
means verification is off). The field names in the paragraphs above are the request-record names;
on the wire every body is snake_case (`sort_order`, `clear_datasource`, …), as is this object:

```json
"verification": {
  "window": "PT15M",
  "sample_interval": "PT1M",
  "failure_threshold": 3,
  "pipeline_failure_threshold": 1,
  "checks": [
    { "kind": "HTTP_HEALTH", "name": "health", "url": "https://svc.example.com/healthz",
      "expected_status": 200, "body_contains": "ok" },
    { "kind": "PROMQL_THRESHOLD", "name": "error-rate", "prometheus_url": "https://prom.example.com",
      "query": "sum(rate(http_errors_total[5m]))", "comparator": "LT", "threshold": 0.05,
      "no_data_is_failure": true }
  ]
}
```

`window` and `sample_interval` are required ISO-8601 durations. A malformed duration, or an
unknown `kind` / `comparator` value, makes the body unreadable and is `400 VALIDATION_ERROR`;
`failure_threshold` is required, 1–20; `pipeline_failure_threshold` (#1331) is optional, 1–20 — the
threshold for [pipeline-pushed samples](#pipeline-pushed-samples-1331), falling back to
`failure_threshold` when omitted or `null`; `checks` holds 1–10 checks. Each check needs `kind`
(`HTTP_HEALTH` / `PROMQL_THRESHOLD`) and `name` (≤ 64 chars). An `HTTP_HEALTH` check needs `url`
(≤ 2048 chars); `expected_status` is 100–599 and defaults to `200`; `body_contains` is optional (≤ 1024 chars). A
`PROMQL_THRESHOLD` check needs `prometheus_url` (≤ 2048 chars), `query` (≤ 4096 chars), `comparator` (`LT` / `LTE`
/ `GT` / `GTE`) and `threshold`; `no_data_is_failure` defaults to `true`. A check missing a field
its kind needs is `400`. On the **update** body an omitted or `null` `verification` leaves the
config unchanged, and `clear_verification: true` removes it (wins over a `verification` sent in the
same request).

**Check credentials (#1333).** Either kind of check may carry an optional credential for a target
that needs one — a Prometheus behind a bearer token, a health endpoint behind an API key:

```json
{ "kind": "PROMQL_THRESHOLD", "name": "error-rate", "prometheus_url": "https://prom.example.com",
  "query": "…", "comparator": "LT", "threshold": 0.05,
  "credential": { "type": "BEARER", "secret": "<token>" } }
{ "kind": "HTTP_HEALTH", "name": "health", "url": "https://svc.example.com/healthz",
  "credential": { "type": "HEADER", "header_name": "X-Api-Key", "secret": "<key>" } }
```

`type` is `BEARER` (sent as `Authorization: Bearer <secret>`) or `HEADER` (sent as
`<header_name>: <secret>`; `header_name` is required, ≤ 128 chars). `secret` is ≤ 4096 chars (longer
is `400`); an empty `secret` counts as omitted. The
secret is AES-256-GCM encrypted before it is stored and is **never returned**: a response check
carries `"credential": { "type": "HEADER", "header_name": "X-Api-Key", "secret_configured": true }`
(omitted when the check has none). A check's credential is write-only, so an edit resolves it
against the stored check **with the same `name`** — and only while the check still targets the
same origin (scheme, host and port of `url` / `prometheus_url`; a path change is fine):

| Request check | Result |
|---|---|
| `clear_credential: true` | No credential (wins over a `credential` sent alongside it). |
| `credential` omitted | The stored credential is kept unchanged (none if no check of that name has one). If the check now targets another origin, `422 credential_secret_required` — a secret never follows a check to another host without being re-entered. |
| `credential` with `secret` | The new secret replaces the stored one. |
| `credential` without `secret` | The stored secret is kept and `type` / `header_name` are updated; with no stored secret to keep (on create, after a rename, or after a move to another origin) it is `422 credential_secret_required`. |

A credential travels only over `https` (`422 credential_requires_https`). The request snapshot
copied when a window opens holds the ciphertext only, so a running window keeps the credential it
started with; a `401` / `403` from the target is a failed sample like any other unexpected status,
and a sample's `detail` never contains the secret.

A config that passes the field rules is then checked semantically (#1024) — rules Bean Validation
cannot express — and a violation is `422 DEPLOYMENT_VERIFICATION_INVALID` on both create and
update, carrying a `reason` code and, for a per-check rule, the `checkName`:

| `reason` | Rule |
|----------|------|
| `window_out_of_range` | `window` is outside `PT1M`..`PT24H`. |
| `sample_interval_out_of_range` | `sample_interval` is outside `PT30S`..`window`. |
| `failure_threshold_exceeds_samples` | `failure_threshold` is greater than `window / sample_interval` (rounded down) — the window could never collect that many failures. |
| `pipeline_failure_threshold_out_of_range` | `pipeline_failure_threshold` is set and outside 1–20. Unlike `failure_threshold` it is not bounded by `window / sample_interval` — pushed samples are not paced by the sample interval. |
| `duplicate_check_name` | Two checks share a `name`. |
| `invalid_url` | A `url` / `prometheus_url` is not an absolute URI, or a `prometheus_url` carries a query string or fragment (the `/api/v1/query` path is appended to it). |
| `scheme_not_allowed` | The URL scheme is not `http` / `https`. |
| `userinfo_present` | The URL carries `user:password@`. |
| `host_missing` | The URL has no host. |
| `host_unresolvable` | The host does not resolve now — a typo fails at save time, not at sample time. |
| `restricted_address` | The host is `localhost`, or resolves to a loopback, unspecified or link-local address. |
| `metadata_endpoint` | The host is a cloud metadata endpoint (`169.254.169.254`, `fd00:ec2::254`, `fd20:ce::254`, `100.100.100.200`, `metadata.google.internal`). |
| `host_not_allowed` | `ACCESSFLOW_DEPLOYGOV_VERIFICATION_ALLOWED_HOSTS` is set and the host is neither an entry nor a subdomain of one. Checked before the host is resolved, so an unlisted host reports this code even when it would also be restricted. |
| `credential_secret_required` | A check's credential has no `secret` and there is no stored secret to keep — on create, when the check was renamed, or when it now targets another origin than the one its stored secret was entered for (#1333). |
| `credential_requires_https` | A check carrying a credential targets an `http` URL (#1333). |
| `invalid_credential_header` | A `HEADER` credential's `header_name` is not an HTTP token, or is a header AccessFlow sets itself or must not send (`Host`, `Content-Length`, `Connection`, `Expect`, `Upgrade`, `Transfer-Encoding`, `TE`, `Trailer`, `Keep-Alive`, `Accept`, `Proxy-*`) (#1333). |
| `invalid_credential_secret` | A `secret` is blank or contains a control character such as a line break (#1333). |

```json
{ "status": 422, "error": "DEPLOYMENT_VERIFICATION_INVALID", "reason": "restricted_address",
  "checkName": "health", "detail": "The verification config is invalid", "timestamp": "…" }
```

Private (RFC 1918) addresses are allowed — Prometheus is almost always internal. The same target
policy runs again before every sample, so an allow-list change takes effect on the next sample.
No check is sampled yet; the sampling job arrives with #1025.

### Trigger permissions

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-pipelines/{id}/permissions` | **Admin.** List per-user trigger grants on the pipeline. Each row denormalizes `userEmail`/`userDisplayName`. |
| `POST` | `/deployment-pipelines/{id}/permissions` | **Admin.** Grant/update a user's access (`201`, upsert by `(pipeline, user)`): `userId`, `canTrigger`, `canBreakGlass`, `expiresAt` (null = standing grant). `404 USER_NOT_FOUND` when the user is missing or in another org. |
| `PUT` | `/deployment-pipelines/{id}/permissions/{permissionId}` | **Admin.** Update an existing grant in place (`200`): same body as `POST` **minus** `userId` (the target user is fixed by the permission id, so `createdBy`/`createdAt` provenance is preserved). `404 DEPLOYMENT_PERMISSION_NOT_FOUND` when the permission is missing or belongs to a different pipeline. |
| `DELETE` | `/deployment-pipelines/{id}/permissions/{permissionId}` | **Admin.** Revoke a grant (`204`). |
| `GET` | `/deployment-pipelines/{id}/permissions/groups` | **Admin.** List group-based grants on the pipeline. Each row carries `groupId`, `groupName`, `memberCount`. |
| `POST` | `/deployment-pipelines/{id}/permissions/groups` | **Admin.** Grant/update a user group's access (`201`, upsert by `(pipeline, group)`): same body as the per-user grant with `groupId` in place of `userId`. `404 USER_GROUP_NOT_FOUND` when the group is missing or in another org. Members inherit the grant; effective access is the **most-permissive union** of a user's direct grant and every unexpired group grant (`canTrigger`/`canBreakGlass` OR-ed; expiry is `null` if any contributing grant never expires, otherwise the latest). |
| `PUT` | `/deployment-pipelines/{id}/permissions/groups/{permissionId}` | **Admin.** Update an existing group grant in place (`200`): same body as the group `POST` **minus** `groupId`. `404 DEPLOYMENT_PERMISSION_NOT_FOUND` when the permission is missing or belongs to a different pipeline. |
| `DELETE` | `/deployment-pipelines/{id}/permissions/groups/{permissionId}` | **Admin.** Revoke a group grant (`204`). |

On the grant and update bodies, an omitted `canTrigger`/`canBreakGlass` reads as `false` —
omitting a flag can only de-escalate, never widen, a grant.

### Freeze windows

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-freeze-windows` | **Admin.** List the org's freeze windows. Paginated (`page`, `size`). `sort` accepts `startsAt`, `endsAt`, `createdAt` and `id` and ignores any other property; the default is `createdAt,desc` (newest first), and `id,asc` breaks ties. |
| `GET` | `/deployment-freeze-windows/{id}` | **Admin.** Get one freeze window. `404 DEPLOYMENT_FREEZE_WINDOW_NOT_FOUND`. |
| `POST` | `/deployment-freeze-windows` | **Admin.** Create a freeze window (`201`). `400 DEPLOYMENT_FREEZE_WINDOW_INVALID` on a shape/scope violation (see below). |
| `PUT` | `/deployment-freeze-windows/{id}` | **Admin.** **Full replacement** — same body as `POST` (partial patch across the one-off↔recurring shape constraint is deliberately not supported). |
| `DELETE` | `/deployment-freeze-windows/{id}` | **Admin.** Delete a freeze window (`204`). |

Body fields: `pipelineId` (nullable — null scopes the window to the whole org), `environmentId`
(nullable — requires `pipelineId` and must belong to it), exactly **one** of the two shapes,
`behavior` (`HOLD`/`REJECT`, required), `reason` (free text surfaced to submitters), `enabled`
(default `true`).

**Freeze-window shape.** A window is either **one-off** — `startsAt` + `endsAt` (ISO-8601
instants, `endsAt` after `startsAt`) — or **recurring weekly** — `daysOfWeek` (non-empty array of
ISO day numbers, 1 = Monday … 7 = Sunday), `startTime` + `endTime` (wall-clock `HH:mm[:ss]`,
`startTime ≠ endTime`; `endTime` before `startTime` spans midnight into the following day), and
`timezone` (a valid IANA zone id, e.g. `Europe/Berlin`). Mixing fields of both shapes, or
supplying neither completely, is `400 DEPLOYMENT_FREEZE_WINDOW_INVALID` — mirroring the database
`chk_deployment_freeze_window_shape` constraint. At evaluation time the most-specific active
window wins (environment > pipeline > org-wide); a window that cannot be evaluated (e.g. its
stored timezone is no longer a valid zone id) **fails closed** and counts as an active `HOLD`.
See [docs/05-backend.md → Deployment governance](05-backend.md).

### Deployment requests (#691)

Base path `/api/v1/deployment-requests`. This is the **pipeline-facing** surface: a CI job triggers a
deployment, AccessFlow risk-scores it, applies routing policy, and parks it for human review. The
trigger authenticates with either a JWT **or an AccessFlow API key** (`X-API-Key: <key>` or
`Authorization: ApiKey <key>`) — CI runners use the API key, and the key's owning user is the
submitter for every downstream rule, including "a submitter can never approve their own deployment".

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/deployment-requests` | Trigger a governed deployment (`202`). Requires an active **`can_trigger`** grant on the pipeline — the most-permissive union of the caller's direct grant and every unexpired group grant; `QUERY_ADMIN` holders bypass the grant. **Idempotent**: when `externalRunId` is supplied, a repeat of the same `(pipelineId, environment, version, externalRunId)` returns the **existing** request with **`200 OK`** and creates nothing (a replayed CI job must not queue a second approval). The grant is checked *before* the replay lookup, so a repeat cannot be used to probe for existing runs. Optional **`queryRequestIds`** — on the wire **`query_request_ids`**, like every body field (#1031, ordered, ≤ 50, distinct, no `null` element; omitted, `null` and `[]` all mean "no links"; a misspelt key is ignored, not refused) names the governed query requests the deployment ships — see *Linked query requests on the trigger* below. `400` (Bean Validation: over 50 ids, a repeated id or a `null` element), `403 DEPLOYMENT_REQUEST_PERMISSION_DENIED`, `404 DEPLOYMENT_PIPELINE_NOT_FOUND` / `DEPLOYMENT_ENVIRONMENT_NOT_FOUND` / `DEPLOYMENT_LINKED_QUERY_NOT_FOUND`, `409 DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH`, `422 DEPLOYMENT_LINKED_QUERY_INVALID`. |
| `GET` | `/deployment-requests` | List requests, newest first, then by `id`. Paginated (`page`, `size`). Optional filters: `status`, `pipeline_id`, `environment` (environment **name**, case-insensitive), `version` (exact), `submitted_by` (honoured only for callers who may see the whole org — a **`DEPLOYMENT_REVIEW`** or **`QUERY_ADMIN`** holder; everyone else is hard-scoped to their own submissions, matching the detail endpoint's visibility rule), `from`, `to` (ISO-8601 instants; `from` inclusive, `to` exclusive), `query_request_id` (#1035 — only the requests that link that query request (see *Linked query requests on the trigger* below); the visibility rule above still applies, and an id that matches nothing pages empty — the query itself is never looked up, so the filter is no existence oracle). The list always carries `linked_queries: []`; read one request for its links. |
| `GET` | `/deployment-requests/{id}` | Get one request with its AI analysis summary and review decisions. Visible to the **submitter**, and to any holder of **`DEPLOYMENT_REVIEW`** or **`QUERY_ADMIN`** in the organization; everyone else gets `404` (never `403` — the endpoint is not an existence oracle). The response also carries **`canReview`** and, while the request is `PENDING_REVIEW`, **`review_progress`** (#1361) — see below. |
| `GET` | `/deployment-requests/{id}/verification-samples` | The request's post-deployment verification samples (#1025), oldest first (`sampled_at` ascending) — one entry per check per tick, plus any [pipeline-pushed samples](#pipeline-pushed-samples-1331). Not paginated: a window is bounded by `window / sample_interval × checks` scheduled samples plus at most 500 pushed ones. Same visibility as the detail read (submitter, `DEPLOYMENT_REVIEW`, `QUERY_ADMIN`); anyone else — and an id in another organization — gets `404 DEPLOYMENT_REQUEST_NOT_FOUND`, never `403`. An unverified request returns `[]`. See [Post-deployment verification](#post-deployment-verification-1025). |
| `POST` | `/deployment-requests/{id}/cancel` | Submitter cancels the request (`204`). Allowed from `PENDING_REVIEW`, or from `APPROVED` while a `scheduledFor` deferral is still in the future. `403 DEPLOYMENT_REQUEST_PERMISSION_DENIED` for a non-submitter, `409 DEPLOYMENT_REQUEST_INVALID_STATE` otherwise. |
| `POST` | `/deployment-requests/{id}/nudge` | Remind the undecided reviewers of your own deployment request in review (`204`, #1455). Same rules, `409 REVIEW_NUDGE_NOT_PENDING` and `429 REVIEW_NUDGE_TOO_SOON` as [`POST /queries/{id}/nudge`](#post-queriesidnudge--response-204). A caller who may read the request but did not submit it gets `403 DEPLOYMENT_REQUEST_PERMISSION_DENIED`; anyone else `404`. Audited as `DEPLOYMENT_REVIEW_NUDGED` with `trigger: "manual"`. The detail read carries `nudge_available_at`. |

**`canReview` on the detail response (#770).** A boolean saying whether **the calling viewer** may
record a decision on this request right now. It is the same predicate
`/deployment-reviews/{id}/approve` and `/reject` enforce, evaluated without throwing: the caller is
not the submitter, the request is still `PENDING_REVIEW`, the caller holds `DEPLOYMENT_REVIEW`, and
— unless they hold `REVIEW_OVERRIDE` — they match one of the resolved review plan's stage-1
approver rules (a plan that is absent or names no approvers stays open to any `DEPLOYMENT_REVIEW`
holder). It exists because those approver rules are not derivable from the payload, so a client
cannot decide for itself whether to offer a decision without risking a
`403 DEPLOYMENT_REVIEWER_NOT_ELIGIBLE` on click. It also answers `false` once the caller has already
voted at this stage — their decision is idempotent, so a second one would replay the first rather
than record anything. It is **detail-only**: every other endpoint returning this body — the list,
the trigger, `confirm-execution` and `outcome` — always reports `false`, exactly as `decisions` is
always `[]` on the list. An id the caller
cannot see never reaches the flag — the visibility `404` fires first.

**Reviewer identity on `decisions`.** Each `decisions[]` entry — on every request body that carries
decisions and on the [gate response](#deployment-gate--outcome-reporting-693) — names the reviewer
as `reviewer_id` plus `reviewer_email` and `reviewer_display_name`, read from the reviewer's user
record when the body is built (the identity a query's `review_decisions[].reviewer` carries, kept
flat here like `submitted_by_email`). Both are additive: `reviewer_id` is unchanged, and they are
omitted only when the reviewer's user row no longer exists (nulls are not serialised), so a client
falls back to the id. A deactivated reviewer keeps their name. The users of one body are loaded in
a single query.

Each entry also carries a nested **`reviewer`** object (#1361) — `id`, `email`, `display_name` and
`role` — the shape a query's and an API request's decision use. `role` is the role the reviewer held
**when deciding** (a system role or a custom role's name), stored in
`deployment_review_decisions.reviewer_role_name` (#1368); a decision older than that column shows the
reviewer's current role.
`reviewer` is additive too: the flat fields stay, and it is omitted when the user row no longer
exists. Like the flat fields it is on the gate response's `decisions[]` as well. There is no
`on_behalf_of` — review delegation does not extend to deployments.

```json
"decisions": [
  {
    "id": "…",
    "reviewer_id": "…",
    "reviewer_email": "bob@company.com",
    "reviewer_display_name": "Bob",
    "reviewer": { "id": "…", "email": "bob@company.com", "display_name": "Bob", "role": "REVIEWER" },
    "decision": "APPROVED",
    "comment": "Looks good",
    "stage": 1,
    "decided_at": "2026-12-03T10:00:45Z"
  }
]
```

**`linked_queries` (#1030, #1031).** Every deployment request response carries `linked_queries`, the
governed query requests the deployment ships, in the trigger's order — never `null` and never
omitted. It is populated on the trigger, the detail, `confirm-execution` and `outcome` responses and
is **always an empty array on the list**, like `decisions`. The gate read (`GET /deployment-gate`)
has its own response shape and carries the same array beside `linked_queries_ready` (#1032) — see
[Deployment gate & outcome reporting](#deployment-gate--outcome-reporting-693).
`sequence_order` is the 0-based position in the trigger's `queryRequestIds`. `status`, `query_type`
and the datasource are read live from the query at response time — never from a stored copy. A
linked query deleted since the trigger keeps its element with `status`, `query_type` and the
datasource **omitted**, so a reviewer sees the hole; `datasource_name` is likewise omitted when it
cannot be resolved (null fields are never sent as `null`):

```json
"linked_queries": [
  {
    "query_request_id": "…",
    "sequence_order": 0,
    "status": "APPROVED",
    "query_type": "DDL",
    "datasource_id": "…",
    "datasource_name": "orders-prod"
  }
]
```

**`review_progress` on the detail response (#1361).** Approvals collected so far and the approver
rules still awaited, in the shape of the query detail's `review_progress`
([`GET /queries/{id}`](#get-queriesid--response)).

```json
"review_progress": {
  "current_stage": 1,
  "required_approvals": 2,
  "stages": [
    {
      "stage": 1,
      "approvals_granted": 1,
      "state": "CURRENT",
      "pending_approvers": [
        { "user": { "id": "…", "email": "carol@company.com", "display_name": "Carol", "role": "ADMIN" } },
        { "role": "REVIEWER" }
      ]
    }
  ]
}
```

- Present only on `GET /deployment-requests/{id}` and only while the request is `PENDING_REVIEW`;
  otherwise the key is **omitted**. The list, the trigger, `confirm-execution`, `outcome` and the
  gate response never carry it.
- Deployment review is single-stage, so `stages` always holds exactly one entry (`stage: 1`,
  `current_stage: 1`). `required_approvals` is the request's own count, fixed when it was routed to
  review. `stages[0].state` is `CURRENT`, or `COMPLETED` in the narrow window where the approvals
  are in but the status has not moved yet.
- `pending_approvers` is **rule-level**, taken from the stage-1 approver rules of the plan the
  review service resolves — the environment's review plan, else the pipeline's. A rule naming a
  user yields that `user`; a role rule yields the `role` name only. A role is never expanded into
  its members, and it stays listed until `required_approvals` is reached, at which point the stage
  is `COMPLETED` and the whole list — named users included — is empty. A named user is omitted when
  inactive, when they are the submitter (or the human the request was submitted on behalf of), or
  when they have already decided, whatever the decision. A rule carrying both a user and a role
  lists both. A named user is not checked for `DEPLOYMENT_REVIEW`.
- The block is still returned when the plan yields no stage-1 rule; `pending_approvers` is then
  empty. That covers two cases the block does not tell apart (an empty list can also mean every
  named user was filtered out): no review plan (or a plan with no
  approver rules at all), where any `DEPLOYMENT_REVIEW` holder may decide, and a plan whose rules
  all sit at stage 2 or later, where deployment review — which only ever decides at stage 1 —
  matches nobody and only `REVIEW_OVERRIDE` holders can decide.
- It is display data. Who may actually decide is determined by the review service alone (see
  `canReview` above for the caller's own answer), so a row here is not a guarantee of eligibility.

**Change ticket on every request body (#994).** Each body this resource returns — list, detail,
trigger, `confirm-execution`, `outcome` — carries `change_ticket_required` (mirrors the environment's
flag; `false` when the environment row is gone) and `change_ticket`, the linked ServiceNow / Jira
ticket that explains the request's change-ticket state, chosen exactly as the gate does: the newest
rejected ticket, else the newest approved one, else the newest linked one. It has the gate's shape
(`system`, `external_key`, `url`, `status`, `resolution`, `decision` — `APPROVED`, `REJECTED` or
absent until the ticketing system's callback decides it; nulls are not serialised) and is omitted when
no ticket is linked. On ServiceNow the ticket is an incident. Unlike the gate, it is present at every status, so a reviewer
sees the ticket while the request is still `PENDING_REVIEW`. The list loads tickets for the whole
page in one query.

```json
"change_ticket_required": true,
"change_ticket": {
  "system": "SERVICENOW",
  "external_key": "INC0010042",
  "url": "https://acme.service-now.com/nav_to.do?uri=incident.do?sys_id=…",
  "status": "New"
}
```

`SubmitDeploymentRequestRequest` fields: `pipelineId` (required), `environment` (required, ≤255 —
the environment **name** within the pipeline, because a CI job knows names, not UUIDs),
`version` (required, ≤255 — the semantic artifact version being deployed, e.g. `2.4.1`),
`commitSha` (≤64), `artifactRef`, `runUrl`, `externalRunId` (the provider-side run identifier;
supplying it is what makes the trigger idempotent), `metadata` (free-form JSON object — changelog,
commit list, diff summary; this is what the AI analyzes. The one key AccessFlow itself reads is
`commit_timestamp` — an offset-qualified ISO-8601 instant, e.g. `git show -s --format=%cI` — which
starts the lead-time clock of the deployment metrics, #984), `justification`, `scheduledFor`
(ISO-8601 instant; an `APPROVED` deployment stays non-releasable at the gate (#693) until the
instant passes, and the submitter may still cancel until then), `breakGlass` (boolean, default
`false` — see below; mutually exclusive with `scheduledFor`, the combination is a `400`
validation error), `queryRequestIds` (wire `query_request_ids`; ordered, ≤ 50, distinct — see
below).

**Linked query requests on the trigger (#1031, epic #1029).** The end-to-end lifecycle — trigger,
analysis, gate, execution at confirmation — is
[18-deployment-governance.md → §8b](18-deployment-governance.md#8b-linked-database-changes-epic-1029).
`queryRequestIds` (wire name `query_request_ids`) names, in order,
the governed query requests the deployment ships. The links are written once, at trigger time, and
are **immutable**: there is no endpoint that edits them. Every id is checked after the trigger grant
and in list order; the first failing id is reported, with the id in the problem `detail` (and, on
the `422`, in a `queryRequestId` property beside `reason`):

| Check | Refusal |
|---|---|
| The query exists, belongs to the caller's organization, and the caller may see it — they submitted it, or they hold `QUERY_VIEW_ALL` (the query-read rule every query read path uses) | `404 DEPLOYMENT_LINKED_QUERY_NOT_FOUND`. A query the caller may not see is indistinguishable from one that does not exist — never `403`. |
| `query_type` is `INSERT`, `UPDATE`, `DELETE` or `DDL` (`SELECT` and `OTHER` are refused) | `422 DEPLOYMENT_LINKED_QUERY_INVALID`, `reason: "query_type"` |
| `status` is not `CANCELLED`, `REJECTED`, `TIMED_OUT` or `FAILED` (pending, approved and executed queries are accepted) | `422`, `reason: "status"` |
| The target environment binds a datasource (`datasourceId`, #877) | `422`, `reason: "environment_unbound"` — an unbound environment refuses every link |
| The query's datasource **is** the environment's datasource — a production deploy can never ship a query aimed at staging | `422`, `reason: "datasource_mismatch"` |

**Replay.** A repeated trigger of the same CI run (see the idempotency rule above) compares its
`queryRequestIds` with the stored links **as sets** — order is ignored. The same set returns the
existing request with `200`; a different set is `409 DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH` (a
different set of changes is a different run id). A replay does **not** re-validate the queries: they
may legitimately have progressed since the first trigger.

Visibility is judged for the **key owner**, not an `X-AccessFlow-On-Behalf-Of` principal: a
service account linking a human's queries needs `QUERY_VIEW_ALL`. A break-glass deploy may carry
links. Nothing force-approves the linked queries — each query keeps
its own review. The `DEPLOYMENT_SUBMITTED` / `DEPLOYMENT_BREAK_GLASS_EXECUTED` audit rows (and a
freeze-window `DEPLOYMENT_REJECTED` at submission) carry `linked_query_count` and
`linked_query_ids`.

**Break-glass / emergency deploys (#692, AF-385 mirror).** `breakGlass: true` is a distinct
submission mode for emergencies. It requires **both** an active **`can_break_glass`** grant on
the pipeline (most-permissive union of direct + group grants; required for everyone —
`QUERY_ADMIN` does **not** bypass it) **and** `allowBreakGlass: true` on the target environment;
either missing is `403 DEPLOYMENT_BREAK_GLASS_NOT_ALLOWED`. The request is persisted with
`submission_reason = EMERGENCY_ACCESS` and **force-approved** (`PENDING_AI → APPROVED`) with no
AI analysis, no routing, and no reviewer fan-out. Freeze windows do **not** stop it — an active
`HOLD` or `REJECT` window is bypassed, and the bypassed window's id is recorded in the
`DEPLOYMENT_BREAK_GLASS_EXECUTED` audit row's metadata. Compensating control: every break-glass
deploy opens a **mandatory retro-review** in the break-glass worklist
(`GET /api/v1/admin/break-glass`, AF-385) that an admin — never the submitter — must acknowledge.
The idempotent-replay rule applies unchanged — and it **wins over escalation**: re-triggering an
already-submitted `(pipelineId, environment, version, externalRunId)` with `breakGlass: true`
returns the existing request in whatever state it is in (a stuck `PENDING_REVIEW` run stays
pending). To break-glass a deployment whose normal trigger is already queued, submit with a new
`externalRunId` (or omit it — deduplication only applies when it is supplied).

**Freeze windows at submission.** A **`REJECT`**-behaviour freeze window active for the target
`(pipeline, environment)` auto-rejects the trigger: the request is persisted and immediately moved
to `REJECTED`, and the window's `reason` is echoed back on the response. A **`HOLD`** window does
**not** block submission — it keeps an approved deployment non-releasable at the gate (#693) until
the window closes.

**State machine.** `PENDING_AI → PENDING_REVIEW → APPROVED`, plus `REJECTED` (reviewer, routing
`AUTO_REJECT`, or a `REJECT` freeze window), `CANCELLED` (submitter), `TIMED_OUT` (the
review-timeout job auto-rejects a `PENDING_REVIEW` request older than its review plan's
`approval_timeout_hours` — #692), and the break-glass force-approve `PENDING_AI → APPROVED`
(#692). `APPROVED → EXECUTED` is the pipeline's [execution
confirmation](#deployment-gate--outcome-reporting-693), and `EXECUTED → FAILED` is the one
post-terminal flip a `FAILED` [outcome report](#deployment-gate--outcome-reporting-693) performs
(#693). An illegal transition returns `409 DEPLOYMENT_REQUEST_INVALID_STATE` and carries the
current status as a `currentStatus` property on the `ProblemDetail`.

### Deployment gate & outcome reporting (#693)

The machine-facing contract the whole feature exists for: a CI pipeline triggers a deployment
(#691), polls the **gate** until it answers `releasable: true`, **confirms execution** when it
proceeds, and **reports the outcome** afterwards. Auth is the same as the trigger: JWT **or an
AccessFlow API key** (`X-API-Key` / `Authorization: ApiKey <key>`); the key's owning user is the
caller for every rule below.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-gate` | Poll releasability. Query params (snake_case): either `request_id=<uuid>` **or** all three of `pipeline=<name>`, `version=<v>`, `environment=<env name>` (any other combination is a `400`). Tuple resolution is case-insensitive on the pipeline and environment names and picks the **newest** request for the tuple. `404 DEPLOYMENT_PIPELINE_NOT_FOUND` / `DEPLOYMENT_ENVIRONMENT_NOT_FOUND` / `DEPLOYMENT_REQUEST_NOT_FOUND` for an unknown pipeline, environment, tuple or id — and also when the request exists but the caller may not see it (never `403`; the CI wrappers treat any `404` as **not releasable**). Visibility: the submitter, a `can_trigger` grant holder on the pipeline, or a `DEPLOYMENT_REVIEW` / `QUERY_ADMIN` holder. |
| `POST` | `/deployment-requests/{id}/confirm-execution` | The pipeline acknowledges it proceeded once the gate answered `releasable: true`; transitions `APPROVED → EXECUTED` (`200`, the full request body; audit action `DEPLOYMENT_EXECUTED`, metadata `trigger=pipeline`; on a `change_ticket_required` environment also `change_ticket_required=true` and either `change_ticket_key` or, for break-glass, `change_ticket_bypassed=break_glass` — #993). Only the submitter, a `can_trigger` holder on the pipeline, or `QUERY_ADMIN` may confirm (`403 DEPLOYMENT_REQUEST_PERMISSION_DENIED`); only from `APPROVED` (`409 DEPLOYMENT_REQUEST_INVALID_STATE`) **and** currently releasable (`409 DEPLOYMENT_NOT_RELEASABLE`). Idempotent: confirming an already-`EXECUTED` request returns `200` and changes nothing. Optional body `{ "execute_linked_queries": true }` (#1032; an absent body, `null` or `false` keep the behaviour above) runs the request's still-`APPROVED` [linked queries](#linked-query-requests-on-confirm-execution-1032) in `sequence_order` before the transition — see below; the audit row then also carries `linked_queries_executed` (count). `409 DEPLOYMENT_LINKED_QUERY_FAILED` when a linked query did not execute (the request is now `FAILED`), `409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS` while another confirmation with `execute_linked_queries` holds the request. |
| `POST` | `/deployment-requests/{id}/outcome` | Report what happened after execution. Body `{ "outcome": "SUCCEEDED" \| "FAILED" \| "ROLLED_BACK", "detail": "…" }` (`detail` optional, ≤4000). Same actor rule as confirm-execution. Only after `EXECUTED` (`409 DEPLOYMENT_REQUEST_INVALID_STATE`). **Idempotent**: repeating the same `outcome` returns `200` and changes nothing; a different `outcome` is `409 DEPLOYMENT_OUTCOME_CONFLICT`. A `FAILED` outcome also flips the request `EXECUTED → FAILED`. **One carve-out (#1025):** a `ROLLED_BACK` report over a stored `SUCCEEDED` is accepted (`200`) when — and only when — the request's `verification_status` is `FAILED`; it runs the normal rollback path (version-tracker revert, rollback follow-up review on a `require_review` environment) and its audit row carries `superseded: "SUCCEEDED"`. Every other differing second report stays `409` — including a `ROLLED_BACK` sent while the verification is still `RUNNING`. Audit action `DEPLOYMENT_OUTCOME_REPORTED`. |
| `POST` | `/deployment-requests/{id}/verification-samples` | Push one verification sample of the pipeline's own — a canary step, a smoke test (#1331). Same actor rule as confirm-execution. Accepted only while the request is `EXECUTED` with `verification_status = RUNNING` (`409 DEPLOYMENT_VERIFICATION_NOT_RUNNING` otherwise — before the `SUCCEEDED` report the window has not opened, after the verdict it is final). **Idempotent on `step_key`**: the first report is `201`, a repeat with the same `passed` is `200` and writes nothing, a repeat with a different `passed` is `409 DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT`. See [Pipeline-pushed samples](#pipeline-pushed-samples-1331). |

**Gate response:**

```json
{
  "request_id": "…",
  "status": "APPROVED",
  "releasable": true,
  "approvals": { "required": 2, "granted": 2 },
  "decisions": [ { "id": "…", "reviewer_id": "…", "reviewer_email": "bob@company.com", "reviewer_display_name": "Bob", "reviewer": { "id": "…", "email": "bob@company.com", "display_name": "Bob", "role": "REVIEWER" }, "decision": "APPROVED", "comment": null, "stage": 1, "decided_at": "…" } ],
  "frozen": false,
  "freeze_reason": null,
  "scheduled_for": null,
  "ai_risk_level": "LOW",
  "change_ticket_required": true,
  "change_ticket": {
    "system": "SERVICENOW",
    "external_key": "CHG0012345",
    "url": "https://acme.service-now.com/change_request.do?sys_id=…",
    "status": "Implement",
    "decision": "APPROVED"
  },
  "verification_status": "FAILED",
  "verification_detail": "health: 3/3 failed samples",
  "linked_queries_ready": false,
  "linked_queries": [
    { "query_request_id": "…", "sequence_order": 0, "status": "EXECUTED", "query_type": "DDL", "datasource_id": "…", "datasource_name": "orders-prod" },
    { "query_request_id": "…", "sequence_order": 1, "status": "PENDING_REVIEW", "query_type": "DDL", "datasource_id": "…", "datasource_name": "orders-prod" }
  ]
}
```

`linked_queries_ready` and `linked_queries` (#1032) are additive. `linked_queries` is the request's
linked query requests in trigger order, read live — the shape of the request body's
response body's [`linked_queries`](#deployment-requests-691) (an empty array when the deployment ships none).
`linked_queries_ready` is `true` when **every** linked query is `APPROVED` or `EXECUTED` — vacuously
`true` with no links — and `false` as soon as one is in any other state or has been deleted. It
reads `false` on the fail-closed error path, which makes no claim.

`verification_status` / `verification_detail` (#1025) are additive (`verification_detail` is
omitted while unset, like every null) and report the
[post-deployment verification](#post-deployment-verification-1025) state; they never feed
`releasable` — verification runs after release.

`change_ticket_required` and `change_ticket` (#993) are additive — a pre-#993 CI wrapper that
branches on `releasable` alone keeps working. `change_ticket_required` mirrors the environment's
`change_ticket_required` flag (it reads `false` on the fail-closed error path, which makes no
claim — like `frozen`); `change_ticket` is the linked ticket the gate judged by — the
newest rejected one when one exists (it is the blocker), else the newest approved one, otherwise the
newest — and is omitted when none is linked, when the
flag is off, or for a break-glass request (nulls are not serialised). `decision` is `APPROVED`,
`REJECTED` or absent (not yet resolved).

**Releasability is one pure, fail-closed function**:
`releasable = status == APPROVED && !frozen && (scheduled_for == null || scheduled_for <= now)
&& (!change_ticket_required || ticket_approved) && linked_queries_ready`.
`linked_queries_ready` (#1032) is evaluated inside the same fail-closed wrapper: a failed query
lookup answers `releasable: false`. Unlike the freeze and ticket conjuncts, **break-glass requests
do not skip it** — an emergency deployment still waits for its linked queries, which need their own
break-glass to bypass review.
`ticket_approved` (#993) holds when **at least one** linked change ticket has
`decision = APPROVED` and **none** has `decision = REJECTED`; it is computed from the
`deployment_tickets` rows only, never from a channel's configuration. No linked ticket, only
unresolved tickets, or a failed lookup all answer `releasable: false` — so a flagged environment
whose request no ticketing channel opened a ticket for **never releases**. Break-glass requests skip
this conjunct exactly as they skip the freeze check, and the bypass is recorded on the
`DEPLOYMENT_EXECUTED` audit row (`change_ticket_bypassed = break_glass`).
`frozen` is true when **any** enabled freeze window (`HOLD` *or* `REJECT` behaviour) is active for
the request's `(pipeline, environment)` — deliberately stricter than "HOLD only": a `REJECT`
window normally auto-rejects at submission, but a request approved *before* the window started
must not sail through mid-freeze. `freeze_reason` echoes the winning window's `reason`.
Break-glass requests (`submission_reason = EMERGENCY_ACCESS`) skip the freeze check entirely —
they already bypassed it at submission. **Any lookup or evaluation error answers
`releasable: false`** — no code path answers "releasable" by default. Requests that become
releasable later (a `HOLD` window closing, a `scheduled_for` instant passing) are additionally
announced **once** by the `ScheduledDeploymentReleaseJob` (see
[05-backend.md](./05-backend.md)), so push-style integrations don't need tight polling.

#### Linked query requests on confirm-execution (#1032)

Approving a deployment never executes the query requests it links. The gate only waits until each
one is `APPROVED` or `EXECUTED`; who runs an `APPROVED` link is the pipeline's choice (either way,
the run-query CI action with `execute: "false"` is how a pipeline submits the queries and stops at
`APPROVED`, ready to link — #1034):

- **The pipeline runs them itself** with `POST /queries/{id}/execute` — which only the query's
  submitter or an admin may call, so the pipeline's key must be the one that submitted them — and
  then confirms with no body. The run-query action submits *new* SQL and cannot run an existing
  linked query. Without `execute_linked_queries`, `confirm-execution` executes nothing: a
  still-`APPROVED` link stays `APPROVED`, and the deployment is confirmed regardless.
- **AccessFlow runs them at confirmation.** With `{ "execute_linked_queries": true }`, after the
  usual actor, state and releasability checks, each link is taken in `sequence_order`: an `EXECUTED`
  one is skipped, an `APPROVED` one is executed through the normal query execution path — as its
  submitter, with every proxy guard, results, the query's own `QUERY_EXECUTED` audit row (metadata
  `trigger=linked_query`) and notifications. Only when every link is `EXECUTED` does the deployment
  move `APPROVED → EXECUTED`.

Releasability is re-checked before every link and before the transition, so a freeze window that
opens mid-run stops the remaining links with `409 DEPLOYMENT_NOT_RELEASABLE` and the request stays
`APPROVED`. A link that is `APPROVED` but **does not run** — its own `scheduled_for` is still in the
future, it is a recurring series, or another execution of it is in progress — answers the same
retryable `409 DEPLOYMENT_NOT_RELEASABLE`; nothing changes.

**No rollback, first failure stops.** When a link's execution ends in any other state than
`EXECUTED` (it failed, it changed state since the gate check, or the attempt threw), the deployment moves
`APPROVED → FAILED`, a system audit row `DEPLOYMENT_LINKED_QUERY_FAILED` is written (null actor,
metadata `trigger=linked_query`, `query_request_id`, `sequence_order`, `query_status`, `pipeline_id`,
`version`), the remaining links are left exactly as they are, and the call answers below.
`queryStatus` is omitted when the attempt threw and no status could be read. If another
confirmation (one without the flag) moved the request out of `APPROVED` while the link ran, nothing
is written and the answer is `409 DEPLOYMENT_REQUEST_INVALID_STATE` instead.

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "error": "DEPLOYMENT_LINKED_QUERY_FAILED",
  "detail": "Linked query request … (position 1) did not execute: FAILED. The deployment is now FAILED; later linked queries were not run",
  "queryRequestId": "…",
  "sequenceOrder": 1,
  "queryStatus": "FAILED",
  "timestamp": "…"
}
```

Statements that already ran are **not** undone. Confirmations that execute links are serialized
per deployment request across replicas: a second one arriving while the first runs is
`409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS`. Retry it: once the first finished, the retry is the usual
idempotent `200` if it succeeded, or `409 DEPLOYMENT_REQUEST_INVALID_STATE` if a link failed and the
request is now `FAILED`. A confirmation without the flag takes no lock. The lock's ceiling is
`accessflow.deploygov.confirm-lock-ttl` (default `PT30M`): it covers the whole linked sequence and
only expires the lock — it never stops a run — so size it above the slowest full set of
migrations.

**Rollback follow-up reviews.** A `ROLLED_BACK` outcome on an environment with
`require_review = true` opens a follow-up review record that approvers must acknowledge —
the deployment-side mirror of the break-glass retro-review. Base path
`/api/v1/deployment-rollback-reviews`, **`DEPLOYMENT_REVIEW`** permission, org-scoped, JWT-side.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-rollback-reviews` | List the org's rollback reviews, newest first. Paginated (`page`, `size`); optional `status` filter (`PENDING_REVIEW` \| `REVIEWED`). |
| `GET` | `/deployment-rollback-reviews/{id}` | Get one review. `404 DEPLOYMENT_ROLLBACK_REVIEW_NOT_FOUND` for a missing or cross-org id. |
| `POST` | `/deployment-rollback-reviews/{id}/acknowledge` | Acknowledge the rollback (`200`, optional `{ "comment": "…" }` ≤2000; audit action `DEPLOYMENT_ROLLBACK_REVIEWED`). The deployment's **submitter can never acknowledge their own rollback** (`409 DEPLOYMENT_ROLLBACK_REVIEW_SELF_ACKNOWLEDGE`). Acknowledging an already-`REVIEWED` record is an idempotent no-op returning the current state. |

### Post-deployment verification (#1025)

When an environment carries a `verification` config (#1023), the pipeline's **`SUCCEEDED`
outcome report** — never `confirm-execution`, which fires before the deploy steps run — opens a
verification window: the config is snapshotted onto the request, `verification_status` becomes
`RUNNING` and `verification_started_at` is the report instant. `DeploymentVerificationJob`
samples every check once per `sample_interval`; a check whose failed-sample count reaches
`failure_threshold` **fails** the verification and flips the request `EXECUTED → FAILED`, while
`outcome` stays `SUCCEEDED` (the pipeline's claim, and the evidence it was wrong). A window that
elapses without a breach ends `PASSED`. There is **no automatic rollback** and no version-tracker
revert on a breach — report `ROLLED_BACK` afterwards (the carve-out above) once you have rolled
back. Break-glass deployments are verified like any other.

| `verification_status` | Meaning |
|---|---|
| `PENDING` | Not started — no outcome reported yet. |
| `RUNNING` | Window open; samples being taken. |
| `PASSED` | The window elapsed with no check reaching its threshold. |
| `FAILED` | A check reached its threshold (or the snapshot was unreadable — fail closed); the request is now `FAILED`. |
| `SKIPPED` | Never verified: no config on the environment (`verification_detail: "no verification configured"`) or a `FAILED` / `ROLLED_BACK` first outcome (`"outcome:FAILED"` / `"outcome:ROLLED_BACK"`). |

Request detail and list bodies carry `verification_status`, `verification_started_at`,
`verification_finished_at` and `verification_detail` (breach detail reads
`"<check>: <n>/<threshold> failed samples"`); the gate carries `verification_status` and
`verification_detail`. Since #1027 the request detail and list bodies — not the gate — also
carry `verification_snapshot`: the config the window was opened with, omitted until a window
opens (and when the stored snapshot cannot be read), e.g. `{ "window": "PT15M",
"sample_interval": "PT30S", "failure_threshold": 3, "check_count": 2,
"pipeline_failure_threshold": 3 }` (`pipeline_failure_threshold` is the *effective* threshold for
pushed samples — the config's own value, or `failure_threshold`; #1331). It deliberately carries
**no** check names, URLs or queries: the request is readable by its submitter and reviewers,
while an environment's config is admin-only. A breach reaches the submitter's browser through
the existing
`deployment.status_changed` WebSocket event.

**Sample entry** (`GET /deployment-requests/{id}/verification-samples`):

```json
[
  {
    "id": "…",
    "deployment_request_id": "…",
    "check_name": "health",
    "check_kind": "HTTP_HEALTH",
    "sampled_at": "…",
    "passed": false,
    "observed_value": "503",
    "detail": "expected status 200, got 503",
    "source": "JOB"
  },
  {
    "id": "…",
    "deployment_request_id": "…",
    "check_name": "canary",
    "sampled_at": "…",
    "passed": true,
    "observed_value": "step 2 of 4 healthy",
    "source": "PIPELINE",
    "step_key": "canary-2"
  }
]
```

#### Pipeline-pushed samples (#1331)

While a window is `RUNNING` the pipeline may add samples of its own with
`POST /deployment-requests/{id}/verification-samples`:

```json
{
  "step_key": "canary-2",
  "check_name": "canary",
  "passed": true,
  "observed_value": "step 2 of 4 healthy",
  "detail": "error rate 0.1%"
}
```

| Field | Rules |
|---|---|
| `step_key` | Required, 1–128 characters of `A-Z a-z 0-9 . _ : -`. The idempotency key, unique per deployment request — use one per canary step or test run. |
| `passed` | Required boolean. |
| `check_name` | Optional, ≤ 64. A display label; defaults to `pipeline`. |
| `observed_value` | Optional, ≤ 255. |
| `detail` | Optional, ≤ 4000. |

The response wraps the stored sample entry with the request's verification status after the push
(`201` when created, `200` for an identical repeat — a repeat is answered from the stored row even
after the window has closed, so a retried CI step that delivered the breaching sample still
succeeds):

```json
{
  "sample": { "id": "…", "deployment_request_id": "…", "check_name": "canary", "sampled_at": "…",
              "passed": true, "observed_value": "step 2 of 4 healthy", "detail": "error rate 0.1%",
              "source": "PIPELINE", "step_key": "canary-2" },
  "verification_status": "RUNNING"
}
```

`verification_status` is `FAILED` when this sample reached the threshold. Errors: `403 DEPLOYMENT_REQUEST_PERMISSION_DENIED`,
`404 DEPLOYMENT_REQUEST_NOT_FOUND`, `409 DEPLOYMENT_VERIFICATION_NOT_RUNNING` (carries
`verificationStatus`), `409 DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT`, and
`409 DEPLOYMENT_VERIFICATION_SAMPLE_LIMIT` once the request holds 500 pushed samples (carries
`limit`; a repeat of a step key already stored is still answered `200`).

**Pushed samples count, but apart from the scheduled checks.** Every failed pushed sample of a
request counts toward one aggregate `pipeline` pseudo-check, whatever its `check_name`; the
threshold is the config's optional `pipeline_failure_threshold` (1–20), falling back to
`failure_threshold` when unset. A pushed sample never counts against a scheduled check — not even
one that shares its name — and a scheduled sample never counts against the pseudo-check. Reaching
the threshold fails the verification **immediately** (the same `EXECUTED → FAILED` flip as a
scheduled breach, `verification_detail: "pipeline: <n>/<threshold> failed samples"`), audited as
`DEPLOYMENT_VERIFICATION_FAILED` with `trigger: "pipeline_sample"` and the pushing caller as the
actor. A pushed *pass* never ends the window early — `PASSED` still waits out the configured
window. Pushing a sample does not move the scheduled sampling cadence.

Sample entries carry `source` (`JOB` for a scheduled check, `PIPELINE` for a pushed sample) and,
for a pushed sample, `step_key`; `check_kind` is omitted on a pushed sample.

### Version inventory & drift (#742)

The read-only answer to "which version runs where right now?", computed over the #741
`deployment_environment_versions` projection. **Drift is a read-time computation only** — there
is no scheduled drift job, no drift notifications, and no semver parsing (version strings are
free-form; comparison is plain string inequality). JWT-side.

Visibility on the two per-pipeline endpoints is service-enforced: **`DEPLOYMENT_PIPELINE_MANAGE`**,
**`DEPLOYMENT_REVIEW`**, **`QUERY_ADMIN`**, or an effective `can_trigger` grant on the pipeline
(trigger holders may see their pipelines' versions). Anything else — including a pipeline in
another org — reads as `404 DEPLOYMENT_PIPELINE_NOT_FOUND`, never `403`, so the endpoints are not
an existence oracle. (`QUERY_ADMIN` is a deliberate addition over the #742 issue text, matching
every other deploygov view-all predicate — the gate and the request list already let admins see
everything these matrices are derived from.)

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-pipelines/{id}/environment-versions` | The version matrix for one pipeline: **every** environment (never-deployed ones included, with null version fields), ordered by `sort_order` then name. Not paginated — the environment list is admin-curated and small. Visibility rule above. |
| `GET` | `/deployment-environment-versions` | The org-wide matrix over environments deployed at least once. **`DEPLOYMENT_PIPELINE_MANAGE`**, **`DEPLOYMENT_REVIEW`** or **`QUERY_ADMIN`** only (a trigger-only user gets `403`). Paginated (`page`, `size`); filters (snake_case): `pipeline_id`, `tag` (exact match against any element of the environment's `tags` array — the same `?tag=` shape as the query-template list), `environment` (name, case-insensitive), `drifted` (boolean). Ordered by pipeline name, then `sort_order`, then environment name. |
| `GET` | `/deployment-pipelines/{id}/environments/{envId}/history` | The environment's deployment timeline, derived straight from `deployment_requests` (no new storage): newest first (`created_at` DESC), paginated (`page`, `size`), optional `status` filter. Same visibility rule as the per-pipeline matrix; an `envId` missing or on a different pipeline is `404 DEPLOYMENT_ENVIRONMENT_NOT_FOUND`. |

**Matrix row:**

```json
{
  "pipeline_id": "…",
  "pipeline_name": "payments-api",
  "environment": { "id": "…", "name": "prod-acme", "tags": ["prod", "acme"], "sort_order": 3 },
  "current_version": "2.4.0",
  "current_request_id": "…",
  "deployed_at": "…",
  "previous_version": "2.3.9",
  "last_outcome": "SUCCEEDED",
  "drift": {
    "latest_version": "2.4.1",
    "latest_deployed_at": "…",
    "drifted": true,
    "days_behind": 4,
    "deployments_behind": 1
  }
}
```

**Drift rules** (all computed per pipeline, at read time):

- `latest_version` / `latest_deployed_at` come from the pipeline's tracker row with the newest
  `deployed_at` whose `last_outcome` is null or `SUCCEEDED` — always over the pipeline's **full**
  row set: the `tag` / `environment` / `drifted` filters narrow which rows you see, never what
  they are compared against.
- `drifted` is plain string inequality between `current_version` and `latest_version`. A row
  whose `current_version` is null (post-rollback unknown, or a never-deployed environment in the
  per-pipeline matrix) is `drifted: true` whenever a latest version exists, with the null
  surfaced as-is; when the pipeline has no successful deployment at all, a null-current row is
  not drifted. The converse also holds and is deliberate: a row with a **non-null**
  `current_version` on a pipeline with **no** qualifying latest (every tracker row's
  `last_outcome` is `FAILED`/`ROLLED_BACK`) reports `drifted: true` against a null
  `latest_version` — the latest is unknown, so the row is conservatively flagged rather than
  declared clean.
- A non-drifted row short-circuits to `days_behind: 0` / `deployments_behind: 0` — an environment
  running the latest version is never "behind", however early it got it.
- `days_behind` = whole days between the row's `deployed_at` and `latest_deployed_at` (clamped at
  0); null when the row has no `deployed_at` or the pipeline has no qualifying latest.
- `deployments_behind` = distinct versions successfully deployed on the pipeline (any
  environment) **after** the row's `deployed_at`, excluding the row's own `current_version`;
  null when the row has no `deployed_at`. "Successfully deployed" means an `EXECUTED` request
  whose outcome is null or `SUCCEEDED`, timed by `deployment_requests.executed_at` — stamped on
  the `APPROVED → EXECUTED` transition since #742 (pre-existing executed rows — including those
  a `FAILED` outcome later flipped to `FAILED` — are backfilled with
  `COALESCE(outcome_reported_at, updated_at)`, a deterministic upper bound of execution time).

**History entry** (the full request detail — AI analysis, decisions — lives on
`GET /deployment-requests/{id}`, whose visibility is narrower: submitter, `DEPLOYMENT_REVIEW`,
or `QUERY_ADMIN` — a `can_trigger`-only or `DEPLOYMENT_PIPELINE_MANAGE`-only caller sees the
history row but 404s on the drill-down. Unlike the `/deployment-requests` list, this endpoint is
addressable by environment id and open to `can_trigger` holders under the 404-never-403 rule):

```json
{
  "request_id": "…",
  "version": "2.4.1",
  "status": "EXECUTED",
  "outcome": "SUCCEEDED",
  "outcome_reported_at": "…",
  "submitted_by": "…",
  "submission_reason": "USER_SUBMITTED",
  "commit_sha": "…",
  "run_url": "…",
  "created_at": "…",
  "executed_at": "…"
}
```

### Deployment metrics (#984, epic #983)

DORA metrics plus the approval-SLA half, **computed at read time** over `deployment_requests` and
`deployment_review_decisions` — no metrics table, no snapshot job. JWT-side. The endpoints share
the visibility rules of the version inventory above: the per-pipeline endpoint is open to
**`DEPLOYMENT_PIPELINE_MANAGE`**, **`DEPLOYMENT_REVIEW`**, **`QUERY_ADMIN`** and effective
`can_trigger` holders and answers `404 DEPLOYMENT_PIPELINE_NOT_FOUND` (never `403`) to anyone
else; the org-wide endpoint is functional-permission-only.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-pipelines/{id}/metrics` | Metrics for one pipeline. `404` when the pipeline is unknown, in another org, or not visible to the caller. |
| `GET` | `/deployment-metrics` | Metrics across the org's pipelines. **`DEPLOYMENT_PIPELINE_MANAGE`**, **`DEPLOYMENT_REVIEW`** or **`QUERY_ADMIN`** only (a trigger-only user gets `403`). Extra optional filter `pipeline_id` — a pipeline in another org simply yields empty metrics. |
| `GET` | `/deployment-metrics/environments` | The same metrics broken down per (pipeline, environment) — #987. Same permissions and filters as `/deployment-metrics` (`pipeline_id` included; a trigger-only user gets `403`). Unpaginated: every environment of every in-scope pipeline is listed, zero-activity ones included, ordered by pipeline name, then environment `sort_order`, then name. |

**Query parameters (all three, snake_case):**

| Param | Type | Description |
|-------|------|-------------|
| `from` | ISO-8601 instant | Window start, inclusive. Default: `to` minus 30 days. |
| `to` | ISO-8601 instant | Window end, exclusive. Default: now — or `from` plus 30 days when only `from` is given. |
| `environment` | string | Environment name, case-insensitive (the version-matrix filter shape). On the two org-wide endpoints it matches that name on every pipeline. An unknown name yields empty metrics, not `404`. |

`from >= to`, or a window longer than **366 days**, is `400 DEPLOYMENT_METRICS_PERIOD_INVALID`.

**Response:**

```json
{
  "period": { "from": "2026-09-23T00:00:00Z", "to": "2026-10-23T00:00:00Z" },
  "deployment_frequency": { "total": 42, "per_day": 1.4 },
  "lead_time": { "p50_seconds": 5400, "p95_seconds": 86400, "sample_size": 42, "source": "MIXED" },
  "change_failure_rate": { "rate": 0.0952, "failed": 3, "rolled_back": 1, "unreported": 5, "executed": 42 },
  "time_to_restore": { "p50_seconds": 1800, "p95_seconds": 7200, "restored": 3, "open_incidents": 1 },
  "approval_latency": { "p50_seconds": 900, "p95_seconds": 14400, "sample_size": 30 },
  "timeout_rate": { "rate": 0.0312, "timed_out": 1, "entered_review": 32 },
  "break_glass_count": 2,
  "daily": [
    { "date": "2026-09-23", "deployments": 2, "failed": 0, "rolled_back": 0 }
  ]
}
```

**Response of `/deployment-metrics/environments` (#987)** — one entry per environment, each the
blocks above narrowed to exactly that environment (the same computation the org-wide endpoint
runs with `pipeline_id` + that environment). Entries carry no `period` or `daily`; the window is
reported once at the top level:

```json
{
  "period": { "from": "2026-09-23T00:00:00Z", "to": "2026-10-23T00:00:00Z" },
  "environments": [
    {
      "pipeline_id": "…", "pipeline_name": "payments-api",
      "environment_id": "…", "environment_name": "production",
      "deployment_frequency": { "total": 12, "per_day": 0.4 },
      "lead_time": { "p50_seconds": 5400, "p95_seconds": 86400, "sample_size": 12, "source": "SUBMITTED_AT" },
      "change_failure_rate": { "rate": 0.0833, "failed": 1, "rolled_back": 0, "unreported": 2, "executed": 12 },
      "time_to_restore": { "p50_seconds": 1800, "p95_seconds": 1800, "restored": 1, "open_incidents": 0 },
      "approval_latency": { "p50_seconds": 900, "p95_seconds": 3600, "sample_size": 10 },
      "timeout_rate": { "rate": 0.0, "timed_out": 0, "entered_review": 10 },
      "break_glass_count": 0
    }
  ]
}
```

`environment` matches the environment name case-insensitively; an unknown name, or a
`pipeline_id` in another org, yields `"environments": []`.

Percentiles are null on an empty sample (never `0`); `rate` fields are null when the
denominator is `0`; `lead_time.source` is null when the sample is empty. Like every response,
null fields are **omitted** from the JSON rather than serialised as `null`, so treat a missing
`p50_seconds` / `rate` / `source` as "no data". `daily` has one entry
per UTC day the window touches, zero-filled. Seconds are rounded to whole numbers.

**Metric definitions.** Each metric is windowed `[from, to)` on its own time axis; day buckets
are UTC days (`date_trunc('day', ts AT TIME ZONE 'UTC')`), independent of the server's zone.

| Metric | Definition |
|---|---|
| Deployment frequency | count of rows with `executed_at` in the window (an `EXECUTED → FAILED` flip keeps its `executed_at`, so it still counts as a deployment); `per_day` = `total` ÷ window length in days |
| Lead time (p50/p95) | `metadata->>'commit_timestamp'` (ISO-8601, documented key), falling back to `created_at`, → `executed_at`. Send an offset-qualified ISO-8601 instant (`Z`, `±hh`, `±hhmm` or `±hh:mm`): the value is read by `af_try_parse_iso_instant` (V203), so a value without an offset, or one it cannot parse, falls back to `created_at` rather than being guessed in some zone. A commit timestamp later than `executed_at` counts as a `0`-second sample. `source` is `COMMIT_TIMESTAMP` (every sample used the commit timestamp), `SUBMITTED_AT` (none did) or `MIXED` |
| Change failure rate | rows with `outcome IN (FAILED, ROLLED_BACK)` ÷ rows with `executed_at` in the window; an unreported outcome counts as not-failed, and the `unreported` count is returned so the UI can caveat |
| Time to restore (p50/p95) | for each `FAILED`/`ROLLED_BACK` outcome reported in the window: `outcome_reported_at` → the `executed_at` of the next request (executed after the failed one) on the same pipeline + environment whose outcome is `SUCCEEDED`; unrestored incidents are excluded from the percentiles and returned as `open_incidents`. A success that executed before the failure was reported counts as a `0`-second restore |
| Approval latency (p50/p95) | `review_started_at` → the request's last `deployment_review_decisions.decided_at`, windowed on that last decision; only requests a human finished deciding (status `APPROVED`, `REJECTED`, `EXECUTED` or `FAILED` with a decision row — a request still in review, timed out or cancelled after a partial approval is left out) — routing auto-approvals and break-glass never waited on anyone; requests decided through a change ticket (#992, system-attributed, no decision row) and rows that pre-date `review_started_at` are excluded too |
| Timeout rate | `TIMED_OUT` ÷ requests that entered review (`review_started_at IS NOT NULL`, or for rows pre-dating the column: a decision row exists or status is `TIMED_OUT`), windowed on `created_at` |
| Break-glass count | rows with `submission_reason = 'EMERGENCY_ACCESS'` in the window, by `created_at` |

Lead time depends on the pipeline putting `commit_timestamp` in its submission `metadata` (for
example `git show -s --format=%cI`); the CI wrappers pass `metadata` through verbatim and author
no keys of their own, so most installs start on the `created_at` fallback.

### Deployment reviews (#692)

Base path `/api/v1/deployment-reviews`, **`DEPLOYMENT_REVIEW`** permission, org-scoped, JWT-only
(the human half of the pipeline — machine auth stays on `/deployment-requests`). The decision
semantics mirror API-call reviews: a **single review stage** (the `stage` column is persisted as
`1` and kept for future multi-stage chains), idempotent per-reviewer decisions, quorum counting
against the request's `required_approvals` (already folded together from the environment
override, review plan, and any routing `REQUIRE_APPROVALS`/`ESCALATE` arithmetic at routing
time), and an immediate terminal reject.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/deployment-reviews` | The caller's pending review queue: `PENDING_REVIEW` requests in the org, **always excluding the caller's own submissions**, filtered to the environments whose resolved review plan the caller may approve (a plan with no approver rules is open to any `DEPLOYMENT_REVIEW` holder; `REVIEW_OVERRIDE` sees everything). Newest first, then by `id`. Paginated (`page`, `size`); optional `pipeline_id` filter. |
| `POST` | `/deployment-reviews/{id}/approve` | Record an approval (`200`, optional `{ "comment": "…" }` ≤2000). Promotes the request to `APPROVED` once distinct approvals reach `required_approvals`. **Idempotent**: a repeat decision by the same reviewer returns the original decision with `duplicate: true` and changes nothing. |
| `POST` | `/deployment-reviews/{id}/reject` | Record a rejection (`200`, same body). A **single** rejection moves the request to `REJECTED` immediately. Also idempotent per reviewer. |

Decision errors: `409 DEPLOYMENT_REQUEST_SELF_APPROVAL` — the submitter (the API key's owning
user) can never decide their own deployment, regardless of role; `409
DEPLOYMENT_REQUEST_INVALID_STATE` (with `currentStatus`) when the request is not
`PENDING_REVIEW`; `403 DEPLOYMENT_REVIEWER_NOT_ELIGIBLE` when the resolved review plan names
approvers and the caller matches none of its stage-1 rules (by user id or role name;
`REVIEW_OVERRIDE` bypasses); `404 DEPLOYMENT_REQUEST_NOT_FOUND` for a missing or cross-org id.
The decision response carries `decisionId`, `decision`, `resultingStatus`, and `duplicate`.
(Note: self-approval is deliberately a `409` here, not the `403` the API-review surface uses —
the conflict is with the resource's provenance, not the caller's permissions.)

### Deployment routing policies (#691)

Base path `/api/v1/admin/deployment-routing-policies`, **`DEPLOYMENT_PIPELINE_MANAGE`**, org-scoped.
Ordered, attribute-based rules evaluated after AI analysis and before reviewer fan-out: the **first
enabled policy by ascending `priority` whose conditions all match** decides how the deployment is
routed; on no match the deployment falls through to the target environment's `requireReview` flag
and review plan.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/deployment-routing-policies` | List the org's policies in ascending `priority` order (not paginated). |
| `GET` | `/admin/deployment-routing-policies/{id}` | Get one policy. `404 DEPLOYMENT_ROUTING_POLICY_NOT_FOUND`. |
| `POST` | `/admin/deployment-routing-policies` | Create (`201`, `Location` header). `409 DEPLOYMENT_ROUTING_POLICY_PRIORITY_CONFLICT`, `400 DEPLOYMENT_ROUTING_POLICY_INVALID`. |
| `PUT` | `/admin/deployment-routing-policies/{id}` | Update. Omitted/null fields stay unchanged; pass `clear_pipeline: true` to widen a pipeline-scoped policy to the whole org. Re-checks the priority guard, excluding the policy itself. |
| `DELETE` | `/admin/deployment-routing-policies/{id}` | Delete (`204`). |

Body fields: `pipeline_id` (nullable — null scopes the policy to every pipeline in the org), `name`
(1–255, required), `action` (`AUTO_APPROVE` / `AUTO_REJECT` / `REQUIRE_APPROVALS` / `ESCALATE`,
required), `required_approvals` (≥1; required for `REQUIRE_APPROVALS` — the absolute approver count,
**replacing** the plan's — and for `ESCALATE` — a delta **added** to the resolved count, default
`1`; must be null for `AUTO_APPROVE` / `AUTO_REJECT`), `priority` (unique within the organization),
`enabled` (default `true`), and `conditions`. **A key the body does not have is `400`**
(`validation.deployment_routing_policy.unknown_field`), on create and on update: a camelCase or
misspelled `pipeline_id` would otherwise be dropped and leave a policy for every pipeline of the
organization, and on update — where a null field means "unchanged" — a silent no-op.

`conditions` is a flat object; **every present key is AND-ed, an absent or empty key is
unconstrained**, and `{}` matches everything. On the wire the keys are snake_case, like every other
request field; the camelCase names in the table below are the stored form. **An unknown key is
`400`** (`validation.deployment_routing_policy.unknown_field`), not ignored: a misspelled or
camelCase key would otherwise bind nothing and leave a policy that matches every deployment.

```json
{
  "environments":   ["production", "prod-eu"],
  "providers":      ["GITHUB_ACTIONS", "GITLAB_CI"],
  "min_risk_level": "HIGH",
  "version_globs":  ["2.*", "*-rc*"],
  "days_of_week":   [5, 6, 7],
  "start_time":     "16:00",
  "end_time":       "23:59",
  "timezone":       "Europe/Berlin"
}
```

| Key | Meaning |
|---|---|
| `environments` | Environment names, case-insensitive, any-of. |
| `providers` | `PipelineProvider` names, case-insensitive, any-of. |
| `minRiskLevel` | Inclusive floor (`LOW`/`MEDIUM`/`HIGH`/`CRITICAL`). **Never matches when the risk signal is absent**, so a risk-gated policy does not fire on a pipeline with `aiAnalysisEnabled: false` — such a deployment falls through to the environment's `requireReview`. |
| `versionGlobs` | Globs over the artifact `version`; `*` matches any run of characters (dots included), everything else is literal, case-insensitive, any-of. |
| `daysOfWeek`, `startTime`, `endTime`, `timezone` | A recurring local-time window, evaluated in the policy's own IANA `timezone` (default `UTC`). ISO day numbering (1 = Monday … 7 = Sunday); the window is `[startTime, endTime)`; an `endTime` before `startTime` spans midnight, with day membership belonging to the day the window *starts*. `daysOfWeek` alone means the whole local day; times alone mean every day. Supplying **one** time without the other is `400 DEPLOYMENT_ROUTING_POLICY_INVALID` — a half-open window has no meaning, and treating it as unconstrained would silently widen the policy to every deployment. |

Validation is at the admin boundary: an unknown timezone, a day number outside 1–7, equal or
half-specified start/end times, or a `requiredApprovals` that does not match the chosen action is
`400 DEPLOYMENT_ROUTING_POLICY_INVALID`. At **evaluation** time a policy that still cannot be
evaluated (its stored `conditions` no longer parse, its timezone was removed from the tz database)
is **skipped with a WARN** — deliberately the opposite of the freeze-window evaluator's fail-closed
behaviour. A broken freeze must still hold deployments; a broken routing policy must never silently
auto-approve or auto-reject, and skipping it drops the deployment through to the environment's
`requireReview` (which defaults to `true`).

## Schema Change Governance (#879, #880, #881, #883, epic #870)

Governed DDL **change sets**: an ordered list of schema statements authored once under a
`deploygov` pipeline, validated at save time, promoted along that pipeline's environment
ladder (#880), and watched afterwards by a scheduled **drift** job (#881). This section covers
**authoring** (create, edit, reorder, freeze), **promotion** and **drift**. Everything under
`/schema-change-sets`, `/schema-change-promotions` and `/schema-drift` requires the
**`SCHEMA_CHANGE_MANAGE`** permission and is org-scoped: a change set, pipeline, environment,
promotion or finding in another organization reads as `404`, never as `403`.

The feature narrative is [20-schema-change-governance.md](20-schema-change-governance.md).

### Change sets

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/schema-change-sets` | List the org's change sets, newest first. Filters `pipeline_id` and `status` (`DRAFT`/`ACTIVE`/`ARCHIVED`), both optional. Paginated (`page`, `size`). Statements are included; `review_warnings` is always empty on reads. |
| `GET` | `/schema-change-sets/{id}` | Get one change set with its ordered statements. `404 SCHEMA_CHANGE_SET_NOT_FOUND`. |
| `POST` | `/schema-change-sets` | Create a change set (`201`), optionally with its initial statements — every statement passes the validation gate below. `404 SCHEMA_CHANGE_PIPELINE_NOT_FOUND`, `409 SCHEMA_CHANGE_SET_NAME_CONFLICT` (same name under the same pipeline). |
| `PUT` | `/schema-change-sets/{id}` | Update `name` / `description` / `status`. Omitted or null fields stay unchanged; renaming re-checks the name guard. `status` may only move to `ARCHIVED` (the same value is a no-op; anything else → `409 SCHEMA_CHANGE_SET_INVALID_STATUS_TRANSITION` — `ACTIVE` is set by promotion, never by hand). Descriptive edits are allowed on frozen and archived sets. |
| `PUT` | `/schema-change-sets/{id}/statements` | Replace the **whole** ordered statement list (an empty list clears it). Runs the validation gate, recomputes `statements_checksum`. `409 SCHEMA_CHANGE_SET_FROZEN` once the set has been promoted, `409 SCHEMA_CHANGE_SET_ARCHIVED` on an archived set. |
| `DELETE` | `/schema-change-sets/{id}` | Delete a change set (`204`) and its statements. `409 SCHEMA_CHANGE_SET_FROZEN` once the set has been promoted — archive it instead. |

`CreateSchemaChangeSetRequest` fields: `pipeline_id` (required — a `deploygov` pipeline of the
caller's organization), `name` (3–255, required), `description` (≤ 2000), `statements`
(optional list of `{ "sql_text" }`, each ≤ 100 000 chars; the list order is the statement
order). `UpdateSchemaChangeSetRequest` fields: `name` (3–255), `description` (≤ 2000), `status`.
`ReplaceSchemaChangeSetStatementsRequest` fields: `statements` (required, may be empty).

**Validation gate.** Every statement is checked, in list order, before anything is stored:

1. **Target resolution** — the pipeline's environments (`deploygov`, in `sort_order`) that bind a
   `datasource_id` are the change set's targets. A non-empty statement list on a pipeline with
   no bound environment is refused with `409 SCHEMA_CHANGE_SET_NO_TARGET_DATASOURCE`, and a
   binding to a datasource that no longer exists with
   `409 SCHEMA_CHANGE_SET_TARGET_DATASOURCE_MISSING`; an empty list never needs a target.
2. **Shape** — a statement that opens a transaction (`BEGIN` / `START TRANSACTION`) is refused
   with `422 SCHEMA_CHANGE_SET_STATEMENT_TRANSACTION_ENVELOPE`; text holding more than one
   statement (a `;` outside string literals, quoted identifiers, comments and `$tag$ … $tag$`
   blocks — a trailing `;` is fine) with `422 SCHEMA_CHANGE_SET_STATEMENT_MULTIPLE`. Each statement
   of a change set runs on its own, autocommit: there is no transaction over a change set.
3. **Parse** — the statement is parsed through the engine-aware query parser for the `db_type`
   of every distinct target datasource; a parse failure is `422 SCHEMA_CHANGE_SET_STATEMENT_INVALID`
   with the parser's reason in `detail`.
4. **Classification** — a statement classified `SELECT` / `INSERT` / `UPDATE` / `DELETE` is
   refused with `422 SCHEMA_CHANGE_SET_STATEMENT_DML` (`queryType` on the body). `DDL` **and**
   `OTHER` (`COMMENT ON`, `GRANT`, `REFRESH MATERIALIZED VIEW`, …) are
   admitted — see the chapter for why the gate is "not DML" rather than "is DDL", and for what
   `OTHER` lets through.
5. **Deterministic SQL review** — the statement is evaluated against the ruleset resolved for
   **each** target datasource (`sqlreview`, #862). A `BLOCK` finding on any target refuses the save
   with `422 SCHEMA_CHANGE_SET_STATEMENT_BLOCKED`, whose body carries every blocking finding under
   `findings`; `WARN` findings are returned on the write response as `review_warnings`.

Every 422 body carries `statementIndex` (zero-based; `ProblemDetail` extension properties are
camelCase, as everywhere else) — for `_BLOCKED` it is `statement_index` on each entry of
`findings`. The statement count is capped by `ACCESSFLOW_SCHEMACHANGE_MAX_STATEMENTS` (default
`50`): `400 SCHEMA_CHANGE_SET_STATEMENT_LIMIT` with `limit` and `actual`.

**Freeze and checksum.** Statements are mutable only while every promotion of the change set is
absent, `FAILED` or `CANCELLED`; any `PENDING` / `IN_REVIEW` / `APPROVED` / `APPLIED` /
`PARTIALLY_APPLIED` promotion freezes the list and the delete. `statements_checksum` is the
SHA-256 hex over the ordered statements — each trimmed with one trailing `;` removed, joined by a
newline — and is `null` for a set without statements; the stored `sql_text` is that normalised
form. Reordering two statements changes the checksum; promotion (#880) copies it onto each
promotion row as evidence of what was sent.

Response shape (`POST` / `PUT …/statements`; reads return the same with `review_warnings: []`):

```json
{
  "id": "6f0e…",
  "pipeline_id": "b3c1…",
  "name": "2026-09-orders-archive",
  "description": "Adds the archived_at column",
  "status": "DRAFT",
  "statements_checksum": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
  "created_by": "1a2b…",
  "created_at": "2026-09-22T10:15:00Z",
  "updated_at": "2026-09-22T10:15:00Z",
  "statements": [
    { "id": "…", "sequence_order": 0, "sql_text": "ALTER TABLE orders ADD COLUMN archived_at TIMESTAMPTZ", "query_type": "DDL", "created_at": "2026-09-22T10:15:00Z" },
    { "id": "…", "sequence_order": 1, "sql_text": "COMMENT ON COLUMN orders.archived_at IS 'soft archive'", "query_type": "OTHER", "created_at": "2026-09-22T10:15:00Z" }
  ],
  "review_warnings": [
    { "statement_index": 0, "datasource_id": "d4e5…", "rule_id": "ddl_statement", "severity": "WARN", "line_number": 1, "message": "ALTER TABLE is a schema change" }
  ]
}
```

`review_warnings` entries carry the same per-finding shape as
[`POST /sql-review/evaluate`](#post-sql-reviewevaluate--request-body-863) plus the change set's
`statement_index` and the `datasource_id` whose ruleset produced it; `message` is rendered into
the caller's `Accept-Language`.

### Promotions (#880)

A **promotion** is one attempt to land a change set on one environment of its pipeline. It runs
as a `requestgroups` request group — one `QUERY` member per statement, in authored order — so it
inherits aggregated AI analysis, union-of-approvers review and the ordered executor. There is no
rollback: each statement runs on its own, autocommit.

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/schema-change-sets/{id}/promotions` | Promote the change set to one environment (`202`). Body `{ "environment_id" }`. Runs the gate below and returns the promotion in `PENDING`. |
| `GET` | `/schema-change-sets/{id}/promotions` | The change set's promotions, newest first. `404 SCHEMA_CHANGE_SET_NOT_FOUND`. |
| `GET` | `/schema-change-promotions/{id}` | One promotion, including `schema_snapshot` once applied. `404 SCHEMA_CHANGE_PROMOTION_NOT_FOUND`. |
| `POST` | `/schema-change-promotions/{id}/cancel` | Cancel a promotion whose group has not been approved (`204`). `409 SCHEMA_CHANGE_PROMOTION_NOT_CANCELLABLE` once it is terminal, executing, or approved for its run. |

**The promotion gate**, in this order, every check failing closed and nothing written until all
of them pass:

| # | Check | Refusal |
|---|-------|---------|
| 1 | The change set exists in the caller's organization | `404 SCHEMA_CHANGE_SET_NOT_FOUND` |
| 2 | It is not archived | `409 SCHEMA_CHANGE_SET_ARCHIVED` |
| 3 | It has statements | `409 SCHEMA_CHANGE_SET_EMPTY` |
| 4 | The environment is on the change set's pipeline | `404 SCHEMA_CHANGE_ENVIRONMENT_NOT_FOUND` |
| 5 | The environment binds a datasource | `422 SCHEMA_CHANGE_ENVIRONMENT_NO_DATASOURCE` (`environmentId`) |
| 6 | That datasource still exists | `409 SCHEMA_CHANGE_SET_TARGET_DATASOURCE_MISSING` |
| 7 | The promoting user holds `can_ddl` on it — **no admin exemption** | `403 SCHEMA_CHANGE_PROMOTION_DDL_FORBIDDEN` (`datasourceId`) |
| 8 | The pipeline's environments carry distinct `sort_order` values | `409 SCHEMA_CHANGE_PROMOTION_LADDER_INVALID` (`pipelineId`) |
| 9 | Every lower-ordered environment **that binds a datasource** records an `APPLIED` promotion of this set | `409 SCHEMA_CHANGE_PROMOTION_LADDER_BLOCKED` (`blockingEnvironmentId`, `blockingEnvironmentName`) |
| 10 | No freeze window is in effect — `HOLD` and `REJECT` both refuse | `409 SCHEMA_CHANGE_PROMOTION_FROZEN` (`environmentId`, `freezeWindowId`, `behavior`, `reason`) |
| 11 | If the environment requires review, the target datasource's review plan actually requires human approval | `422 SCHEMA_CHANGE_PROMOTION_REVIEW_UNENFORCEABLE` (`environmentId`, `datasourceId`) |
| 12 | No non-terminal promotion of this set to this environment exists | `409 SCHEMA_CHANGE_PROMOTION_CONFLICT` (`changeSetId`, `environmentId`) |

Submitting the group can still refuse the promotion, and then nothing is saved either:
`422 DATA_CHANGE_UNRECORDABLE` when the target's data change ledger refuses what it cannot record and a
statement is such a change (a `MERGE`, for example) or cannot be parsed by the ledger (#1683).

On success the change set moves `DRAFT → ACTIVE`, the promotion row records
`statements_checksum` recomputed from the statements it sent, and the request group is submitted
with `scheduled_for = now` so the existing `ScheduledGroupRunJob` runs it as soon as it is
approved (within `ACCESSFLOW_REQUESTGROUPS_RUN_POLL_INTERVAL`, default `PT1M`). One consequence:
an `APPROVED` promotion can no longer be cancelled.

**Status projection.** The promotion mirrors its group: `PENDING_REVIEW → IN_REVIEW`,
`APPROVED → APPROVED`, `EXECUTED → APPLIED`, `PARTIALLY_EXECUTED → PARTIALLY_APPLIED`,
`FAILED → FAILED`, and `REJECTED` / `TIMED_OUT` / `CANCELLED → CANCELLED`. Only `APPLIED` counts
toward the ladder gate. Once `APPLIED` is committed the target is introspected and the result stored as `schema_snapshot`
with `snapshot_taken_at` — the `PROMOTION_SNAPSHOT` drift baseline (#881). That happens a moment
after the status changes and can fail without affecting it, so a promotion may read `APPLIED` with
a null snapshot. On `FAILED` / `PARTIALLY_APPLIED` the first failed member's message is copied
onto `error_message`. The **list** endpoint omits `schema_snapshot` (it is a whole introspection
per row); read one promotion to get it.

Response shape (`202` on promote; the two reads return the same):

```json
{
  "id": "aa11…",
  "change_set_id": "6f0e…",
  "environment_id": "c2d3…",
  "environment_name": "staging",
  "datasource_id": "d4e5…",
  "request_group_id": "9b8c…",
  "status": "PENDING",
  "statements_checksum": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
  "promoted_by": "1a2b…",
  "submitted_at": "2026-09-22T10:20:00Z"
}
```

`applied_at`, `error_message`, `schema_snapshot` and `snapshot_taken_at` are omitted until set, as
every null field is in this API.

Every **outcome** is audited against the `schema_change_promotion` resource — only the
intermediate `IN_REVIEW` projection is not, since the request group already records its own review
trail. `SCHEMA_CHANGE_PROMOTION_SUBMITTED` carries the acting user; `_APPROVED` (#882), `_APPLIED`,
`_PARTIALLY_APPLIED` and `_FAILED` are system rows with a null actor and `trigger=request_group`.
`_CANCELLED` appears on both paths: with the acting user when someone cancels, and as a system row
when the group was **rejected or timed out** — those project onto the same `CANCELLED` promotion
status, and `metadata.group_status` (`REJECTED` / `TIMED_OUT` / `CANCELLED`) is what tells them
apart. Do not filter `_CANCELLED` on a non-null actor expecting to see every cancellation.

### Pipelines and the ladder preview (#883)

Two read-only endpoints the web UI needs to name pipelines and explain the promotion ladder to a
`SCHEMA_CHANGE_MANAGE` holder who does not also hold `DEPLOYMENT_PIPELINE_MANAGE` (the
`/deployment-pipelines` reads are gated on that permission). Neither writes anything.

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/schema-change-pipelines` | The organization's deployment pipelines, each with its environments in ladder order. Not paginated. |
| `GET` | `/schema-change-sets/{id}/ladder` | The change set's ladder: one rung per environment of its pipeline, in `sort_order`, with the newest promotion to it and — when it cannot be promoted — why. `404 SCHEMA_CHANGE_SET_NOT_FOUND`. |

A pipeline:

```json
{
  "id": "b3c1…", "name": "orders", "active": true,
  "environments": [
    { "id": "c2d3…", "name": "staging", "sort_order": 0, "datasource_id": "d4e5…" },
    { "id": "e6f7…", "name": "deploy-only", "sort_order": 1 },
    { "id": "f8a9…", "name": "prod", "sort_order": 2, "datasource_id": "d4e5…" }
  ]
}
```

A ladder (null fields are omitted from the wire):

```json
{
  "change_set_id": "6f0e…",
  "pipeline_id": "b3c1…",
  "rungs": [
    { "environment_id": "c2d3…", "environment_name": "staging", "sort_order": 0, "datasource_id": "d4e5…",
      "latest_promotion": { "id": "aa11…", "status": "APPLIED", "…": "…" },
      "state": "APPLIED" },
    { "environment_id": "e6f7…", "environment_name": "deploy-only", "sort_order": 1,
      "state": "BLOCKED", "blocker": "NO_DATASOURCE" },
    { "environment_id": "f8a9…", "environment_name": "prod", "sort_order": 2, "datasource_id": "d4e5…",
      "state": "BLOCKED", "blocker": "FREEZE_ACTIVE",
      "freeze_window_id": "0b1c…", "freeze_behavior": "HOLD", "freeze_reason": "Quarter close" }
  ]
}
```

Every environment of the pipeline is a rung, deploy-only ones included (they read `BLOCKED` /
`NO_DATASOURCE`). `latest_promotion` has the promotion response shape without `schema_snapshot`.
`state` is, in this precedence: `IN_PROGRESS` (a `PENDING` / `IN_REVIEW` / `APPROVED` promotion is
open — it wins even over an earlier `APPLIED` one), `APPLIED` (an `APPLIED` promotion exists — what
the ladder gate counts), then `BLOCKED` or `PROMOTABLE`. `blocker` is set exactly when `state` is
`BLOCKED`; the checks run in the promotion gate's order, with one addition the gate does not have:

| Blocker | Gate check | Meaning | Extra fields |
|---|---|---|---|
| `SET_ARCHIVED` | 2 | The change set is archived. | — |
| `SET_EMPTY` | 3 | The change set has no statements. | — |
| `NO_DATASOURCE` | 5 | The environment binds no datasource — a deploy-only rung. | — |
| `DATASOURCE_MISSING` | 6 | The bound datasource no longer exists. | — |
| `PARTIALLY_APPLIED` | *none — UI advisory* | The newest promotion here ran part-way; nothing rolls it back, so the UI steers the author to a new change set. **The gate does not refuse it**: a `POST …/promotions` to that environment is accepted and re-runs every statement. A newer `FAILED` / `CANCELLED` attempt there clears the advisory. | — |
| `LADDER_INVALID` | 8 | Two environments of the pipeline share a `sort_order`. | — |
| `LOWER_ENVIRONMENT_NOT_APPLIED` | 9 | A lower rung that binds a datasource has no `APPLIED` promotion of the set. | `blocking_environment_id`, `blocking_environment_name` |
| `FREEZE_ACTIVE` | 10 | A freeze window is in effect now (`HOLD` or `REJECT`). | `freeze_window_id`, `freeze_behavior`, `freeze_reason` |

The ladder is a **preview** of the promotion gate, not a substitute for it. It leaves out gate
check 7, `can_ddl` (`403 SCHEMA_CHANGE_PROMOTION_DDL_FORBIDDEN`), which depends on who is
promoting; check 11, review enforceability (`422 SCHEMA_CHANGE_PROMOTION_REVIEW_UNENFORCEABLE`),
which depends on the target's review plan; and check 12, the open-promotion conflict, which the
rung already shows as `IN_PROGRESS`. A `PROMOTABLE` rung can still be refused by checks 7 and 11,
or by a state change between the read and the `POST`. The freeze window reports its
behaviour and reason but not an end time: `deploygov`'s evaluator answers "is one in effect now",
not "until when".

### Schema drift (#881)

Base path `/api/v1/schema-drift`. A scheduled job introspects each schema-bound environment,
compares it against a baseline and records findings. **Drift never writes** to the database it
scans: findings are recorded, acknowledged or resolved, never corrected, and there is no
remediation endpoint by design.

Scheduled scanning is **opt-in per pipeline** and **off by default** — it opens connections to
customer databases on a timer, so an upgrade never starts scanning an estate nobody asked it to
scan. The job drains the configuration table rather than enumerating pipelines, because `deploygov`
exposes no cross-organization pipeline listing. The opt-in governs the **scheduler only**: *Scan now*
works on any schema-bound environment, including one whose pipeline is disabled or has never been
configured (it then uses `PREVIOUS_ENVIRONMENT`).

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/schema-drift/scans` | List scans, newest `started_at` first. Filters `pipeline_id`, `environment_id`, both optional. Paginated (`page`, `size`). |
| `GET` | `/schema-drift/findings` | List findings, most recently seen first. Filters `pipeline_id`, `environment_id`, `status` (`OPEN`/`ACKNOWLEDGED`/`RESOLVED`), all optional. Paginated. `pipeline_id` is resolved through the owning scan, so findings stay visible after the environment they name is deleted. An id that matches nothing yields an empty page, not a `404`. |
| `POST` | `/schema-drift/scans` | Scan one environment now (`202`). Body `{ "environment_id" }`. Returns the scan receipt immediately — introspection cannot sit on a request thread. There is no single-scan read: to follow it, list `GET /schema-drift/scans?environment_id=…` and wait for that `id`'s `finished_at`. `404 SCHEMA_CHANGE_ENVIRONMENT_NOT_FOUND`, `404 DATASOURCE_NOT_FOUND` (the bound datasource has been deleted), `409 SCHEMA_DRIFT_SCAN_IN_PROGRESS`, `422 SCHEMA_CHANGE_ENVIRONMENT_NO_DATASOURCE`. |
| `POST` | `/schema-drift/findings/{id}/acknowledge` | Accept a finding (`200`). Idempotent on one already acknowledged. `404 SCHEMA_DRIFT_FINDING_NOT_FOUND`, `409 SCHEMA_DRIFT_FINDING_NOT_ACKNOWLEDGEABLE` once resolved, `409 SCHEMA_DRIFT_CONCURRENT_UPDATE` when a running scan re-observed it at the same moment (retry). |
| `GET` | `/schema-drift/configs` | List the organization's configured pipelines. Pipelines never configured are not listed. Not paginated — at most one row per pipeline. |
| `GET` | `/schema-drift/configs/{pipelineId}` | Get one pipeline's configuration. A pipeline never configured returns the disabled defaults **without an `id`**. `404 SCHEMA_CHANGE_PIPELINE_NOT_FOUND`. |
| `PUT` | `/schema-drift/configs/{pipelineId}` | Create or replace it (`200`). A **replacement, not a patch**: an omitted `baseline_environment_id` clears the designation. `400` on validation, `404 SCHEMA_CHANGE_PIPELINE_NOT_FOUND`, `409 SCHEMA_DRIFT_CONCURRENT_UPDATE` (two first-time writes raced — retry), `422 SCHEMA_DRIFT_BASELINE_ENVIRONMENT_INVALID`. |

The `PUT` body:

```json
{
  "enabled": true,
  "baseline": "BASELINE_ENVIRONMENT",
  "baseline_environment_id": "…",
  "scan_interval_hours": 24
}
```

`enabled`, `baseline` and `scan_interval_hours` are required; `scan_interval_hours` is 1–720.
`baseline_environment_id` is read only for `BASELINE_ENVIRONMENT`, and must then be an environment of
the same pipeline that binds a datasource. It may be any such rung — including one the job will also
scan; that rung simply records `BASELINE_ENVIRONMENT_IS_TARGET` instead of comparing against itself.
An interval shorter than `ACCESSFLOW_SCHEMACHANGE_DRIFT_POLL_INTERVAL` (default six hours) behaves
like that interval, since the job only looks for due pipelines once per poll.

The `409` on *Scan now* means "running **somewhere** in the cluster", not on the node you reached:
each environment is scanned under a cluster-wide lock. The check is bounded by that lock's own
ceiling, so a scan row orphaned by a replica that died mid-run stops blocking new scans once its
lock could no longer be held. The `404` is always resolved before the `409`, so an environment you
cannot see is indistinguishable from a busy one.

A scan (null fields are omitted from the wire, as everywhere in this API):

```json
{
  "id": "…", "pipeline_id": "…", "environment_id": "…", "datasource_id": "…",
  "baseline": "PREVIOUS_ENVIRONMENT",
  "started_at": "2026-09-22T10:00:00Z", "finished_at": "2026-09-22T10:00:31Z",
  "applicable": true, "findings_count": 4, "partial": false
}
```

- **`applicable: false`** means the datasource's engine *samples* rather than reading a catalog, so
  it was never contacted at all. Deliberately distinct from an applicable scan that found nothing.
- **`partial: true`** means the table cap, the findings cap or the time budget cut the scan short.
  A partial scan never resolves a finding under a table it did not reach.
- **`findings_count`** is every finding the scan **observed** — newly opened, reopened and still
  present, acknowledged ones included — not just new ones, counted when the scan finished. A finding
  belongs to the scan that last observed it, so once a later scan runs, listing an older scan's
  findings returns only those nobody has seen since; the older scan's `findings_count` keeps the
  number it recorded.
- **`error_message`** is a stable reason code, not prose. It is written once by a background job
  and read afterwards in every locale, so the UI localizes it. Absent when the scan compared a
  baseline and nothing needs explaining.

| Reason code | Meaning |
|---|---|
| `ENGINE_NOT_APPLICABLE` | The engine samples rather than reading a catalog. |
| `BASELINE_PREVIOUS_ENVIRONMENT_NOT_FOUND` | No lower rung of the ladder binds a datasource. |
| `BASELINE_ENVIRONMENT_NOT_CONFIGURED` | The mode is `BASELINE_ENVIRONMENT` but none is designated. |
| `BASELINE_ENVIRONMENT_NOT_FOUND` | The designated environment is gone, or is not on this pipeline. |
| `BASELINE_ENVIRONMENT_IS_TARGET` | The designated environment *is* the one being scanned. The designation is pipeline-wide, so the job reaches it on every run; comparing it against itself would be vacuously clean. |
| `BASELINE_ENVIRONMENT_NO_DATASOURCE` | The designated environment binds no datasource. |
| `BASELINE_ENGINE_MISMATCH` | Baseline and target run different engines, whose type vocabularies differ. |
| `BASELINE_SNAPSHOT_MISSING` | Nothing applied here yet, or the **newest** applied promotion carries no snapshot (it is taken just after the apply, and never if the target was unreachable then). An older promotion's snapshot is never used instead — it would report the newest change set's own DDL as drift. |
| `BASELINE_SNAPSHOT_UNREADABLE` | The stored snapshot could not be deserialized. |
| `BASELINE_DATASOURCE_REBOUND` | The environment has been rebound since the snapshot was taken. |
| `BASELINE_INTROSPECTION_FAILED` | The **reference** database could not be introspected. The scanned one was not contacted. |
| `TARGET_INTROSPECTION_FAILED: <cause>` | The **scanned** database could not be introspected. |
| `SCAN_FAILED: <cause>` | Both databases were read, but the scan failed inside AccessFlow while diffing or recording findings. Not a customer-database problem. |
| `FK_COMPARISON_SUPPRESSED` | One side reported no foreign keys at all, so they were not compared (see below). |
| `SCAN_SUPERSEDED` | A manual scan lost the cluster race and never ran. |

A finding:

```json
{
  "id": "…", "scan_id": "…", "environment_id": "…",
  "object_path": "public.orders.email",
  "finding_kind": "NULLABILITY_MISMATCH",
  "expected_value": "NOT NULL", "actual_value": "NULL",
  "status": "OPEN",
  "first_detected_at": "2026-09-01T10:00:00Z",
  "last_seen_at": "2026-09-22T10:00:00Z"
}
```

`resolved_at` appears once a later scan has marked the finding `RESOLVED`, and is omitted otherwise.

`object_path` is `schema`, `schema.table` or `schema.table.column`; `expected_value` is the
baseline's side and `actual_value` the scanned environment's (either is absent when that side lacks
the object). Names may themselves contain dots — Elasticsearch and BigQuery flatten nested fields
into dotted column names, and index names often carry dates — so the path is a display string, not
something to split. One finding exists per `(object_path, finding_kind)`, so a column both retyped
and made nullable produces **two** findings on the same path — each has its own fix and its own
resolve lifecycle. A missing schema or table is reported once, at the level of the absence, and is
never descended into.

`FOREIGN_KEY_MISMATCH` is reported on the **owning column**, carrying that column's whole set of
references on each side (`customers.id` vs `(none)`). If one side reports no foreign keys *across
the entire schema* while the other reports some, they are not compared at all and the scan records
`FK_COMPARISON_SUPPRESSED` — a whole side reporting none is far more often a failed metadata read
than a real schema. Such a scan leaves existing foreign-key findings exactly as they were: not
comparing is not the same as finding them fixed.

An **acknowledgement accepts the difference as it stands.** A later scan that sees the same object
path with *different* values reopens it: accepting `text` where the baseline says `varchar` is not
accepting `int4`. A finding a later scan no longer observes becomes `RESOLVED`; one that reappears
is reopened in place, keeping its original `first_detected_at` so a flapping object stays visible.

A configuration:

```json
{
  "id": "…", "pipeline_id": "…", "enabled": true,
  "baseline": "PREVIOUS_ENVIRONMENT", "scan_interval_hours": 24,
  "last_scan_at": "2026-09-22T10:00:00Z",
  "last_scan_error": "prod: TARGET_INTROSPECTION_FAILED: connection refused"
}
```

`baseline_environment_id` is present only when `baseline` is `BASELINE_ENVIRONMENT`; `last_scan_error`
only when the last run had a failed scan. `last_scan_at` and `last_scan_error` are written **once per pipeline run** by the scheduler, after
every environment has been visited — never by *Scan now*, and never by a single environment. A run
in which another replica was holding one of the environments is not stamped, so the pipeline stays
due. `last_scan_error` lists every environment whose scan **failed** in that run
(`staging: TARGET_INTROSPECTION_FAILED: …; prod: SCAN_FAILED: …`); configuration states such as an
inapplicable engine or a missing baseline are not failures and appear only on the scan rows.

`SCHEMA_DRIFT_SCAN_COMPLETED` is audited once per scan against the `schema_drift_scan` resource —
a null actor with `trigger=schedule` for the job, the requesting user with `trigger=manual` for
*Scan now* — carrying `environment_id`, `pipeline_id`, `datasource_id`, `baseline`, `applicable`,
`partial`, `findings_count`, `duration_ms` and the `reason` when one was recorded.
`SCHEMA_DRIFT_FINDING_ACKNOWLEDGED` (`environment_id`, `object_path`, `finding_kind`,
`previous_status`) and `SCHEMA_DRIFT_CONFIG_UPDATED` (`pipeline_id`, `enabled`, `baseline`,
`scan_interval_hours`, `baseline_environment_id`) always carry the acting user.

**What drift cannot see** is as important as what it can — the full fidelity limits are in
[20-schema-change-governance.md](20-schema-change-governance.md#7-schema-drift-881).

## Data Lifecycle Manager (AF-499)

Base path `/api/v1/lifecycle`. All retention-policy endpoints are **ADMIN-gated** and org-scoped.

### Retention policies

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/lifecycle/policies` | **Admin.** List retention policies. Paginated (`page`, `size`). Without a `sort` the order is `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. |
| `GET` | `/lifecycle/policies/{id}` | **Admin.** Get a single policy. `404 RETENTION_POLICY_NOT_FOUND`. |
| `POST` | `/lifecycle/policies` | **Admin.** Create a policy. `201`. Body: `{datasource_id, name, description?, target_table?, target_columns?, classification_tag?, timestamp_column, retention_window, action, transform_type?, soft_delete_column?, conditions?, raw_where?, cron_schedule?, enabled?}` (AF-519 adds `conditions`/`raw_where`/`cron_schedule`). Field names are snake_case on the wire, as everywhere in this API; a camelCase key is ignored, not refused. `400 INVALID_RETENTION_POLICY` (`reason`: `NO_TARGET`/`TRANSFORM_REQUIRED`/`TRANSFORM_NOT_ALLOWED`/`INVALID_WINDOW`/`SOFT_DELETE_UNSUPPORTED_DATASOURCE` — `SOFT_DELETE` is accepted only for a PostgreSQL, MySQL, MariaDB, Oracle, SQL Server or custom-JDBC datasource); `422 INVALID_ERASURE_CONFIG` (`reason`: `CONDITION_COLUMN_REQUIRED`/`CONDITION_VALUE_ARITY`/`INVALID_RAW_WHERE`/`INVALID_CRON`/`UNSUPPORTED_DATASOURCE`); `404 DATASOURCE_NOT_FOUND` when `datasource_id` does not exist or belongs to another organization — the same answer for both. |
| `PUT` | `/lifecycle/policies/{id}` | **Admin.** Update a policy. `200`. Same body (no `datasource_id`). `404 DATASOURCE_NOT_FOUND` when the policy's datasource is not one of the organization's. `400 INVALID_RETENTION_POLICY` with the same reasons as create, `SOFT_DELETE_UNSUPPORTED_DATASOURCE` included: a policy saved for an engine datasource before that check can be moved to another action, not re-saved as a soft delete. |
| `DELETE` | `/lifecycle/policies/{id}` | **Admin.** Delete a policy. `204`. |
| `POST` | `/lifecycle/policies/{id}/preview` | **Admin.** Dry-run impact (matched tables, best-effort estimated rows via the proxy's non-committing dry-run, method) **without executing**. `200`. |

`action` ∈ `HARD_DELETE`/`SOFT_DELETE`/`PSEUDONYMIZE`; `transform_type` ∈
`SHA256_SALTED`/`FORMAT_PRESERVING`/`TOKENIZATION` (required iff `PSEUDONYMIZE`); `retention_window`
is an ISO-8601 period (`P7Y`, `P30D`) or duration (`PT720H`). `conditions` is
`{conditions:[{column, operator, values, negate}]}` (AND-combined, bound predicates; `operator` ∈
row-security operators + `IS_NULL`); `raw_where` is a JSqlParser-validated boolean SQL clause;
`cron_schedule` is a 6-field Spring cron. **Retention/erasure-rule runs now execute** (AF-519): the
scan job stages a `lifecycle_run` when a policy is age-eligible (honouring `cron_schedule` when set),
and `RetentionPolicyExecutionJob` drains STAGED runs through the proxy (HARD_DELETE / SOFT_DELETE
physical/marker writes; PSEUDONYMIZE stays read-time enforced). `SOFT_DELETE` exists on relational
datasources only: on any other, a `DELETE` on a table an older soft-delete policy still names is
refused with `422` rather than run as a hard delete.

### Right-to-erasure (deletion requests)

Self-service (any authenticated user):

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/lifecycle/erasure-requests` | Submit an erasure request. `202` (AI scope detection runs async → `PENDING_REVIEW`). Body: `{datasource_id, subject_type?, subject_identifier?, target_table?, target_columns?, conditions?, raw_where?, reason?}` (AF-519: subject is optional; provide a subject and/or a target table + conditions/`raw_where`). `422 INVALID_ERASURE_CONFIG` (`reason` incl. `EMPTY_REQUEST`/`TARGET_TABLE_REQUIRED`).; `404 DATASOURCE_NOT_FOUND` when `datasource_id` does not exist or belongs to another organization. |
| `GET` | `/lifecycle/erasure-requests` | List the caller's own requests. Paginated. Without a `sort` the order is `createdAt,desc` (newest first) with `id,asc` as the tie-breaker. |
| `GET` | `/lifecycle/erasure-requests/{id}` | Get one of the caller's own requests. `404 DELETION_REQUEST_NOT_FOUND`. |
| `POST` | `/lifecycle/erasure-requests/{id}/cancel` | Cancel while `PENDING_SCOPE_AI`/`PENDING_REVIEW`. `204`. `409 DELETION_REQUEST_INVALID_STATE`. |

A request is read or cancelled by id only by the user who submitted it. Anyone else — another member
of the organization, a reviewer, an admin — gets `404 DELETION_REQUEST_NOT_FOUND` from both calls, the
same answer as for an id that does not exist, so neither confirms that the id is real. A reviewer
reads a request that awaits their decision in the review queue below.

Review queue — **review-plan based, REVIEWER or ADMIN** (AF-519; replaces the former admin-only
`/admin/lifecycle/erasure-requests` review endpoints). Eligibility follows the datasource review plan
+ scoped-reviewer set, with an ADMIN backstop; multi-stage plans are honoured:

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/lifecycle/erasure-reviews` | List requests the caller can act on (admins see all `PENDING_REVIEW` excluding their own; plan-eligible reviewers see requests routed to them). Paginated. |
| `POST` | `/lifecycle/erasure-reviews/{id}/approve` | Approve (`{comment?}`). Only the final stage → `APPROVED`. Submitter can never self-approve (`403 DELETION_REQUEST_SELF_APPROVAL`); a non-eligible caller gets `403 DELETION_REQUEST_REVIEWER_NOT_ELIGIBLE`. |
| `POST` | `/lifecycle/erasure-reviews/{id}/reject` | Reject (`{comment?}`) → `REJECTED`. |

Requests stuck in `PENDING_REVIEW` past `accessflow.lifecycle.review-timeout` are auto-rejected by
`ErasureReviewTimeoutJob`. State machine: `PENDING_SCOPE_AI → PENDING_REVIEW → APPROVED → EXECUTED`
(+ `REJECTED`, `FAILED`, `CANCELLED`). An approved request ends `FAILED`, not `EXECUTED`, when a
table's delete failed (`failure_reason`: `Failed tables: …`) or when it had no table in scope
(`failure_reason`: `No table in scope`). A request that names only a subject takes its tables from
the datasource's enabled retention policies, so where none names a table it has nothing to delete
from.

### Retention-adherence compliance report

A `RETENTION_ADHERENCE` report type joins the existing compliance suite (proof of data retirement over
`lifecycle_runs`):

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/admin/compliance/reports/retention-adherence` | **Auditor/Admin.** Lifecycle runs (retention + erasure actions) over `[from, to)` on the run's `created_at`, optional `datasourceId` scope. |
| `GET` | `/admin/compliance/reports/export?type=RETENTION_ADHERENCE&format=PDF\|CSV` | Signed PDF/CSV export (RS256 over `JWT_PRIVATE_KEY`), same as the other report types. |

Rows carry `run_id`, `datasource_id`, `datasource_name`, `kind`, `action`, `status`, `method`,
`affected_rows`, `policy_id`, `deletion_request_id`, `finished_at`, `created_at`.

## Error Codes (`error` property on `ProblemDetail`)

The following codes are returned in addition to the per-endpoint codes documented above:

| `error` | Status | Meaning |
|---------|--------|---------|
| `API_CONNECTOR_NOT_FOUND` | 404 | Unknown connector id, or not accessible to the caller. |
| `API_CONNECTOR_DUPLICATE_NAME` | 409 | A connector with that name already exists in the org. |
| `API_SCHEMA_NOT_FOUND` | 404 | Unknown schema id for the connector. |
| `API_SCHEMA_PARSE_ERROR` | 422 | The uploaded schema could not be parsed (`reason` carries detail). |
| `API_SCHEMA_FETCH_ERROR` | 422 | The schema could not be fetched from `sourceUrl` (#517; `reason` carries detail). |
| `API_SCHEMA_NOT_REFRESHABLE` | 422 | A refresh, refresh policy or refresh interval was requested for a schema with no `sourceUrl` (#893). |
| `API_SCHEMA_REVISION_NOT_FOUND` | 404 | Unknown schema revision id, or it belongs to another schema (#893). |
| `API_SCHEMA_REVISION_ALREADY_ACCEPTED` | 409 | The revision already is the schema's governed catalog (#893). |
| `API_SCHEMA_DRIFT_FINDING_NOT_FOUND` | 404 | Unknown drift finding id for the connector (#893). |
| `API_PERMISSION_NOT_FOUND` | 404 | Unknown connector-permission id. |
| `API_CONNECTION_TEST_FAILED` | 502 | The connectivity probe failed (`reason` carries detail). |
| `API_REQUEST_NOT_FOUND` | 404 | Unknown API request id, or not visible to the caller. |
| `API_REQUEST_INVALID_STATE` | 409 | The request is not in a state that allows the action (`currentStatus`). |
| `API_REQUEST_EXECUTION_IN_PROGRESS` | 409 | The request was already sent to the API, or is being sent, and its outcome is not recorded yet. Returned by execute and cancel. |
| `API_PAGINATION_CONFIG_INVALID` | 422 | A pagination config is incomplete for its strategy, out of range, uses something other than a dot-path, or names an operation missing from the connector's catalog when it has one (#980). `detail` is localized. |
| `API_RECURRENCE_INVALID` | 400 | The recurrence of a submitted API request is unusable (#979): bad rule, an end without a rule or a rule without an end, too short an interval, no occurrence before the end, or combined with `scheduled_for` or break-glass. `detail` is localized. |
| `API_REQUEST_SELF_APPROVAL` | 403 | The submitter attempted to approve their own request. |
| `API_REQUEST_COMPOSITION_SESSION_REQUIRED` | 403 | `GET /api-requests/{id}/composition` was called with an API key; it needs a signed-in session (#1456). |
| `API_REQUEST_PERMISSION_DENIED` | 403 | Caller lacks read/write/break-glass on the connector. |
| `API_REQUEST_VALIDATION_ERROR` | 422 | The call failed validation against the connector schema (`reason`). |
| `API_REQUEST_PATH_NOT_ALLOWED` | 422 | An absolute `request_path` names a scheme, host or port other than the connector's `base_url`, or an authority that does not parse or contains a `{{…}}` placeholder (#1523). |
| `API_REPLAY_OPERATION_UNAVAILABLE` | 422 | A replayed request's operation is no longer in the connector's catalog (`operationId`, #886). |
| `RESUBMISSION_SOURCE_NOT_FOUND` | 404 | `resubmission_of` names no query (or API request) of the caller's own (#1456). The same answer for a missing one and for someone else's. |
| `RESUBMISSION_SOURCE_INVALID` | 422 | The request named by `resubmission_of` cannot be resubmitted: `reason` is its status, `RECURRING_OCCURRENCE`, or `EMERGENCY_ACCESS` for a break-glass API call (#1456). |
| `API_RESPONSE_DIFF_NOT_AVAILABLE` | 404 | The API request has no stored response snapshot, or there is no previous run to diff against (`apiRequestId`, #887). |
| `API_RESPONSE_DIFF_INCOMPATIBLE` | 422 | The `against` request is not an earlier `EXECUTED` run of the same connector + operation with a stored snapshot (#887). |
| `API_RESPONSE_DIFF_UNSUPPORTED` | 422 | A response being diffed is neither JSON nor XML, or does not parse (`contentType`, #887). |
| `API_EXECUTION_FAILED` | 502 | The upstream API call could not be executed (`reason`). |
| `API_CONNECTOR_QUOTA_EXCEEDED` | 429 | The connector's `calls_per_minute` / `calls_per_day`, or the submitter's `per_user_share_percent` slice of them, is used up at **execution** (#972). The request stays `APPROVED` and is already queued for an automatic retry — do not call execute again. Body: `limitKind` (`MINUTE` / `DAY` / `USER_MINUTE` / `USER_DAY`), `retryAfterSeconds`, `throttledUntil`, `queuedForRetry: true`; no `Retry-After` header. Not `QUOTA_EXCEEDED`. |
| `API_USAGE_RANGE_INVALID` | 422 | `GET /api-connectors/{id}/usage` was given a range over 92 days, or `from` after `to` (`maxDays`, #973). |
| `QUOTA_EXCEEDED` | 409 | An organization quota (AF-456 — datasources, users, queries per day; `quotaType`, `limit`) is exhausted when something is created or submitted. Unrelated to `API_CONNECTOR_QUOTA_EXCEEDED`, which is a connector's call rate checked when an approved API request executes. |
| `SCIM_TOKEN_NOT_FOUND` | 404 | Unknown SCIM token id for the caller's organization (#621). |
| `SCIM_TOKEN_NAME_CONFLICT` | 409 | A SCIM token with that name already exists in the org (#621). |
| `DEPLOYMENT_PIPELINE_NOT_FOUND` | 404 | Unknown deployment-pipeline id, or the pipeline is in another organization (#688) — or, on the version-inventory endpoints, a pipeline the caller may not see (#742). |
| `DEPLOYMENT_PIPELINE_DUPLICATE_NAME` | 409 | A deployment pipeline with that name already exists in the org (#688). |
| `DEPLOYMENT_ENVIRONMENT_NOT_FOUND` | 404 | Unknown environment id, or the environment belongs to a different pipeline (#688, also the history endpoint's rule — #742). |
| `DEPLOYMENT_ENVIRONMENT_DUPLICATE_NAME` | 409 | The pipeline already has an environment with that name (#688). |
| `DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT` | 409 | Another environment of the pipeline already holds the requested `sortOrder` (`sortOrder` property) — the ladder position is unique per pipeline (#877). |
| `DEPLOYMENT_VERIFICATION_INVALID` | 422 | An environment's `verification` config breaks a semantic rule or targets a URL the outbound policy refuses (`reason`, optional `checkName` properties) (#1024). |
| `DEPLOYMENT_PERMISSION_NOT_FOUND` | 404 | Unknown pipeline-permission id, or the grant belongs to a different pipeline (#688). |
| `DEPLOYMENT_FREEZE_WINDOW_NOT_FOUND` | 404 | Unknown freeze-window id, or the window is in another organization (#688). |
| `DEPLOYMENT_FREEZE_WINDOW_INVALID` | 400 | Freeze-window shape/scope violation — mixed one-off and recurring fields, inverted bounds, bad timezone or day numbers, or `environmentId` without a matching `pipelineId` (#688). |
| `DEPLOYMENT_REQUEST_NOT_FOUND` | 404 | Unknown deployment-request id, or the request is not visible to the caller (#691). |
| `DEPLOYMENT_REQUEST_INVALID_STATE` | 409 | The deployment request is not in a state that allows the action (`currentStatus`) (#691). |
| `DEPLOYMENT_REQUEST_PERMISSION_DENIED` | 403 | Caller holds no `can_trigger` grant on the pipeline, or is not the submitter of the request being cancelled (#691). |
| `DEPLOYMENT_ROUTING_POLICY_NOT_FOUND` | 404 | Unknown deployment-routing-policy id, or the policy is in another organization (#691). |
| `DEPLOYMENT_ROUTING_POLICY_PRIORITY_CONFLICT` | 409 | Another deployment routing policy in the organization already uses that `priority` (#691). |
| `DEPLOYMENT_ROUTING_POLICY_INVALID` | 400 | Routing-policy conditions or `requiredApprovals` are invalid — unknown timezone, day number outside 1–7, equal start/end times, or an approval count that does not match the action (#691). |
| `DEPLOYMENT_GATE_QUERY_INVALID` | 400 | The gate takes either `request_id` alone, or all three of `pipeline`, `version` and `environment` (#693). |
| `DEPLOYMENT_NOT_RELEASABLE` | 409 | Confirm-execution on an `APPROVED` request that is not currently releasable — an active freeze window, a `scheduled_for` still in the future, an unapproved change ticket (#993) or a linked query that is not yet `APPROVED`/`EXECUTED` (#1032) (`currentStatus`) (#693). |
| `DEPLOYMENT_LINKED_QUERY_FAILED` | 409 | Confirm-execution with `execute_linked_queries` stopped at a linked query whose execution did not end `EXECUTED`; the deployment is now `FAILED` and later links are untouched (`queryRequestId`, `sequenceOrder`, and `queryStatus` unless no status could be read) (#1032). |
| `DEPLOYMENT_CONFIRMATION_IN_PROGRESS` | 409 | Another confirm-execution with `execute_linked_queries` is still running for this deployment request — retry (#1032). |
| `DEPLOYMENT_OUTCOME_CONFLICT` | 409 | A different outcome has already been reported for this deployment request (#693). |
| `DEPLOYMENT_VERIFICATION_NOT_RUNNING` | 409 | A verification sample was pushed while no verification window is open — before the `SUCCEEDED` report, on an unverified environment, or after the verdict (`verificationStatus` property) (#1331). |
| `DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT` | 409 | The `step_key` of a pushed verification sample was already reported with the opposite result (`stepKey` property) (#1331). |
| `DEPLOYMENT_VERIFICATION_SAMPLE_LIMIT` | 409 | The deployment request already holds the most pipeline-pushed verification samples it may — 500 (`limit` property) (#1331). |
| `DEPLOYMENT_LINKED_QUERY_NOT_FOUND` | 404 | A `query_request_ids` entry on the trigger does not exist, is in another organization, or is not visible to the caller — the three are indistinguishable (#1031). |
| `DEPLOYMENT_LINKED_QUERY_INVALID` | 422 | A linked query cannot be shipped by this deployment (#1031): `reason` is `query_type`, `status`, `environment_unbound` or `datasource_mismatch`; `queryRequestId` property. |
| `DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH` | 409 | A replay of the same CI run named a different set of linked query requests than the first trigger (#1031). |
| `DEPLOYMENT_ROLLBACK_REVIEW_NOT_FOUND` | 404 | Unknown rollback-review id, or the record is in another organization (#693). |
| `DEPLOYMENT_ROLLBACK_REVIEW_SELF_ACKNOWLEDGE` | 409 | The deployment's submitter can never acknowledge their own rollback review (#693). |
| `SCHEMA_CHANGE_PIPELINE_NOT_FOUND` | 404 | The `pipeline_id` names no deployment pipeline in the caller's organization (#879). |
| `SCHEMA_CHANGE_SET_NOT_FOUND` | 404 | Unknown change-set id, or the set is in another organization (#879). |
| `SCHEMA_CHANGE_SET_NAME_CONFLICT` | 409 | A change set with that name already exists under the same pipeline (`pipelineId`, `name`) (#879). |
| `SCHEMA_CHANGE_SET_NO_TARGET_DATASOURCE` | 409 | Statements were supplied but no environment of the pipeline binds a datasource, so there is nothing to parse or review against (`pipelineId`) (#879). |
| `SCHEMA_CHANGE_SET_TARGET_DATASOURCE_MISSING` | 409 | An environment of the pipeline binds a datasource that no longer exists in the organization (`pipelineId`, `datasourceId`) — the binding is a bare id, so a deleted datasource stays bound; rebind or clear it (#879). |
| `SCHEMA_CHANGE_SET_STATEMENT_LIMIT` | 400 | More statements than `ACCESSFLOW_SCHEMACHANGE_MAX_STATEMENTS` allows (`limit`, `actual`) (#879). |
| `SCHEMA_CHANGE_SET_STATEMENT_INVALID` | 422 | Statement `statementIndex` could not be parsed for a target datasource's engine; `detail` carries the parser's reason (#879). |
| `SCHEMA_CHANGE_SET_STATEMENT_DML` | 422 | Statement `statementIndex` classifies as `SELECT` / `INSERT` / `UPDATE` / `DELETE` (`queryType`) — a change set carries schema statements only (#879). |
| `SCHEMA_CHANGE_SET_STATEMENT_TRANSACTION_ENVELOPE` | 422 | Statement `statementIndex` opens a transaction; each statement of a change set runs on its own (#879). |
| `SCHEMA_CHANGE_SET_STATEMENT_MULTIPLE` | 422 | Statement `statementIndex` holds more than one statement (#879). |
| `SCHEMA_CHANGE_SET_STATEMENT_BLOCKED` | 422 | A deterministic SQL review rule at `BLOCK` severity fired for at least one statement on at least one target datasource; `findings` lists them (#879). |
| `SCHEMA_CHANGE_SET_FROZEN` | 409 | The change set has a promotion that is not `FAILED` / `CANCELLED`, so its statements and its existence are frozen (#879). |
| `SCHEMA_CHANGE_SET_ARCHIVED` | 409 | Statement edits on an `ARCHIVED` change set (#879). |
| `SCHEMA_CHANGE_SET_INVALID_STATUS_TRANSITION` | 409 | `status` may only be moved to `ARCHIVED` by hand (`currentStatus`, `requestedStatus`) (#879). |
| `SCHEMA_CHANGE_SET_EMPTY` | 409 | Promotion of a change set with no statements (#880). |
| `SCHEMA_CHANGE_ENVIRONMENT_NOT_FOUND` | 404 | The environment is not on the change set's pipeline, or does not exist in the caller's organization (`environmentId`) (#880). |
| `SCHEMA_CHANGE_ENVIRONMENT_NO_DATASOURCE` | 422 | The environment binds no datasource, so there is nothing to promote to or scan (`environmentId`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_NOT_FOUND` | 404 | Unknown promotion id, or the promotion is in another organization (#880). |
| `SCHEMA_CHANGE_PROMOTION_DDL_FORBIDDEN` | 403 | The promoting user lacks `can_ddl` on the target datasource — no admin exemption (`datasourceId`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_LADDER_INVALID` | 409 | The pipeline's environments do not carry distinct `sort_order` values, so the ladder cannot be evaluated (`pipelineId`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_LADDER_BLOCKED` | 409 | A lower-ordered environment that binds a datasource has no `APPLIED` promotion of this set (`blockingEnvironmentId`, `blockingEnvironmentName`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_FROZEN` | 409 | A freeze window is in effect for the environment — `HOLD` and `REJECT` both refuse (`environmentId`, `freezeWindowId`, `behavior`, optional `reason`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_REVIEW_UNENFORCEABLE` | 422 | The environment requires review but the target datasource's review plan would not require human approval (`environmentId`, `datasourceId`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_CONFLICT` | 409 | A non-terminal promotion of this set to this environment already exists (`changeSetId`, `environmentId`) (#880). |
| `SCHEMA_CHANGE_PROMOTION_NOT_CANCELLABLE` | 409 | The promotion is terminal, executing, or already approved for its run (`currentStatus`) (#880). |
| `SCHEMA_DRIFT_FINDING_NOT_FOUND` | 404 | The drift finding does not exist in the caller's organization (`findingId`) (#881). |
| `SCHEMA_DRIFT_SCAN_IN_PROGRESS` | 409 | A drift scan of this environment is already running somewhere in the cluster (`environmentId`) (#881). |
| `SCHEMA_DRIFT_FINDING_NOT_ACKNOWLEDGEABLE` | 409 | The finding has already been resolved by a later scan (`findingId`, `currentStatus`) (#881). |
| `SCHEMA_DRIFT_BASELINE_ENVIRONMENT_INVALID` | 422 | The designated drift baseline is missing, is not on this pipeline, or binds no datasource (`pipelineId`, `baselineEnvironmentId`) (#881). |
| `SCHEMA_DRIFT_CONCURRENT_UPDATE` | 409 | A drift finding was re-observed by a running scan while being acknowledged, or two first-time configuration writes for one pipeline raced (`resourceId`). Safe to retry (#881). |

| Code | HTTP | Source | Notes |
|------|------|--------|-------|
| `INVALID_SQL` | 422 | `InvalidSqlException` | SQL did not parse, contained multiple statements outside a `BEGIN/COMMIT` envelope, or violated transaction constraints (mixed SELECT+DML, DDL inside transaction, etc. — see `detail`). For MongoDB also: an operation that cannot join a write batch, or a write option the engine does not honour (#1264). |
| `QUERY_EXECUTION_FAILED` | 422 | `QueryExecutionFailedException` | The customer database rejected the query. Body includes `sqlState` and `vendorCode`. |
| `QUERY_EXECUTION_TIMEOUT` | 504 | `QueryExecutionTimeoutException` | Query exceeded the configured statement timeout. Body includes `timeoutSeconds`. |
| `DATASOURCE_ACCESS_DENIED` | 403 | `DatasourceAccessDeniedException` | The submitter's permission on the datasource does not cover the statement (`reason`, `datasource_id`, `capability`, `objects`, `requestable`) (#1447). |
| `DATASOURCE_UNAVAILABLE` | 422 | `DatasourceUnavailableException` | Datasource is missing or marked inactive. |
| `DATA_CHANGE_UNRECORDABLE` | 422 | `DataChangeUnrecordableException` | The statement, or a statement of the request group, cannot be recorded in the data change ledger, and the datasource refuses what it cannot record. Nothing was saved. Body includes `reason` (#1683). |
| `POOL_INITIALIZATION_FAILED` | 503 | `PoolInitializationException` | HikariCP could not open a pool to the customer database (bad credentials, host unreachable, etc.). |
| `QUERY_CONCURRENCY_LIMIT` | 503 | `QueryConcurrencyLimitExceededException` | The global in-flight execution budget (`ACCESSFLOW_PROXY_EXECUTION_MAX_CONCURRENT`, #49) stayed saturated past the acquire timeout — retry later. |
| `USER_NOTIFICATION_NOT_FOUND` | 404 | `UserNotificationNotFoundException` | The notification id does not belong to the authenticated caller. |
| `NOTIFICATION_PREFERENCES_INVALID` | 422 | `NotificationPreferenceInvalidException` | The caller's notification settings break a rule of [`/me/notification-preferences`](#notification-preferences). Body includes `reason` (#1483). |
| `NOTIFICATION_PREFERENCES_CONCURRENT_UPDATE` | 409 | `NotificationPreferenceConcurrentUpdateException` | The caller's notification settings were saved since `version` was read (#1483). |
| `UNSUPPORTED_LANGUAGE` | 400 | `UnsupportedLanguageException` | A BCP-47 code in a localization request is not one of the eight supported languages. Body includes `language`. |
| `LANGUAGE_NOT_IN_ALLOWED_LIST` | 400 | `LanguageNotInAllowedListException` | User attempted to pick a language that is not in the org's `available_languages`. Body includes `language`. |
| `USER_PREFERENCE_INVALID` | 400 | `UserPreferenceInvalidException` | A key, a value or the resulting document was refused by [`/me/preferences`](#me-preferences-mepreferences). Body includes `reason`, and `key` when a single key is at fault. |
| `SAVED_VIEW_NOT_FOUND` | 404 | `SavedViewNotFoundException` | Unknown saved view id, or the view belongs to another user. |
| `SAVED_VIEW_NAME_CONFLICT` | 409 | `SavedViewNameConflictException` | The caller already has a view with this name (ignoring case) on the same list. |
| `SAVED_VIEW_LIMIT_REACHED` | 409 | `SavedViewLimitExceededException` | The caller already has the maximum number of views of the list. Body includes `limit`. |
| `SAVED_VIEW_INVALID` | 400 | `SavedViewInvalidException` | The list, the name or the state was refused by [`/me/saved-views`](#me-saved-views-mesaved-views). Body includes `reason`. |
| `ILLEGAL_LOCALIZATION_CONFIG` | 400 | `IllegalLocalizationConfigException` | Empty `available_languages`, or `default_language` not in `available_languages`. |
| `API_KEY_NOT_FOUND` | 404 | `ApiKeyNotFoundException` | Unknown API key id, or the key is owned by another user. |
| `API_KEY_DUPLICATE_NAME` | 409 | `ApiKeyDuplicateNameException` | The caller already has an API key with the requested name. |
| `API_KEY_BOOTSTRAP_DECLARED` | 409 | `ApiKeyBootstrapDeclaredException` | Revoke of a service account's bootstrap-declared key (#871) — a changed reconcile would reactivate it; rotate the secret at the bootstrap source and restart. Body includes `apiKeyId`. |
| `USER_IS_SERVICE_ACCOUNT` | 409 | `UserIsServiceAccountException` | `PUT` or `DELETE /admin/users/{id}` targeted a service account (#1130). Body includes `service_account_path` — the `/api/v1/admin/service-accounts/{id}` resource to use instead. |
| `SERVICE_ACCOUNT_NOT_FOUND` | 404 | `ServiceAccountNotFoundException` | Unknown service account id, another organization, or a human user (#871). Body includes `serviceAccountId`. |
| `SERVICE_ACCOUNT_KEY_NOT_FOUND` | 404 | `ServiceAccountKeyNotFoundException` | Unknown API key id, or the key is not owned by that service account (#871). Body includes `apiKeyId`. |
| `SERVICE_ACCOUNT_BOOTSTRAP_MANAGED` | 409 | `ServiceAccountBootstrapManagedException` | A bootstrap-declared field (`display_name`, `role`, `role_id`) would change on a `managed_by = BOOTSTRAP` account (#871). Body includes `field`. |
| `SERVICE_ACCOUNT_KEY_BOOTSTRAP_DECLARED` | 409 | `ServiceAccountKeyBootstrapDeclaredException` | Revoke / rotate of the key declared in bootstrap YAML (#871). `detail` names the remediation. Body includes `apiKeyId`. |
| `SERVICE_ACCOUNT_KEY_REVOKED` | 409 | `ServiceAccountKeyRevokedException` | Rotate of an already-revoked key (#871). Body includes `apiKeyId`. |
| `SERVICE_ACCOUNT_KEY_NAME_CONFLICT` | 409 | `ServiceAccountKeyNameConflictException` | The service account already has a key with that name (#871). Body includes `name`. |
| `SERVICE_ACCOUNT_OWNER_INVALID` | 422 | `ServiceAccountOwnerInvalidException` | `owner_user_id` is unknown, inactive, in another organization or not a `HUMAN` principal (#871). Body includes `ownerUserId`. |
| `SERVICE_ACCOUNT_UNKNOWN_MCP_TOOL` | 422 | `ServiceAccountUnknownMcpToolException` | An `mcp_tool_allow_list` entry is not a catalog tool name (#871). Body includes `tool`. |
| `SERVICE_ACCOUNT_DELEGATION_NOT_FOUND` | 404 | `ServiceAccountDelegationNotFoundException` | Unknown delegated-principal grant, another organization, a grant of a different account on the admin surface, or not the caller's own grant on `/me` (#874). Body includes `delegationId`. |
| `SERVICE_ACCOUNT_DELEGATION_EXISTS` | 409 | `ServiceAccountDelegationExistsException` | A live (unrevoked, unexpired) grant already lets the service account act for that human; an expired one is retired and replaced (#874). Body includes `serviceAccountId`, `principalUserId`. |
| `SERVICE_ACCOUNT_DELEGATION_PRINCIPAL_INVALID` | 422 | `ServiceAccountDelegationPrincipalInvalidException` | The named human is unknown, in another organization, inactive, or a service account (#874). Body includes `principalUserId` when one was given. |
| `SERVICE_ACCOUNT_DELEGATION_INVALID` | 422 | `ServiceAccountDelegationInvalidException` | `expires_at` is not in the future (#874). |
| `ON_BEHALF_OF_NOT_PERMITTED` | 403 | *(written by `ApiKeyRequestFilter`, no exception type)* | `X-AccessFlow-On-Behalf-Of` on a JWT session (`reason=not_api_key`), or naming a human the calling service account may not act for (`reason=not_permitted` — one opaque code for unknown / other organization / inactive / not human / no live grant) (#874). |
| `ON_BEHALF_OF_REVIEW_FORBIDDEN` | 403 | *(written by `ApiKeyRequestFilter`, no exception type)* | `X-AccessFlow-On-Behalf-Of` sent to a review / decision endpoint — an agent may submit *for* a human, never vote *as* one (#874). |
| `SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` | 429 | *(written by `ApiKeyRequestFilter` from `ServiceAccountRateLimitExceededException`)* | An API-key request exceeded its identity's per-minute or per-day window (#873). Body includes `limit` and `retryAfterSeconds`; a real `Retry-After` header is set. JWT sessions are never limited. |
| `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` | 401 | `ServiceAccountSignInException` | Password login, refresh, or an SSO exchange for a service account (#869) — API-key-only; no session is ever issued. SAML / OAuth2 success handlers redirect with the same code. |
| `REQUEST_GROUP_ON_BEHALF_OF_CONFLICT` | 409 | `IllegalRequestGroupStateException.OnBehalfOfConflict` | A request-group draft already naming a different on-behalf-of principal was submitted with another (#874). |
| `DATA_BUDGET_NOT_FOUND` | 404 | `DataBudgetNotFoundException` | Unknown data-budget id, or the budget belongs to another datasource / organization (#942). |
| `ILLEGAL_DATA_BUDGET` | 422 | `IllegalDataBudgetException` | A data budget with no limit, a value out of range, an unknown applies-to role, or an applies-to user / group outside the organization (#942). |
| `DATA_BUDGET_EXHAUSTED` | 409 | `DataBudgetExhaustedException` | A table preview (`GET /datasources/{id}/sample-rows`) by a user whose data budget on the datasource is used up (#942). Body includes `budgetId`, `maxRows`, `maxBytes`, `windowMinutes`. Query execution records `FAILED` with the same message instead of returning it. |
| `ROUTING_POLICY_NOT_FOUND` | 404 | `RoutingPolicyNotFoundException` | Unknown routing-policy id, or the policy is in another organization. |
| `ROUTING_POLICY_PRIORITY_CONFLICT` | 409 | `RoutingPolicyPriorityConflictException` | Another routing policy in the organization already uses that priority. |
| `ROUTING_POLICY_INVALID` | 422 | `RoutingPolicyInvalidException` | Malformed condition tree, action/`required_approvals` mismatch, or a reorder set that doesn't match the org's policies. |
| `SQL_REVIEW_RULESET_NOT_FOUND` | 404 | `SqlReviewRulesetNotFoundException` | Unknown SQL review ruleset id, or the ruleset is in another organization (#863). Body includes `rulesetId`. |
| `SQL_REVIEW_RULESET_ENVIRONMENT_CONFLICT` | 409 | `SqlReviewRulesetConflictException` | Another SQL review ruleset in the organization is already bound to that environment (#863). Body includes `environment`. |
| `SQL_REVIEW_RULESET_DEFAULT_CONFLICT` | 409 | `SqlReviewRulesetConflictException` | The organization already has an organization-wide default SQL review ruleset (#863). |
| `SQL_REVIEW_RULESET_INVALID` | 422 | `IllegalSqlReviewRulesetException` | Unknown or duplicate `rule_id`, or malformed rule `params` (#863). `detail` is localized and names the offending rule / value. |
| `QUERY_SUGGESTION_RECOMPUTE_IN_PROGRESS` | 409 | `QuerySuggestionRecomputeInProgressException` | Another replica, or the scheduled aggregation, already holds this datasource's suggestion-rebuild lock (#776). Body includes `datasourceId`. |
| `INVALID_REPORT_PERIOD` | 400 | `InvalidReportPeriodException` | Compliance-report period is missing, inverted (`from` after `to`), or exceeds `accessflow.compliance.max-report-period`. |
| `ANOMALY_NOT_FOUND` | 404 | `AnomalyNotFoundException` | Unknown behavioural-anomaly id, or the anomaly is in another organization (UBA, AF-383). |
| `ANOMALY_INVALID_STATE` | 409 | `AnomalyInvalidStateException` | Tried to acknowledge / dismiss an anomaly that is not in the required state (already acknowledged or dismissed). |
