# 07 — Security Design

## Authentication

### JWT (RS256)

- Access tokens signed with RSA-2048 private key (`JWT_PRIVATE_KEY` env var)
- Access token TTL: **15 minutes**
- Refresh token TTL: **7 days**, stored in `HttpOnly; Secure; SameSite=Strict` cookie
- Refresh token rotation: each use issues a new token and invalidates the old one
- Revocation: invalidated refresh tokens stored in Redis with TTL matching remaining lifetime
- On access token expiry, frontend automatically calls `POST /auth/refresh` via Axios interceptor

### Public (unauthenticated) endpoints

The `SecurityConfiguration` `permitAll()` list is short and intentional. Every other endpoint requires a valid JWT (or an API key, see below). The current public surface:

- `/auth/login`, `/auth/refresh`, `/auth/logout` — JWT lifecycle.
- `/auth/setup`, `/auth/setup-status` — first-run wizard.
- `/auth/localization-config` — read-only `{ available_languages, default_language }` consumed by the login-page language selector. Returns the **union** of allow-lists across all `localization_config` rows, never per-org identity, so a multi-tenant deployment is not forced to disclose which orgs exist. Falls back to `["en"]` / `"en"` on a fresh deployment.
- `/auth/oauth2/providers`, `/auth/oauth2/exchange`, `/auth/saml/enabled`, `/auth/saml/exchange` — SSO discovery + one-time exchange-code redemption.
- `/auth/invitations/*`, `/auth/invitations/*/accept`, `/auth/password/forgot`, `/auth/password/reset/*` — invitation + password-reset flows tied to single-use tokens. The invitation preview does not name the user groups the invitation carries (#1491).
- `/api-docs/**`, `/swagger-ui/**`, `/actuator/health`, `/actuator/info` — docs + probes.
- `/ws` — WebSocket upgrade (auth happens in `JwtHandshakeInterceptor`, not here).
- `/api/v1/integrations/slack/actions`, `/api/v1/integrations/slack/commands` — inbound Slack callbacks. JWT-exempt because Slack cannot attach an `Authorization` header to these server-to-server posts; they are authenticated instead by the `X-Slack-Signature` HMAC inside the controller (see [Slack request verification](#slack-request-verification-af-362)). The self-service linking endpoints (`/api/v1/integrations/slack/link-codes`, `/api/v1/integrations/slack/link`) stay JWT-authenticated.
- `/api/v1/integrations/servicenow/webhook/{channelId}`, `/api/v1/integrations/jira/webhook/{channelId}` — inbound ticket status callbacks (AF-453). JWT-exempt for the same reason; authenticated inside the controller by `X-AccessFlow-Signature: sha256=HMAC-SHA256(webhook_secret, "v1:{timestamp}:{rawBody}")` over the channel's encrypted secret, compared in constant time, with `X-AccessFlow-Timestamp` held to `accessflow.notifications.ticketing.signature-tolerance` (default `PT5M`) and a Redis replay guard (`TicketingReplayGuard`) refusing a second sighting of a signature. See [08-notifications.md → Ticketing inbound webhooks](08-notifications.md#ticketing-inbound-webhooks--bi-directional-sync-af-453).

### Two-factor authentication (TOTP)

Every LOCAL user can opt in to TOTP-based 2FA from `/profile`. SAML-provisioned users authenticate through their IdP and cannot enrol locally — they rely on the IdP's MFA controls instead.

- **Standard:** RFC 6238 TOTP, SHA-1, 6 digits, 30-second window. Implemented via `dev.samstevens.totp:totp` (current pin: 1.7.1) — re-verify against the latest stable on each bump.
- **Secret storage:** the shared secret is AES-256-GCM encrypted on the user row (`users.totp_secret_encrypted`, `@JsonIgnore`) via the existing `CredentialEncryptionService`. The plaintext exists only inside `DefaultTotpVerificationService.verify`, never on a response.
- **Enrolment flow:** `POST /me/totp/enroll` generates the secret and an otpauth URL (issuer `AccessFlow`, label `<email>`) plus a base64-PNG QR data URI. `totp_enabled` stays false until `POST /me/totp/confirm` proves possession by verifying a 6-digit code; the same call returns 10 single-use backup recovery codes (plaintext, **once**) and persists them as bcrypt hashes inside an AES-encrypted JSON array.
- **Login enforcement:** `LocalAuthenticationService.login` rejects 2FA-enabled accounts that present no `totp_code` with HTTP 401 `TOTP_REQUIRED`. A valid 6-digit code OR an unused backup code unlocks the session; a backup code is removed from the encrypted blob on first successful use.
- **Disable:** `POST /me/totp/disable` requires the caller's current password, then clears the secret, `totp_enabled`, and the backup-codes blob. All refresh tokens are revoked on disable (via `SessionRevocationService`).
- **Password change side effect:** `POST /me/password` also revokes all refresh tokens, forcing the user to sign in again on every device.
- **Self-service password reset:** the public `POST /api/v1/auth/password/forgot` issues a SHA-256-hashed, single-use token stored in `password_reset_tokens` with a 1-hour TTL (`ACCESSFLOW_SECURITY_PASSWORD_RESET_TTL`). The request endpoint always returns 202 and silently skips unknown / SSO-only / inactive / null-password-hash accounts so it does not leak which emails are registered. Issuing a new token revokes any prior pending token for the same user (enforced by a partial unique index on `(user_id) WHERE status = 'PENDING'`). On `POST /api/v1/auth/password/reset/{token}` success the user's password hash is rotated and **all refresh tokens are revoked** via `SessionRevocationService` — identical to the `POST /me/password` side effect.
- **Replay & rate limiting:** the underlying TOTP library tolerates the immediately preceding 30-second window for clock skew; outside that, replays are rejected. There is no application-level lockout yet — that's a deferred item.

### WebSocket handshake

The realtime endpoint at `/ws` is exempt from `JwtAuthenticationFilter` and authenticates the upgrade through `realtime/internal/ws/JwtHandshakeInterceptor` instead. Browsers do not allow custom headers on a WebSocket upgrade, so the access token is supplied as a query parameter: `ws://host/ws?token=<JWT>`.

- The same RSA signing key, expiry rules, and token-type checks apply — there is **no separate WS token**.
- The handshake interceptor calls the public `AccessTokenAuthenticator` (`security/api/`); on failure the upgrade is rejected with HTTP 403.
- After the handshake, no further per-frame auth is performed — the validated `JwtClaims` are stored on the session for the lifetime of the connection.
- The frontend reconnects whenever the access token rotates (after a `/auth/refresh` 200), so a long-running socket cannot outlive its credentials.
- `/ws` is added to the `permitAll()` list in `SecurityConfiguration` because the handshake interceptor — not the JWT filter — is the auth boundary here.

### SAML 2.0 SSO

All JWT mechanisms remain in place. Additionally:

- SP-initiated flow is exposed at `GET /api/v1/auth/saml/init/default` (302 to IdP). IdP-initiated flows also work because Spring Security SAML2 accepts unsolicited SAMLResponses at `POST /api/v1/auth/saml/acs`.
- Configuration is **fully DB-driven** (`saml_config` row per organization). Admins paste the IdP metadata URL + IdP signing certificate from `/admin/saml`; no `spring.security.saml2.*` properties. The metadata URL must be `http` or `https` with a host: Spring's resource loader would also read a `file:` or `classpath:` location, so the save refuses one (`422 SAML_CONFIG_INVALID`, bootstrap included) and a stored one is never loaded — SAML stays off, with a `WARN`, until the URL is corrected.
- The SP signing keypair (used to sign AuthnRequests and shipped in `GET /api/v1/auth/saml/metadata/{registrationId}`) follows a **hybrid env-var override + auto-generate fallback** sourcing model:
  - When both `ACCESSFLOW_SAML_SP_SIGNING_KEY_PEM` and `ACCESSFLOW_SAML_SP_SIGNING_CERT_PEM` are populated, those values are used verbatim. The operator owns rotation; AccessFlow never persists this material.
  - Otherwise, on the first call that needs the keypair (`/init`, `/metadata`, or `/acs`) AccessFlow generates a self-signed RSA-2048 keypair, encrypts the private key with `ENCRYPTION_KEY` (AES-256-GCM via `CredentialEncryptionService`), and persists both PEMs into `saml_config.sp_private_key_pem` / `saml_config.sp_certificate_pem` so the values survive restarts.
- On successful SAML assertion:
  1. Extract `attr_email`, `attr_display_name`, optional `attr_role` per the org's mapping config (defaults `email` / `displayName`).
  2. Look up the user by email. If they already exist with `auth_provider=SAML`, the row is reused. If they exist with `auth_provider=LOCAL` and a populated `password_hash`, sign-in is rejected with `SAML_LOCAL_EMAIL_CONFLICT` — auto-linking is unsafe because anyone able to assert the same email at the IdP could otherwise take over the local account. If the matched user is a `SERVICE_ACCOUNT` (#869), `findOrProvision` throws `ServiceAccountUserException` — checked **ahead of** the LOCAL-conflict rule, because a bootstrap-seeded bot is `LOCAL` with an unusable hash and would otherwise surface as a misleading conflict — and the handler redirects with `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` before any group sync, exchange code or audit row. An IdP that happens to own a bot's email must never mint it an interactive session.
  3. Otherwise JIT-provision a new user with `auth_provider=SAML` and `role = saml_config.default_role` (or the asserted role when `attr_role` is configured and the value matches a known `UserRoleType`).
  4. Mint a one-time exchange code in Redis (`saml:exchange:` namespace, 60s default TTL configurable via `ACCESSFLOW_SAML_EXCHANGE_CODE_TTL`) and 302 to `${ACCESSFLOW_SAML_FRONTEND_CALLBACK_URL}?code=<code>`. The frontend posts the code to `/api/v1/auth/saml/exchange`, which consumes it (single-use) and returns the same JWT pair shape as `/auth/login`. Tokens never appear in the redirect URL.
- Both successful and failed sign-ins write to `audit_log` via `USER_LOGIN` / `USER_LOGIN_FAILED`.
- SAML session lifetime: when the IdP sends `SessionNotOnOrAfter`, the access token TTL is capped at that horizon; refresh tokens issued before that timestamp continue to work up to it.
- **Load-bearing regression check:** [`e2e/tests/auth-saml-login.spec.ts`](../e2e/tests/auth-saml-login.spec.ts) drives the full IdP roundtrip against a `kristophjunge/test-saml-idp` (SimpleSAMLphp) container in [`e2e/docker-compose.e2e.sso.yml`](../e2e/docker-compose.e2e.sso.yml). Run via `cd e2e && npm run test:sso`; CI runs it as part of the `e2e` job.

### OAuth 2.0 / OIDC SSO

All JWT mechanisms remain in place. Configuration is **fully DB-driven** (`oauth2_config`
table, one row per `(organization_id, provider)`); there are no `spring.security.oauth2.client.*`
properties. Four cloud providers ship with built-in templates: `GOOGLE`, `GITHUB`, `MICROSOFT`,
`GITLAB`. The admin enters only `client_id`, `client_secret`, optional `scopes_override`, and
(for Microsoft) `tenant_id`. Authorization / token / userinfo URLs come from
`OAuth2ProviderTemplate.TEMPLATES` and are never user-editable for these four, so a
misconfigured row cannot redirect the browser to a hostile authorization server.

Two enterprise variants — `GITHUB_ENTERPRISE` (GitHub Enterprise Server) and `GITLAB_ENTERPRISE`
(self-managed GitLab) — share the same URL conventions as their cloud counterparts but accept
a configurable `base_url` (e.g. `https://github.acme.corp`). The well-known sub-paths
(`/login/oauth/authorize`, `/api/v3/*` for GHES; `/oauth/authorize`, `/oauth/userinfo`,
`/oauth/discovery/keys` for self-managed GitLab) remain compiled into `OAuth2ProviderTemplate`
— only the origin is operator-editable. `base_url` is admin-only-editable, must be `https://`,
and is rejected on activation unless it parses as an origin with no path / query / fragment.
That preserves the "no admin-entered authorization URL routing" invariant — the worst an
operator can misconfigure is pointing the OAuth flow at the wrong corporate host (an outage,
not a credential exfiltration vector).

A seventh provider, `OIDC`, is generic: the admin supplies `display_name` and the IdP's
`authorization_uri`, `token_uri`, `user_info_uri`, `jwk_set_uri`, and `issuer_uri` (plus
optional attribute-name overrides) directly on the row. This is the integration surface for
Keycloak, Auth0, Okta, Authentik, Zitadel, and any other generic OIDC provider. Threat-model
note: OIDC URLs are **admin-only-editable** (RBAC role `ADMIN`, audit-logged via
`BootstrapResourceUpsertedEvent` and the standard `oauth2_config` audit trail). They are
never readable or writable from an unauthenticated endpoint, so the "never trust admin-entered
URLs" invariant the original four-provider design enforced at compile time is preserved for
unauthenticated traffic. Operators who delegate OIDC URL editing to non-admins are explicitly
trusting those operators with the equivalent of full SSO control.

**Account-linking model — verified email + safe rejection.** The success handler:

1. Pulls `email` (and `email_verified` when the provider supplies it) from the userinfo
   payload. For GitHub it falls back to `GET /user/emails` with the access token and picks
   the row where `primary=true AND verified=true`.
2. Rejects sign-in with `OAUTH2_EMAIL_UNVERIFIED` when the provider says the email is not
   verified. Google / Microsoft / GitLab include `email_verified`; GitHub uses the
   `/user/emails` filter described above. We never trust an unverified email.
3. Looks up the matching user by email. If they already exist with
   `auth_provider=OAUTH2` (or `auth_provider=LOCAL` **without** a password hash, i.e.
   admin-created shell account), the existing row is reused.
4. Rejects with `OAUTH2_LOCAL_EMAIL_CONFLICT` when an existing user has
   `auth_provider=LOCAL` **and** a populated `password_hash`. The admin must manually
   convert the account before the user can sign in via OAuth — auto-linking would let
   anyone who controls a provider account with the same email take over a local account.
5. Rejects with `SERVICE_ACCOUNT_SIGN_IN_BLOCKED` when the matched user is a
   `SERVICE_ACCOUNT` (#869) — `findOrProvision` checks this **before** the LOCAL-conflict rule
   in step 4 (a bootstrap-seeded bot is `LOCAL` with an unusable hash), and the handler
   redirects before group sync, the exchange code and the audit row. A service account
   authenticates by API key only; an IdP account with the same email is not a way around that.
6. JIT-provisions a new user otherwise, with `auth_provider=OAUTH2` and `role =
   oauth2_config.default_role` (per-provider).

**Redirect handshake.** Spring Security's `oauth2Login()` handles the browser redirect to
the provider and the code-for-token exchange. The custom success handler then issues a
one-time exchange code via `OAuth2ExchangeCodeStore` (Redis, 60 s default TTL) and redirects
the browser to `${ACCESSFLOW_OAUTH2_FRONTEND_CALLBACK_URL}?code=…`. The frontend posts the
code to `/api/v1/auth/oauth2/exchange`, which consumes it (single-use) and returns the same
JWT pair shape as `/auth/login`. Tokens never appear in the redirect URL itself.

**Membership and domain restrictions.** Two optional per-provider allowlists on
`oauth2_config` restrict who may complete sign-in once the email has been resolved:

- `allowed_email_domains` — case-insensitive match against the resolved email's domain. Empty
  / NULL means any domain is accepted. This is the surface used to lock down a Google
  Workspace deployment to its corporate domain.
- `allowed_organizations` — provider-native membership identifiers. Empty / NULL means
  AccessFlow does not call the provider for membership. The success handler computes the
  user's membership set via `OAuth2MembershipResolver` and rejects the login unless the
  allowlist intersects it. Per-provider semantics:
  - **GITHUB** — calls `GET https://api.github.com/user/orgs` with the issued access token
    and compares the returned `login` values (case-sensitive). The token must carry the
    `read:org` scope, otherwise only public memberships are visible. Activating a GitHub
    config with a non-empty `allowed_organizations` while `scopes_override` does not include
    `read:org` is rejected with `OAUTH2_CONFIG_INVALID` (HTTP 422) — operators must add
    `read:org` to the scopes-override field explicitly.
  - **GITHUB_ENTERPRISE** — same as `GITHUB` but the orgs call hits
    `{base_url}/api/v3/user/orgs` on the operator's self-hosted instance. The same `read:org`
    activation rule applies.
  - **GITLAB** — reads the OIDC `groups` claim from userinfo (full group paths, e.g.
    `acme/team`). Empty when the `groups` scope is not included.
  - **GITLAB_ENTERPRISE** — same as `GITLAB` (OIDC `groups` claim from self-managed GitLab's
    userinfo endpoint at `{base_url}/oauth/userinfo`).
  - **MICROSOFT** — reads the `groups` claim, which contains AAD group object IDs. Azure AD
    must be configured to emit it (App registration → Token configuration → groups claim).
  - **GOOGLE** — `allowed_organizations` is ignored; the equivalent surface is
    `allowed_email_domains` (matching the Workspace `hd` concept).
  - **OIDC** — reads the claim named by `oauth2_config.groups_attribute`. If that column is
    NULL/blank, no groups are extracted (allowlist effectively empty). Restrict OIDC sign-in
    by `allowed_email_domains` instead, or configure the IdP to emit a groups claim and set
    the column accordingly.

Failed restrictions redirect with `?error=OAUTH2_EMAIL_DOMAIN_NOT_ALLOWED` or
`?error=OAUTH2_ORG_NOT_ALLOWED`. The handler **fails closed**: a HTTP error from the GitHub
orgs API yields an empty membership set, so a configured allowlist will reject the login
rather than silently allowing it.

**Secret storage.** `oauth2_config.client_secret_encrypted` is AES-256-GCM ciphertext via
the existing `CredentialEncryptionService`. The entity field is `@JsonIgnore` and the admin
API returns `"********"` whenever a secret is stored — the plaintext never leaves
`DynamicClientRegistrationRepository.build`.

**Dynamic config refresh.** `DynamicClientRegistrationRepository` caches
`ClientRegistration`s per registration id and listens for `OAuth2ConfigUpdatedEvent` /
`OAuth2ConfigDeletedEvent` via `@ApplicationModuleListener`, mirroring
`AiAnalyzerStrategyHolder`. Config changes take effect on the next authorize request — no
application restart.

### SCIM 2.0 provisioning (#621)

Identity providers (Okta, Microsoft Entra ID, Keycloak, OneLogin) drive user and group
lifecycle over `/scim/v2/Users` and `/scim/v2/Groups` — the joiner/mover/leaver follow-on to
SSO. Implemented by the standalone `scim` module.

- **Authentication.** A long-lived per-organization bearer token, never a JWT. Format
  `af_scim_<32-byte base64url>`; only the SHA-256 hex hash and a 12-char display prefix are
  stored (`scim_tokens.token_hash`, `token_prefix`), the plaintext is shown **once** on
  creation (same reasoning as API keys: 256 bits of entropy make the unsalted hash safe to
  look up per request). Multiple named tokens per org allow zero-downtime rotation; revocation
  sets `revoked_at` and takes effect on the next request.
- **Filter chain.** `/scim/v2/**` has its own `SecurityFilterChain` (`@Order(0)`, ahead of the
  SAML/OAuth2/catch-all chains) with `ScimTokenAuthenticationFilter` and a dedicated entry
  point that answers 401 in the SCIM error envelope
  (`urn:ietf:params:scim:api:messages:2.0:Error`) — IdP provisioning engines do not parse
  ProblemDetail. CSRF and CORS are disabled: SCIM is server-to-server, a browser never calls
  it. The org is **derived from the token**, never from the request; every request re-checks
  `scim_config.enabled` and the org-disabled kill-switch, exactly like the JWT and API-key
  filters. The filter's `SCIM` authority never overlaps `PERM_*`/`ROLE_*`, so a SCIM token can
  never reach a JWT-guarded endpoint.
- **Write boundary.** SCIM owns exactly: the mapped email, display name, `externalId`,
  `active`, and group memberships. It can never write roles, `platform_admin`, passwords, TOTP
  settings, or row-security attributes — there is no role-escalation surface. User responses
  never contain password-shaped fields (the wire records have none). SCIM-provisioned users
  carry `auth_provider = SCIM` and a NULL password hash: local login is impossible and they
  sign in through the org's SAML/OIDC SSO (whose email-match provisioning accepts non-LOCAL
  rows without tripping the local-account takeover guard).
- **A request is read the way the identity provider means it.** Three places where a looser
  reading would leave AccessFlow disagreeing with the IdP about who a user is or whether they are
  active: (1) a `POST` with `active: false` creates the user **deactivated** — a user disabled at
  the source never starts out active here; (2) `ScimPatchPath` splits a PatchOp path into
  attribute, value filter and sub-attribute, and only a path that names the one address
  AccessFlow keeps (`emails[type eq "work"].value`, `emails[primary eq true].value`, the entry
  holding the current address, `emails.value`, or a whole `emails` list) writes the email — a
  path into a `home` entry or a `.primary` flag used to overwrite the sign-in address with a
  second address or with the text `true`, and the email is what SSO sign-in matches an account
  by; (3) an attribute name is compared case-insensitively and may carry the resource's own
  core schema URN, while a name under another schema's URN is never read as a core attribute.
  The exact forms are in [docs/04-api-spec.md](04-api-spec.md) → SCIM.
- **Deactivation fan-out.** `active=false` (PATCH, PUT, or DELETE — AccessFlow never
  hard-deletes users) flips `is_active` and publishes `core.events.UserDeactivatedEvent`; the
  security module revokes all refresh tokens and the access module revokes the user's APPROVED
  JIT grants through the ordinary revocation path (system-attributed). Outstanding access
  tokens expire naturally within `ACCESSFLOW_JWT_ACCESS_TOKEN_EXPIRY` (default 15 minutes).
  The same event unifies admin-UI deactivation, so all paths behave identically.
  Work the user left approved does not run on their behalf afterwards: a scheduled or linked
  query, a recurring occurrence and a scheduled request group recheck the submitter when they
  fire and end `FAILED` instead (a recurring series halts) — see
  [docs/05-backend.md → deferred-run recheck](05-backend.md#deferred-run-recheck).
- **Group provenance.** SCIM-pushed memberships carry `source = SCIM` in
  `user_group_memberships`, disjoint from `MANUAL` rows (added by an admin, or by a
  [default group](05-backend.md#default-groups-for-new-users-1490)) and SSO-login `IDP` rows — no
  path can overwrite another's memberships. Deleting a group over SCIM cascades its
  memberships **and** its group-based grants (`datasource_group_permissions`,
  `api_connector_group_permissions`) — the correct semantics for "group removed at the IdP",
  and audited with member counts.
- **Failure modes.** Unknown/revoked token, disabled config, disabled org → 401 (SCIM
  envelope). Duplicate email/externalId/group name → 409 `scimType=uniqueness` (emails are
  globally unique across orgs; the IdP then adopts the existing user via its `userName eq`
  lookup). User quota exhausted (create or reactivation) → 403. Unsupported filter → 400
  `invalidFilter`; unsupported PatchOp path/op → 400 `invalidPath`/`invalidValue`. SCIM error
  details are intentionally not localized — the consumer is a machine.
- **Audit.** Every SCIM mutation writes a synchronous audit row (`SCIM_USER_PROVISIONED`,
  `SCIM_USER_UPDATED`, `SCIM_USER_DEACTIVATED`, `SCIM_GROUP_SYNCED`, `SCIM_GROUP_DELETED`)
  with `actor_id = NULL` and the token identity (`scim_token_id`, `scim_token_name`) in the
  metadata. Admin config/token changes audit as `SCIM_CONFIG_UPDATED` / `SCIM_TOKEN_CREATED` /
  `SCIM_TOKEN_REVOKED` with the caller as actor.
- **Load-bearing regression check:** `e2e/tests/admin-scim-config.spec.ts` — config CRUD,
  show-once token issue/revoke, Okta-shaped provisioning, Entra-shaped deactivation, and the
  401 envelope after revocation.

Operator setup guide (Okta / Entra ID walkthroughs): `website/docs/configuration/auth/#cfg-scim`.

### API key authentication

Users may create personal API keys (under **Profile → API keys**) to authenticate the MCP
server and other programmatic clients without a browser session; an admin issues keys on a
**service account's** behalf instead (see "Service accounts are API-key-only" below and
[22-service-accounts.md](22-service-accounts.md)). The flow:

- **Format.** `af_<32-byte base64url, no padding>` — ~38 characters. Generated with
  `SecureRandom`; the `af_` prefix is informational.
- **Storage.** Only the `SHA-256` hash (hex, 64 chars) and a 12-char display prefix are
  persisted (`api_keys.key_hash`, `api_keys.key_prefix`). The plaintext is shown **once** on
  creation and is unrecoverable thereafter. Hashing is plain SHA-256 (not bcrypt) because lookup
  happens on every request and the keys carry 256 bits of entropy — brute force is infeasible.
- **Header parity.** The filter accepts either `X-API-Key: <key>` (preferred for MCP clients)
  or `Authorization: ApiKey <key>` (parity with `Authorization: Bearer <jwt>`). The CORS
  config exposes `X-API-Key` as an allowed header.
- **Scope.** A key acts as its owning user — same role, same datasource permissions, same
  review-self-approval block. There is no separate scope model: an API key can hit any endpoint
  the user can hit, including `/mcp/**`. The one narrowing is a service account's
  `mcp_tool_allow_list` (#872): `GuardedToolCallback` wraps every MCP tool and returns
  `permission_denied` for a tool outside the list before the tool runs. It only ever removes
  tools — never adds permissions — and REST endpoints are unaffected.
- **Rate limiting (#873).** Every API-key-authenticated request is counted per identity by the
  `serviceaccounts` module's `ApiKeyRequestFilter` (a servlet filter at order 0, inside the
  security chain, after authentication *and* authorization) — a `service_accounts` row's
  `rate_limit_per_minute` / `rate_limit_per_day` when set, otherwise the deployment defaults
  (`ACCESSFLOW_SERVICEACCOUNTS_RATE_LIMIT_REQUESTS_PER_MINUTE`, 120; `…_PER_DAY`, 0 = unlimited).
  Over the cap: `429 SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED` with a `Retry-After` header. JWT
  sessions are never limited. It is a **resource guardrail, not an authorization control**, so it
  fails open when Redis is unreachable — the request is still authenticated, permission-bounded
  and audited, and failing closed would take every agent and CI pipeline down on a Redis blip.
- **On-behalf-of attribution (#874).** An API-key request may name the human it acts for with
  `X-AccessFlow-On-Behalf-Of: <uuid | email>`. Three security properties hold by construction:
  1. **Zero privilege change.** The header is resolved by the same order-0 `ApiKeyRequestFilter`
     and parked in a request attribute — never on the `Authentication`. `JwtClaims` is never
     rebuilt, re-resolved or widened from the named human, and nothing in `security` or any
     permission resolver reads the attribute; the only reader is
     `serviceaccounts.api.OnBehalfOfPrincipalService`, consumed by submission controllers and the
     audit contributor. `OnBehalfOfIntegrationTest` pins it: a READONLY bot naming an ADMIN gets the
     same 403s and the same `/me` profile with and without the header.
  2. **Consent, validated, fail-loud.** The named human must be an active `HUMAN` of the same
     organization holding a live `service_account_delegated_principals` grant for that account
     (given by the human at `/me/service-account-delegations` or by a `USER_MANAGE` /
     `SERVICE_ACCOUNT_MANAGE` admin). Any miss is one opaque `403 ON_BEHALF_OF_NOT_PERMITTED
     reason=not_permitted` — the header cannot enumerate emails — and a JWT session sending it gets
     `reason=not_api_key`. Nothing is ever silently dropped, so a misconfigured agent is obvious on
     its first request.
  3. **Never a vote.** On every review / decision surface the header is refused outright
     (`403 ON_BEHALF_OF_REVIEW_FORBIDDEN`), the MCP `review_query` tool answers `permission_denied`
     when a principal is present, and `*_review_decisions.on_behalf_of_user_id` — the #622
     provenance column that *confers reviewer eligibility* — is never written from it. What the
     header does do is close the approval-laundering hole: the named human becomes a second
     submitter identity under the self-approval ban (below).
  The attribution itself rides in `audit_log.metadata` (`on_behalf_of_user_id`, plus
  `api_key_id` and `service_account` on every API-key request), inside the HMAC chain — see
  [Audit Log Integrity](#audit-log-integrity).
- **Lifecycle.** Per-user CRUD endpoints live at `/api/v1/me/api-keys` (see
  `docs/04-api-spec.md`). Revocation sets `revoked_at = now()` and is idempotent; revoked or
  expired keys never authenticate.
- **Filter placement.** `ApiKeyAuthenticationFilter` (in the `security` module, sibling to
  `JwtAuthenticationFilter`) runs before
  `JwtAuthenticationFilter` in the main security chain. If no API key header is present, the
  JWT filter still gets a chance. The API-key filter resolves the key to
  `ResolvedApiKey(apiKeyId, userId)` and populates an `ApiKeyAuthenticationToken` — a token that
  implements the public `security.api.ApiKeyAuthentication` marker (exposing `apiKeyId()`, #869)
  and carries the **same `JwtClaims` principal** the JWT path mints, so downstream controllers
  and MCP tools are auth-agnostic. The key id lives on the token beside the claims, never inside
  them: `JwtClaims` is the permission-carrying principal and is deliberately unchanged, so nothing
  read during permission resolution can ever see which key (or, later, which on-behalf-of human)
  made the request.
- **Audit.** `api_keys.last_used_at` is bumped on each successful authentication. Bumps are
  best-effort and swallow exceptions to avoid impacting auth latency.
- **Service accounts are API-key-only (#869).** A `users` row with
  `principal_type = SERVICE_ACCOUNT` (#868) can never hold an interactive session:
  `POST /auth/login`, `POST /auth/refresh` and both SSO exchanges (`/auth/oauth2/exchange`,
  `/auth/saml/exchange`) reject it with HTTP 401 `SERVICE_ACCOUNT_SIGN_IN_BLOCKED`
  (`security.api.ServiceAccountSignInException`, thrown by `LocalAuthenticationService` at the
  same three chokepoints as the disabled-tenant guard), and the SAML / OAuth2 success handlers
  redirect with `error=SERVICE_ACCOUNT_SIGN_IN_BLOCKED` before issuing an exchange code. The
  password-login check runs before the password is verified, so the rule holds regardless of
  the (bootstrap-seeded, unusable) hash. **Accepted trade-off:** this makes `/auth/login` the one
  pre-credential outcome that is not collapsed into the generic `UNAUTHORIZED` envelope — an
  anonymous caller who already knows a bot's email can confirm it is a service account. That
  reveals nothing usable (a bot has no password to guess and its key carries 256 bits of entropy)
  and was chosen over a generic 401 so the rule is observable and testable; flip the order of the
  guard and the password check in `LocalAuthenticationService.login` if the oracle ever matters.
  A password reset is likewise never emailed for a service account. The refresh guard means a person adopted as a service account by bootstrap loses their
  session on the next token rotation. The key itself keeps working — it is the only credential a
  service account has.

See `docs/13-mcp.md` for the end-user guide.

### Slack request verification (AF-362)

Inbound Slack callbacks (`/api/v1/integrations/slack/actions`, `/api/v1/integrations/slack/commands`) are JWT-exempt and authenticated by the Slack **signing secret** instead. `SlackRequestVerifier`:

- Reads the **raw** request body (the controller binds `@RequestBody String`; nothing accesses request parameters first, so the form stream stays intact for an exact-bytes HMAC).
- Looks up the org's `slack_app_config` by the payload's `api_app_id`, decrypts its signing secret, and recomputes `HMAC-SHA256` over the base string `v0:{X-Slack-Request-Timestamp}:{body}`. The result (`v0=<hex>`) is compared against `X-Slack-Signature` in **constant time** (`MessageDigest.isEqual`).
- **Rejects (401):** missing `X-Slack-Signature` / `X-Slack-Request-Timestamp`; a timestamp outside the ±`accessflow.notifications.slack.signature-tolerance` window (default 5 min); and an HMAC mismatch.
- **Replay protection:** every verified signature is recorded in Redis (`slack:sig:<sig>`, `SETNX` with TTL = the tolerance window) by `SlackReplayGuard`; a second sighting within the window is rejected as a replay.

Secrets at rest: `slack_app_config.bot_token_encrypted` and `signing_secret_encrypted` are AES-256-GCM ciphertext via `CredentialEncryptionService`, `@JsonIgnore` on the entity, and never returned by the admin API (only `has_bot_token` / `has_signing_secret` booleans). Approve/Reject clicks run through the same `ReviewService` path as REST, so the self-approval block and RBAC/stage checks apply identically — a Slack user can never approve their own query.

---

## Authorization — Roles & the permission catalog (AF-522)

Functional authorization is **permission-based**. A fixed, code-defined catalog of functional
permissions (`core.api.Permission`, 46 values grouped for display — see
`GET /api/v1/admin/permissions`) is composed into **roles**:

- The **5 system roles** (`ADMIN`, `REVIEWER`, `ANALYST`, `READONLY`, `AUDITOR`) are immutable
  **global** rows in the `roles` table (`organization_id IS NULL`, `is_system = true`), seeded by
  `V114` with permission sets that reproduce the matrix below exactly. Their authoritative
  definition is `core.api.SystemRolePermissions` (the DB seeds mirror it; runtime resolution for
  system roles always answers from the code map).
- **Custom roles** are org-scoped rows an admin composes from the catalog at `/admin/roles`
  (`ROLE_MANAGE` permission). Admins cannot invent permissions — only combine them. A custom role's
  name must not collide (case-insensitively) with a system name or another custom role in the org.
  Deleting a role still assigned to users is rejected (`409 ROLE_IN_USE`); editing/deleting a
  system role is rejected (`409 ROLE_SYSTEM_IMMUTABLE`).

**Reading the role list.** `GET /admin/roles` accepts `ROLE_MANAGE`, `USER_MANAGE` **or**
`SERVICE_ACCOUNT_MANAGE`. The list gives a `USER_MANAGE` or `SERVICE_ACCOUNT_MANAGE` holder nothing new to
assign: it holds the system roles and the organization's own custom roles, which are exactly the roles
those permissions may already give to a user or a service account. It does show that holder each role's
description and permissions, so they can see what they are about to assign; the service-account form
warns from them when a role can approve requests. System roles are shared by all organizations, so
`assigned_user_count` covers the caller's organization only.

Screens that only name a role (an approver rule, a routing condition, the scope of a data policy) read
`GET /admin/roles/options` instead. It returns id, name and the system flag, never a description,
permissions or a user count, and accepts the permission that guards each of those screens:
`REVIEW_PLAN_MANAGE`, `ROUTING_POLICY_MANAGE`, `MASKING_POLICY_MANAGE`, `ROW_SECURITY_MANAGE`,
`ROW_LIMIT_POLICY_MANAGE`, `EXPORT_POLICY_MANAGE`, `DATA_BUDGET_MANAGE` and `API_CONNECTOR_MANAGE`. A new
screen of that kind adds its permission there, not to `GET /admin/roles`.

Everything else on `/admin/roles`, a single role and every write included, and `/admin/permissions` need
`ROLE_MANAGE`.

**Reading users and groups for a select.** `GET /admin/users` needs `USER_MANAGE` and `GET /admin/groups`
needs `GROUP_MANAGE`, and so does every write on them. Screens that only pick a user or a group read
`GET /admin/users/options` and `GET /admin/groups/options` instead. Both cover the caller's organization
only.

- **What they return.** A user option is id, email, display name and principal type, for active users only;
  never a role, sign-in method, last sign-in or attributes. Email is included because a display name is
  optional and not unique, and picking the wrong person would give them access or show them unmasked data. It
  is not a new disclosure: `GET /me/review-delegations/candidates` already names colleagues by email to
  every signed-in user, though it leaves out service accounts, which this read includes. A group option is id
  and name; never a description, members or a member count. Some holders could not see group names before;
  that is accepted, because a group cannot be picked without its name.
- **Who may read both.** `DATASOURCE_PERMISSION_MANAGE`, `MASKING_POLICY_MANAGE`, `ROW_SECURITY_MANAGE`,
  `ROW_LIMIT_POLICY_MANAGE`, `EXPORT_POLICY_MANAGE`, `DATA_BUDGET_MANAGE`, `API_CONNECTOR_MANAGE` and
  `DEPLOYMENT_PIPELINE_MANAGE`.
- **Who may read one.** Users: also `GROUP_MANAGE` (to add a member) and `SERVICE_ACCOUNT_MANAGE` (to name an
  owner or a principal). Groups: also `ROUTING_POLICY_MANAGE`.

Each of these permissions guards a write that takes a user or group id. A new screen with such a write adds
its permission there, not to the full list.

**Enforcement.** Each permission maps to the Spring Security authority `PERM_<name>`; endpoints are
gated `@PreAuthorize("hasAuthority('PERM_…')")` and service-layer checks test the caller's resolved
permission set. The **access token** carries the role's resolved `permissions` claim (plus
`role_id`/`role_name`), minted at login/refresh — a role edit propagates within the 15-minute
access-token TTL. API-key callers get **per-request** resolution (the key filter already loads the
live profile). Tokens minted before AF-522 (no permissions claim) fall back to deriving the set
from their system-role claim. A principal on a system role also keeps the legacy `ROLE_<name>`
authority during the transition.

**Authenticated-only endpoints.** A handful of install-level reads carry
`@PreAuthorize("isAuthenticated()")` and no permission at all, because the answer is the same for
every user and contains no organization data. The one added by #836 is
`GET /api/v1/system/update-status` (is a newer stable release out, and where is its changelog
entry) — any signed-in user, any role, sees it; it is what the sidebar version chip renders. The
JWT filter chain still rejects anonymous callers (`401`).

**Role-name matching.** Users carry `role_id` → `roles`; the legacy `users.role` enum column stays
populated for system-role users (and NULL for custom-role users) for backward compatibility.
Everything that targets roles *by name* — masking `reveal_to_roles`, row-security
`applies_to_roles` (and its `user.role` predicate variable), routing-policy `requester_role`
conditions, and review-plan approver rules — matches the user's effective role **name**
case-insensitively, so custom roles participate in those policies exactly like system roles.
Admin-side validation resolves the names against the org's role catalog.

**Invariants unchanged:** the self-approval bans (query/access/attestation/group review) are
identity-based and hold regardless of permissions; the `platform_admin` flag stays orthogonal;
per-datasource permissions (can_read/can_write/can_ddl/can_break_glass, allow-lists, masking, row
security, JIT) are a separate system untouched by the catalog.

**v1 limitations:** SSO JIT-provisioning `default_role` (SAML/OAuth2) still selects a *system*
role; admin notification fan-outs (anomaly alerts, break-glass alerts) and setup detection still
target the system `ADMIN` role — custom-role users with admin-like permissions do not receive
them.

### Reviewer delegation (#622)

A reviewer may name a delegate to cover their review duty for a window. Three properties are
enforced in the service layer, not the UI:

1. **A delegation never grants a permission.** The delegate still needs `QUERY_REVIEW` /
   `API_REQUEST_REVIEW` in their own right — the permission check runs before delegation is ever
   resolved. Delegation widens *which requests* an already-permitted reviewer may act on.
2. **The self-approval ban covers both identities.** A delegate can never decide their own request,
   and can never use a delegation from A to decide a request **A** submitted — or had submitted
   *for* them by an agent (#874). Such a request does not appear in their queue and returns 403 if
   decided directly.
3. **No transitivity.** Resolution is exactly one hop: A→B→C confers nothing on C. Enforced by
   construction (the lookup never traverses) rather than by validation on write, which creating the
   two delegations in the other order would defeat.
4. **Never to an agent.** A delegation cannot *target* a service account (#874,
   `422 ILLEGAL_REVIEW_DELEGATION`; agents are omitted from the candidate picker): review authority
   is not handed to non-human identities. The opposite direction — a human letting an agent act
   *for* them with no authority at all — is `service_account_delegated_principals`.

Both parties' `is_active` flags are re-checked on every resolution, so deactivating either one — by
an admin or by SCIM deprovisioning — stops the delegation conferring eligibility immediately,
without waiting for a cleanup job. Every decision taken under a delegation records both identities
plus the delegation id, and `GET /admin/review-delegations` (`QUERY_ADMIN`) is the oversight surface
that lets an auditor interpret an `on_behalf_of` entry.

**Governance change in this release:** API-request review previously had *no* approver check — any
holder of `API_REQUEST_REVIEW` could decide any pending request in the organization. It now honours
the connector review plan's approver rules. This is opt-in by configuration: a connector with no
review plan, or a plan with no approver rules, behaves exactly as before. Only a connector whose plan
an admin actually configured with approvers now restricts who may decide its requests.

---

### System-role matrix

The matrix below defines the **system roles'** permission sets (the pre-AF-522 behaviour,
preserved exactly). Capability ↔ permission mapping examples: submit SELECT/DML/DDL →
`QUERY_SUBMIT_SELECT`/`QUERY_SUBMIT_DML`/`QUERY_SUBMIT_DDL`; approve/reject queries →
`QUERY_REVIEW`; view all history → `QUERY_VIEW_ALL`; the ADMIN-only oversight surfaces
(list/export any user's queries, view any results, execute/replay any approved query, submit
without a per-datasource grant) → `QUERY_ADMIN`; "always an eligible approver" → `REVIEW_OVERRIDE`.
`REVIEW_OVERRIDE` is also what it takes to decide a query on a datasource with no review plan
(#1517): the caller needs it **and** `QUERY_REVIEW`. There are no approver rules to match, so a
`QUERY_REVIEW` holder without the override cannot act on it, and a delegation never lends the
override. The self-approval ban still
applies first.

| Capability | READONLY | ANALYST | REVIEWER | ADMIN | AUDITOR |
|-----------|----------|---------|----------|-------|---------|
| Delegate own review duty (#622) | ✓ | ✓ | ✓ | ✓ | ✓ |
| Submit SELECT queries | ✓ | ✓ | ✓ | ✓ | — |
| Submit DML queries (INSERT/UPDATE/DELETE) | — | ✓ | ✓ | ✓ | — |
| Submit DDL queries | — | — | — | ✓ | — |
| View own query history | ✓ | ✓ | ✓ | ✓ | — |
| View all query history | — | — | ✓ | ✓ | — |
| Approve / reject queries | — | — | ✓ | ✓ | — |
| Approve own submitted queries | — | — | — | — | — |
| View approval likelihood on a query (AF-645) | — | — | ✓ | ✓ | — |
| View approval likelihood on own submitted query | — | — | — | — | — |
| Request time-bound datasource access (AF-378) | ✓ | ✓ | ✓ | ✓ | — |
| Review / approve / reject access requests | — | — | ✓ | ✓ | — |
| Approve own access request | — | — | — | — | — |
| Early-revoke an active grant | — | — | — | ✓ | — |
| View / export the over-provisioned access report (`ACCESS_USAGE_REPORT_VIEW`, #625) | — | — | — | ✓ | ✓ |
| Trace a hypothetical request through the live evaluators (`DATASOURCE_PERMISSION_MANAGE`, AF-859) | — | — | — | ✓ | — |
| Read who can reach a table (`DATASOURCE_PERMISSION_MANAGE` or `ACCESS_USAGE_REPORT_VIEW`, AF-859) | — | — | — | ✓ | ✓ |
| Read the privileged-access report — who can reach data with no permission row (`DATASOURCE_PERMISSION_MANAGE` or `ACCESS_USAGE_REPORT_VIEW`, #968) | — | — | — | ✓ | ✓ |
| View AI analysis results | ✓ | ✓ | ✓ | ✓ | — |
| Re-run AI analysis on a failed query (`POST /queries/{id}/reanalyze`) | — | — | ✓ | ✓ | — |
| Create / edit datasources | — | — | — | ✓ | — |
| Manage user permissions | — | — | — | ✓ | — |
| Create / edit review plans | — | — | — | ✓ | — |
| View audit log | — | — | — | ✓ | — |
| Manage external audit sinks (`AUDIT_SINK_MANAGE`, #628) | — | — | — | ✓ | — |
| Manage deployment pipelines (`DEPLOYMENT_PIPELINE_MANAGE`, #684) | — | — | — | ✓ | — |
| Review deployment requests (`DEPLOYMENT_REVIEW`, #684) | — | — | ✓ | ✓ | — |
| Manage SQL review rulesets and custom rules + read the rule catalog (`SQL_REVIEW_MANAGE`, #861/#863/#1010) | — | — | — | ✓ | — |
| Manage service accounts (`SERVICE_ACCOUNT_MANAGE`, #868) | — | — | — | ✓ | — |
| Manage network zones and see the TCP peer on `/network-zone/me` (`NETWORK_ZONE_MANAGE`, #1423) | — | — | — | ✓ | — |
| Configure a datasource's data change ledger (`RETENTION_POLICY_MANAGE`, #1656) and purge recorded values early (#1680) | — | — | — | ✓ | — |
| Manage schema change sets, promotions and drift findings (`SCHEMA_CHANGE_MANAGE`, seeded by #878; gates `/schema-change-sets`, `/schema-change-promotions` and `/schema-drift` — #879–#881) | — | — | — | ✓ | — |
| Lint SQL against a visible datasource's ruleset (`POST /sql-review/evaluate`, #863) | ✓ | ✓ | ✓ | ✓ | — |
| Manage notification channels | — | — | — | ✓ | — |
| Configure AI provider | — | — | — | ✓ | — |
| Manage users (invite/create/deactivate) (`USER_MANAGE`) | — | — | — | ✓ | — |
| List roles to assign (`ROLE_MANAGE`, `USER_MANAGE` or `SERVICE_ACCOUNT_MANAGE`) | — | — | — | ✓ | — |
| List role names for a settings screen (`GET /admin/roles/options`; the permission of that screen) | — | — | — | ✓ | — |
| List users or groups for a settings screen's select (`GET /admin/users/options`, `GET /admin/groups/options`; the permission of that screen) | — | — | — | ✓ | — |
| Invite users into user groups (`USER_MANAGE` and `GROUP_MANAGE`, #1491) | — | — | — | ✓ | — |
| Configure SAML | — | — | — | ✓ | — |
| Configure OAuth providers | — | — | — | ✓ | — |
| View compliance reports (`/admin/compliance/*`, AF-459) | — | — | — | ✓ | ✓ |
| Export signed compliance reports (PDF/CSV) | — | — | — | ✓ | ✓ |
| Manage recertification campaigns (create/open/cancel, AF-384) | — | — | — | ✓ | — |
| Certify / revoke attestation items | — | — | ✓ | ✓ | — |
| Attest own access grant | — | — | — | — | — |
| Export attestation evidence CSV | — | — | — | ✓ | ✓ |

**Key rule:** A user can never approve their own query request, regardless of role — and since
#874 "their own" includes a request an agent or CI job submitted **on their behalf**
(`on_behalf_of_user_id`). The same widening applies to API requests, deployment requests, rollback
reviews and request groups: the named human is a submitter identity for the ban, is excluded from
the review queue, and cannot be reached through a reviewer delegation either. Without it, "Alice
tells her agent to submit, then Alice approves" passes the `reviewerId != submittedBy` check with
two different UUIDs.

**Invitations (#1491):** adding a person to a user group grants everything the group grants, so an
invitation that names groups needs `GROUP_MANAGE` like any other membership change; a custom role with
only `USER_MANAGE` gets `403 INVITATION_GROUPS_FORBIDDEN` and can still invite without groups. For
that role a bulk invite (#1492) is refused as a whole when its batch list or any row names a group. The
answer `409 INVITATION_EMAIL_ALREADY_MEMBER` is given only for the caller's own organization: an email
used in another one gets the same answer as an unknown address, so the endpoint never reveals it.
That person cannot accept, because an email belongs to one account in the whole deployment.

**Approval likelihood (AF-645):** the advisory approval-outcome prediction is served only to callers
holding `QUERY_REVIEW` who are not the query's submitter — a reviewer reading their own request is
excluded too. `QueryReadController` omits the `approval_prediction` block from the response for
everyone else rather than relying on the client to hide it, and `RealtimeEventDispatcher` keeps the
submitter out of the `query.prediction_complete` fan-out for the same reason. The rule exists so
nobody can read the likely verdict on their own open request and cancel-and-resubmit against it.

**Access recertification (AF-384):** an `ADMIN` creates, opens, cancels, and exports evidence for
attestation campaigns; a `REVIEWER` or `ADMIN` certifies/revokes the individual items they are
eligible for (eligibility derives from the datasource's reviewers, falling back to org admins). A
reviewer can **never attest their own grant** — the self-review block is enforced in
`DefaultAttestationReviewService` at the service layer (403 `ATTESTATION_REVIEWER_NOT_ELIGIBLE`),
exactly as the query-review and access-request self-approval blocks are. A `REVOKE` decision (or the
end-of-campaign `REVOKE` default) hard-deletes the materialised `datasource_user_permissions` row via
the existing permission-revoke service. Evidence CSV export is additionally available to `AUDITOR`.

**AUDITOR (AF-459)** is a dedicated **read-only compliance role**. It is granted *only* the
compliance-reporting endpoints (`/api/v1/admin/compliance/*`, gated `hasAnyRole('AUDITOR','ADMIN')`)
and the auditor dashboard (`/admin/auditor`); it has no datasource permissions, so it cannot submit
queries, and it cannot reach any other admin surface. Its frontend home redirect is `/admin/auditor`
(not `/editor`) — since AF-522 the redirect is permission-driven (a user holding
`COMPLIANCE_REPORT_VIEW` but not `QUERY_SUBMIT_SELECT` lands on the auditor dashboard). The role's
permission set is `{COMPLIANCE_REPORT_VIEW, ATTESTATION_EVIDENCE_EXPORT, ACCESS_USAGE_REPORT_VIEW,
BREAK_GLASS_VIEW, ANOMALY_VIEW}`.

**Over-provisioned access (#625):** `ACCESS_USAGE_REPORT_VIEW` gates both
`/api/v1/admin/over-provisioned-access` and its CSV export
(`@PreAuthorize("hasAuthority('PERM_ACCESS_USAGE_REPORT_VIEW')")`). It is held by `ADMIN` (which holds
the whole catalog) and `AUDITOR`, seeded by `V134` — the `role_permissions.permission` column is
`VARCHAR` against a code-defined catalog, so a new value needs no DDL. The report exposes *who holds
which standing grant and when they last used it*, which is activity data about other users; that is
why it is an admin/auditor surface and not something a grant holder can read about themselves or
anyone else. The recommendation it carries is **advisory only** — no authorization decision anywhere
reads it, and nothing is revoked on its strength.

**Privileged access (#968):** the org-wide complement of that report — the identities that can reach
data *without* any standing grant to report on. `GET /api/v1/admin/privileged-access` lists every
active user whose effective role carries `QUERY_ADMIN` (the submission service skips the per-datasource
gate for them outright, so no permission screen ever shows them) and every holder of an unexpired
`can_break_glass` grant, direct or inherited through a group, one row per identity with the role that
carries the bypass, the datasources and expiry of each break-glass grant, and the user's submission
history read from `query_requests`. Gated exactly as the effective-access explainer is
(`hasAnyAuthority('PERM_DATASOURCE_PERMISSION_MANAGE','PERM_ACCESS_USAGE_REPORT_VIEW')`) — no new
`Permission` value — and audited on **every** read as `PRIVILEGED_ACCESS_REPORT_VIEWED` against the
organization, with the row count and the filters applied but never an email or a role name. A custom
role carrying `QUERY_ADMIN` resolves identically to the system `ADMIN` role, because the same
`RolePermissionHolderLookupService` that the explainer uses inverts the catalog. **Advisory only:**
nothing revokes on its strength; a bypass ends through a role change, an attestation campaign, or an
explicit permission edit.

**Per-table row limits (#934):** `ROW_LIMIT_POLICY_MANAGE` gates the per-datasource row-limit-policy
CRUD (`/api/v1/datasources/{id}/row-limit-policies`,
`@PreAuthorize("hasAuthority('PERM_ROW_LIMIT_POLICY_MANAGE')")`). It sits in the `DATA_POLICIES`
group and is held by `ADMIN` (seeded by `V185`).

**Per-user data budgets (#942):** `DATA_BUDGET_MANAGE` gates the per-datasource data-budget CRUD
(`/api/v1/datasources/{id}/data-budgets`, `@PreAuthorize("hasAuthority('PERM_DATA_BUDGET_MANAGE')")`)
and receives the `DATA_BUDGET_EXHAUSTED` notification. It sits in the `DATA_POLICIES` group and is
held by `ADMIN` (seeded by `V194`). Two read endpoints are not admin surfaces: a user's own standing
(`GET /datasources/{id}/data-budgets/me`) needs only authentication and resolves the datasource the
way the rest of the API does, so an invisible datasource is 404, never an empty 200; another user's
usage (`GET /admin/users/{id}/data-budget-usage`) needs `DATA_BUDGET_MANAGE` **or** `USER_MANAGE`
and is org-scoped (a foreign user is 404).

**Result-export governance (#626):** `EXPORT_POLICY_MANAGE` gates the per-datasource export-policy
CRUD (`/api/v1/datasources/{id}/export-policies`,
`@PreAuthorize("hasAuthority('PERM_EXPORT_POLICY_MANAGE')")`); it sits in the `DATA_POLICIES` group
beside masking / row security and is held by `ADMIN` (seeded by `V146`, same `VARCHAR`-catalog
convention as `V134`). The **export endpoints themselves are not admin surfaces**:
`GET /queries/{id}/results/export` and `/export-decision` carry the results endpoint's own
authorization — `QUERY_ADMIN` or the query's submitter, anyone else receiving an indistinguishable
404. Policy enforcement has **no implicit ADMIN bypass**: a policy whose `applies_to_*` lists are
empty denies, caps, or watermarks admins exactly as it does everyone else. Every export writes a
`RESULT_EXPORTED` audit row (fail-hard on the download path — no audit row, no bytes), and the
watermark is baked into the signed bytes, so removing it invalidates the RS256 signature. A CSV
export is not always an exact copy of the stored cells: text a spreadsheet could read as a formula
is delivered with a single quote in front — see
[CSV exports opened in a spreadsheet](#csv-exports-opened-in-a-spreadsheet).

The results grid can copy to the clipboard (#1500). Copying a whole row or column is offered only when
the export decision allows an export without a watermark or a row cap, and only for the rows of the page on
screen; a single cell can always be copied. Unlike a CSV export, copied text is not guarded against being
read as a formula by a spreadsheet: it is exactly what the table shows. This keeps the grid consistent with the export policy, but it is
**not a DLP control and not an audited egress**: the values are already in the browser, text can still be
selected by hand, and no audit row is written.

**SIEM & WORM audit streaming (#628):** `AUDIT_SINK_MANAGE` gates the external-audit-sink CRUD and
test endpoints (`/api/v1/admin/audit-sinks`,
`@PreAuthorize("hasAuthority('PERM_AUDIT_SINK_MANAGE')")`); it sits in the `COMPLIANCE` group and is
held by `ADMIN` (seeded by `V148`, same `VARCHAR`-catalog convention as `V134`/`V146`). Sink secrets
(Splunk HEC token, HTTPS-batch HMAC secret, S3 secret access key) are AES-256-GCM encrypted at rest
and masked as `********` on read — the notification-channel contract — and never appear in the
`AUDIT_SINK_*` audit rows. Streaming is read-only over the append-only `audit_log` and strictly
downstream of the synchronous write path: a compromised or dead sink can never block, mutate, or
truncate the in-database chain, and every exported event carries its `previous_hash`/`current_hash`
so an exported window is independently chain-verifiable (the S3 WORM segments are additionally
RS256-signed with the same key as compliance exports).

**Deployment governance (#684, epic #682):** two permissions in the new `DEPLOYMENT_GOVERNANCE`
group, seeded by `V151` (same `VARCHAR`-catalog convention as `V134`/`V146`/`V148`) —
`DEPLOYMENT_PIPELINE_MANAGE` (held by `ADMIN`) and `DEPLOYMENT_REVIEW` (held by `ADMIN` and
`REVIEWER`). What each one gates, and why triggering a deployment deliberately has no functional
permission at all, is in
[Deployment governance security](#deployment-governance-security-epic-af-682) below.

**Service accounts (#868, epic #867):** `SERVICE_ACCOUNT_MANAGE` sits in the `USERS` group beside
`USER_MANAGE` / `GROUP_MANAGE` / `ROLE_MANAGE` and is held by `ADMIN` only (seeded by `V174`, same
`VARCHAR`-catalog convention as `V134`/`V146`/`V148`/`V151`/`V171`). Since #871 it gates the whole
`/admin/service-accounts` surface — create / update / deactivate and issuing, rotating and revoking
API keys **on behalf of** an account — every mutation audited as `SERVICE_ACCOUNT_*` against
resource `service_account`. Three rules there are security-relevant: (1) a UI-created account
defaults to `READONLY`, not the bootstrap reconciler's `ADMIN`; (2) rotation never revokes — it
issues the replacement and *expires* the old key after a grace window (`ACCESSFLOW_SERVICEACCOUNTS_ROTATION_GRACE`,
default 24 h, or a per-request `grace_period`), so a leaked key is handled by **revoke**, not rotate;
(3) the one key bootstrap declares (`api_keys.bootstrap_declared`) can be neither revoked nor
rotated, on the admin surface *or* through the account's own `/me/api-keys` — `importOrUpdate`
clears `revoked_at` on every changed reconcile, so a revoke would only appear to work until the
next restart; the 409 names the real remediation (rotate the secret at the bootstrap source, then
restart). The generic users API cannot reach around that boundary: `PUT` and `DELETE
/admin/users/{id}` (`USER_MANAGE`) refuse a `SERVICE_ACCOUNT` target with `409
USER_IS_SERVICE_ACCOUNT` (#1130, `service_account_path` names the right resource), so a service
account's role, active flag and display name change only behind `SERVICE_ACCOUNT_MANAGE` and the
bootstrap-managed guard. Its row-security `attributes` are written only through the same
`PUT /admin/service-accounts/{id}` (the `attributes` field, #1130) — UI-owned, so editable on a
`BOOTSTRAP` account, and bounded exactly like the users API. The users page (#875) lists service
accounts with a *Service account* badge and a principal-type filter (default: everyone) and routes
their row action to `/admin/service-accounts/{id}` instead of the user edit modal and offers no *Deactivate* on them; `GET /admin/users` exposes
`principal_type` and accepts `?principal_type=` for exactly this. Since #869 the discriminator itself is enforced on the sign-in
surface — password, refresh, SAML and OAuth2 all reject a `SERVICE_ACCOUNT` (see "API key
authentication" above) — while by API key a service account still authenticates and is authorized
exactly as the role on its **own** `users` row dictates — `owner_user_id` (the human it acts for)
confers nothing. The discriminator is set only through `UserAdminService.setPrincipalType`,
called from the `serviceaccounts` module in the same transaction as the detail row — no other code
path can type a user (`PrincipalTypeChokepointTest`, an ArchUnit rule, fails the build on any other
caller), and `security` never depends on `serviceaccounts` (it reads `principalType`
off `core.api.UserView`).

**Deterministic SQL review (#861, epic #860 — full chapter: [docs/19-sql-review.md](19-sql-review.md)):** `SQL_REVIEW_MANAGE` sits in the `WORKFLOW_ADMIN`
group beside `ROUTING_POLICY_MANAGE` and is held by `ADMIN` only (seeded by `V171`, same
`VARCHAR`-catalog convention as `V134`/`V146`/`V148`/`V151`). Since #863 it gates the ruleset CRUD
(`/admin/sql-review-rulesets`, every mutation audited as `SQL_REVIEW_RULESET_*`) and the localized
rule catalog (`GET /sql-review/rules`). Since #1010 it also gates organization-defined custom rules
(`/admin/sql-review-rules`): every create / update / delete is audited from the controller as
`SQL_REVIEW_RULE_CREATED` / `SQL_REVIEW_RULE_UPDATED` / `SQL_REVIEW_RULE_DELETED` (resource
`sql_review_rule`; create and update carry metadata `rule_id`, `name`, `category`,
`default_severity`, `enabled`, a delete row carries the resource id only), while the
draft run `POST /admin/sql-review-rules/test` persists, audits and publishes nothing. A custom rule is
scoped to its organization — another organization's rule is a 404 and never enters its catalog. Its
`sql_matches` regex runs under a step budget and is skipped for a statement that exhausts it, which
**fails open** like a throwing built-in: treat a regex rule as a lint, not a security boundary (see
[docs/19-sql-review.md → Custom rules](19-sql-review.md#custom-rules-1009-epic-1008)). The read-only evaluation endpoint
(`POST /sql-review/evaluate`) is deliberately **not** behind it: any signed-in user may lint SQL
against a datasource they can see, authorized exactly as `POST /queries/analyze` and
`POST /queries/dry-run` — a direct or group permission row, or `QUERY_ADMIN` — and a datasource the
caller cannot see is a **404**, never a 403, so the endpoint cannot be used to learn which ruleset
(or which protected-table globs) a hidden datasource carries. It persists nothing and writes no audit
row. A datasource's `environment` attribute is written under the existing `DATASOURCE_MANAGE`
permission — it is datasource configuration, not policy.

Since #864 a `BLOCK` finding is **enforced**, and the enforcement is a strengthening only: at the
`PENDING_AI` decision point it suppresses every path that would have approved the query without a
person — routing `AUTO_APPROVE`, the grant-covered fast path (#582) and the review plan's
`requires_human_approval=false` / `auto_approve_reads` — and the query lands in `PENDING_REVIEW`.
It never rejects (a routing `AUTO_REJECT` still rejects), never bypasses a reviewer, and never
loosens anything. Findings are evaluated and persisted synchronously at submission, so they bind
even when AI analysis is skipped or fails, and the same guard is applied to every query member of
a request group. Every suppression is system-attributed in the audit log as `SQL_REVIEW_BLOCKED`
(null actor, `trigger=sql_review`, the rule ids and the paths it closed).

**Break-glass is the documented exemption**: an emergency execution records its findings on the mandatory
`break_glass_events` retro-review but is not gated by them — emergency access stays an emergency
path, and the compensating controls (admin fan-out, `QUERY_BREAK_GLASS_EXECUTED`, the
admin-only acknowledgement) are unchanged. Findings are stored as `rule_id` + `args` and rendered
per reader, so no English text is ever persisted; the reviewer-facing fields (`sql_review_findings`
on the query detail, break-glass log and request-group detail; `sql_review_blocking_count` on the
review queue) are subject to the same read authorization as the objects they hang off.

**Schema change governance (#878, epic #870):** `SCHEMA_CHANGE_MANAGE` sits in the
`WORKFLOW_ADMIN` group beside `ROUTING_POLICY_MANAGE` and `SQL_REVIEW_MANAGE` and is held by
`ADMIN` only (seeded by `V179`, the same `VARCHAR`-catalog convention as `V171`/`V174`). It gates
change-set authoring (#879), promotion (#880) and the drift worklist, scan-now and configuration
(#881). It is deliberately a functional permission, not a bypass — see
[Schema change promotion security](#schema-change-promotion-security-880) below.

**Schema drift exposes schema across the ladder (#881).** Drift introspects through
`DatasourceAdminService.introspectSchemaForSystem`, which is organization-scoped but **not**
per-datasource permission-gated, and records schema, table and column names in its findings. A
holder of `SCHEMA_CHANGE_MANAGE` can therefore trigger a scan of — and read the structure of — any
datasource bound to an environment of their organization's pipelines, including one they hold no
query grant on. Promotion is the only schemachange path with a per-datasource check (`can_ddl`, no
admin exemption). This is intended — the permission governs schema across the whole ladder — but it
makes `SCHEMA_CHANGE_MANAGE` a schema-disclosure grant as well as a workflow one, which matters when
adding it to a custom role. Drift never writes to the databases it reads.

### Platform admin (super-admin) — `PLATFORM_ADMIN` authority (AF-456)

`users.platform_admin` is an **orthogonal boolean flag, not a fifth role** — the four roles above are
unchanged. A platform admin keeps their home-org `role` (e.g. `ADMIN`) **and** is additionally granted
the extra Spring Security authority `PLATFORM_ADMIN`. The JWT carries a `platform_admin` claim and the
login / `GET /me` user object exposes a `platform_admin` boolean.

- **What it unlocks.** Only the cross-org tenant-management plane at `/api/v1/platform/organizations`
  (`@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")` — see [04-api-spec.md → Platform Organizations](04-api-spec.md#platform-organizations))
  and the read-only scheduled-job monitor at `/api/v1/platform/jobs` (#923 — see
  [04-api-spec.md → Platform Jobs](04-api-spec.md#platform-jobs-923)), which is process-wide rather
  than per-tenant and so has no `Permission` catalog value.
  It grants **no** extra capability inside any single org — the role matrix above still governs every
  tenant-scoped action.
- **How it's granted.** The bootstrap admin and the first-run setup-wizard admin are provisioned as
  platform admins; a pre-existing bootstrap admin is promoted on an upgrade re-run. Otherwise the flag
  is set explicitly on the `users` row.
- **Why a flag, not a role.** It is genuinely orthogonal — a platform admin is still a normal member of
  their home org with whatever role that org assigns. Modelling it as a role would have forced an
  artificial choice between "org admin" and "platform admin".

**Sorting lists** (`sort`; [rules](04-api-spec.md#general)). The order of the rows can reveal a column
that the response leaves out: a caller who can add rows of their own can narrow down the hidden value
by where those rows land. Lists whose rows hold or join such a column — query SQL, password and token
hashes, encrypted credentials — therefore sort only by a fixed set of properties, checked in the
service, and ignore every other one.

**CSV export of query history** (`GET /queries/export.csv`) reuses the same org-scoping and
submitter rules as `GET /queries`: non-admin callers receive only their own queries; admins may
override `submitted_by` to scope to a specific user. No additional role is required, and the
endpoint never returns SQL text — only the metadata fields already visible on the list page.

**Searching query history** (`GET /queries?q=`, #1477;
[rules](04-api-spec.md#get-queries--query-parameters)). The list and the detail have different
readers: `QUERY_ADMIN` lists every query of the organization and everyone else only their own, while
`GET /queries/{id}` answers the submitter and holders of `QUERY_VIEW_ALL`. The search never adds a row
to the list. The SQL-text match therefore applies to a row only
when the caller could open that query, so a search never tells whether SQL the caller cannot read
contains a given text. The match on the start of the id follows the list. The person named by an
`X-AccessFlow-On-Behalf-Of` header gains nothing here. The CSV export has no text search.

---

## Multi-tenant isolation (AF-456)

A deployment hosts one or more `organizations`, each a fully isolated tenant. Isolation is
**defense-in-depth**, with the org boundary derived server-side rather than trusted from the client.

- **Org is always derived from the JWT principal.** Every tenant-scoped endpoint reads
  `organizationId` from the authenticated principal — never from a request body or path. A user
  cannot reference another org's data by guessing an id, because the queries are filtered by the
  principal's org. The **only** endpoints that legitimately take a foreign org id by path are the
  platform-admin management plane at `/api/v1/platform/organizations`, gated by the `PLATFORM_ADMIN`
  authority.
- **An AI configuration is bound and used only within its own org.** Filtering by the
  principal's org covers the object a request addresses, not an id the request carries to
  *another* object. A datasource, an API connector and a deployment pipeline each store an
  `ai_config_id`, and a configuration holds a provider key, an endpoint, a prompt, a knowledge base
  and a tracing target: binding one of another organization would spend that organization's key
  and send it the binder's SQL. So the id is refused when the binding is saved —
  `422 ILLEGAL_AI_CONFIG_BINDING`, the same answer for an unknown id and for another
  organization's — and checked again before a provider is called with it, where a mismatch is a
  failed analysis that sends the request to human review. The other direction is closed too: what
  counts as a use of a configuration — its `in_use_count`, and the datasources named when its
  delete is refused with `409 AI_CONFIG_IN_USE` — is read within the configuration's organization,
  so a binding saved before these checks never shows the owner another organization's datasource
  and never keeps them from deleting the configuration. That delete clears the id on the other
  organization's datasource. No audit row records it; the server's log identifies the datasource
  and its organization, by id, in a `WARN`. See
  [05-backend.md → An AI configuration is used only by its own organization](05-backend.md#an-ai-configuration-is-used-only-by-its-own-organization).
- **A datasource accepts only a review plan of its own org.** A review plan names the
  approvers of a datasource's queries and settles whether a human is asked at all. One of another
  organization would put that organization's administrators in charge of the datasource's review
  policy, with their own users as its named approvers. So a `review_plan_id` on a datasource is
  refused when it is saved unless the plan belongs to the caller's organization —
  `404 REVIEW_PLAN_NOT_FOUND`, the same answer for an unknown id and for another organization's,
  and the one an API connector and a deployment pipeline give for theirs. The check applies when
  a datasource is saved: it does not correct a binding an earlier release stored, which stays in
  effect until an administrator replaces the plan.
- **Disabled-org kill-switch.** `organizations.disabled` blocks a tenant in two places: at
  authentication (login, refresh, SSO exchange — local and SSO) and at request time. The JWT and
  API-key auth filters perform a lightweight per-request org-status lookup and reject any request
  whose org is disabled. There is **no cache**, so disabling a tenant takes effect immediately —
  in-flight sessions stop working on their next request, not at token expiry.
- **Per-org quotas — fail-on-breach (`409 QUOTA_EXCEEDED`).** Three nullable caps on the org row —
  `max_datasources`, `max_users`, `max_queries_per_day` (NULL or 0 = unlimited) — are enforced
  count-based at the service layer: datasource creation checks `max_datasources`; user creation and
  invitation issuance check `max_users` (active-user count); query submission checks
  `max_queries_per_day` (a rolling trailing-24h count over `query_requests` — no counter table, no
  reset job). A breach throws and the API responds `409 Conflict` with `error: "QUOTA_EXCEEDED"` and a
  localized `detail` naming the limit. Quotas bound consumption; they are not an access boundary.
  They count **queries per organization**; the per-user, data-volume counterpart is the
  [data budget](#per-user-data-volume-budgets-942), which bounds how many rows and bytes one person
  reads from one datasource over a rolling window.
- **Multi-org login routing is future work.** Per-org login pages / SSO routing across multiple orgs
  are explicitly out of scope for AF-456. Unauthenticated provider discovery degrades gracefully when
  more than one org exists (it never discloses per-org identity — see
  [`GET /auth/localization-config`](04-api-spec.md#get-authlocalization-config) and the OAuth2/SAML
  discovery endpoints).

All four organization lifecycle mutations are audited against the target org
(`ORGANIZATION_CREATED` / `ORGANIZATION_UPDATED` / `ORGANIZATION_DISABLED` / `ORGANIZATION_ENABLED`).

---

## Datasource-Level Access Control

Beyond platform roles, every action against a customer database is validated against the caller's
**effective permission** — the most-permissive union of their direct `datasource_user_permissions` row
and every unexpired `datasource_group_permissions` grant for a group they belong to (AF-530). Boolean
capabilities are OR-ed, allow-lists (`allowed_schemas`/`allowed_tables`) unioned, and `restricted_columns`
intersected (a column is masked only when **every** contributing grant masks it), each grant's `expires_at`
honoured independently. Two fields are deliberate inversions. `row_limit_override`: the **smallest** non-null value
wins, so a wide group grant can never raise a tight per-user cap, and the proxy clamps it to the datasource
cap and the global ceiling (#933). The deny-lists — `denied_schemas` / `denied_tables` (#939),
`denied_columns` (#935, #1099) and `denied_shapes` (#940) — are **unioned**: a table, column or query shape stays denied when **any** contributing
grant — direct, group or JIT — denies it, so a permissive group grant can never lift a denial from a direct
grant, and a group grant's denial binds every member. The merge is computed once in `DefaultDatasourceUserPermissionLookupService.findFor`,
the single choke-point every enforcement path (proxy, JIT/break-glass gates, masking/row-security scoping,
`requestgroups` checks) reads through, so groups behave here exactly as they already do for
masking-reveal and row-security. Granting a group access lets an admin onboard a whole team without a
row per member; JIT materialisation still manages the per-user row specifically (via `findDirectFor`,
which ignores group grants). The check below runs against that resolved effective permission:

```
User attempts query on datasource
         │
         ▼
Does an effective permission exist for the user (direct grant OR any group grant)?
  NO  → 403 Forbidden
  YES ↓
Does permission allow this query type?
  can_read=false + SELECT query → 403
  can_write=false + DML query   → 403
  can_ddl=false + DDL query     → 403
         ↓
Is access expired?
  expires_at < now → 403
         ↓
Are allowed_schemas / allowed_tables set?
  YES → walk parsed JSqlParser AST (TablesNamesFinder), normalise identifiers (strip quotes, lowercase),
        intersect with allow-list; reject (403, `error.permission.table_not_allowed`) on any miss.
        Unqualified references match `allowed_tables` only when the bare name is listed —
        a schemas-only allow-list does NOT cover them.
        The same check binds every `QUERY` member of a request group, break-glass groups
        included (`DefaultRequestGroupService.validatePermission`).
  Violation → 403
         ↓
Are denied_schemas / denied_tables set? (#939 — checked with or without an allow-list)
  YES → match every referenced table against the deny-lists; a denial ALWAYS beats the allow-list.
        denied_tables: either name a dot-aligned suffix of the other (`salary` denies every
        schema's `salary`; `crm.salary` also denies an unqualified `salary`).
        denied_schemas: any reference carrying the schema as a non-final segment, AND every
        unqualified reference (the gate cannot know where search_path resolves it).
        Reject (403, `error.permission.table_denied`) on any hit.
  Violation → 403
         ↓
Are denied_columns set? (#935, relational engines only)
  YES → resolve every column the parsed statement references (select items, WHERE, JOIN ON/USING,
        GROUP BY, HAVING, ORDER BY, subqueries, UPDATE SET targets, INSERT column lists, RETURNING)
        to its candidate tables; a `*` / `t.*` / column-list-less INSERT on a table a denied entry
        names counts as a reference; an unanalysed parse and an OTHER statement (MERGE, CALL — a
        request-group member) reach every entry; reject (403, `error.permission.column_not_allowed`)
        on any hit.
  Violation → 403
         ↓
Are denied_shapes set? (#940, relational engines only)
  YES → read the statement's shapes from the JSqlParser AST (JOIN, UNION / set operation, SUBQUERY,
        CTE, GROUP_BY, HAVING, AGGREGATE, WINDOW_FUNCTION — anywhere in the statement, unioned
        across a BEGIN…COMMIT batch); reject (403, `error.permission.shape_denied`) on any hit.
        A statement whose shape could not be analysed has every denied shape (fail closed).
  Violation → 403
         ↓
Are restricted_columns set?
  YES → AI analyzer is told which columns are sensitive (informational — never auto-rejects)
        SELECT result rows have those values replaced with "***" before persistence
         ↓
  PROCEED to review plan
```

**Discovery follows the same rules (#936).** `GET /datasources/{id}/schema` and every surface built on
it (editor autocomplete, table preview, AI preview / text-to-SQL context, MCP `get_datasource_schema`)
show a non-admin only the tables their allow-list covers and their deny-lists do not reach (a denied
schema is never listed; #939), without their denied columns, and without
foreign keys that start from or point at a denied column or at a hidden table — through the same
`core.api.AllowedTables` / `DeniedTables` / `DeniedColumns` matchers the gate above uses. Where the view cannot tell
what the gate would allow it fails closed: a bare `allowed_tables` entry shows a table only when no
other schema has one of the same name. Admins and system-actor introspection are unfiltered; the JIT request form keeps its
name-only unfiltered listing, because requesting access to something you cannot yet see is its purpose.

### Automatic query suggestion visibility (#776)

The editor's suggestion rail offers **other analysts' approved SQL**. That makes visibility the
whole security question: showing someone a query against a table they are not allow-listed for would
disclose that the table exists, which is precisely what the allow-list is for. The read service —
not the controller — enforces the following, in this order, and each step answers a different
question:

1. **Can the caller see the datasource at all?** Resolved through `DatasourceAdminService`
   (`getForAdmin` for a `QUERY_ADMIN` caller, `getForUser` otherwise), which answers **404, never
   403**, so the endpoint cannot be used to probe for datasources. Because visibility is itself
   grant-based, a caller with no unexpired grant stops here.
2. **Do they hold an unexpired grant?** If not, an empty rail. In practice step 1 has already
   answered 404 for such a caller; this is the fail-closed guard for the narrow race where a grant
   lapses between the two reads.
3. **Does the grant carry the capability the query type needs?** A read-only analyst is never shown
   a DDL suggestion they could not submit.
4. **Is every referenced table inside their allow-list, and outside their deny-lists?**
   `DatasourcePermissionChecker.blockedTables` (allow-list misses plus #939 denials) must come back empty. This is safe **only** because the aggregation guarantees
   `referenced_tables` is never empty — that method reports "nothing rejected" for an empty set, so
   a row whose tables could not be resolved would clear this check for everyone. The aggregation
   drops such rows rather than storing them; do not relax that guard.

A `QUERY_ADMIN` caller skips steps 2–4, mirroring the submission path: that permission already means
"submit against any datasource without a per-resource grant", so filtering their rail would hide
queries they can run today.

Two further properties are worth stating plainly.

**A suggestion inherits the literals of the query it was mined from.** A mined `WHERE email =
'…'` predicate carries a value someone typed. That is acceptable precisely because of step 4: the
caller is allow-listed for the tables involved and could author the same query themselves, so the
suggestion reveals nothing they could not already reach. It is not acceptable without that filter,
which is why the filter is in the service and not the UI.

**The corpus excludes what went around the approval path.** `EMERGENCY_ACCESS` (break-glass,
AF-385) is excluded because it bypassed review entirely — break-glass SQL is exactly the SQL that
must not be recommended onward. The corpus does *not* require a human decision: a routing policy's
`AUTO_APPROVE`, a `pre_approve_queries` grant, and a plan needing no human approval all reach
`APPROVED` and are all included, because each is the organisation's own configured judgement about
that shape. The line drawn is "went through the approval path", not "a person read it". `RECURRING` occurrences and recurring-series parents are excluded as
machine-generated. Rejected, timed-out, cancelled and still-pending queries never enter, because
only `APPROVED` and `EXECUTED` are read.

Suggestions are **advisory only**: nothing in the path touches routing policies, grant-covered
auto-approval, or any decision. A suggestion that is submitted is analysed, routed and reviewed like
any other query, and carries `submission_reason = HISTORY_SUGGESTION` in the audit trail. Submitter
identities are never returned — the API exposes counts.

### Just-in-time (JIT) time-bound access requests (AF-378, AF-567)

A user can self-request temporary, scoped access — to a datasource or an API connector (AF-567) — instead of an admin pre-granting it. The request flows through the **same reviewer-eligibility + multi-stage approval machinery** as query review, with these security invariants:

- **A requester can never approve their own request.** Enforced in `DefaultAccessReviewService.prepareDecision()` at the service layer (not just the UI) — `requesterId == reviewerId` raises `AccessDeniedException` (403), exactly as the query-review self-approval block does.
- **Eligibility is identical to query review.** The reviewer must be an approver at the request's current stage in the resource's review plan (the datasource's plan, or the connector's `review_plan_id`) *and* — for datasource requests — within the datasource's scoped-reviewer set (`datasource_reviewers`) when one is configured (reviewer scoping is a datasource-only concept). `REVIEWER`/`ADMIN` role is necessary but not sufficient.
- **Grants are time-boxed.** On final-stage approval the system writes a `datasource_user_permissions` or `api_connector_user_permissions` row with `expires_at = now + requested_duration` (bounded by `accessflow.access.min-duration` / `max-duration`). `AccessGrantExpiryJob` revokes it on expiry (`EXPIRED`); an admin may early-revoke (`REVOKED`). Once expired/revoked the permission row is gone, unless another request or an admin holds it (see below), so the standard access checks return 403 — and the connector-side effective-permission resolver already excludes rows past `expires_at` even before deletion.
- **Pre-existing-permission policy.** A JIT grant **never silently deletes a standing (admin-granted, non-expiring) direct permission** — approval fails with `ACCESS_GRANT_ALREADY_EXISTS` (409) in that case. An existing *time-boxed* direct permission — JIT or admin-created with an expiry — is revoked and replaced (extend/widen), and the restrictions on it carry over onto the new grant, so a JIT approval never lifts one: `denied_columns` / `denied_schemas` / `denied_tables` / `denied_shapes` (#939), `restricted_columns`, `row_limit_override` and `bytes_scanned_limit_override` (#941) on a datasource, `restricted_response_fields` on a connector; group grants are never considered or touched. This preserves standing access as the source of truth while letting JIT grants stack predictably.
- **Privilege ceiling on connector requests (AF-567).** A connector access request can only convey `can_read`/`can_write` plus an operation allow-list validated against the connector's catalog — `can_break_glass` and response-field-restriction changes are never self-requestable, and the materialised grant always carries `can_break_glass = false`.
- **The newest approved request owns the access.** When a second request for the same resource is approved while the first is still active, the access follows the second one only. The first request expiring or being revoked early changes its status and leaves the newer permission in place, so **to end the access, revoke the newest request**. Revoking that one removes the permission, and the older request's access does not come back.
- **An admin's connector grant is not part of the request.** When an admin grants a user standing access to an API connector while an access request of theirs is active, or removes or extends the expiry of the permission the request created, that permission stays when the request expires or is revoked. **To end that access, remove the permission on the connector's permissions tab**; the request's `REVOKED` status does not cover it. A permission that ends no later than the request is still removed by an early revoke, whatever else an admin changed on it.
- **`REVOKED` does not by itself mean that the access is gone.** In both cases above the revoke response and the audit row carry `permission_retained: true`, and `permission_outcome` names the reason: `KEPT_FOR_ANOTHER_REQUEST` or `KEPT_AS_ADMIN_GRANT`. **During an incident, check that flag** and then end the access where it is held. It covers the user's direct permission only; access through a user group is separate. Expiry records the same on `ACCESS_GRANT_EXPIRED`.

### Break-glass / emergency access (AF-385)

A distinct submission mode that **skips pre-approval** for genuine emergencies, with compensating controls and these non-negotiable security invariants:

- **Gated by an explicit `can_break_glass` permission, required for everyone — including admins.** Unlike normal submission (where admins bypass the per-datasource permission check), break-glass is enforced for all callers at the service layer (`DefaultBreakGlassService`): a non-null, non-expired `datasource_user_permissions` row with `can_break_glass=true` **and** the capability for the parsed query type **and** the table allow-list **and** the table/schema deny-lists (#939) **and** the denied columns, else `BreakGlassNotPermittedException` (403). Time-boxed via the grant's `expires_at`.
- **All proxy guards still apply.** The query runs through the identical execution path — schema/table allow-list, dynamic masking, row-level security, and row caps are enforced exactly as for a reviewed query. Break-glass bypasses *approval*, never the *data-protection* controls.
- **Justification is mandatory** and captured on the `break_glass_events` row and in the audit metadata.
- **Compensating controls.** Instant fanout to every active org admin (incl. PagerDuty); a prominently distinct `QUERY_BREAK_GLASS_EXECUTED` audit row (not `QUERY_EXECUTED`); and a mandatory retro-review.
- **A submitter can never acknowledge their own break-glass event.** Enforced at the service layer (`SelfAcknowledgeNotAllowedException`, 403), mirroring the query-review and JIT self-approval blocks. The retrospective reconciliation (`BREAK_GLASS_REVIEWED`) must be performed by a different admin.
- **State-machine safety.** The break-glass path is `PENDING_AI → APPROVED → EXECUTED` (no `QuerySubmittedEvent`, `submission_reason=EMERGENCY_ACCESS`); the illegal-transition guard still rejects anything off-path. The executed query lands in its normal terminal state and is never re-opened — the retro-review is tracked alongside it.

### Column-level restrictions

`datasource_user_permissions.restricted_columns` is a `TEXT[]` of fully-qualified `schema.table.column` entries. This is a **defense-in-depth, value-masking** control — not a primary access boundary:

- Restricted columns can still be referenced in SQL (WHERE, JOIN, GROUP BY, etc.). The system does not reject the query; it masks the value in the SELECT response and informs the AI reviewer.
- Masking happens in `JdbcResultRowMapper` before rows are added to the in-memory result and before they are written to `query_request_results.rows`. The raw value never lands in our database. The sentinel is `"***"`; `null` stays `null`.
- On the relational engines a value is masked by the column it is **read from**, not the name it is returned under: `SELECT ssn AS x`, `upper(ssn)`, `row_to_json(u)`, a `UNION` branch, a derived table or `WITH` item that renames the column are all masked, and a result whose shape cannot be decided is masked whole rather than refused. A value computed from a restricted column is always `***`. The rule is in [docs/05-backend.md](05-backend.md) → "Column-level masking". The **engine plugins** hold the same rule on their own tokenizers: a renamed column keeps its policy, a computed value or a whole-row rendering is `***`, and a result the plan cannot line up is masked whole (MongoDB refuses a renaming read instead). On Elasticsearch / OpenSearch the relevance `_score` is hidden when a scoring clause reads a masked field.
- The AI analyzer renders `*RESTRICTED*` markers next to flagged columns in the schema context and is instructed to emit `RESTRICTED_COLUMN_ACCESS` issues (severity `LOW`) — the workflow state machine ignores this category for auto-rejection logic.
- For high-confidentiality data where the value must never be retrievable at all, use `denied_columns` (below), a `denied_tables` entry (#939) or an `allowed_tables` omission for the whole table, or a database-side view that excludes the column.

### Denied columns — block, not mask (#935)

`denied_columns` (`TEXT[]` on both `datasource_user_permissions` and `datasource_group_permissions`)
is the stricter sibling of `restricted_columns`: a query that **references** a denied column is
rejected with 403 before it is persisted, reviewed or executed. It is an access boundary, enforced at
every gate that evaluates a permission — submission (REST and MCP), the per-occurrence recheck of a
recurring series (a newly denied column halts the series), break-glass, dry-run, every `QUERY`
member of a request group (break-glass groups included), the table preview (`/sample-rows` and the
MCP `get_column_samples` tool, which read every column, so a denied column anywhere on the table
refuses the preview), and the access simulator, which reports the refusal as
`workflow.access_simulation.permission.column_denied`. All of them call one matcher,
`core.api.DeniedColumns`, so they cannot disagree.

- **Entries name their table.** Each entry is `table.column` or `schema.table.column`; a bare column
  name is refused at grant time (400). Entries are normalised (quotes stripped, lowercased).
- **References come from the AST.** `SqlStatementInspector` resolves each column through the FROM
  scope of its statement: an alias to its table, a derived table or `WITH` name to nothing (the inner
  query is walked on its own, so its columns are caught at the source). It fails closed in two
  places. An unqualified column in a multi-table query takes **every** table in scope as a candidate,
  so `SELECT id FROM a JOIN b` is refused when either `a.id` or `b.id` is denied; for the same
  reason, a column alias reused in `ORDER BY` can produce a false rejection. An unknown qualifier —
  SQL Server's `inserted` / `deleted`, PostgreSQL's `excluded` — takes itself and every table in
  scope as candidates.
- **Wildcards need no introspection.** `SELECT *`, `t.*`, `RETURNING *` and an `INSERT` without a
  column list are refused when they reach a table a denied entry names. So is every shape that returns
  whole rows without naming a column: `TABLE t`, pipe syntax (`FROM t |> …`), a bare alias or table
  name used as a value (PostgreSQL's `SELECT u`, `row_to_json(u)`, `(u).col`), and an alias that
  renames columns by position (`t AS u(a, b)`). A table name that is also one of its column names
  (`SELECT status FROM status`) is read the same way. So are PostgreSQL's functional notation for the
  built-in row functions (`u.row_to_json`, `u.concat`, `u.max`), a `NATURAL` join at any nesting
  depth (it compares every same-named column), and any `*` other than the direct argument of
  `COUNT` / `COUNT_BIG` (SQL Server's `CHECKSUM(*)` hashes every column). PostgreSQL's prefix `@` (absolute
  value) is read as a column reference, since JSqlParser parses `@salary` as a MySQL variable. JSqlParser misreads a parenthesised
  `(TABLE t)` FROM item as a table named `TABLE`, which would hide `t` from every check, so the
  parser refuses that statement with 422. Expanding `*` against the
  live schema would give the same answer, but the check does not need the schema, so a missing or
  stale schema cannot open a gap. A deny entry for a column that no longer exists still refuses
  `SELECT *` on its table. `COUNT(*)` is not a wildcard. `EXISTS (SELECT * …)` is, and is refused on
  a table with a denied column; write it as `SELECT 1`.
- **Schema matching.** When both the entry and the referenced table carry a schema, they must match.
  When either lacks one, the table name alone decides.
- **Relational engines only.** Column references are resolved only on the JSqlParser path. A grant
  with `denied_columns` on an engine-managed datasource (every plugin engine, warehouses included) is
  refused with 422 `DENIED_COLUMNS_NOT_SUPPORTED`. If a parse did not analyse columns, any non-empty
  deny list refuses the query rather than being skipped. DDL that touches a table with a denied
  column is refused outright, because DDL can expose a column without reading it (`RENAME COLUMN`, a
  generated column, `CREATE VIEW … AS SELECT`). DDL the parser cannot walk is refused whenever the
  deny list is non-empty. `OTHER` statements (`MERGE`, `CALL`, …) are never column-analysed, so
  one is refused whenever the deny list is non-empty. A standalone query never reaches this — no
  capability grants `OTHER` — but a request-group member can: `can_write` admits an `OTHER` member
  (`can_break_glass` in a break-glass group), and without this rule
  `MERGE INTO t USING (SELECT ssn FROM users) …` would read a denied `users.ssn`.
- **Known limits.** The check reads the SQL, not the database catalog. It cannot see a value the
  database computes from a column the SQL never names: a view's or function's own body, SQL inside a
  string argument, or a user-defined or extension function over the row type called in PostgreSQL's
  functional notation (`u.my_fn` for `my_fn(u)`). Every built-in PostgreSQL function that accepts a
  whole row is covered (`u.concat`, `u.max`, `u.hash_record`, `u.to_jsonb`, … — enumerated from
  `pg_proc`), at the cost of refusing a real column with one of those names on a table that has a
  denied column. The table allow-list shares these limits. Where a value must be unreachable even
  through those, expose the table to the grantee only through a database-side view that omits the
  column.
- **DDL for deny-listed users.** Any DDL the parser cannot walk (`CREATE FUNCTION`, some `ALTER`
  forms) is refused for a user whose effective grant denies any column, even on an unrelated table.
- **Precedence with masking.** Deny is evaluated before execution, so a column that is both denied and
  restricted is rejected. A column that is only restricted keeps masking exactly as before.
- **Who it binds.** Like the table allow-list, `QUERY_ADMIN` holders skip the per-datasource gate at
  submission. Break-glass enforces it for everyone. A JIT request cannot ask for denied columns; a
  JIT grant carries only those of the expiring direct row it replaces (#939). Denied columns union
  across grants (#1099), so a grant that denies nothing never lifts another grant's deny, and a group
  grant's deny binds every member. Entries are compared by the column they name, not by spelling:
  `users.ssn` on one grant and `public.users.ssn` on another merge to `users.ssn`, which denies `ssn`
  in every schema's `users` table.

### Table / schema deny-lists (#939)

`denied_schemas` and `denied_tables` (`TEXT[]` on both permission tables) are the subtractive
counterpart of the allow-list: `allowed_schemas=[crm]` + `denied_tables=[crm.salary]` grants all of
`crm` — including tables created after the grant — except `crm.salary`. A denial is evaluated after the
allow-list and **always wins**; it also works with no allow-list at all. All gates share one matcher,
`core.api.DeniedTables`.

- **Fail-closed matching.** The gate reads SQL, not the database's name resolution, so every rule
  errs toward refusing. A `denied_tables` entry matches when either name is a dot-aligned suffix of
  the other: bare `salary` denies `salary` in every schema, and `crm.salary` denies `crm.salary`,
  `db.crm.salary` **and** an unqualified `salary`. A `denied_schemas` entry matches any reference
  carrying it as a non-final segment and **every unqualified reference** — while any schema is
  denied, the grantee must schema-qualify table names. A `schema.*` entry in `denied_tables` denies the
  whole schema. Matching is case-insensitive with identifier quotes stripped and runs segment by segment
  from the right: an empty segment (SQL Server `db..salary`) matches anything, an Oracle `@dblink`
  suffix is ignored, and a reference that is a pattern (`*` / `?`, e.g. an Elasticsearch index pattern
  `sal*`) is denied by any entry at all.
- **Entry validation.** A `denied_schemas` entry is a single name (no dots, no `*` / `?`); a
  `denied_tables` entry is `table`, `schema.table` or `schema.*` with no empty segment. Anything else is
  refused at grant time (400), and again at the service layer for non-web callers.
- **Union merge.** Denials union across direct, group and JIT grants (the inverse of every other
  merged field). A permissive grant cannot dissolve a denial, and a group grant's denial binds every
  member. `denied_columns` merges the same way (#1099).
- **Removing a grant can widen access.** A denial lives on its grant row, so revoking or expiring that
  row (an attestation revoke, expiry, an admin revoke) removes the denial too, and another grant the user
  still holds may then expose the table.
- **Where it is enforced.** Everywhere the allow-list is: submission (REST and MCP) and the recurring
  per-occurrence recheck (403 `error.permission.table_denied`), break-glass (for everyone), dry-run
  (403), the access simulator (`denied_tables` detail, `workflow.access_simulation.permission.table_denied`),
  the effective-access reverse index (not granted), query suggestions (not offered), the table preview
  (404, as if absent), and the filtered schema view — denied tables and schemas are hidden from the
  schema browser, autocomplete, MCP tools and AI text-to-SQL context. Request-group `QUERY` members
  are checked too; they are still not checked against the allow-list, a pre-existing gap tracked as a
  follow-up.
- **Who it binds.** Like the allow-list, `QUERY_ADMIN` holders skip the per-datasource gate at
  submission; break-glass enforces it for everyone. A JIT access request cannot add a deny-list, but a
  JIT grant never lifts one: denials union across grants, and when a JIT approval replaces the user's
  expiring direct row, that row's denials (tables, schemas and columns) carry over onto the new grant.
- **Known limits.** Deny-lists apply to every engine, relational and plugin. On engines whose names
  carry no schema (MongoDB collections, DynamoDB tables, Redis keys) every reference is unqualified, so
  a `denied_schemas` entry refuses every query — use `denied_tables` there. A denial only sees the
  references the parser or engine plugin reports, the same limit as the allow-list: views and the bodies of
  user-defined functions are invisible to the AST walk. The built-in SQL-text functions
  (`query_to_xml`, `dblink`, `OPENQUERY`, `DBMS_XMLGEN`, …) are recognised by name and make the
  statement report `*`, so a restricted user is refused them — a list of known built-ins, not a
  proof ([05-backend.md](05-backend.md#sql-text-functions)). A Neo4j statement is checked by the labels it names, not by other labels the same nodes
  carry. An engine plugin that cannot name a table for certain reports the marker `*`, which is
  refused under an allow-list and under a deny-list: a MongoDB `$lookup` / `$graphLookup` /
  `$unionWith` over a collection it cannot read off the text (a plain one is reported by name), a
  Redis key listing that crosses prefixes or key whose prefix cannot be named (`GET :1`), and a
  FROM item a SQL-shaped engine's parser does not understand. Pair a deny-list with database-side
  grants on the pool account where the table must be unreachable even through those.

### Query-shape deny-lists (#940)

`denied_shapes` (`TEXT[]` on both permission tables) restricts the **grammar** a grantee may use, not
just the statement type and the tables: an analyst can be limited to single-table
`SELECT … WHERE … ORDER BY` by denying `JOIN`, `UNION`, `SUBQUERY`, `CTE`, `GROUP_BY`, `HAVING`,
`AGGREGATE` and `WINDOW_FUNCTION`. Shapes do not restrict the statement type — a grant with `can_write`
still admits a single-table `UPDATE … WHERE` — so pair them with the read/write/DDL flags.

- **Detection.** One walker, `proxy.internal.QueryShapeDetector`, reads the JSqlParser AST of every
  statement — subqueries, CTE bodies and `INSERT … SELECT` included — and a `BEGIN … COMMIT` batch
  carries the union of its statements' shapes. All gates share one matcher, `core.api.DeniedShapes`.
- **Fail closed.** A parse whose shape was not analysed — any engine plugin, or a statement the walker
  cannot traverse — counts as having every denied shape, so a deny-list is never silently skipped. A
  non-empty list is refused at grant time for an engine-managed datasource (422
  `DENIED_SHAPES_NOT_SUPPORTED`), so in practice it only ever binds relational datasources.
- **Aggregate scope.** `AGGREGATE` is the engines' built-in aggregate set matched by name (a
  best-effort list), `JSON_ARRAYAGG` / `JSON_OBJECTAGG`, and any `WITHIN GROUP` / `FILTER`ed call. A
  user-defined aggregate, a built-in missing from the list, or an aggregate wrapped in a view or
  function is not detected — pair the deny-list with database-side privileges where that matters.
- **Where it is enforced.** Submission (REST and MCP) and the recurring per-occurrence recheck (403
  `error.permission.shape_denied`), break-glass (for everyone), dry-run (403), request-group `QUERY`
  members, and the access simulator (`denied_shapes` detail,
  `workflow.access_simulation.permission.shape_denied`). `QUERY_ADMIN` holders skip it at submission,
  like the rest of the per-datasource gate.
- **Merge.** Denials union across direct, group and JIT grants; a JIT approval that replaces an
  expiring direct row carries its `denied_shapes` over, and a JIT request cannot ask for them.
- **Softer alternative.** The `query_shape` routing condition escalates, requires extra approvals for,
  or auto-rejects a shape through a routing policy instead of refusing it at the grant. It fails closed
  the other way — an unanalysed shape does not match — so prefer the grant when the rule must hold.

### Bytes-scanned cost caps (#941)

A pre-execution **cost guardrail** for bytes-billed warehouses (BigQuery, Snowflake, Databricks),
where a row cap does nothing about cost: `datasources.max_bytes_scanned_per_query` and a per-grant
`bytes_scanned_limit_override` refuse a query whose pre-flight bytes-scanned estimate exceeds the
cap. It is a resource guardrail on an **estimate**, not an access boundary and not a billing control:
an over-estimate refuses a legitimate query, an under-estimate lets an expensive one through.

- **Merge — most restrictive wins.** The datasource cap and every contributing grant's override
  combine to the smallest value, so a permissive group grant can never raise a tight cap, and a JIT
  approval that replaces a time-boxed row carries the replaced row's override over — an approval
  never widens cost.
- **Configurable only where it can hold.** The engines that report no bytes estimate refuse the
  fields at config time (422 `BYTES_SCANNED_CAP_NOT_SUPPORTED`); a cap there would silently never
  fire, or refuse everything.
- **Fails closed, explicitly.** A capped query with no estimate is never silently allowed: the
  datasource's `bytes_cap_missing_estimate` either holds every automatic approval for a person
  (`REQUIRE_REVIEW`, the default) or refuses the query (`REJECT`).
- **Enforced twice, for everyone.** When the query leaves `PENDING_AI` (rejected before routing, so
  no policy and no plan can approve it) and again just before execution — which covers scheduled,
  recurring, grouped and **break-glass** runs and a cap lowered after approval. `QUERY_ADMIN` holders
  are not exempt: the cap binds the datasource, not the reviewer.
- **Audited.** `QUERY_BYTES_SCANNED_CAP_ENFORCED` (null actor) records the limit, its source, the
  estimate and the outcome whenever the cap changed an outcome.

### Per-user data-volume budgets (#942)

A **slow-exfiltration control.** Every per-query cap — `max_rows_per_query`, row-limit policies, the
result byte cap — bounds one read, so a user who stays under all of them can still copy a table out a
few thousand rows at a time. A data budget bounds the **sum**: how many result rows and/or bytes each
targeted user may read from one datasource over a rolling window (1 hour to 31 days). Like the org
quotas it bounds consumption rather than granting or denying access, and with no budget configured
nothing changes.

- **Per person, never pooled.** A budget scoped to a role or group gives every member their own
  allowance; one heavy reader cannot exhaust a colleague's. Several applying budgets combine to the
  most constrained, and `REJECT` beats `REQUIRE_REVIEW`.
- **Counts what was delivered.** Rows after row security and every cap, masked rows included, and
  the result's estimated in-memory size, measured the same way for every engine. Every read path
  charges it: interactive, scheduled, recurring, grouped, table previews (including through MCP) and
  break-glass. Writes are never charged. Usage is charged from the moment a budget exists.
- **Enforced twice.** When the query leaves `PENDING_AI` — an exhausted `REJECT` budget rejects before
  routing, an exhausted `REQUIRE_REVIEW` budget suppresses every automatic approval (a routing
  `AUTO_APPROVE`, the JIT grant fast path, the plan's own auto-approval) so a person decides — and
  again just before execution, where a run is capped to the allowance left, and an exhausted budget
  fails the run unless a person approved it under `REQUIRE_REVIEW`. That second check covers scheduled
  and recurring runs approved while allowance remained. `QUERY_ADMIN` holders are not exempt unless
  the budget's scope leaves them out.
- **Only a budget-forced review lifts the budget.** Under `REQUIRE_REVIEW` an approved query runs
  past an exhausted budget only if the exhausted budget itself sent it to review
  (`data_budget_review_forced`); an approval given while allowance remained never does, so a user
  cannot pre-approve a large read and unlock it by spending the rest on small ones. Request-group
  members are refused under any exhausted budget (group review is not budget-aware — fail closed).
- **Break-glass is counted, never capped or blocked.** An emergency read is not cut short or refused
  by a budget (the per-query row and byte caps still apply) and is still counted. Its control is the
  mandatory retro-review, not the budget.
- **Known overshoot.** Standing is read before a run and charged after it, so concurrent reads by one
  user can each overshoot by up to one query's worth. An estimate, not billing.
- **Audited and notified.** `QUERY_DATA_BUDGET_ENFORCED` (null actor) whenever a budget changed an
  outcome, `DATA_BUDGET_CREATED/_UPDATED/_DELETED` for configuration; the user is warned at the
  optional threshold, and the user plus every `DATA_BUDGET_MANAGE` holder is told when it runs out.

### Dynamic data masking policies (AF-381)

`masking_policy` rows extend the static masking above with **per-column strategies** and a
**conditional reveal** evaluated per query submitter. Same trust posture — a defense-in-depth
value-rendering control, not an access boundary:

- **Strategies** (configurable by parameters, never by code — #944):

  | Strategy | `strategy_params` | Output | Fails closed when |
  |---|---|---|---|
  | `FULL` | — | `***` (the legacy behaviour; the raw value is never read) | — |
  | `PARTIAL` | `visible_suffix` 1–256 (default 4) | keep the last N chars | — (a value no longer than N becomes one `*` per character) |
  | `KEEP_FIRST` | `visible_prefix` 1–256 (default 4) | keep the first N chars: `0912******` | — (a value no longer than N becomes one `*` per character) |
  | `HASH` | `salt` (optional; set by lifecycle pseudonymization) | stable SHA-256 hex — same input, same digest, enabling correlation without disclosure | — |
  | `EMAIL` | — | `j***@domain` | the value is not email-shaped |
  | `FORMAT_PRESERVING` | — | digits → `*`, letters → `x`, separators kept | — |
  | `CONSTANT` | `replacement` 1–256 chars | the constant (e.g. `REDACTED`); the raw value is never read | — |
  | `NULLIFY` | — | `null` (distinct from `FULL`'s sentinel); the raw value is never read | — |
  | `REGEX_REPLACE` | `pattern` ≤ 512, `replacement` ≤ 256 (`$n` / `${name}`) | `replaceAll` over the value | **no match** (or only empty matches), a backtracking budget is exceeded, the value is over 4,096 chars or the output over 8,192, or any regex error |
  | `NUMERIC_BUCKET` | exactly one of `bucket_size` (> 0) or `boundaries` (1–50 strictly ascending, comma-separated) | floor to a multiple (`54321` → `50000`), or a band (`<18`, `[18, 30)`, `>=65`) | the value is not a number, or exceeds 1,000 digits of precision or scale |
  | `DATE_GENERALIZE` | `precision` `YEAR` \| `QUARTER` \| `MONTH` | `1987`, `1987-Q2`, `1987-05` | the value does not start with a `yyyy-MM` date |

  **Why configuration and not a masking SPI.** A plugin would run user-supplied code on every value of
  every governed result, inside the one path whose job is keeping raw values in. Parameterised
  strategies cover the common requests with none of those failure modes, and every one of them
  **fails closed**: a value a strategy cannot apply to is rendered as `***`, never passed through — the
  reason an unmatched `REGEX_REPLACE` value is masked rather than returned unchanged. `java.util.regex`
  has no timeout, so the regex is evaluated over a character sequence that aborts after a fixed read
  budget; catastrophic backtracking costs one `***`, not a stalled query. Parameters are validated
  **when the policy is saved** (`core.api.MaskingStrategyParamsValidator`, shared by datasource and
  API-connector masking): a malformed regex, a pattern that matches the empty string (it would
  match every value without masking it), a replacement referencing a group the pattern does not
  define, an unknown precision, or a parameter the strategy does not accept is a `422` with a specific,
  localized detail — never a failure during someone's query.
- **Reveal is explicit only.** A submitter sees the unmasked value only when their role, one of their
  group ids, or their user id is listed in the policy's `reveal_to_*` columns. There is **no implicit
  ADMIN bypass** — admins are masked too unless explicitly revealed, so the rule is fully expressed in
  the row and auditable. Masking is keyed on the query **submitter** (`submittedByUserId`), consistent
  with `restricted_columns`.
- **No unmasked persistence.** Masking is applied at result-read time in the proxy (`ColumnMasker`),
  before serialization and before the `query_request_results` snapshot is stored. The raw value is read
  transiently into the masker and discarded; for `FULL` the raw value is never materialized at all.
- **No value in a failure message.** A server quotes the value it could not cast or convert
  (`invalid input syntax for type integer: "123-45-6789"`), and PostgreSQL prints the whole failing
  row under a constraint violation, so a statement built to fail could read a masked column, or a
  row that row-level security hides, out of the stored `error_message`. When the request carries a
  column mask, a restricted column or a row-security predicate, `SqlExceptionTranslator` therefore
  stores only the first line of the driver's message, with everything from its first quote
  character to its last replaced by `***` (and nothing after the first quote when a later line
  quotes too, since the first line may then end inside a value). Quotes are not paired: a value
  can carry quotes of its own. The SQLSTATE and vendor code are kept. The cost is that identifiers
  go with the values (`column *** does not exist`), for every failed statement of a user some
  mask, restricted column or row-security policy on the datasource applies to. **Known limits:** a
  value the server prints unquoted on the first line is kept (SQL Server's *The duplicate key
  value is (…)*, Oracle's `ORA-29257: host … unknown`); engine plugins report their own failure
  text; and whether a statement fails at all still tells its author one bit.
- **Audit.** The ids of the policies that actually applied to a result are recorded in the
  `QUERY_EXECUTED` audit metadata (`applied_masking_policy_ids`). Unmasked values are never logged or
  stored. Policy create/update/delete emit `MASKING_POLICY_CREATED/UPDATED/DELETED` audit actions.
- **Precedence.** An explicit policy overrides the `FULL` default that a bare `restricted_columns`
  entry would apply to the same column; a `restricted_columns` entry with no covering policy is
  unchanged (backward compatible).

### Aggregate disclosure — what masking does not bound

Masking, row caps and row-level security bound the rows and values a query **returns**, not what it
**discloses**. `SELECT COUNT(*) FROM customer WHERE national_id = '…'` returns one unmasked number and
still confirms a specific person, because masking acts on output values only — a masked column can be
filtered on, grouped by and aggregated over. If a column must not be probed, **deny** it
([`denied_columns`](#denied-columns--block-not-mask-935), #935, which checks every column position including predicates and aggregate
arguments); mask it only when seeing it in rendered form is acceptable. The minimum-group-size design,
its explicit non-goals and the detect-first recommendation are in
[docs/21-aggregate-disclosure.md](21-aggregate-disclosure.md) (design, #943 — not implemented).

### API connector response masking & classification (AF-518)

`api_connector_masking_policy` brings the same model to API-connector responses (the apigov module),
adapted to non-tabular bodies — same trust posture, a defense-in-depth value-rendering control, not
an access boundary.

- **Matcher types.** A policy targets a response field by `api_masking_matcher_type`: `SCHEMA_FIELD`
  (operation + field via the parsed catalog, resolved to a JSON dot-path), `JSON_PATH` (dot-path into
  a JSON body), `XML_PATH` (XPath into an XML/SOAP body, evaluated with an XXE-hardened parser), or
  `REGEX` (regex over a JSON/text body; first capture group or whole match masked). Strategies and
  `reveal_to_*` semantics are identical to AF-381 (no implicit ADMIN bypass; keyed on the call
  **submitter**).
- **No unmasked persistence.** Resolved policies are merged with the legacy per-permission
  `restricted_response_fields` and applied by `ApiResponseMasker` (reusing `ColumnMasker`) **once**,
  before the immutable response snapshot is stored — the raw body never persists.
- **Fails closed (#1108).** Each policy is evaluated on its own, and an error never lets a raw value
  through. When a policy that applies cannot be evaluated — an invalid XPath or regex, an XPath that
  does not select nodes — or the body cannot be parsed in the format its masks target (malformed XML
  under `XML_PATH` masks; malformed JSON under `JSON_PATH`/`SCHEMA_FIELD` masks, which includes a
  JSON body cut at the response-size cap), the **whole** snapshot is replaced with `***` and a WARN
  names the policy id. The call itself is not failed: the upstream request has already run, so it
  stays `EXECUTED` with the redacted snapshot. Partial content (a `206`, or a `multipart/byteranges`
  body) is redacted whole while any mask applies, since a slice chosen by the submitter's `Range`
  header cannot be masked. A body in the format **none** of the structural masks can read — an XML
  body with only JSON-path masks, or a JSON body with only `XML_PATH` masks — is redacted whole as
  well: the submitter picks the format wherever the API negotiates it (an `Accept` header, a
  `format` parameter), so passing it through would hand back the fields the masks name. A body that
  is neither JSON nor XML (CSV, YAML, plain text) is redacted whole too while a structural mask
  applies to the caller; under `REGEX` masks only it is left to them.
- **A GraphQL caller cannot rename a masked field.** `JSON_PATH` / `SCHEMA_FIELD` masks (and the
  legacy `restricted_response_fields`) find a field by the keys of the response, and in GraphQL the
  caller chooses those keys with aliases. On a GraphQL connector, while such a mask applies to the
  caller, a call whose document gives an alias to a field named in a mask path — the field itself or
  one on the way to it — is not sent and ends `FAILED`, and so is a call whose document AccessFlow
  cannot read (a `query` URL parameter, a persisted query, a batch). `REGEX` masks that key on a
  field name are not covered: on GraphQL, write a dot-path mask or match the value's shape.
- **Audit.** The ids of the policies that changed the response are recorded in the
  `API_REQUEST_EXECUTED` audit metadata (`appliedMaskingPolicyIds`): a policy that resolved for the
  caller but found nothing to mask in this body is not listed, and a whole-body redaction lists
  every policy. Policy/tag mutations emit
  `API_CONNECTOR_MASKING_POLICY_CREATED/UPDATED/DELETED` and
  `API_CONNECTOR_CLASSIFICATION_TAG_ADDED/REMOVED` audit actions.
- **Routing policies (#1330).** `/admin/api-routing-policies` is gated by `API_CONNECTOR_MANAGE`,
  not `ROUTING_POLICY_MANAGE` and not a new permission. The policies are part of a connector's
  configuration, edited on its settings page, and the decision trace that checks them is already
  under that permission; a second permission would let someone author a rule they cannot simulate.
  The consequence to keep in mind: an `AUTO_APPROVE` policy removes human review of outbound calls,
  so `API_CONNECTOR_MANAGE` is a review-bypassing permission and should be held as narrowly as
  `ROUTING_POLICY_MANAGE` is for queries (both are ADMIN-only by default). One limit bounds it:
  routing is skipped when AI analysis failed, so a policy never auto-approves a call that could
  not be scored. Writes are validated strictly (typed conditions, unknown fields
  refused, a foreign connector answered `404`) and audited as
  `API_ROUTING_POLICY_CREATED/UPDATED/DELETED` on resource `api_routing_policy`.
- **Call templates (#978).** Creating a template at `/api-call-templates` needs `QUERY_SUBMIT_DML`;
  the other endpoints need a signed-in user, and the service decides by ownership. Another user's
  `PRIVATE` template, or one from another organization, is `404`; a `TEAM` template is readable
  organization-wide and `403` on change by anyone but its owner, administrators included. Version
  history follows the template's *current* visibility. A template grants nothing: permission, the
  operation allow-list and the path's origin are checked when the call is submitted. Headers and
  bodies are stored in plain text, so a credential typed into a `TEAM` template is readable by the
  whole organization, and editing it out leaves it in the older versions. Only the owner can delete
  the template or make it private, so rotate the credential. Credentials belong on the connector.
- **Classification.** `api_connector_classification_tag` tags a field with
  PII/PCI/PHI/GDPR/FINANCIAL/SENSITIVE; tagging auto-derives a masking policy and raises the apigov
  AI analyzer's risk for calls to the operation (fail-safe, never lowers the LLM verdict).

### Row-level security policies (AF-380)

`row_security_policy` rows filter **which rows** a submitter can see (SELECT) or change (UPDATE/DELETE)
on a table — a primary access boundary at the row grain, enforced in the proxy at the AST layer.

- **Parameter-bound, never concatenated.** The proxy builds the predicate AST from the policy's
  structured `column / operator / value` parts and binds the value(s) as JDBC parameters (`?`) — it
  never string-concatenates the value into SQL (CLAUDE.md security rule #1). Admins author a structured
  predicate, not raw SQL, so there is no injection surface from the policy definition itself.
- **`applies_to` polarity is inverted vs. masking.** Where masking `reveal_to_*` *exempts* the listed
  targets, row-security `applies_to_*` *applies* to them. All three empty ⇒ the policy filters **every**
  submitter (governance-safe default); non-empty narrows by role / group / user id. There is **no
  implicit ADMIN bypass** — with empty `applies_to_*`, admins are filtered too. Keyed on the query
  **submitter** (`submittedByUserId`), consistent with masking and `restricted_columns`.
- **Fail-closed.** A `VARIABLE` that cannot be resolved (a missing `users.attributes` key, or
  `user.groups` for a user in no groups) collapses to an always-false `1=0` predicate, so the submitter
  sees nothing rather than everything.
- **Reject, don't leak.** Query shapes the rewriter cannot provably filter (a policied table inside a
  `UNION`, a CTE, a sub-select, an `INSERT … SELECT`, or an `UPDATE … FROM` / `DELETE … USING` join onto
  another policied table) are rejected with **HTTP 422** (`ROW_SECURITY_UNREWRITABLE`), never run
  unfiltered. The test is per **occurrence** of a policied table, not per name: a second reference to
  a table that was already filtered — a self-join or multi-table form in an `UPDATE` / `DELETE`, a
  sub-select onto the target in `SET` / `WHERE` / `RETURNING`, a sub-select in `LIMIT` / `OFFSET` /
  `WINDOW` / `QUALIFY` of a `SELECT` — is rejected the same way. So are the statements that rewrite or
  copy rows with no `WHERE` to add the predicate to: an upsert (`ON CONFLICT … DO UPDATE`,
  `ON DUPLICATE KEY UPDATE`) into a policied table or an `INSERT OVERWRITE` of one, `MERGE`,
  `REPLACE INTO`, and `CREATE TABLE … AS SELECT` / `CREATE` or `ALTER VIEW … AS SELECT` over one —
  and `EXPLAIN` of a statement over a policied table, which reports on (with `ANALYZE`, runs) the
  statement as submitted. Plain DDL (`ALTER`, `DROP`,
  `TRUNCATE`) is not row-filtered; it is governed by `can_ddl`. See
  [docs/05-backend.md](05-backend.md) → "Row-level security policies". DML inside a `BEGIN…COMMIT` batch is rewritten per-statement so a user cannot wrap an
  UPDATE to bypass the predicate. A MongoDB write batch (#1264) is rewritten the same way — every
  operation, before the first one runs — and an insert or an upsert into a policied collection
  rejects the whole batch with nothing written. A MongoDB aggregation whose `$lookup`,
  `$graphLookup` or `$unionWith` reads a policied collection is rejected, an Elasticsearch index
  pattern that covers a policied index — by name, or through an alias or data stream it expands to
  on the cluster — is rejected (a concrete alias or data stream is resolved, so its policy applies),
  and a Redis key listing that crosses prefixes is
  rejected under any policy; the engine sections of docs/05 give the exact rules. The engines that
  splice text share a set of guards — the engine must read the text as the server does or refuse it
  (a lone carriage return is rejected), every mention of a policied table is counted independently
  of the parser, and constructs that move rows past a `WHERE` are refused — pinned by a
  statement-shape corpus per engine; see docs/05 → "Row security in the engine plugins: shared
  guards".
- **Composition.** Row security composes with the schema/table allow-list (checked at submission) and
  column masking (applied at result-read): the security-barrier subquery exposes all columns via
  `SELECT *`, so masking still finds them; rows are filtered first, then surviving rows' columns masked.
- **Predicate variables hold only what AccessFlow stores.** Built-ins resolve from the user record
  (`user.id` / `user.email` / `user.role`) and group memberships (`user.groups`); `:user.<key>` resolves
  from the admin-set `users.attributes` map. Attributes are **not** synced from the IdP — an admin sets
  them explicitly, so there is no implicit trust of arbitrary IdP claims.
- **Audit.** The ids of the policies actually applied to an execution ride on the `QUERY_EXECUTED`
  metadata (`applied_row_security_policy_ids`); no row data is stored. Policy create/update/delete emit
  `ROW_SECURITY_POLICY_CREATED/UPDATED/DELETED` audit actions.
- **Effective statement is stored, values redacted (#937).** The rewritten statement that actually ran
  is frozen on the query's immutable snapshot (`query_snapshots.effective_sql`), so an auditor sees the
  spliced predicate without reconstructing it from policy rows that may since have been edited or
  deleted. It keeps every predicate value as its `?` placeholder — storing the bound values would copy
  user attributes and group ids into the audit trail — and is `NULL` when nothing was rewritten.
  Engine-plugin datasources (MongoDB, Redis, …) splice filters into native commands and so store no
  effective statement; their applied policy ids remain the audit record, as they do for members of a
  request group, which executes without a snapshot. Readable on `GET /queries/{id}` (submitter or
  `QUERY_VIEW_ALL`) and in the signed regulatory-audit-trail export.
  **The submitter sees the predicate's shape, not its values** — deliberately, per #937's "behind the
  existing permissions": which column filters them, the operator, how many `?` an `IN` list carries
  (so how many group / attribute values they hold), and an always-false `1 = 0` when their attribute
  did not resolve. Before #937 the policy text was admin-only. The values themselves never leave the
  proxy.
- **Bound values never reach a persisted plan.** The pre-flight cost estimate (AF-624) dry-runs the
  governed statement with the submitter's values bound, and engines inline those values into plan
  predicate text (PostgreSQL `Index Cond` / `Filter`, MySQL `attached_condition`, MongoDB stage
  filters). So the persisted estimate never stores a value. On PostgreSQL each node's `detail` is
  taken from a generic plan of the same statement, which the server plans from `$n` placeholders
  without being sent any row-security value (#1093). Elsewhere, and on PostgreSQL in `raw_plan` and
  whenever the generic plan is unavailable or differs in shape, each value is replaced with
  `<row-security>`, matched in its quoted and escaped forms and, for a number, by its value (#1094).
  The masked text is checked again: a `detail` that may still carry a word of a value, a number
  equal to one, or a literal the server converted a value into (MySQL / MariaDB `DATE'…'`) is
  dropped, and such a `raw_plan` nulled — the #1092 behaviour, kept for that piece only (V188
  stripped the rows stored before #1092). MongoDB's raw `explain` is always dropped, because its
  index bounds can carry a value as a hashed-index hash or a collation sort key. Elasticsearch /
  OpenSearch, Snowflake and Databricks can print a value in a form its own text cannot match
  (keyword normalizers, epoch dates, folded casts), so their text is always dropped, as is that
  of any relational dialect or engine added later until its renderings are known. Reviewers and `QUERY_VIEW_ALL` holders never see another user's attribute values and
  nothing is kept at rest. Operation, table, row and cost figures are kept, always from the bound
  plan. The ad-hoc `POST /queries/dry-run` still returns
  the full plan, but only to the caller about their own values, and stores nothing. A node's
  `attributes` (#1341) are outside this redaction on purpose: they are filled from per-engine
  allow-lists of structural fields — index names, access types, cost components — that never hold
  predicate text or a row-security value, so they are persisted with the estimate and shown as-is.
  A field that can hold expression text (`Sort Key`, `OutputList`, `sort_key`, index bounds,
  spans) must never be added to one of those lists. One structural field is still a function of a
  bound value: MySQL / MariaDB prune partitions on the literal Connector/J inlines, so on a table
  partitioned by a row-security column the surviving partition name gives the value away — the
  `partitions` attribute is therefore dropped from the disclosure plan whenever a value was bound.
  The MySQL / MariaDB `plan_table` is never part of the disclosure plan and is never stored: the
  estimate path does not fetch it, and only the ad-hoc dry run returns it, to the caller alone. It
  is accepted only when its columns are the classic `EXPLAIN` set, because a server configured
  with `explain_format=TREE` or `JSON` answers a bare `EXPLAIN` with plan text instead.

### Per-table row-limit policies (#934)

`row_limit_policy` rows cap how many rows a SELECT may return when it reads a given table, optionally
only for the listed roles, groups or users. They are a data-exfiltration guardrail at the table grain,
layered on the existing caps.

- **Only ever lowers the cap.** The effective limit is the minimum of the global
  `ACCESSFLOW_PROXY_EXECUTION_MAX_ROWS`, the datasource's `max_rows_per_query`, the grantee's merged
  `row_limit_override` (#933) and every matching policy. No policy can raise a limit, so a
  misconfigured policy can only make results smaller.
- **Most restrictive wins.** A query that joins several limited tables takes the lowest cap among the
  policies that both name one of its tables and apply to the submitter.
- **Lenient matching fails safe.** A policy on `crm.customer` also matches an unqualified `customer` in
  the SQL, a database-qualified `mydb.crm.customer` still matches it, names compare case-insensitively,
  and a schema-less policy matches the table in any schema. Over-matching can only tighten the cap, so
  neither leaving the schema off nor adding a database name gets a user more rows. This is the opposite choice
  from the table allow-list, where an exact match is the safe reading.
- **Unattributed queries fall back, not open.** When the parser cannot determine a query's tables, no
  policy matches and the datasource cap and grant override still apply — never "unlimited".
- **Same scope rules as row security.** `applies_to_*` empty ⇒ the policy applies to every submitter,
  admins included, keyed on the query submitter. Enforcement covers direct, scheduled, recurring,
  break-glass and grouped executions and the table preview (`/sample-rows`).
- **Audit.** The ids of the lowest-cap matching policies ride on the `QUERY_EXECUTED` metadata
  (`applied_row_limit_policy_ids`) when that cap is the binding one — at or below both the grant
  override and the datasource cap; grouped executions write only their group-level audit row.
  Create/update/delete emit
  `ROW_LIMIT_POLICY_CREATED/UPDATED/DELETED`.

### Policy simulator (AF-630)

A dry run of a **draft** routing / row-security / masking policy against the organization's own
historical traffic. Its security posture is defined by three deliberate choices.

- **Strictly read-only, and it never touches a customer database.** The simulator opens no
  connection, resolves no credentials, and executes nothing. Its only inputs are AccessFlow's own
  tables (`query_requests`, plus `query_request_results` for masking); row-security shapes are
  classified **statically** — relational dialects through the same `RowSecurityRewriter` that governs
  real execution, engine-managed ones through the plugin's offline
  `QueryEngine.classifyRowSecurity(...)` SPI. Nothing is written: the draft is a detached,
  never-persisted entity, and the result exists only in the HTTP response.
- **No new permission, no new privilege.** Each endpoint is gated by the permission that already
  governs the policy kind it simulates — `ROUTING_POLICY_MANAGE`, `ROW_SECURITY_MANAGE`,
  `MASKING_POLICY_MANAGE`. There is no umbrella endpoint: it would have to be gated by the union of
  the three, handing (say) a masking admin a routing preview they cannot otherwise obtain. Everything
  is organization-scoped, and a `datasource_id` outside the caller's org is `DATASOURCE_NOT_FOUND`.
- **A bounded, deliberate disclosure.** A holder of one of those permissions can already read the
  policy set; the simulation additionally shows them **aggregate counts over other people's
  historical queries** and a **per-user impact list**. That is inherent to the feature — "these four
  users would lose access to these tables" is the answer an admin is asking for — and it is the
  reason the response stops there. **Drill-down rows carry no SQL text**: those permissions do not
  otherwise grant read access to other people's queries, and a simulation must not become a side
  channel for them. Samples carry the query id only, so a caller who *also* holds `QUERY_VIEW_ALL`
  can follow the link and be authorized for the statement on that endpoint.

Two safety properties follow the fail-closed rule elsewhere in the proxy. An engine that cannot
classify offline (Cassandra / ScyllaDB without a live `CqlSession`, or an unresolvable plugin JAR)
returns `UNKNOWN`, which is counted as **unclassifiable** and is never reported as unaffected — an
admin must not read "we could not tell" as "nothing breaks". And the replay's unavoidable
approximations (memberships and the UBA signal read as of *now*, masking matched on bare column
names) are returned as explicit `caveats` rather than smoothed over, so the UI cannot imply a
precision the data does not have. Mechanism:
[docs/05-backend.md → Policy simulator](05-backend.md#policy-simulator-af-630).

### Access explainer (AF-859)

Two read-only admin endpoints — `POST /admin/access-simulations` (trace one hypothetical request
through the live evaluators) and `GET /admin/effective-access` (who could submit a statement class
against one table). Distinct from the policy simulator above: that one replays *historical traffic*
against a *draft policy*; this one replays *current policy* against a *hypothetical request*.

- **Read-only, and structurally so.** A simulation creates no `query_requests` row, opens no
  connection to a customer database, publishes no event, sends no notification, and makes no AI call.
  That is enforced by construction rather than by discipline: the simulation service is not wired to a
  persistence service, a state service, an event publisher, an AI analyzer or a notification
  dispatcher, and a test asserts its declared dependencies contain none of them. Row security is
  classified through the same offline `RowSecurityClassificationService` the policy simulator uses.
- **The AI verdict is an input, never a call.** `risk_level` / `risk_score` are supplied by the
  caller as the *hypothetical* verdict. Calling the provider would spend the organization's AI budget
  against the AF-55 guardrails and make the endpoint non-deterministic, so the simulator never does.
- **No new permission.** `access-simulations` requires `DATASOURCE_PERMISSION_MANAGE`.
  `effective-access` requires `DATASOURCE_PERMISSION_MANAGE` **or** `ACCESS_USAGE_REPORT_VIEW`, so
  auditors — who already read this class of data at `/admin/over-provisioned-access` (#625) — can use
  it read-only. Adding a `Permission` value would fan out to `SystemRolePermissions`, the `V114` seed
  rows and their parity test, and the frontend union, for no capability those two do not already
  describe. Both are organization-scoped; a `datasource_id` or `user_id` outside the caller's
  organization is `DATASOURCE_NOT_FOUND` / `USER_NOT_FOUND`, never `403`.
- **The org-wide view of the same two bypasses** is the privileged-access report (#968):
  `GET /admin/privileged-access` lists every identity whose row here would carry a
  `QUERY_ADMIN_BYPASS` or `BREAK_GLASS` source, across every datasource at once, under the same
  permission gate as `effective-access`.
- **The same two guarantees now cover the other two request kinds** (AF-967).
  `POST /admin/api-call-simulations` (`API_CONNECTOR_MANAGE`) and
  `POST /admin/deployment-simulations` (`DEPLOYMENT_PIPELINE_MANAGE`) trace a hypothetical API call
  and a hypothetical deployment through their own evaluators, under the permission that already
  governs each kind — again no new `Permission` value. Both are read-only by construction and assert
  it against their declared field types, and the API-call one additionally **never contacts the
  governed third-party API**: a simulator wired to an HTTP client would turn an explainer into an
  unaudited outbound request. Both write an `ACCESS_SIMULATION_RUN` row — against the connector and
  the pipeline respectively — and the API-call row deliberately carries no request path, headers or
  body, for the same reason the query row carries no SQL.
- **Simulating *as* another user reads their access and grants nothing.** The endpoints return no data
  from the customer database and confer no capability on the caller or the simulated user. What they
  do disclose is the organization's access topology — allow-lists, group provenance, row-security
  shapes, masking policies and reviewer sets — which is why an analyst or a reviewer cannot reach
  either one, and why both write an `ACCESS_SIMULATION_RUN` audit row naming the subject user,
  datasource and table, following the `AUDIT_LOG_EXPORTED` / `OVER_PROVISIONED_ACCESS_EXPORTED`
  precedent for sensitive reads. **Neither audit row carries the SQL**: `DATASOURCE_PERMISSION_MANAGE`
  does not otherwise grant read access to query text, and an audit row must not become a side channel.

- **The effective-permission explorer is narrower still (#946).**
  `GET /admin/effective-access/users/{userId}/datasources/{datasourceId}` returns one user's merged
  access with the masking policies that apply to (or reveal to) them, their resolved row-security
  predicates and their effective row cap. That discloses masking and row-security configuration and a
  user's resolved attribute values, so it requires `DATASOURCE_PERMISSION_MANAGE` **alone** — not the
  auditor's `ACCESS_USAGE_REPORT_VIEW` — is organization-scoped (a user or datasource elsewhere is a
  404, never a 403), and writes an `EFFECTIVE_PERMISSION_VIEWED` audit row naming the target user on
  every read. It computes nothing itself: every value comes from the resolution services enforcement
  uses, including the executor's own row-cap clamp, so it cannot report access the proxy would refuse.

- **Everyone may read their own access, and less of it (#1448).** `GET /me/access` and
  `GET /me/access/datasources/{datasourceId}` need no permission because the subject is always the
  authenticated user (`MeAccessController` takes no user id). The response is a separate projection
  (`MyDatasourceAccessDetail`), not the explorer's: masking and row security appear as column and table
  names only, and it never carries policy or grant ids, masking strategies or parameters, revealed
  masks, row-security columns, values or expressions, match reasons, the names of groups that give the
  caller no access, or anyone's email. The column and table names cover the whole
  datasource, so they can include a masked column or a filtered table outside the caller's allow-lists.
  A datasource the caller holds no grant on is `404 DATASOURCE_NOT_FOUND`, the same as one that does not
  exist. These reads are not audited.

The explainer's honesty rule is the same one the policy simulator follows. A hypothetical request
carries no client context and no cost estimate, so conditions keyed on those evaluate to `false`; a
policy that would fire on the real submission can therefore report as unmatched. Those approximations
are returned as explicit `caveats` (`CLIENT_CONTEXT_ABSENT`, `COST_ESTIMATE_ABSENT`) rather than
smoothed over. Mechanism:
[docs/05-backend.md → Access explainer](05-backend.md#access-explainer-af-859).

### Decision explanations (#1449)

`decision_explanation` on `GET /queries/{id}` tells whoever may read a query why it was approved
automatically, rejected automatically or sent to review. The full decision trace stays admin-only.

- **Redacted when written, not when read.** `query_decision_explanations` holds only values of two closed
  enums. It never holds a policy, grant or reviewer id, a policy condition, a policy that did not match,
  a threshold or free text. `QueryDecisionExplainer` is the only place that maps a decision to these
  values.
- **One shape for every reader.** The submitter, reviewers and admins get the same value. Who may read
  the query is unchanged (`QueryReadAccessService`; otherwise 404).
- **`PRE_APPROVAL_WITHHELD` does not say why.** A high AI risk and an open behavioural anomaly are stored
  as the same value, so the row itself never reveals an anomaly.
- **Known limit: the reason can sometimes be inferred.** The same response carries
  `ai_analysis.risk_level`. If the risk is LOW or MEDIUM, or there was no AI analysis,
  `PRE_APPROVAL_WITHHELD` can only mean an open anomaly. For the submitter this adds nothing: users
  already see their own anomalies (`GET /anomalies/mine`). Anyone else with `QUERY_VIEW_ALL` can learn
  that the submitter had an open anomaly on that datasource, but not what it was. This is accepted so
  that submitters are told their pre-approval did not apply.

Mechanism: [docs/05-backend.md → Decision explanation](05-backend.md#decision-explanation-1449).

### Data classification tags (AF-447)

`data_classification_tag` rows let admins tag tables/columns as `PII`, `PCI`, `PHI`, `GDPR`,
`FINANCIAL`, or `SENSITIVE` and have AccessFlow **derive stricter handling automatically**, rather than
configuring every masking/review rule by hand.

- **ADMIN-only.** All classification endpoints (`/datasources/{id}/classification-tags*` and the org-wide
  `/admin/data-classifications`) require the ADMIN role and are organization-scoped (datasource must
  belong to the caller's org, else `DATASOURCE_NOT_FOUND`).
- **Derived masking is additive and reversible-safe.** Tagging a column auto-creates a `masking_policy`
  (idempotent); **deleting a tag never deletes the derived policy**, so a classification change can never
  silently weaken an in-place masking control — removing the control is always an explicit, separate,
  audited action on the Masking tab.
- **Classification raises AI risk deterministically.** A query that references a tagged table gets a
  fixed risk-score bump on top of the LLM verdict (the level can only rise), so sensitive-data access is
  escalated by the routing engine even if the model under-rates it.
- **Audit.** Tag add/remove emit `DATA_CLASSIFICATION_TAG_ADDED` / `DATA_CLASSIFICATION_TAG_REMOVED`
  (resource `data_classification_tag`); the org-wide list endpoint is the evidence base for compliance
  reporting.

### Context-aware routing conditions (AF-446)

Routing policies (see [docs/05-backend.md → "Policy-as-code routing engine"](05-backend.md)) can match on the
**client context** of a submission as well as the query itself: `source_ip` (CIDR allow-list, IPv4/IPv6),
`user_agent` (glob), `time_since_last_approval` (recency on the same datasource), and `cicd_origin`.

- **Trust model of the captured context.** The source IP is taken from the `X-Forwarded-For` first hop
  when that is an IP address literal (else the remote address), so it is only trustworthy behind a
  proxy that overwrites that header —
  deployments that expose AccessFlow directly should not rely on it for hard security decisions. A
  first hop that is not an address is passed over, not treated as a missing IP: the request is then
  judged by the address of the connection, which behind a proxy is the proxy's. The
  user-agent is fully client-controlled. `cicd_origin` is set from the **API-key authentication channel**
  (the `security.api.ApiKeyAuthentication` marker, which a client cannot forge without a valid key) **or**
  the `X-AccessFlow-CI` header (client-controlled, opt-in). These conditions are intended to *raise*
  scrutiny (escalate / require approvals), not to be the sole grant of trust.
- **Fail closed.** When a required signal is absent (no IP, no user-agent, no prior approval) the leaf
  evaluates to **false**, so a permissive `AUTO_APPROVE` policy never fires on missing context; express
  "escalate unknown origin" as `not(source_ip(<corporate CIDRs>)) → ESCALATE`, which stays true on a
  missing IP. CIDR syntax is validated at create/update (422 on a malformed block).
- **Captured at submission, evaluated later.** Routing runs asynchronously after AI analysis, so the IP,
  user-agent, and CI/CD flag are persisted on `query_requests` at submission time and read back when the
  condition context is built; they are never re-derived from a request that no longer exists.
- **Audit.** A matched `ESCALATE` / `REQUIRE_APPROVALS` policy records its id, resolved
  `effective_min_approvals`, and reason on the `QUERY_REVIEW_REQUESTED` audit row.

### Network zones (#1423)

An organization can tie datasource visibility to the network a request comes from, for
deployments where the development and production networks are separate segments and one
AccessFlow instance serves both. Settings live in `network_zone_settings` and are edited at
`/admin/network-zones` (`NETWORK_ZONE_MANAGE`). Off by default.

- **Client address.** The TCP peer, unless the peer is a configured trusted proxy; then
  `X-Forwarded-For` is read **right to left** and the first hop that is not itself a trusted proxy
  wins. A client-supplied header from an untrusted peer is ignored, and a forged left-most hop
  behind a trusted proxy is never reached. This is deliberately stricter than the routing
  conditions above, which take the first hop and are only meant to raise scrutiny. CIDR blocks are
  parsed as literals — a host name is refused, never resolved. Because a trusted proxy's header is
  believed, trusted proxies that together cover every IPv4 or every IPv6 address (`0.0.0.0/0`, or
  `0.0.0.0/1` plus `128.0.0.0/1`) are refused, and a block wider than IPv4 `/8` or IPv6 `/32` is
  saved with a warning the admin page shows (#1539).
- **Decision.** The longest matching zone prefix wins; an address no zone covers gets
  `unmatched_environments` (empty = nothing). Each zone lists datasource `environment` values, plus
  `UNSET` for a datasource with no environment. `restrict_admins` decides whether `ADMIN` and
  platform admins are bound too.
- **Enforcement point.** `netzone` advises the module services every datasource-scoped path goes
  through, without changing them. `NetworkZoneRules` lists every method of every guarded service
  with what happens to it, and `NetworkZoneRulesTest` fails the build when a method is added to a
  guarded interface without a rule; an unclassified method is refused at run time. Guarded:
  `DatasourceAdminService`, `DatasourceLookupService.findById` (the connection descriptor every
  execution path resolves — request-group execution and the proxy included),
  `DatasourceUserPermissionLookupService`, `QueryRequestLookupService`,
  `QueryResultPersistenceService` and `QuerySnapshotService` (stored results, so result export),
  the five per-datasource policy services (masking, row security, export, row limit, data
  budget), data classification, datasource reviewers, `RequestGroupService` and
  `GroupReviewService`, retention policies and erasure requests, JIT access requests and their
  review, sensitive-data discovery findings, the break-glass log, schema drift (#1535 — scans
  and findings are listed only for reachable datasources, and starting a scan or acknowledging a
  finding of an unreachable one answers 404) and schema change promotions (reading, starting
  and cancelling a promotion; a promotion carries a post-apply snapshot of its target schema, and
  promotions to an unreachable datasource are left out of a change set's promotion list; the
  change set's ladder keeps each rung's state but hides the promotion behind it).
- **How a call is decided.** Arguments are read by name: a `datasourceId`, `queryRequestId` or
  `requestGroupId` (and per service an `id`, `policyId`, `requestId`, `accessRequestId`, `eventId`,
  `parentId`, `findingId`, `promotionId` or deployment `environmentId`), in a parameter or inside a
  command record, is resolved to the datasources it touches. A drift finding resolves to the
  datasource of the scan that last observed it, and a deployment environment to the datasource it
  binds. An id inside a list, optional or map is read under the name of the parameter or
  component that holds it. `NetworkZoneNamingConventionTest` fails the build when a checked
  method takes or returns an id the guard does not read and the rule table does not list as
  ignored for that service (arguments and results separately), or when a checked method carries
  no reference the guard can read at all, so a renamed parameter or result field cannot silently
  skip the check. A request group is in zone only when every query member is. Out
  of zone, a call answers exactly like a missing record: `Optional.empty()`, `false`, or the
  owning module's not-found error, so the client gets **404, never 403** and the zone does not
  reveal which records exist. An unknown id, or one from another organization, is denied.
- **Lists.** Every organization-wide list is narrowed inside the database query itself, so its
  totals and pages are exact however long it is: query lists, request-group lists, the query
  review queue, the schema drift scan and finding lists, the datasource list, the review queues
  of request groups, erasure requests and JIT access requests, and the break-glass log. API
  connector access requests and API or deployment break-glass events name no datasource and are
  always listed. The discovery findings of an out-of-zone datasource answer 404, like any other
  part of it; filtering the break-glass log by an out-of-zone datasource returns an empty page.
  The request-group review queue's total stays an upper bound, as it is without zones, because
  which groups a reviewer may approve is still decided per page after the query. The remaining paged results (a user's own erasure and access requests, and the
  retention policies, a short administrative list) are filtered after the call; such a page is rebuilt
  from the whole result inside one read-only transaction, so its totals never count what was
  removed. The rebuild reads at most 5,000 rows: a longer result is **refused with 403
  `NETWORK_ZONE_INCOMPLETE_SCOPE`** (and a WARN), never listed in part, because a cut list would
  look complete (#1541). A zone that reaches every datasource of the organization skips the
  rebuild. A collection returned whole (not a page) comes back unchanged when nothing is removed;
  when rows are removed, a set comes back as an ordered set and any other collection as a list,
  each in its original order.
- **Reports and exports.** A report or export over a period (the compliance reports and the
  query CSV export) is either complete or refused: when it is not scoped to a datasource, it runs
  only if the zone reaches every datasource of the organization, and otherwise answers **403
  `NETWORK_ZONE_INCOMPLETE_SCOPE`**. Scope it to a reachable datasource to run it. A report is
  never silently shortened.
- **Environment changes.** Creating a datasource in, or moving one into, an environment the zone
  cannot reach (`UNSET` included) is refused with **403 `NETWORK_ZONE_ENVIRONMENT_NOT_REACHABLE`**.
- **WebSocket.** `/ws` frames a client sends are classified by the address of the upgrade request,
  captured at the handshake, so a socket opened from one network keeps that network for its
  lifetime. Messages the server pushes are decided per socket by the same address (#1536): a push
  about a query (status, review requests and decisions, execution, AI analysis, estimates,
  predictions, comments), a request group, a JIT access request or a schema change promotion goes
  only to the sockets whose zone reaches every datasource it touches, so a reviewer's tab opened
  from the wrong network stays silent while the same reviewer's tab inside the zone still gets it.
  A query watch is checked on every push. A collaboration room re-checks each member before it
  relays an edit to or from it, at most every 30 seconds per member, and evicts a member that is no
  longer in zone with `collab.denied`; the check runs only when a frame flows, so a member of an
  idle room is evicted on the next relay. A push that cannot be decided is not sent to that socket.
- **API keys and MCP.** A request authenticated with an API key is bound like a session. So are
  MCP tool calls: the stateless transport runs each tool on the request thread, so a tool reaching
  an out-of-zone datasource answers like a missing record.
- **Execution.** Executing an approved query or request group, and a break-glass execution, are
  bound like every other write: from the wrong network they answer 404 and nothing runs.
- **Deliberately not guarded.** Only removing a person's standing access is allowed from any
  network: revoking a user or group grant, revoking a JIT grant and removing a datasource
  reviewer. Taking access away must never depend on where the administrator sits. Every other
  write stays bound to the zone, including deactivating a datasource, cancelling or rejecting a
  request, deleting a policy and running a deployment's linked queries. These reads are exempt
  too, by name in `NetworkZoneRules`: datasource name and id lookups (`findRef`,
  `findActiveRefsByOrganization`, `findRefsByAiConfigId`, `countsByAiConfigIds`,
  `findActiveAiAnalysisAiConfigIdsByOrganization`, `findByCredentialReference`), the guard's own
  scope lookups (`findScope`, `findScopesByOrganization`), `findDirectRefFor` (which direct
  permission an ended access request leaves behind, so that a revoke works from any network),
  `mergeContributions` (a pure merge of
  permissions already read through guarded methods), the API-connector listings of JIT access
  requests (connectors, not datasources), and the scheduler's id scans, which never run on a
  client request. Some of them feed views that show datasource names; see *Not covered*.
- **Denials are logged, not audited.** Every zone denial is logged at WARN with the user,
  organization, client address, zone and target, at most one line every 10 seconds **per
  organization**; the next line for that organization says how many were left out, so one
  organization's denials never hide another's. The zone name is admin-supplied and is logged with
  control characters replaced and its length capped. Denials deliberately write no audit row:
  anyone on an unlisted network could otherwise fill the append-only audit log with one row per
  probe (#1541). When the client address cannot be read at all (forwarded headers applied in
  front of the application without the peer valve), a WARN is logged at most once a minute.
- **Results of writes.** The guard sits outside the transaction advisor, so a result it refuses
  has already been committed. Every write therefore names what it touches in its arguments, which
  are checked before the call; a write whose *result* is refused means an argument was missed, and
  it is logged at ERROR naming the method so the gap shows up in production.
- **Not covered.** The guard sees only the services above. These read datasource-scoped data
  through their own paths and are **not** restricted by a zone: behavior anomalies, access
  attestation campaigns, AI query explanations, deployment pipelines bound to a datasource,
  dashboards, and schema change sets — a change set's statements are authored DDL rather than
  data read from a datasource, and it spans every environment of its pipeline, so it can be
  listed, read and edited from any network; promoting it to an environment is bound to the zone
  of that environment's datasource. A drift finding is judged by the datasource it was observed
  on, not by its baseline: under the previous-environment and baseline-environment baselines its
  expected value is another environment's schema, which a reachable finding shows even when that
  environment's datasource is out of zone (a scan does not record the baseline datasource). Saved query
  templates are not restricted either: a template names a datasource and holds SQL text, and it
  can be read and edited from any network, though running it is bound to the zone like any other
  query. These `/ws` pushes go to every open socket of the recipient whatever its network:
  `notification.created` (the notification's id, type, query id and time — the inbox it refreshes
  is itself not covered), `anomaly.detected`, `attestation.campaign_opened` and
  `deployment.status_changed`. A settings change reaches requests and pushes on other nodes only
  after their 30-second settings cache expires; a collaboration member re-verified just before
  that can stay trusted for up to another 30 seconds. The following still show datasource **names** (not data) from any network: per-user data-budget
  usage, the grant-usage report, the notification inbox, the audit log and the configuration
  checkup's review-coverage checks (#1463). Its checks on datasource errors, read replicas and
  drivers (#1464) read the zone-filtered datasource list instead: for a caller
  bound by a zone they pass over a datasource the zone does not reach. A query resubmitted to
  another datasource shows its original's id and status, even when the original's datasource is out
  of zone (#1456). None of these runs a
  query or returns its rows. Do not rely on a zone to hide them from a network.
- **Platform administrators.** An administrator with no organization is not bound by any
  organization's zones, `restrict_admins` included.
- **Zones follow the environment label.** A datasource is in a zone because of its `environment`
  value and nothing else; AccessFlow does not check which network the database itself sits on. A
  production database registered as `DEVELOPMENT` is reachable from the development zone.
- **`restrict_admins` is not a control over administrators.** With it on, an administrator sees
  only the zone's datasources, but a `NETWORK_ZONE_MANAGE` holder can still change the zones from
  any network, and the audit log and organization settings stay readable. Treat zones as a
  guard against mistakes and against users on the wrong network, not as a boundary an
  administrator cannot cross.
- **Precondition.** Behind a reverse proxy, every proxy hop must be listed as a trusted proxy, and
  the proxy must append the client address to `X-Forwarded-For`. A proxy that is not listed makes
  every request carry the proxy's own address and fall into one zone (or none). A listed proxy is
  never itself the client: when it sends no `X-Forwarded-For`, when every hop in it is a trusted
  proxy, or when the hop is not an IP address, the client is unknown and nothing is reachable —
  so a load balancer that does not set the header (L4, or one that sends only `Forwarded`) must
  not be listed, or every request through it is denied. `GET /network-zone/me` shows the
  address a request was classified by.
- **Scope.** The restriction applies only on an authenticated HTTP request thread. Scheduled jobs,
  asynchronous listeners (AI analysis, notifications) and already-approved scheduled runs have no
  client network and are not restricted — a query approved from the right network still runs on
  schedule. The decision is computed once per request.
- **Fail closed.** A stored settings row that no longer compiles is treated as enabled with nothing
  reachable. Settings are cached per organization for 30 seconds; another replica picks a change
  up within that window.
- **Audit.** `NETWORK_ZONE_SETTINGS_UPDATED` carries the whole configuration before and after.
  `GET /network-zone/me` shows a user how their request was classified.
- **When a settings save fails.** `NETWORK_ZONE_SETTINGS_UPDATED` is written before the save commits,
  so a save whose audit row cannot be written is not saved. The audit log commits on its own
  connection, so a save that is then rolled back is answered by a
  `NETWORK_ZONE_SETTINGS_UPDATE_REVERTED` row carrying the attempted settings (#1541). The two commits
  are not atomic, so after a failure at that moment trust the stored settings, not the trail:
  - The connection is lost during `COMMIT`: AccessFlow treats the save as rolled back and writes the
    `REVERTED` row, although the database may have committed it. The row looks like any other.
  - The transaction manager cannot tell the outcome, or the `REVERTED` row cannot be written: there is
    no second row, only an ERROR log line.
  - The process dies between the two commits, or the audit connection is lost while the first row
    commits: the `UPDATED` row can stay with no second row and no such log line.
- **Connections.** `NetworkZoneConnectionService.callAs` runs work as a client captured at a
  WebSocket handshake. It *replaces* any zone of an HTTP request on the same thread rather than
  narrowing it, so it is only called where no request is in flight (`realtime` frame handling).

### Data change ledger (#1656)

A datasource can keep the row values an `UPDATE` or `DELETE` changed. That makes AccessFlow hold
customer data it otherwise never sees, so it is off by default, set per datasource, and turning it on
asks for confirmation. How it records is in
[05-backend.md → Data change ledger](05-backend.md#data-change-ledger-1656).

- **At rest.** Row values are encrypted (AES-256-GCM under `ENCRYPTION_KEY`) in chunks of at most 100
  rows. In the clear are the table name, the operation, the row count and the column names. Records are
  deleted when their retention ends (1–3650 days, fixed when recorded), or earlier by a purge (below).
- **Masking.** Values are masked before they are stored, with the masking policies and
  `restricted_columns` that applied to the submitter. A column in `denied_columns` is left out of the
  record: not even its name, a `NULL` in it or the fact that it changed is kept.
  The real value of a masked column never reaches the ledger, so no reader, administrator or holder of
  the key can recover it, and a later policy change does not alter a record. Whether a masked value
  changed is recorded and shown.
- **Who sees it.** Anyone who may read the query sees that rows changed. The values follow the query's
  results: the submitter or a `QUERY_ADMIN` holder. The submitter also needs `can_read` on the
  datasource when they look, otherwise `UPDATE … SET x = x` would let a write-only user read rows, and
  gets no more than a query would give them: their row limit applies to each recorded statement and
  every page spends their data budget, which also cuts a page it does not cover in full.
- **Fail closed.** If the settings cannot be read, the statement does not run. If the record cannot be
  stored, the change is rolled back. `reject_unrecordable` (on by default) refuses what cannot be
  recorded, upserts, `REPLACE` and `MERGE` included. What the statement's text already shows is refused
  at submission, so no reviewer is asked (#1683); the execution checks again. Every change of a table
  that cannot roll back (MyISAM, for example) is refused too, before it runs. When
  `reject_unrecordable` is off, a change that cannot be recorded runs and leaves an entry with the reason instead of values. On a table that cannot roll
  back, that entry is lost, and the change is not, if the record cannot be stored. What the ledger never
  looks at (below) leaves no entry at all.
- **Audit.** `CHANGE_LEDGER_SETTINGS_UPDATED` carries the old and new settings.
  `DATA_CHANGE_VALUES_READ` is written for every page with values that someone other than the submitter
  reads, and without that row the values are not returned. The submitter's own pages are not audited:
  they count towards the data budget like the results of a query.
  The values themselves never reach `audit_log`.
- **When a settings save fails.** `CHANGE_LEDGER_SETTINGS_UPDATED` is written before the save commits,
  so a save whose audit row cannot be written is not saved. The audit log commits on its own
  connection, so a save that is then rolled back is answered by a
  `CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED` row carrying the attempted settings (#1679). The two commits
  are not atomic, so after a failure at that moment trust the stored settings, not the trail:
  - The connection is lost during `COMMIT`: AccessFlow treats the save as rolled back and writes the
    `REVERTED` row, although the database may have committed it. The row looks like any other.
  - The transaction manager cannot tell the outcome, or the `REVERTED` row cannot be written: there is
    no second row, only an ERROR log line.
  - The process dies between the two commits, or the audit connection is lost while the first row
    commits: the `UPDATED` row can stay with no second row and no such log line.
- **Purging early (#1680).** A `RETENTION_POLICY_MANAGE` holder can delete recorded values of a
  datasource before their retention ends, by table, time range and query. The page also needs
  `DATASOURCE_MANAGE`, as all datasource settings do. The API does not, and it accepts an API key like
  other admin endpoints; the audit row then names the key. A purge destroys evidence, so:
  - The entry stays and shows that its values were purged, and when. Its table, operation, row count and
    column names stay too.
  - `DATA_CHANGE_VALUES_PURGED` records who, when, the filter, the counts and a required reason — never
    the values. Without that row nothing is deleted. It is written before the commit, with the same
    limits as a settings save: a purge that is rolled back is answered by
    `DATA_CHANGE_VALUES_PURGE_REVERTED`.
  - The permission is not tied to who made a change: a holder can purge the record of their own. The
    control is the audit row, which the application can write but not change or delete.
  - The reason is free text in an insert-only log. Do not put the person's data in it.
  - It removes the rows from AccessFlow's database only. Backups and snapshots of it keep them for as
    long as you keep those, and a browser that already loaded a page of values can show it until
    it is reloaded.
- **After a right-to-erasure run.** The run does not purge the ledger. Its audit row lists, per recorded
  table name, how many entries still hold values (`change_ledger_entries`), and says so when they could
  not be counted (`change_ledger_check_failed`). To finish the erasure in the ledger, purge those tables
  (*Datasource settings → Change ledger → Delete recorded values early*).
  - That deletes the recorded values of everyone in them: there is no filter for one person.
  - The list can name a table of another schema, because it compares the last part of the name only. It
    misses a change made through a view, or directly on a partition or child table, which is recorded
    under that name.
  - The ledger is not the only place in AccessFlow that can hold the person's data. Neither the run nor
    the purge touches the SQL text of past queries or their stored results (`query_request_results`).

  Why the run does not purge by itself is in
  [05-backend.md → Data change ledger](05-backend.md#change-ledger-purge).

**Not covered.**

- Right-to-erasure and retention runs of the `lifecycle` module are never recorded. They do not remove
  values the ledger already holds either: those stay until their own retention ends or they are purged
  (above). Choose `retention_days` with that in mind.
- Plain `INSERT`, `CALL`, DDL including `TRUNCATE`, rows changed by triggers or cascades, and changes
  made outside AccessFlow.
- Request groups. With `reject_unrecordable` on, a group with an `UPDATE` or `DELETE` is refused when it
  is submitted; in a break-glass group, that member fails when it runs.
- Every engine other than PostgreSQL, MySQL and MariaDB.
- The ledger is a record for people, not tamper-evident: rows are not chained like `audit_log`.

### External decision hook trust model (#945)

The decision hook lets an operator plug their own decision logic into routing over outbound HTTP
(mechanics: [docs/05-backend.md → External decision hook](05-backend.md#external-decision-hook-945)).
It sits inside the enforcement path, so its trust model is spelled out here.

**What the hook is trusted to do.** Add friction, never remove it. Its vocabulary is `ALLOW`,
`ESCALATE`, `REQUIRE_APPROVALS` and `REJECT`; there is no approve, and `REQUIRE_APPROVALS` is clamped
to the review plan's minimum, so no answer can lower the number of approvals a query needs. `ALLOW`
only means "no objection" — the grant fast path and the review plan still decide. A compromised or
misconfigured endpoint can therefore at worst reject or delay queries; it can never approve one.

**What it is not trusted with.** It runs only when no local routing policy matched, so it can never
override an explicit policy. It is never consulted on the AI-failure path, and never after a
bytes-scanned cap or data budget has already refused the query. It is not an authorization source:
the self-approval ban, reviewer eligibility and every proxy guard at execution are untouched.

**Fail closed.** Every failure — timeout, transport error, non-2xx (redirects are not followed),
oversized or unparseable body, missing or wrong response signature, a `request_id` that does not
echo the request, an unknown decision, an address refused at call time, an open circuit breaker —
counts as `FAILED` and sends the query to human review with every auto-approve path suppressed. None
of them means "allow". A dead endpoint therefore degrades AccessFlow to "everything that the hook
covers needs a person", which is the safe direction.

**Integrity in both directions.** Requests are signed with `X-AccessFlow-Signature: sha256=<HMAC>`
over the raw body — the notification-webhook contract, so the endpoint verifies it the way it already
verifies webhooks. Responses must be signed with the same secret over their raw body and must echo
the request's random `request_id`; AccessFlow verifies the signature in constant time before parsing,
so a network attacker cannot forge or replay an answer. The secret is 32–512 characters, stored
AES-256-GCM encrypted (`decision_hooks.secret_encrypted`, `@JsonIgnore`), write-only in the API
(`secret_configured` only) and never written to a log or an audit row.

**Disclosure.** The payload carries identity, datasource, query type, referenced tables, the AI
verdict, the cost estimate and client context — so `ROUTING_POLICY_MANAGE`, which manages hooks,
now also decides where submitter data such as email, client IP and user agent is sent. Grant it to a
custom role with that in mind; every create and update is audited with the endpoint's origin
(`endpoint_origin`, never the full URL). It does **not** carry the SQL text unless the hook has
`include_sql` on: the SQL can contain literal values, and sending them to a third-party endpoint is a
disclosure the operator must choose, not inherit.

**SSRF.** The endpoint URL is admin-supplied and called from inside the deployment's network. By
default `DecisionHookUrlGuard` requires `https://` with a host and no user-info or fragment, and
refuses hosts that are, or resolve to, loopback, unspecified, private (RFC 1918), link-local, cloud
metadata, CGNAT (`100.64.0.0/10`), benchmarking, reserved, multicast or unique-local IPv6 addresses,
also when embedded in IPv4-mapped, IPv4-compatible, NAT64 or 6to4 IPv6 forms. The check runs at
save time (422 `DECISION_HOOK_INVALID`) and again after DNS resolution on every call
(`SSRF_BLOCKED`, which fails closed). Redirects are never followed, so an allowed endpoint cannot
bounce the call to a refused one. The residual gap is DNS rebinding between the call-time lookup and
the HTTP client's own connection; operators who need a hard guarantee should also restrict egress at
the network layer.

`ACCESSFLOW_WORKFLOW_DECISION_HOOK_ALLOW_PRIVATE_NETWORK=true` is the expected setup for an
in-cluster policy service or an OPA sidecar (`http://localhost:8181`). It admits plain `http://` and
every address **except** two categories — loopback, private, CGNAT and unique-local targets, and
also unspecified, reserved and multicast ones. It does **not** admit link-local addresses or the
cloud metadata endpoints (`169.254.169.254`, `100.100.100.200`, `fd00:ec2::254`, `fd20:ce::254`,
`metadata.google.internal`): those are refused whatever the switch says. Before #1332 the switch
skipped every address check, so a deployment that had it on could be pointed at the metadata
endpoint; a hook saved against such an address now fails closed with `SSRF_BLOCKED`. The address
ranges come from the shared classifier — see
[Outbound address policy](#outbound-address-policy-1332).

**Availability.** Each call is bounded by the hook's `timeout_ms` (100–10000). A per-hook circuit
breaker opens after `circuit-failure-threshold` consecutive failures and fails every consult closed
without a call for `circuit-open-duration`, so a dead endpoint cannot stall every submission.

### Calling application (#938)

Every request can be attributed to the **application** that made it — recorded as
`application_name` + `application_name_source` on `query_requests` and in the metadata of every
audit row the request writes (`security.api.RequestApplicationService`,
`security.internal.ApplicationAuditMetadataContributor`). Two sources, with different trust:

- **`API_KEY` — trustworthy.** The optional `application_name` stored on the API key that
  authenticated the request. A caller cannot forge it without the key, and it always wins: the
  holder of a named key cannot relabel itself with the header. Set at issue time only; a rotation
  inherits it.
- **`HEADER` — untrusted.** The `X-AccessFlow-Application` request header, used only when the key
  names no application or the caller has a JWT session. It is entirely client-controlled: the value
  is trimmed, dropped when blank or containing control characters (no log / CSV / CEF injection), and
  truncated to 100 characters, and the UI labels it *Untrusted* on the query detail and audit log.
  Spring Security's firewall refuses most control characters before the application sees the
  value, by throwing when the header is read; `DefaultRequestApplicationService` takes that as
  the same dropped value, so the request is served and the text reaches neither the row nor a log.
  Not on `/mcp`, nor on the `/ws` handshake: both read every header of a request before anything
  else happens, so a value the firewall refuses there refuses the request
  (`400 REQUEST_REJECTED`).

This is **identification and audit only** — not an authorization dimension and not a routing
operand. Should a future routing condition read it, it must follow the `cicd_origin` precedent above:
a `HEADER` source must never be the sole basis of a permissive `AUTO_APPROVE`, and the leaf must fail
closed on a missing or header-sourced value.

### Lifecycle pseudonymization & salt rotation (AF-499)

A `PSEUDONYMIZE` retention policy applies an **irreversible** read-time transform to its target
columns, enforced through the same post-fetch `ColumnMasker` as masking policies (the proxy returns
transformed values; the raw data is never sent over the wire).

A retention policy or erasure request can only name a datasource of its own organization: the id
is checked when it is written and again before a run deletes anything, and policies are read by
organization and datasource together. An erasure request names a data subject, so it is read by id
only by the user who submitted it: a reviewer sees it in the review queue while it awaits their
decision, and the read answers anyone else with the 404 of an id that does not exist. The audit
log is a separate record and keeps the subject and the requester of every request for holders of
`AUDIT_LOG_VIEW`. See [docs/05-backend.md](05-backend.md) → "Data Lifecycle Manager".

- **Per-org salt.** `SHA256_SALTED` / `TOKENIZATION` transforms are salted with a per-organization
  secret held in `lifecycle_salt`, **AES-256-GCM encrypted** at rest (`CredentialEncryptionService`)
  and `@JsonIgnore`d — it is never serialized in any response. The plaintext salt is only ever passed
  to the masker as a transform parameter.
- **Rotation is one-way.** `LifecycleSaltService.rotate` issues a fresh salt and bumps `version`;
  values already hashed under a previous salt **stay hashed** and cannot be recovered — that
  irreversibility is the point. Rotating changes the digest of future reads, not the meaning of past
  ones.
- **Forget-but-keep-aggregates.** Pseudonymization preserves row presence, so counts and aggregates
  survive while the PII itself is irreversibly transformed.

---

## Database Credential Security

- Customer DB credentials stored in `datasource.password_encrypted` as AES-256-GCM ciphertext
- Encryption key: `ENCRYPTION_KEY` env var (32-byte hex) — never stored in database
- `password_encrypted` is **excluded from all API serialization** (`@JsonIgnore`)
- Credentials are decrypted only inside the `QueryProxyService` at JDBC pool creation time
- The decrypted password is passed directly to HikariCP and not retained in application memory beyond pool initialization
- A dedicated low-privilege service account is recommended on each customer database (SELECT only, or specific table grants matching `allowed_tables` and withholding what `denied_tables` / `denied_schemas` cover)

### Credentials in connection URLs (#1520)

`datasources.jdbc_url_override` and `datasource_read_replicas.jdbc_url` are stored as plain text,
next to the encrypted `password_encrypted`. A password typed into one of them would sit in the
database unencrypted, so connection URLs are not allowed to carry credentials at all:

- **Detection** — `core.api.JdbcUrlCredentials`, one pure JDK class shared by the write path,
  the response mapping and the replica pool label used in logs, the health dashboard and the
  `DATASOURCE_REPLICA_FALLBACK` audit row (the SPA mirrors it in `src/utils/jdbcUrlCredentials.ts`).
  A credential is the password of a `scheme://user:password@host` userinfo (any scheme — `jdbc:…`,
  `bolt://`, `neo4j+s://`, `mongodb+srv://`, `https://`; an `@` inside the password is covered,
  the last `@` before the path ends it), Oracle's `jdbc:oracle:thin:user/password@`, or the value
  of a parameter after `?`, `&`, `;`, `(`, `,`, `:` or `/` whose name — lower-cased, with `_`, `-`
  and `.` removed — contains `password`, `passwd`, `pwd`, `secret`, `credential`, `apikey`, `token`,
  `privatekey`, `accesskey`, `passphrase`, `passcode`, `pvtkey` (BigQuery's `OAuthPvtKey`) or
  `keyvaultproviderclientkey` (SQL Server; its plain `clientKey` is a file location and passes), or
  is Teradata's `LOGDATA`. Two kinds of parameter are settings rather than secrets and pass:
  a name ending in `file`, `path`, `url`, `uri`, `type`, `class`, `classname`, `callback`, `encoding`,
  `charset`, `provider`, `mode`, `method` or `plugin` (`private_key_file`,
  `passwordCharacterEncoding`, `sslpasswordcallback`, `credentialType`, `CredentialsProvider`),
  and a value that is empty, a flag (`true`, `false`, `on`, `off` — `useDefaultGSSCredential=true`)
  or a token kind (`access_token`, `id_token` — `OIDC_TOKEN=id_token`). A username alone is not a
  credential. `,`, `:` and `/` start a parameter only before the first `?` or `;`, for the drivers
  that put parameters in the path; after it they belong to a value, so `?password=a,b` is one
  password and `?sessionVariables=a=1,default_password_lifetime=0` is none. In the path, a value
  ends at `;` after a `:` (DB2: `…/SAMPLE:password=…;user=…;`), otherwise at the next `,` outside
  single quotes (Teradata: `…/USER=…,PASSWORD=…`), and at `)` inside parentheses (MySQL:
  `//(host=…,password=…)/db`). A submitted URL that contains the literal `<redacted>` counts as
  carrying one, which is why only an exact echo of the stored, masked URL gets through (below). Not
  detected: a raw `/`, `?`, `#` or `;` inside a userinfo password, and a raw `&` inside a parameter
  value — such a URL is malformed unless percent-encoded, and percent-encoded secrets are detected. Also
  not detected: a path parameter after a raw `?` or `;` inside another path value; a parameter after
  a `,` in the query string, which the Neo4j JDBC 4.x driver accepts (`?user=…,password=…`); and the
  userinfo password of a later host when an earlier one has only a username
  (`//u1@h1,u2:p2@h2`). After `?`, `&` or `;` a `(` or `)` is part of the value, wherever it stands
  (`?password=(x)`), and the mask runs to the next `&` or `;`. After `(` a value ends at the first
  `)`, and an empty one (`(PASSWORD=)`) is no credential; a `(` inside it extends the mask to the
  next `&` or `;`, or to the end of the URL. A raw `;` in a parameter value, and a raw `)` in a
  value that follows `(`, are detected but end the mask early, so a read shows the rest of that
  value.
- **Write** — `DatasourceAdminServiceImpl` refuses a credential on create and update with 422
  `DATASOURCE_URL_CONTAINS_CREDENTIALS` and a `field`, never the value. It is the one chokepoint,
  so the UI, the REST API, the Terraform provider and the bootstrap reconciler all get the refusal.
  One exception keeps forms working: a submitted URL equal to the **masked form of the stored URL**
  (for a replica, matched by `id`) keeps the stored value unchanged. `POST …/test-replica` applies
  the same substitution, so testing a masked replica row connects with the stored URL. That
  endpoint sends a replica's stored password to the replica's stored URL only: any other URL
  without a password in the same request is refused (`422 DATASOURCE_REPLICA_PASSWORD_REQUIRED`)
  before a connection is opened, so the test cannot be pointed at another host to collect a
  password the caller never saw.
- **Read** — `DatasourceResponse` returns connection URLs only to `DATASOURCE_MANAGE` holders, with
  every credential replaced by `<redacted>`. Grantees, and `QUERY_ADMIN` holders without
  `DATASOURCE_MANAGE`, get no `jdbc_url_override` and an empty `read_replicas` list. Masking is in
  the web layer only: `core.api.DatasourceView` still carries the stored value, which the proxy
  needs to connect and the bootstrap reconciler fingerprints.
- **MongoDB** — a `mongodb+srv://` or replica-set override cannot be expressed with host/port
  fields, so the MongoDB engine (1.0.14+) merges the datasource's `username` and password into an
  override that has no userinfo, percent-encoded, at connect time only; the stored URL stays
  credential-free. An override that already has userinfo is used as written.

Rows written before this rule keep working. To find them, run on the AccessFlow database:

```sql
SELECT 'datasource' AS kind, id, name AS label FROM datasources
 WHERE jdbc_url_override ~* '://[^/?#@[:space:]:;]*:[^/?#[:space:];]+@|^jdbc:oracle:[a-z0-9]+:[^/@:[:space:]]+/[^[:space:]]+@'
    OR regexp_replace(lower(jdbc_url_override), '[_.-]', '', 'g') ~ '[?&;(,:/][[:space:]]*[a-z0-9]*(password|passwd|pwd|secret|credential|apikey|token|privatekey|accesskey|passphrase|passcode|pvtkey|keyvaultproviderclientkey|logdata)[a-z0-9]*[[:space:]]*=[[:space:]]*[^[:space:]]'
UNION ALL
SELECT 'read_replica', r.id, d.name FROM datasource_read_replicas r JOIN datasources d ON d.id = r.datasource_id
 WHERE r.jdbc_url ~* '://[^/?#@[:space:]:;]*:[^/?#[:space:];]+@|^jdbc:oracle:[a-z0-9]+:[^/@:[:space:]]+/[^[:space:]]+@'
    OR regexp_replace(lower(r.jdbc_url), '[_.-]', '', 'g') ~ '[?&;(,:/][[:space:]]*[a-z0-9]*(password|passwd|pwd|secret|credential|apikey|token|privatekey|accesskey|passphrase|passcode|pvtkey|keyvaultproviderclientkey|logdata)[a-z0-9]*[[:space:]]*=[[:space:]]*[^[:space:]]';
```

The query is deliberately broader than the detector: it normalises parameter names the same way but
skips the setting-name and setting-value exclusions and the rule on where `,`, `:` and `/` count,
so it can list a row the detector would
accept — review each hit rather than trusting an empty list blindly. For each row it returns: move the password into the password field, save the URL without
it, and **rotate that password on the target database** — it has been stored in clear text and, before
this fix, was readable by every user with a grant on the datasource.

### External secret stores (AF-448)

High-security deployments can keep datasource credentials in an external secret manager instead
of the local AES layer. When a provider is enabled (`accessflow.secrets.*` — see
[docs/09-deployment.md → Secrets Manager](09-deployment.md)), the datasource credential fields
(`password`, each `read_replicas[].password`, `api_key`, `private_key_passphrase`) accept a **secret reference** that is stored
verbatim in the credential column and resolved through the store at credential-use time:

| Provider | Reference syntax | Resolution |
|----------|------------------|------------|
| HashiCorp Vault | `vault:<mount>/<path>#<field>` | KV v2 (default) reads `<mount>/data/<path>` and extracts `data.data.<field>`; KV v1 reads `<mount>/<path>`. Auth: static token, AppRole (renewed by spring-vault's session manager), or Kubernetes service-account JWT. |
| AWS Secrets Manager | `aws:<name-or-arn>[#jsonField]` | `GetSecretValue` on the `SecretId`; without `#jsonField` the whole `SecretString` is the value, with it the string is parsed as a JSON object. Credentials via the SDK default chain (env vars, IRSA, instance profile) or explicit static keys. |
| Azure Key Vault | `azure:<secret-name>` | Latest version of the named secret from the configured vault URL. Credentials via `DefaultAzureCredential` (workload/managed identity) or an explicit client-secret credential. |

Semantics and guarantees:

- **Detection is by prefix** — AES-GCM ciphertext is Base64 and can never contain `:`, so a
  stored value with a lowercase `vault:` / `aws:` / `azure:` prefix is never ciphertext. Anything
  else is encrypted locally exactly as before (the local AES layer remains the default and
  fallback). The prefix is the only marker, so a **raw password that itself starts with one of
  the three prefixes is read as a reference** and cannot be stored: with that provider disabled
  the save is refused (`400 SECRET_PROVIDER_DISABLED`), with a malformed remainder it is refused
  (`400 INVALID_SECRET_REFERENCE`), and otherwise it is saved unencrypted as a reference that
  fails at first use. Because the text after the prefix may therefore be a password, no failure
  path echoes it: the error detail, the log line and the audit row name the provider and show
  the rest as `<redacted>`.
- **Resolve-at-use, never cached.** References are resolved at JDBC pool init, native-engine
  client construction, test-connection, and schema introspection. The resolved plaintext follows
  the same drop-after-pool-init discipline as decryption (Security rule #4); AccessFlow never
  caches resolved secret values. Provider auth tokens are managed and refreshed by the SDKs.
- **Write-time validation.** Saving a datasource with a malformed reference returns
  `400 INVALID_SECRET_REFERENCE`; a reference to a provider that is not enabled returns
  `400 SECRET_PROVIDER_DISABLED`. Store failures at use time surface as
  `502 SECRET_RESOLUTION_FAILED`.
- **Every external resolve is audited** — a `DATASOURCE_SECRET_RESOLVED` row carries the provider
  and the reference (a store path the store has just resolved, never the secret value). A
  `DATASOURCE_SECRET_RESOLUTION_FAILED` row carries the provider, `reference` as
  `<provider>:<redacted>`, and an `error` that names the kind of failure and the store client's
  exception classes — never the path, the field or the store's own message, which can quote
  either (or, for a secret that is not the expected JSON, its value). The owning datasource or
  connector is on the row; the same applies to the `API_CONNECTOR_SECRET_*` rows and to the
  `ERROR` log line.
- **Rotation caveat.** Rotating the secret in the external store does not restart live
  connection pools — the new value is picked up on the next pool creation (credential change,
  pool eviction, or restart). Re-save or test the datasource to force a refresh.
- **API connectors (#1018).** The same grammar, validation and storage rule apply to every
  write-only API connector secret: each `credentials` value, `oauth2_client_secret`,
  `oauth2_refresh_token`, `oauth2_password` and `mtls_client_key`. A connector reference is resolved
  where the secret is used — `credentials` values on every execution, OAuth2 secrets on every token
  fetch, the mTLS key on every TLS context build — never cached by the connector, and audited on the connector as `API_CONNECTOR_SECRET_RESOLVED` /
  `API_CONNECTOR_SECRET_RESOLUTION_FAILED`. A store failure fails the request closed; the value
  never appears in the error. For a referenced mTLS key the key/certificate match is checked at
  first use, and a rotated key is picked up when the cached TLS context expires
  (`ACCESSFLOW_APIGOV_MTLS_CONTEXT_TTL`).

---

## API Access Governance security (AF-500)

The `apigov` module governs outbound API calls (REST / SOAP / GraphQL / gRPC) with the same security
posture as the query proxy:

- **Auth-secret encryption.** For the header-based methods (API key, bearer token, basic
  user/pass, custom header) a connector's auth material is supplied as a credential map,
  serialized and AES-256-GCM encrypted via `CredentialEncryptionService` into
  `api_connectors.auth_credentials_encrypted`. The column is `@JsonIgnore`; read DTOs expose only
  `auth_method` + a `has_credentials` boolean — the secret is never returned. On the call path it is
  decrypted inside `ApiExecutionService` at call time and passed straight to the outbound HTTP
  client; test connection and the credential-age check also decrypt the blob, only to find and
  resolve secret references, and never send or return a value.
  OAuth2 secrets and the mTLS key have their own encrypted columns (the two bullets below). Any of
  these secrets may be a secret reference instead of a value — see
  [External secret stores](#external-secret-stores-af-448) → *API connectors (#1018)*.
- **Supported auth methods** (`api_auth_method`): `NONE`, `API_KEY`, `BEARER_TOKEN`, `BASIC`,
  `OAUTH2_CLIENT_CREDENTIALS`, `CUSTOM_HEADER`, `MTLS`.
- **mTLS client certificates (#1017).** An `MTLS` connector stores its PEM certificate chain in
  `mtls_client_cert_pem` (returned only as subject / SHA-256 fingerprint / `not_after`) and its private
  key AES-256-GCM encrypted in `mtls_client_key_encrypted` (`@JsonIgnore`, never returned). The pair is
  parsed and the key matched against the leaf on write (422 `API_CONNECTOR_MTLS_INVALID`).
  `ApiConnectorSslContextProvider` is the only place a connector `SSLContext` is built; the plaintext
  key exists only inside the in-memory `KeyStore` handed to the `KeyManagerFactory` and is never logged,
  audited or held on the entity. A connector with no usable material **fails closed** — execution
  marks the request `FAILED`, test connection and the health probe report failure; nothing is sent
  without the certificate. The schema fetch (upload, filter preview, scheduled refresh) presents the
  certificate and applies `tls_verify` too (#1406), but **only on the connector's base URL origin**
  (scheme, host, port): a schema URL anywhere else gets the default trust store and no certificate, so
  neither the certificate nor a trust-all handshake reaches an unrelated host; a same-origin fetch
  without material fails closed (`422 API_SCHEMA_FETCH_ERROR`, a recorded refresh error). mTLS does
  not cover the OAuth2 token endpoint or the gRPC TCP probe. `tls_verify = false` is honoured for every HTTP connector (no certificate or hostname
  verification, one `WARN` per context build).
- **No credentials among default headers.** `default_headers` are stored unencrypted and returned
  to everyone who can use the connector (the request editor shows them). Well-known credential
  headers (`Authorization`, `Proxy-Authorization`, `Cookie`, `X-API-Key` and similar) are refused
  there on create and update (`422 API_CONNECTOR_HEADER_NOT_ALLOWED`); one stored before the check
  is returned to callers without `API_CONNECTOR_MANAGE` as `***`. The name list cannot be complete:
  a credential under another header name is not detected.
- **A stored secret stays with its host.** A connector update that moves `base_url` or
  `oauth2_token_uri` to another origin (scheme, host or port) is refused with
  `422 API_CONNECTOR_SECRET_REQUIRED` unless the same request replaces or clears every stored secret
  that would be sent there (`credentials` and the OAuth2 secrets for the base URL, the OAuth2
  secrets for the token endpoint), so someone who can edit a connector but never saw its secret
  cannot have it delivered to a host of their choosing. The mTLS key and connector variables are
  not covered — see [docs/17 §1](17-api-governance.md#a-stored-secret-stays-with-its-host).
- **Credential age and rotation (#1019).** `credentials_rotated_at` records when a connector's
  secrets were last set, and the `API_CONNECTOR_SECRET_STALE` warning fires once per episode when
  secrets AccessFlow stores are older than `ACCESSFLOW_APIGOV_SECRET_MAX_AGE`. It is advisory: no
  request path reads it, a stale connector keeps working, and it has no PagerDuty trigger. Secrets
  held only as references are never stale. `POST /api-connectors/{id}/rotate-credentials` replaces
  secrets in one call, evicts the cached OAuth2 token and TLS context, and is audited as
  `API_CONNECTOR_CREDENTIALS_ROTATED` with the rotated field names only — never a value.
  Certificate expiry is shown on the read view (`mtls_cert_not_after`) but has no notification of
  its own.
- **Outbound OAuth2 token sourcing (#506).** For `OAUTH2_CLIENT_CREDENTIALS` connectors, AccessFlow
  fetches/caches/refreshes the upstream access token itself (grant types `CLIENT_CREDENTIALS` /
  `REFRESH_TOKEN` / `PASSWORD`; client auth `CLIENT_SECRET_BASIC` / `CLIENT_SECRET_POST`). The client
  secret, refresh token, and resource-owner password are AES-256-GCM encrypted at rest in dedicated
  `oauth2_*_encrypted` columns (`@JsonIgnore`, never returned — only `oauth2_*_configured` booleans
  are). The fetched access token is cached **encrypted** in Redis
  (`apigov:oauth2:token:<connectorId>`) with TTL = `expires_in − skew` and refreshed on expiry or a
  single upstream `401`. The token, secret, refresh token, and password are **never logged, audited,
  or serialized**; a real token fetch records only an `API_CONNECTOR_OAUTH2_TOKEN_REFRESHED` audit
  row (grant type only, no token).
- **Group-based access (AF-530).** An admin may grant a **user group** access to a connector
  (`api_connector_group_permissions`); members inherit it. The effective permission a submitter is
  checked against is the most-permissive union of their direct grant and every unexpired group grant —
  `can_*` OR-ed, `allowed_operations` unioned, `restricted_response_fields` intersected — computed by
  `EffectiveApiConnectorPermissionResolver`, the one component every connector enforcement point routes
  through (submit-time permission check, response-field masking, text-to-API access, admin visibility).
- **Response-field masking.** A submitter's effective `restricted_response_fields` (dot-paths) are
  redacted from the JSON response recursively (including through arrays and nested objects) via the
  shared `ColumnMasker` (FULL strategy) before the response snapshot is persisted — the unmasked body is
  never stored. Mirrors the query masking model and is keyed on the submitter's effective grant.
- **Response-size cap.** The executor reads at most `max_response_bytes` and flags `truncated`,
  bounding memory and exfiltration blast radius.
- **Connector rate limits and budgets are resource controls, not a safety boundary (#972, #973).**
  `ApiConnectorRateLimiter` **fails open**: when Redis is unreachable a governed call runs unmetered
  and a `WARN` is logged (at most one a minute) — the service-account limiter's decision (epic #867), because
  failing closed on a Redis blip would halt every governed call at once. Every such call is still
  permission-checked, reviewed and audited. This is the opposite of `DefaultAiRateLimiter`, which
  refuses the AI call (fails closed). Break-glass (`EMERGENCY_ACCESS`) bypasses the limiter entirely, though its
  calls still count toward usage and the budget. The monthly budget is an accounting control that
  **never blocks a call**: reaching it sends one admin notification a month and sets a routing fact,
  and only an `AUTO_REJECT` routing policy an admin creates on `budgetExhausted` turns it into a
  rejection — of new submissions only. (A used-up budget does halt a recurring series, #979.) Do not read either as a guarantee that an upstream is never
  called more often, or more expensively, than configured. Usage reporting
  (`GET /api-connectors/{id}/usage`) shows a non-admin only their own daily rows (the month-to-date
  spend stays connector-wide) and answers `404`, never `403`, to anyone without a grant on the
  connector. See [docs/17 §10](17-api-governance.md#10-rate-limits-quotas--call-budgets-epic-970).
- **A submitter can never approve their own API request.** Enforced in `DefaultApiReviewService`
  (`SelfApprovalNotAllowedException`, 403), exactly like the query-review / JIT / break-glass blocks.
- **Reviewers and admins may view any API request's detail + response snapshot** in their org —
  `DefaultApiRequestService.get`/`downloadResponse` allow the submitter, any `REVIEWER`, or any
  `ADMIN` (parity with the "View all query history" row); everyone else gets `404`. Viewing is not
  execution: `execute` stays submitter/admin and `cancel` stays submitter-only, so a reviewer can
  read a request from the review queue (`/reviews?tab=api`) without being able to run or cancel it. The
  one exception is an approved recurring series (#979), which any `API_REQUEST_REVIEW` holder may stop.
- **A recurring API request is rechecked before every call (#979).** One approval covers the series, and
  routing is not evaluated again, so the recheck is the only gate between that approval and each call. It
  uses current state (submitter, role, grant, connector, catalog, budget), fails closed, and a halt is
  final. A client cannot submit `submission_reason=RECURRING`, and neither a series nor an occurrence can
  be executed by hand.
- **A paginated fetch stays on the connector and stays masked (#980).** One approval covers every page of
  the call. A next link must keep the base URL's scheme, host and port and stay below its path, because the
  connector's credentials go with it and nobody reviewed it; `ApiCallExecutor` checks the origin again
  before sending. Joining pages at `items_path`
  removes the envelope that a JSON-path or schema-field mask names, so each such mask also applies relative
  to the items. A `REGEX` mask does not follow: it sees the joined items without their envelope, so review
  a connector's `REGEX` policies before setting `items_path`. An operation's config is visible to whoever
  can see its operations; changing it needs `API_CONNECTOR_MANAGE` and is audited
  (`API_CONNECTOR_PAGINATION_UPDATED/DELETED`). A connector default applies only to a catalog read sent as
  a `GET`, so it never repeats a write.
- **Break-glass parity.** Emergency access requires a per-user/per-connector `can_break_glass` grant
  (required for everyone, including admins), executes immediately through all guards, writes a
  prominent `API_REQUEST_BREAK_GLASS_EXECUTED` audit row, and opens a mandatory retro-review.
- **Dynamic-variable secrets (AF-613).** A connector variable of kind `HMAC` stores its shared key in
  `api_connector_variables.secret_encrypted`, AES-256-GCM encrypted via `CredentialEncryptionService`
  under the same rules as `auth_credentials_encrypted`: `@JsonIgnore`, never returned by a GET (the
  view exposes only `has_secret`), never logged, decrypted only inside the resolver at call time.
- **Resolved values are never persisted or logged.** The resolver cannot distinguish a signature
  (harmless) from a `CONSTANT` holding a shared secret (not harmless), so every resolved value is
  treated as sensitive: none reach `api_requests`, the response snapshot, or the logs. They are also
  scrubbed out of any upstream failure message before it lands in the persisted, reviewer-visible
  `error_message` — the JDK's `IOException` embeds the full URI, which may carry a `query:`-targeted
  signature.
- **No scripting.** Variable evaluation is template substitution plus a fixed function set only — no
  expression language, no `eval`, no user-supplied code — deliberately mirroring the engine plugins'
  rejection of server-side scripting (`$where`, Painless, CQL UDFs).
- **Single-pass substitution.** A resolved value is never re-scanned for further placeholders. This
  is the containment property behind per-request overrides: an override of `{{signingKey}}` stays
  eleven literal characters and can never expand into that variable's value.
- **CRLF rejection.** No resolved value — computed or submitter-supplied — may contain CR, LF or NUL.
  Any of them landing in a header is request splitting, and an override on a `header:`-targeted
  variable is the natural delivery mechanism. Rejected both at submit time (immediate 422) and in the
  resolver.
- **Overrides are deny-by-default.** Supplying a per-request override needs `can_override_variables`
  on the connector grant, a capability distinct from submitting and never conferred by a JIT access
  grant. A secret-bearing variable can never be marked overridable — enforced by the admin service
  *and* a database CHECK constraint, so the rule survives a manual data fix. A name outside the
  connector's overridable set is rejected with a single uniform message regardless of whether the
  variable is unknown, not overridable, or secret-bearing, so the set cannot be enumerated. Overrides
  are persisted and shown to reviewers, so an approval covers exactly what will execute; the resolved
  *outputs* (nonce, signature) are never surfaced.
- **Accepted gap: config TOCTOU.** A reviewer approves, an admin then edits the connector's
  variables, and the scheduled run executes against the new config. The identical gap already exists
  for `default_headers`, masking policies and auth credentials, so it is documented rather than fixed
  here alone; `API_CONNECTOR_VARIABLE_UPDATED` audit rows make the change traceable.
- **Replay copies input, never secrets (#886).** `POST /api-requests/{id}/replay` re-submits the
  stored path, headers, query params, body and overrides as a **new** request; the replay command has
  no field for connector credentials or resolved variable values, which are decrypted and resolved
  only when the new request executes. It is **submitter-only** (anyone else, `QUERY_VIEW_ALL`
  included, gets `404`), because nobody else can read the stored headers and body — a typed API key,
  say — and they must not be resent under another name. The new request is permission-checked for
  the replaying caller exactly as any submission is (admins exempt, as there), re-enters AI → routing → review, and keeps the self-approval ban; overrides the
  caller may no longer set are dropped. See [docs/17 §8](17-api-governance.md#8-replay--response-diff-epic-885).
- **Only the submitter reads a stored call back (#1456).** `GET /api-requests/{id}/composition`
  returns the caller's own headers, query parameters, body and form files, exactly as typed. It has
  no permission input: a reviewer, a `QUERY_VIEW_ALL` holder and an admin get the same `404` as for an
  unknown id. A reviewer who needs to see a header has to ask the submitter. An API key is
  refused with `403 API_REQUEST_COMPOSITION_SESSION_REQUIRED`, whatever the id: a key acts as its
  owner, and a `SERVICE_ACCOUNT_MANAGE` holder can issue one, which would let them read what a
  service account typed. A service account cannot sign in, so nobody can read its compositions back.
- **A resubmission link confers nothing (#1456).** The link of a resubmitted query or API request to
  its original is display data: no decision, routing or execution path reads it.
- **The response diff never unmasks (#887).** `GET /api-requests/{id}/diff` applies the detail
  view's visibility rule to **both** sides (submitter or `QUERY_VIEW_ALL`; otherwise `404`, never
  `403`, so it cannot probe for another user's runs), compares the already-masked stored snapshots,
  never re-masks, unmasks or calls the upstream API, and parses XML with the same hardened
  `SecureXmlParsers` as masking (no DOCTYPE, no external entities).
- **Outbound fetches (#893, #894, #1332).** apigov contacts admin-supplied addresses in three
  places: the governed call itself (`ApiCallExecutor`), the connector probe (`ApiConnectorProber`,
  behind *Test connection* and the opt-in `ApiConnectorHealthJob`) and the schema fetch
  (`SchemaSourceFetcher`, behind upload, the filter preview and the opt-in `ApiSchemaRefreshJob`;
  it carries the connector's TLS context only on the connector's own origin — #1406).
  All three apply the baseline [outbound address policy](#outbound-address-policy-1332) before
  connecting: a target that is, or resolves to, a loopback, unspecified or link-local address or a
  cloud metadata endpoint is refused, and none of them follows a redirect — the prober used to, and
  a `3xx` is now reported as the reachable response it is. There is deliberately **no private-range
  block** like the decision hook's: governing internal APIs is the product's core use case, so most
  connector base URLs and many schema URLs *are* private addresses. Within the private ranges the
  exposure is bounded by who can set the URLs — only a `PERM_API_CONNECTOR_MANAGE` holder can store
  a `source_url` or base URL. What a refusal looks like:
  - a refused governed call fails the request (`FAILED`) with the reason as its error message;
  - a refused probe is a failed probe;
  - a refused fetch is `ApiSchemaFetchException`.

  The OAuth2 token endpoint of an `OAUTH2_CLIENT_CREDENTIALS` connector is **not** behind this
  policy. The fetcher sets
  a 15 s connect and request timeout and rejects a document over 5 MiB — measured after the body
  has been read, so it is a size check, not a download cap. The prober sends no connector auth.
  The two jobs widen **cadence**, not **reach**. Both are opt-in per schema and per connector, skip
  inactive connectors, and keep their bounds (`timeout_ms` for the probe). Probe
  history (`GET /api-connectors/{id}/health`) is admin-only, because probe messages can name internal
  hosts. Operators who need a hard egress boundary should enforce it at the network layer. See
  [docs/17 §9](17-api-governance.md#9-schema-drift--connector-health-epic-890).

---

## Request chaining & grouping security (AF-501)

The `requestgroups` module bundles several query members (across possibly different datasources) and
API-call members (AF-500 connectors) into one grouped request. Bundling **never weakens** a member's
security posture — every per-member control still fires, and the group aggregates them conservatively:

- **Per-member permission validation at build/submit time.** Each member is validated against the
  submitter's permission for its target — `datasource_user_permissions` for a query member,
  `api_connector_user_permissions` (AF-500) for an API member. A user can only bundle a datasource /
  connector they are permitted to use; an un-permitted target is rejected (403), exactly as a
  standalone submission would be. Read/write classification is enforced per member. An API member
  goes through the checks of a standalone API request (`apigov.api.ApiCallAccessPolicy`): the
  catalog operation it names decides read or write, the operation allow-list applies, and the
  member must send the operation it names.
- **Break-glass requires every member target.** A break-glass group
  (`submission_reason = EMERGENCY_ACCESS`) requires a non-expired `can_break_glass` grant on **every**
  member target — datasources and connectors alike. A single member lacking it fails the whole group;
  the bundle cannot be used to smuggle one un-eligible target past emergency access. A `QUERY`
  member also needs the capability for its statement (`can_read`, `can_write` or `can_ddl`), as a
  standalone break-glass query does: the emergency waives review, never the capability, so a
  read-only grant with `can_break_glass` cannot write or run DDL through a group.
- **Union of approvers, satisfy every plan.** The group's eligible approvers = the **union** across all
  member plans, and the group reaches `APPROVED` only when **every** member plan's per-stage
  `min_approvals_required` is satisfied. No member's review policy is loosened by being grouped.
- **A submitter can never approve their own group.** Enforced at the service layer
  (`SelfApprovalNotAllowedException`, 403), exactly like the query-review / JIT / break-glass / API
  blocks. One decision is recorded per reviewer/stage covering the whole group.
- **Who can read a group (#1362).** `GET /request-groups/{id}` returns the whole bundle — every
  member's SQL or composed API request (headers and body included), its AI analysis, and the review
  decisions. It is readable by the submitter, a `QUERY_ADMIN` holder, and the group's reviewers:
  while the group is `PENDING_REVIEW`, anyone the decision guard itself would accept (review
  permission, an eligible approver or delegate, never a submitter identity), and afterwards anyone
  who recorded a decision on it. That last grant is by the decision row alone — it does not lapse
  when the group leaves review or the reviewer later loses `QUERY_REVIEW`, so a reviewer can always
  re-read what they decided on. A delegator whose delegate decided for them holds no decision row
  and gets no read access from it. Everyone else in the organization gets 403; another
  organization's group is 404.
- **Per-member masking & row-security still apply.** Each query member resolves and applies its
  datasource's masking + row-security directives at execution; each API member applies the connector's
  per-user response-field masking. The group does not bypass any member's data-protection control.
- **No distributed rollback — an APPROVED group is *not* atomic.** Members run in `sequence_order`; on
  the first failure (with `continue_on_error=false`) the run stops and the remaining members are
  `SKIPPED`, but **already-applied members stay** — there is no cross-target rollback (one cannot roll
  back a committed Postgres DDL because a later Mongo write failed). This is surfaced explicitly in the
  UI and docs so reviewers and submitters understand that approving a bundle is not a transaction.

---

## Deployment governance security (epic AF-682)

Deployments are the third governed request surface, and the one whose caller is a machine — see
[18-deployment-governance.md](18-deployment-governance.md) for the feature as a whole.

**Permissions.** Two, in the `DEPLOYMENT_GOVERNANCE`
group, seeded by `V151` (same `VARCHAR`-catalog convention as `V134`/`V146`/`V148`).
`DEPLOYMENT_PIPELINE_MANAGE` (held by `ADMIN`) gates pipeline / environment / freeze-window /
trigger-grant administration — since #688 it guards the whole `/api/v1/deployment-pipelines/**`
and `/api/v1/deployment-freeze-windows/**` admin surface, and since #691 also
`/api/v1/admin/deployment-routing-policies/**` (class-level `@PreAuthorize` on all three).
`DEPLOYMENT_REVIEW` (held by `ADMIN` and `REVIEWER`) is, since #691, an **active read-visibility
gate**: together with `QUERY_ADMIN` it decides who may read a deployment request they did not
submit, on both `GET /deployment-requests` and `GET /deployment-requests/{id}` (a caller with
neither sees only their own submissions, and an id they may not read returns `404`, never `403`).
Since #692 it also gates the deployment review surface (`/api/v1/deployment-reviews/**`,
per-method `@PreAuthorize` plus the same service-layer re-check the API-review path uses). The
review service enforces the **never-approve-your-own-request invariant** — the API key's owning
user is the submitter, and their self-decision is a `409 DEPLOYMENT_REQUEST_SELF_APPROVAL`
regardless of role — and honours review-plan approver rules opt-in (a plan with approver rules
restricts deciding to its stage-1 approvers, by user id or role name; `REVIEW_OVERRIDE` bypasses;
no plan/no rules stays open to any `DEPLOYMENT_REVIEW` holder). Review delegation (#622) does not
apply to deployments.

**Deployment break-glass (#692, AF-385 mirror).** `breakGlass: true` on the trigger requires the
effective per-pipeline **`can_break_glass`** grant **and** `allow_break_glass = true` on the
target environment — both, for everyone, with **no admin bypass** (unlike `can_trigger`, which
`QUERY_ADMIN` bypasses). It force-approves with no AI analysis, routing, or reviewer fan-out, and
bypasses freeze windows (`HOLD` and `REJECT`). Compensating controls: a prominent
`DEPLOYMENT_BREAK_GLASS_EXECUTED` audit row whose metadata records any bypassed freeze window,
and a mandatory retro-review row in `break_glass_events` (V153 adds `deployment_request_id` +
`pipeline_id`) written synchronously in the same transaction — acknowledged on the AF-385 admin
worklist by an admin who is never the submitter.

**Triggering a deployment is deliberately governed by no functional permission (#691).**
`POST /api/v1/deployment-requests` is the one authenticated `/api/v1` surface with no class-level
`@PreAuthorize`: authorization is the per-pipeline `can_trigger` grant resolved by
`EffectiveDeploymentPermissionResolver` (most-permissive union of the caller's direct grant and
every unexpired group grant), with `QUERY_ADMIN` holders bypassing it. CI runners reach it with an
**AccessFlow API key** (`X-API-Key` / `Authorization: ApiKey …`), which
`ApiKeyAuthenticationFilter` resolves into the same `JwtClaims` principal as the JWT path — so the
API-key user is the submitter for every downstream rule, including "a submitter can never approve
their own deployment". The grant is checked *before* the idempotent-replay lookup, so a caller
without one cannot use a repeated trigger to probe whether a given CI run exists.

**The deployment gate, confirm-execution and outcome endpoints (#693) share that model.**
`GET /api/v1/deployment-gate` and the `POST /deployment-requests/{id}/…` mutations —
`confirm-execution`, `outcome` and, since #1331, `verification-samples` — carry no
class-level `@PreAuthorize` either — authorization lives in the services. All three mutations
share one actor rule (`DeploymentRequestActorGuard`: the submitter, an effective `can_trigger`
holder, or `QUERY_ADMIN`). A pushed verification sample is a write that can fail a release: it is
accepted only while the verification window is open, a caller outside the organization gets
`404`, failed pushed samples are counted apart from the scheduled checks, and the breach they
cause is audited against the pushing caller rather than the system. The gate read uses a
**visibility** predicate (submitter ∨ effective `can_trigger` ∨ `DEPLOYMENT_REVIEW` ∨
`QUERY_ADMIN`) whose failure is a **404, never a 403**: an under-permissioned poll reads exactly
like an unknown tuple, the CI wrappers treat any 404 as not-releasable, and the endpoint cannot be
used to probe which versions or requests exist — a request miss and a not-visible request share
one error code. (Pipeline and environment name resolution reports distinct 404 codes, matching
the trigger endpoint's behaviour — those names are org-internal configuration, not request
state.) The mutations use an **actor** rule (submitter ∨
`can_trigger` holder ∨ `QUERY_ADMIN`) with a 403 — acting on a request is a permission matter.
Releasability itself is fail-closed: one pure function whose default answer is not-releasable,
with any lookup/evaluation error answering `releasable: false`, and **any** active freeze window
(`HOLD` or `REJECT`) blocking release — except for break-glass requests, which already bypassed
the freeze at submission. The rollback follow-up worklist
(`/api/v1/deployment-rollback-reviews`) is JWT-side `PERM_DEPLOYMENT_REVIEW`, and the
deployment's submitter can never acknowledge their own rollback — the same "never the submitter"
rule as break-glass, enforced in the service.

**Change tickets (epic #989).** A deployment's ServiceNow / Jira change ticket syncs back through
the **same** inbound webhook as a query ticket — same endpoint, HMAC signature, timestamp
tolerance, replay guard and JWT exemption; the `external_id` is matched against query tickets
first, then deployment tickets. The gate's change-ticket conjunct reads only the persisted
`deployment_tickets.decision`, never live channel configuration, and fails closed (no ticket,
an unresolved ticket or a lookup error is *not releasable*). One control boundary is documented
rather than enforced: the callback's `actor` is free text that AccessFlow cannot map to a user, so
**the never-approve-your-own-request rule does not cover a ticket approval** — a submitter who
approves their own change ticket is not stopped. The actor is recorded in the audit row; the
compensating control is `bidirectional_sync = false` on the channel, under which a ticket can
satisfy the gate but only an AccessFlow reviewer decides the deployment. See
[18-deployment-governance.md → 7. Change tickets](18-deployment-governance.md#7-change-tickets-epic-989).

**Metrics and idle-review escalation (epic #983).** The read-only metrics endpoints follow the
version inventory's visibility rule. `GET /api/v1/deployment-pipelines/{id}/metrics` carries no
`@PreAuthorize`; the service opens it to `DEPLOYMENT_PIPELINE_MANAGE`, `DEPLOYMENT_REVIEW`,
`QUERY_ADMIN` and effective `can_trigger` holders and answers **404, never 403**, to everyone
else, so a caller cannot probe which pipelines exist. The org-wide `GET /api/v1/deployment-metrics`
and `GET /api/v1/deployment-metrics/environments` are **functional-permission-only**
(`@PreAuthorize` on the three permissions — a trigger-only caller gets 403), because they span
every pipeline in the organization. The signed `DEPLOYMENT_METRICS` compliance export is a
`COMPLIANCE_REPORT_VIEW` read: an auditor sees every pipeline's metrics without holding any
deployment permission — aggregate numbers only, never request detail. Escalation and nudges
(`DeploymentReviewEscalationJob`, #985) are **notify-only**: they never widen who may decide a
deployment, never touch the self-approval ban or plan-approver eligibility, and never decide
anything. An escalation adds every active org admin as a *recipient*, not as an eligible
reviewer, and it pages PagerDuty through `REVIEW_STALLED` like a stalled query review. See
[18-deployment-governance.md → 10a](18-deployment-governance.md#10a-dora-metrics--approval-slas-epic-983).

**Outbound target policy for verification checks (#1024, epic #1022).** A post-deployment
verification check makes AccessFlow fetch an admin-supplied URL from inside the network — an
HTTP health endpoint or a Prometheus `/api/v1/query`. `deploygov/internal/verification/VerificationTargetPolicy`
owns that policy and stays inside `deploygov`; the address ranges come from the shared classifier
(see [Outbound address policy](#outbound-address-policy-1332)). It differs from the decision hook
on purpose: the hook refuses private (RFC 1918) ranges unless
`ACCESSFLOW_WORKFLOW_DECISION_HOOK_ALLOW_PRIVATE_NETWORK` is on, while Prometheus is almost always
internal, so **private ranges are allowed** here. `VerificationTargetPolicy` refuses:

- any scheme but `http` / `https`, a URL with `userinfo`, and a URL with no host;
- `localhost` / `*.localhost`, and any host that resolves — even one of several addresses — to a
  loopback, unspecified or link-local address, also when carried inside an IPv4-mapped,
  IPv4-compatible, NAT64 or 6to4 IPv6 address;
- the cloud metadata endpoints `169.254.169.254` (AWS, Azure, GCP, OCI), `fd00:ec2::254` (AWS IPv6),
  `fd20:ce::254` (GCP IPv6), `100.100.100.200` (Alibaba Cloud) and `metadata.google.internal`;
- a host that does not resolve (fail closed);
- when `ACCESSFLOW_DEPLOYGOV_VERIFICATION_ALLOWED_HOSTS` is set, any host that is neither an entry
  nor a subdomain of one. Empty means no pin, not "nothing".

The policy runs at save time (`422 DEPLOYMENT_VERIFICATION_INVALID`) and again **before every
sample**. Redirects are never followed, so a target cannot bounce the fetch elsewhere; the body is
capped at 64 KiB, and the whole fetch — the policy's DNS lookup included — is bounded by
`ACCESSFLOW_DEPLOYGOV_VERIFICATION_REQUEST_TIMEOUT`.
Datadog and other metrics providers are out of scope. The residual gap, as for decision hooks, is
DNS rebinding between the policy's lookup and the HTTP client's own; the JVM's positive
lookup cache (30 s by default) usually returns the array the policy just checked, and the gap
widens if an operator sets `networkaddress.cache.ttl=0`. The save-time check resolves each host
inside the environment write transaction, so a slow resolver holds a pooled connection for that
time — accepted, because the timeout bounds it and admin writes are rare.

**Credentials for verification targets (#1333).** A check may carry one credential — a bearer
token or one named header with a secret value — for a target that needs it. The rules:

- **Encrypted at rest.** `deploygov/internal/verification/VerificationCredentialResolver` encrypts
  the secret with `CredentialEncryptionService` (AES-256-GCM, `ENCRYPTION_KEY`) before the config
  is encoded; the stored config and the request snapshot copied from it hold the ciphertext only.
  `VerificationCredentialHeaders` decrypts it in memory just before each fetch; a secret that no
  longer decrypts fails the sample (`credential unreadable`) — fail closed.
- **Write-only.** No response carries the secret or its ciphertext — the environment response
  says `secret_configured: true`, and the gate, request and samples responses carry no checks at
  all. An edit keeps the stored secret of the same-named check unless it sends a new one or
  `clear_credential` — and only while the check still targets the **same origin** (scheme, host,
  port). A renamed check, or one whose URL now points at another origin, needs the secret again
  (`422 credential_secret_required`), so an admin who never saw the secret cannot point the check
  at a host they control and collect it. A credential the incoming config itself carries is
  ignored — only the per-check change can set one.
- **https only, no redirects.** A credentialed check targeting `http` is refused at save time
  (`422 credential_requires_https`). Redirects are never followed, so the header cannot be bounced
  to another host.
- **Header hygiene.** A `HEADER` credential must name an HTTP token outside the headers
  AccessFlow sets or must not send (`Host`, `Content-Length`, `Connection`, `Expect`, `Upgrade`,
  `Transfer-Encoding`, `TE`, `Trailer`, `Keep-Alive`, `Accept`, `Proxy-*`); the secret may not
  contain control characters, so it cannot split a header.
- **Never echoed.** Fetch failures are reported by fixed reason strings and exception class names,
  never by message, URL or header; the credential records redact their `toString`.

**The same rule for other write-only secrets.** A stored secret that AccessFlow sends to an
admin-chosen address is reused only for the address it was saved for. An update that changes the
scheme, host or port of that address without the secret in the same request is refused with 422,
so someone who can edit the object but never saw the secret cannot collect it:

| Object | Address | Secret | Refusal |
|---|---|---|---|
| Notification channel (EMAIL) | `smtp_host`, `smtp_port` | `smtp_password` | `NOTIFICATION_CHANNEL_SECRET_REQUIRED` |
| Notification channel (SERVICENOW / JIRA) | `instance_url` / `base_url` | `password` / `api_token` | `NOTIFICATION_CHANNEL_SECRET_REQUIRED` |
| AI config | `endpoint` (or `provider` while it is empty); `rag_endpoint`; `embedding_endpoint` / `embedding_provider`; each `models[]` entry | `api_key`; `rag_api_key`; `embedding_api_key`; `models[n].api_key` | `AI_CONFIG_SECRET_REQUIRED` |
| Audit sink (SPLUNK_HEC) | `url` | `token` | `AUDIT_SINK_SECRET_REQUIRED` |
| Read-replica connection test | the endpoint's stored `jdbc_url`, compared whole | the endpoint's stored password | `DATASOURCE_REPLICA_PASSWORD_REQUIRED` |
| System SMTP — save, and a test with unsaved settings | `host`, `port` | `smtp_password` | `SYSTEM_SMTP_SECRET_REQUIRED` |
| Datasource | `host`, `port`, `database_name`, `jdbc_url_override` (compared whole) | `password`; `api_key` | `DATASOURCE_SECRET_REQUIRED` |
| Datasource read replica | the endpoint's `jdbc_url`, compared whole | the endpoint's own password, or the datasource `password` when it has none | `DATASOURCE_SECRET_REQUIRED` |

Each refusal names the secret in `field` and never a value. A path-only change keeps the stored
secret. Secrets that only sign or verify are outside the rule because they are never sent: the
webhook `secret`, the ticketing `webhook_secret`, the HTTPS-batch sink `secret` and the S3 sink's
secret access key.

**System SMTP.** `POST /admin/system-smtp/test` takes unsaved settings, so it is covered as well as
the save: a test that names another host or port signs in only with a password sent in the same
request, and is refused before anything is sent otherwise. With no `username` the sender does not
authenticate and no password is sent at all, so that case is allowed — on a save it also drops the
stored password, which belonged to the old server (`DefaultSystemSmtpService`).

**Datasources.** `PUT /datasources/{id}` follows the rule with three differences
(`DatasourceAdminServiceImpl`):

- **The database name counts as part of the address.** It is concatenated into the connection URL
  without validation, so it can carry a parameter that moves the connection. A connection URL is
  compared whole for the same reason, as the replica test already does. Changing `username` or
  `ssl_mode` does not need the password.
- **`api_key` may be cleared instead of replaced** (an empty string), as on an API connector. The
  Snowflake private-key passphrase is outside the rule: it never leaves AccessFlow.
- **A read replica with no password of its own connects with the datasource's.** So an endpoint may
  use the datasource password only at a URL that already used it. Adding such an endpoint, moving
  one, or clearing an endpoint's own password needs the datasource `password` in the same request;
  the refusal names `read_replicas[n].password`, because giving the endpoint its own password is
  the other way to save. An endpoint's own stored password is not kept across a change of its URL,
  and the datasource password does not stand in for it.

A value sent back unchanged is not a change, so a form that resubmits every field keeps working. A
password stored as a secret reference (`vault:` / `aws:` / `azure:`) follows the same rule: the
reference is sent again.

### Outbound address policy (#1332)

Every guard on an admin-supplied URL classifies addresses with one JDK-only class,
`core.api.OutboundAddressClassifier`. It reports which categories an address falls into — loopback,
unspecified, link-local, cloud metadata, private, CGNAT, reserved, multicast — after unwrapping an
IPv4 address carried inside IPv6 (IPv4-mapped, IPv4-compatible, NAT64, 6to4), and by name for
`localhost`, `*.localhost` and `metadata.google.internal`. It holds no policy; each guard decides
which categories it refuses:

| Call site | Guard | Loopback, unspecified | Link-local, metadata | Private, CGNAT | Reserved, multicast | Unresolvable host | Redirects |
|---|---|---|---|---|---|---|---|
| Decision hook (default) | `DecisionHookUrlGuard` | refused | refused | refused | refused | transport failure, fails closed | never followed |
| Decision hook (`ALLOW_PRIVATE_NETWORK=true`) | `DecisionHookUrlGuard` | allowed | **refused** | allowed | allowed | transport failure, fails closed | never followed |
| Deployment verification check | `VerificationTargetPolicy` | refused | refused | allowed | allowed | refused | never followed |
| API governance — governed call, connector probe, schema fetch | `core.api.OutboundTargetGuard` | refused | refused | allowed | allowed | transport failure | never followed |
| Webhook, ServiceNow and Jira channels | `core.api.OutboundTargetGuard` | refused | refused | allowed | allowed | transport failure | never followed; a `3xx` is a failed delivery |

`OutboundTargetGuard` (`core.internal.DefaultOutboundTargetGuard`) is the baseline the last two rows
share. It has **no switch**: a deployment cannot re-admit loopback, link-local or the metadata
endpoints for those call sites. A mock on `localhost` therefore no longer works as a connector base
URL, a schema URL or a webhook target — use an address on a private range instead.

`OutboundTargetGuard` also refuses a URL that is not `http(s)`, has no host, or carries user-info
(`https://user:pass@host/`) — a connector base URL, schema URL or channel URL written that way
worked before #1332 and is now refused at call time.

The guard decides which addresses a governed API call may reach; the connector decides which
**host**. An absolute `request_path` must keep the connector base URL's scheme, host and port
(#1523) — refused at submission with `422 API_REQUEST_PATH_NOT_ALLOWED` and again by
`ApiCallExecutor` on the final, variable-substituted URL — so the connector's auth headers, mTLS
client certificate and TLS settings never travel to a host the connector's administrator did not
configure. See
[docs/17-api-governance.md](17-api-governance.md#4-governed-call-pipeline) §4.

**Not behind any of these guards** — the list is not exhaustive; all but the last are set by an
administrator:

- an API connector's OAuth2 token endpoint;
- the Slack, Discord, Microsoft Teams, Telegram and PagerDuty channels;
- the audit sinks;
- the AI provider and Langfuse base URLs (a local Ollama on `localhost` is the normal setup);
- the OAuth2 / OIDC and SAML endpoints;
- the Web Push endpoint a browser registers for its own subscription.
 The residual gap everywhere a guard does apply is DNS
rebinding between the guard's lookup and the HTTP client's own. Operators who need a hard egress
boundary enforce it at the network layer.

---

## Schema change promotion security (#880)

Promoting a change set applies DDL to a real database, so `schemachange` keeps three guarantees of
its own rather than inheriting them from the request group it delegates to. The full narrative is
[20-schema-change-governance.md → Promotion](20-schema-change-governance.md#6-promotion-880).

- **`can_ddl` on the target datasource, for everyone.** `SCHEMA_CHANGE_MANAGE` lets a user author
  and promote; it never grants schema authority on a database. Every promotion additionally
  requires an active `can_ddl` grant for the **promoting user** on the environment's bound
  datasource, checked in `DefaultSchemaChangePromotionService` against
  `DatasourceUserPermissionLookupService.findFor` — a pure grant merge with **no admin
  exemption**. An organization admin without the grant is refused with
  `403 SCHEMA_CHANGE_PROMOTION_DDL_FORBIDDEN` before anything is written.
- **The group is then created as an admin, deliberately.** `requestgroups`' own per-member check
  returns early for `QUERY_ADMIN` holders — precisely the bypass this module must not inherit —
  and, for a statement classified `OTHER` (`GRANT`, `COMMENT ON`, `REFRESH MATERIALIZED VIEW`), it
  would demand `can_write`, a DML permission that says nothing about schema authority. So
  `schemachange` makes the authorization decision itself and applies it to every statement, which
  is strictly stronger than delegating would have been. The flag is not persisted and never
  reaches routing, review or execution. Do not "fix" it by passing `admin = false`.
- **The ladder and freeze windows fail closed.** A promotion to an environment is refused until
  every lower-ordered environment *that binds a datasource* records an `APPLIED` promotion of the
  same change set, and refused outright while any freeze window is in effect — `HOLD` as well as
  `REJECT`, since an unevaluable window degrades to `HOLD`. The gate also asserts that the
  pipeline's `sort_order` values are distinct: over an all-equal column "every lower-ordered
  environment" is the empty set and the check would pass vacuously.

Two properties of this path are worth stating plainly because they are not what a reader might
assume:

- **Approval strictness is a property of the target datasource, not the environment.** A group's
  review plan is resolved from the datasource alone, so a per-environment `required_approvals` or
  `review_plan_id` override is not honoured. To stop that from silently weakening a production
  rung, a promotion to an environment with `require_review = true` whose datasource has no plan
  requiring human approval is refused with
  `422 SCHEMA_CHANGE_PROMOTION_REVIEW_UNENFORCEABLE` rather than auto-approved.
- **Cancel attribution is split.** The group's own cancel is submitter-only, so it is invoked as
  the promoter; the `REQUEST_GROUP_CANCELLED` audit row therefore names the promoter while the
  `SCHEMA_CHANGE_PROMOTION_CANCELLED` row names the real caller and carries
  `cancelled_on_behalf_of_submitter: true`.

## Custom JDBC Driver Trust Boundary

Admin-uploaded JDBC driver JARs (see [`docs/05-backend.md`](05-backend.md#admin-uploaded-drivers-94--142)) live on the AccessFlow filesystem unencrypted. The trust anchors are:

- **Admin-only RBAC** — `POST /datasources/drivers`, `GET /datasources/drivers`, and the delete endpoint all require `hasRole('ADMIN')`. The upload flow is the only way to add a custom driver; the static `DriverRegistry` is compile-time and cannot be mutated at runtime.
- **Pinned SHA-256, verified twice** — The admin enters the expected SHA-256 on upload; the server computes the actual digest while streaming bytes to disk and refuses to persist on mismatch. Every subsequent `resolveCustom(...)` re-verifies the on-disk JAR against the persisted descriptor before instantiating the classloader, so an attacker who tampers with the file (e.g. via a privileged shell on the host) is caught at the next pool init.
- **Per-driver classloader isolation** — Each uploaded JAR loads into its own `URLClassLoader` keyed by `custom_jdbc_driver.id`. Two datasources targeting different uploaded drivers — even with the same `db_type` — cannot share static state. This also limits the blast radius of a malicious driver to its own classloader and the customer DB it connects to; it cannot reach AccessFlow beans (which live on the parent classloader and are not exported into the child).
- **No remote download path** — Unlike the bundled registry, uploaded drivers are never fetched from Maven Central or any remote URL. They are admin-supplied and verified locally.
- **Org-scoped visibility** — Every list / lookup / delete is filtered by `organization_id`. A driver uploaded by org A is invisible to org B, even at the `GET /datasources/types` catalog level.
- **Driver class probe** — At upload time the server instantiates the declared driver class in a throwaway classloader and asserts it implements `java.sql.Driver`. Uploads where the declared class is missing or wrong-typed are rejected with `422 CUSTOM_DRIVER_INVALID_JAR` so they cannot be referenced by a datasource later.
- **JARs are not encrypted at rest.** AccessFlow does not encrypt driver JARs because their contents are not secret (they typically come from public Maven coordinates) and the file is signed-by-content via SHA-256. Operators who need at-rest encryption should mount `${ACCESSFLOW_DRIVER_CACHE}` on a volume that provides it (e.g. dm-crypt / KMS-managed cloud volumes).

The 50 MB upload limit (`spring.servlet.multipart.max-file-size=50MB`) is a defence-in-depth bound — far above any legitimate driver (Snowflake's bundle, the largest in common use, is ~30 MB) and small enough that a runaway upload cannot fill an operator's storage volume.

---

## SQL Injection Prevention

AccessFlow uses defense-in-depth against injection attacks:

1. **JSqlParser validation** — All SQL is parsed before any execution path. Queries that fail to parse are rejected with HTTP 422. This blocks syntactically invalid injection attempts. Multi-statement input is rejected by default; the one exception is a `BEGIN; … COMMIT;` envelope wrapping a homogeneous INSERT/UPDATE/DELETE batch — these are accepted and executed under a single JDBC transaction. Inside a transaction, SELECT (whether SELECT-only or mixed with DML), DDL, `ROLLBACK`, `SAVEPOINT`, and nested `BEGIN` are all rejected as defense-in-depth — the proxy refuses any submission that doesn't fit the narrow "atomic DML batch" use case.

   **MongoDB is the one engine plugin that accepts several statements (#1264).** Its parser — not JSqlParser — admits `;`-separated write statements, `bulkWrite` and multi-element JSON `update` / `delete` commands as one batch, under the same narrowing: only insert, update, replace and delete operations may be combined, and a read, a DDL operation or `findOneAndUpdate` inside a batch is rejected. Two things differ from the SQL envelope and are deliberate. A batch **without** an envelope is not atomic: it runs in order and stops at the first failure with the earlier operations applied, which is how MongoDB itself runs a script or a `bulkWrite`, and the failure message states which operation failed and how many completed before it. A batch **inside** `BEGIN; … COMMIT;` (or `session.startTransaction(); … session.commitTransaction();`) is one multi-document transaction, refused before any write on a standalone server that cannot provide one. A write option the engine does not honour (`collation`, `arrayFilters`, `hint`, `writeConcern`, `bypassDocumentValidation`, …) is rejected with HTTP 422 rather than dropped, so a write never runs differently from the text a reviewer approved. Every other engine plugin still rejects multi-statement input.

   **MySQL and MariaDB metadata statements are parsed by a dedicated closed grammar (#1246).** `SHOW TABLES`, `SHOW COLUMNS`, `SHOW INDEX` / `SHOW KEYS`, `SHOW CREATE TABLE` and `DESCRIBE` have no usable JSqlParser syntax tree — most come back as an opaque token bag, the schema-qualified forms do not parse at all — so the table allow-list could not see what they name. `MetadataStatementParser` recognises them instead, on these two dialects only, and classifies them as reads. The defense is in how little it accepts and in what is executed:

   - **The grammar is closed.** Five statement families, an optional `FULL`, an optional `LIKE 'pattern'` (a plain literal of letters, digits, `_`, `$`, `-`, `%` and `\`, bound as a parameter), a table as `tbl`, `db.tbl` or `tbl FROM db`. No comments (MySQL executes the body of `/*! … */`), no `WHERE` (it admits subqueries — a read past the allow-list), ASCII only with an explicit whitespace set (Unicode case folding must not manufacture a keyword), identifiers from a character whitelist. A qualified table followed by another `FROM db` is refused, because MySQL lets the trailing database override the qualifier and the gate would then authorize a different table than the server describes. Anything outside the grammar is refused exactly as it was before this feature — classified `OTHER` and answered 422, or a parse failure. The full grammar is in [docs/05-backend.md](05-backend.md#mysql--mariadb-metadata-statements-1246).
   - **The submitted text is never executed.** The proxy prepares the statement re-rendered from the parsed form: identifiers re-quoted, the `LIKE` pattern bound. A difference between this parser and MySQL's lexer therefore cannot change what a recognised statement runs. As a backstop, on these dialects a statement whose first word — read the way the server reads it, inside an executable `/*! … */` comment included — is `SHOW`, `DESCRIBE` or `DESC`, and which is not on this path, is refused before a connection is taken.
   - **Table statements are gated like `SELECT *`.** The named table goes through the allow-list and both deny-lists, and a column deny-list refuses the statement when it denies any column of that table, since a description shows all of them.
   - **`SHOW TABLES` is filtered row by row** to the tables the submitter could name in a query — the same `AllowedTables` / `DeniedTables` matchers the gates use, so the listing shows only tables the reader could query — the #936 principle that what a user can see never disagrees with what they can query. It is not bounded by the schema browser, though: the browser shows the base tables of the datasource's own database, while a listing also shows views, and the tables of any other database the grant covers. With no grant to take the lists from, and no `QUERY_ADMIN`, the listing is refused rather than returned whole: execution does not re-verify a grant, so a revoked one must not widen what its former holder sees. Break-glass binds administrators to the grant here as it does everywhere.

   What a read grant discloses through these statements is covered in [What metadata statements disclose](#what-metadata-statements-disclose-1246) below.

   **Writes hidden inside a query shape are refused, not reclassified.** JSqlParser models a statement by its outer shape, so `WITH d AS (DELETE FROM t RETURNING *) SELECT count(*) FROM d` is a `Select` and `SELECT * INTO new_t FROM t` is a plain select — classified `SELECT`, they would need only `can_read`, ride the auto-approve-reads paths, and execute on the `SELECT` path. `SqlParserServiceImpl` therefore walks every statement (`SqlStatementInspector`) and rejects with HTTP 422 (`error.sql_embedded_write_not_allowed`) any statement containing, at any depth: a data-modifying `WITH` item (`INSERT` / `UPDATE` / `DELETE … RETURNING`, also on an outer `INSERT` / `UPDATE` / `DELETE`), `SELECT … INTO <table>` (PostgreSQL, SQL Server `#temp`), an `INTO TEMP` table, or MySQL `INTO OUTFILE` / `INTO DUMPFILE` (a server-side file write when the pool account holds `FILE`). Rejection rather than reclassification keeps the permission model fail-closed: a statement that both reads and writes has no single capability that describes it, and the plain `INSERT` / `UPDATE` / `DELETE` / `CREATE TABLE … AS` it wraps can be submitted instead. The check sits in the one parser every relational path shares, so query submission, break-glass, request-group members, the access simulator, dry-run and `POST /sql-review/evaluate` all inherit it. If the walk itself fails on a `SELECT` / `INSERT` / `UPDATE` / `DELETE`, the statement is rejected (`error.sql_analysis_failed`, 422) rather than passed with an empty table set.

   **The parser and the server must read the text alike.** The tables the allow-list checks come from JSqlParser's parse, but outside the paths that re-render (metadata statements, transactional batches, row-security rewrites) the proxy executes the *submitted text*. That is sound only while JSqlParser and the target server agree on where every comment and string literal begins and ends, and they do not always agree: a construct one of them reads as a comment or a literal and the other reads as code lets a statement name one table to the gate and read another from the server. `DialectSqlLexGuard` therefore refuses, with HTTP 422 (`error.sql_lexical_ambiguous`), any statement containing a construct whose reading is not identical across the two. It is a forward scan with no grammar of its own — it only separates code from comments and literals, using the target dialect's own quoting and escaping, so it never fires inside a legitimate literal — and it refuses rather than guesses:

   | Dialect | Refused outside a string or quoted identifier |
   |---|---|
   | MySQL, MariaDB, `CUSTOM` | executable comments `/*! … */` and `/*M! … */` (the server runs their body); `--` not followed by whitespace or a control character (not a comment on the server); any `#` (a comment on the server, not to the parser); a nested `/*` inside a block comment (the server does not nest); a lone carriage return inside a line comment (the parser ends the comment there, the server at the line feed); a backslash inside a `'…'` string (the server escapes with it); any `"…"` (a string on the server, an identifier to the parser); `$$` (a dollar-quoted string to the parser) |
   | PostgreSQL | a backslash inside an `E'…'` string; a quote directly after an odd run of backslashes inside a plain `'…'` string (on a session with `standard_conforming_strings` off the server reads it as escaped, the parser as a quote — and a session can switch that setting for itself with `SELECT set_config(…)`, which names no table); a lone carriage return inside a line comment |
   | Oracle | a nested `/*`; a lone carriage return inside a line comment |
   | SQL Server | a lone carriage return inside a line comment; a `[ … ]` identifier whose body holds a quote, a backtick or a comment marker (the parser has no square-bracket quoting and lexes the body as code) |
   | every relational dialect | `//` (a line comment to the parser, a division sign to every server — `6 //*c*/ 2, ssn FROM secret` is `6` to the parser and `6 / 2, ssn FROM secret` to the server); `q'…'` / `nq'…'` alternative quoting (one literal to the parser on every dialect: against Oracle its match is greedy, and every other server reads an identifier followed by an ordinary string — a column with a string alias on MySQL, MariaDB and SQL Server, a typed literal on PostgreSQL); an ASCII control character other than tab / CR / LF, and any non-ASCII space, line / paragraph separator or format character (zero-width space, BOM, …) — the parser folds some into an identifier where a server splits tokens on them |

   `CUSTOM` is held to the MySQL rules because an uploaded driver may speak the MySQL protocol. The check runs in `SqlParserService.parse(sql, dbType)` — so submission, break-glass, request-group members, the access simulator, dry-run, SQL review, recurring ticks (re-parsed each run) and execution-time re-parses all inherit it — and again in `DefaultQueryExecutor` in front of every path that sends submitted text to the server (single statements, transactional envelopes, `EXPLAIN` planning, affected-row counts), so a statement stored `APPROVED` or scheduled before the check existed, and an erasure or retention policy's raw `WHERE`, are refused before a connection is taken. An already-approved query refused at execution is recorded `FAILED` (a scheduled run) or answered 422 (an interactive one); a recurring series is halted. A recognised MySQL / MariaDB metadata statement is exempt: it is re-rendered from its parsed form, never executed as written.

   *False positives, by design.* On MySQL / MariaDB a `"…"` string and a `'…'` string containing a backslash are refused even when harmless — write strings in single quotes and double an embedded quote (`'it''s'`); on PostgreSQL an `E'…'` string with a backslash escape and a plain string whose closing or doubled quote directly follows an odd run of backslashes (`'C:\dir\'` — write `'C:\dir' || chr(92)`; `'C:\dir'` and a regex such as `'\d+'` pass); on every dialect any `q'…'` literal and a `//` operator (PostgreSQL allows a user-defined one — call its function instead); on SQL Server a bracketed name containing a quote or comment marker. Executing JSqlParser's deparsed statement instead of the submitted text was considered and not taken: the deparse is faithful only to what JSqlParser understood, so it would silently change legitimate statements (MySQL `"…"` strings would run as identifiers, optimizer hints would vanish), and the parser would still be reading the text with lexing rules the server does not share. Parsing each dialect with JSqlParser's own dialect preset was not taken either: it closes some cases (backslash escapes, `#`) but not executable comments, `--` spacing, comment nesting or alternative quoting, and it changes how every passing statement is read. **Known limit:** with no square-bracket quoting, the parser does not read ordinary SQL Server `[ … ]` identifiers in a `FROM` clause at all (it refuses them as unparseable) — a usability gap, not a bypass.

2. **PreparedStatement only** — The proxy engine uses `PreparedStatement` exclusively for everything that executes. No string concatenation or interpolation is used to build queries. Transactional batches use one `PreparedStatement` per inner statement, never `Statement.execute()` of a stacked string, and `QueryExecutor.dryRun` refuses a transactional envelope outright rather than planning one, so no stacked string reaches a dialect planner either.

   A MySQL / MariaDB metadata statement (above) is prepared as well: the text is generated from the parsed statement — identifiers quoted by `IdentifierQuoter`, as on the sample-data path — and the `LIKE` pattern is a bound parameter.

   There is exactly one carve-out, and it never executes anything: **the SQL Server dry-run plan read** (`SqlServerDryRunPlanner`, AF-762). `mssql-jdbc` returns no SHOWPLAN rows at all over the prepared/RPC path, so the plan query is issued as a plain `Statement` language batch. Four properties bound it: the statement text is the caller's own SQL, already JSqlParser-validated and allow-list-checked; nothing is concatenated into it; the planner refuses to run when the row-security rewrite produced binds, so no value is ever interpolated; and `SET SHOWPLAN_ALL ON` means SQL Server plans the statement rather than running it — for DDL and `SET` as much as for DML. All four are verified against a real SQL Server 2022 in `DefaultQueryExecutorMssqlIntegrationTest`, which asserts that an `UPDATE`/`DELETE` dry-run leaves every row untouched and that a `CREATE TABLE` / `DROP TABLE` dry-run changes no schema.

3. **Schema allow-listing at AST level** — If `allowed_schemas` or `allowed_tables` is configured, the parsed SQL AST is walked by `SqlStatementInspector` (a `TablesNamesFinder` subclass) to extract referenced tables. It records tables itself instead of trusting the finder's final set, which drops every name that matches *any* derived-table, LATERAL or `WITH` alias in the statement (`… EXISTS (SELECT 1 FROM (SELECT 1) AS secret)` used to erase the real `secret`): a derived-table alias never hides a table, and a `WITH` name hides an unqualified table only inside the statement that declares it and only after its own body (every name of a `WITH RECURSIVE` list is visible throughout the list), so `WITH secret AS (SELECT * FROM secret) …` still reports `secret`. It also descends into positions the finder skips — window `PARTITION BY`, a function call's aggregate `ORDER BY` / `LIMIT` / `HAVING` / keyword arguments, array subscripts, `TOP`, and `XMLTABLE` / `JSON_TABLE` arguments in `FROM`. Row security (`RowSecurityRewriter`) uses the same walker, so both controls see the same table set. Identifiers are normalised (quotes stripped, ASCII-lowercased) before comparison; the union across `BEGIN; …; COMMIT;` envelopes is enforced as a single set. The same table set is then checked against the grant's `denied_schemas` / `denied_tables` (#939), which beat the allow-list and apply with or without one. Violations are rejected (HTTP 403) without touching the database. **Functions that reach data without naming it:** functions that take SQL *text* and run it server-side — PostgreSQL `query_to_xml('select … from t', …)`, `dblink(…)`, SQL Server `OPENQUERY(…)` / `OPENROWSET(…)`, Oracle `DBMS_XMLGEN.GETXML(…)` — are opaque to an AST walk, so the tables they read are not in the set. The built-in ones are recognised by name (`proxy/internal/SqlTextFunctions`) and make the statement report the marker `*`, a table that cannot be named: an allow-list and a deny-list refuse it, a column deny-list fails closed, `RowSecurityRewriter` refuses the statement under any row-security or soft-delete directive, and under a column mask the whole result is masked. **Known limit:** that is a list of known built-ins, not a proof — a view, a user-defined function or a built-in missing from the list is still not seen. For those, use the deterministic SQL review `disallowed_function` rule or revoke `EXECUTE` / `SELECT` for the pool account; on PostgreSQL the read-only session in (7) stops write variants on the `SELECT` path. The list and the per-control behaviour: [docs/05-backend.md → "Functions that reach data without naming it"](05-backend.md#sql-text-functions). See [docs/05-backend.md → "Schema / table allow-list enforcement"](05-backend.md#schema--table-allow-list-enforcement) for the full match algorithm.

4. **DDL blocked by default** — `can_ddl=false` (the default) prevents CREATE/ALTER/DROP from being executed even if submitted by an ANALYST or REVIEWER.

5. **Row cap enforcement** — `max_rows_per_query` is enforced via JDBC `setMaxRows()`, not by appending LIMIT to the query string. The executor reads one extra row beyond the cap to set a `truncated=true` flag on the result, then discards it. MariaDB's driver does not pass the cap on to a MySQL server; there reading stops at the cap and the connection is [given up](05-backend.md#streamed-reads) if much is left.

6. **Statement timeout** — `accessflow.proxy.execution.statement-timeout` (default 30s) is applied via `PreparedStatement.setQueryTimeout()`. Driver-level cancellation paths (PostgreSQL SQLState `57014`, MySQL `HY008`/`70100`) are mapped to `QueryExecutionTimeoutException` → HTTP 504, distinct from generic execution failures (HTTP 422). So is MySQL's own execution time limit (error 3024), which the [data change ledger](05-backend.md#change-ledger-streaming) uses for its reads on MySQL and MariaDB in place of `setQueryTimeout()`. On a `SELECT` with a MySQL or MariaDB driver, AccessFlow [keeps the limit itself](05-backend.md#streamed-reads) once rows arrive, by aborting the connection and ending its session with `KILL`. The submitted text is not changed for it, and a `MAX_EXECUTION_TIME` hint in that text does not extend the limit. The statement timeout works by asking the server to cancel, so it cannot end a wait for a server that is out of reach: `RoutingDataSourceResolver` also sets a network timeout of the statement timeout plus 30 s before it hands the connection over, after which the connection counts as lost. It is set before the session reset in (8), so it covers the reset, the statement and a dry-run; the reset has the statement timeout as well. It is best effort: a driver that cannot set it still runs the statement.

7. **Read-only connection for SELECT** — `Connection.setReadOnly(true)` is set for `SELECT` queries before execution, as a backstop if a misclassified statement ever reaches the executor (for example a `SELECT` approved before the check in (1) existed). The proxy runs with `autoCommit=true`, and pgjdbc's default `readOnlyMode=transaction` **ignores** `setReadOnly(true)` under autocommit, so every PostgreSQL pool (primary and read replicas, bundled or uploaded driver) is built with the driver property `readOnlyMode=always`: the session is then genuinely read-only and a write on the `SELECT` path fails with SQLSTATE `25006`. Side effects of that: on the `SELECT` path, PostgreSQL also refuses `SELECT … FOR UPDATE / FOR SHARE` and functions that write (`nextval`, `setval`, user functions that modify data). A `jdbc_url_override` that sets its own `readOnlyMode` query parameter wins over the pool property — do not set one. `DefaultQueryExecutorPostgresIntegrationTest` pins the behaviour against a real PostgreSQL. pgjdbc applies it with a separate `SET SESSION CHARACTERISTICS` round trip, so **behind a transaction-mode pooler (PgBouncer `pool_mode=transaction`, RDS Proxy) it is not guaranteed** — the next statement may run on a different server connection; point AccessFlow at the database directly or at a session-mode pool if you rely on this layer. On other engines the read-only flag is only as strong as the driver makes it (MySQL Connector/J propagates it to the server session by default; other drivers may treat it as a hint), so there the parser checks in (1) and (3) are the control.

8. **A pooled session starts clean** — A pooled connection outlives the statement that used it, and a statement can change the session. On PostgreSQL `SELECT set_config('search_path', 'other', false)` is an ordinary read, and from then on an unqualified `items` resolves through that setting, not to the table the allow-list checked; the session role can be changed the same way. Refusing the function by name would not close it, because a SQL-text function can call it (the known limit in (3)). So `RoutingDataSourceResolver`, the one place a governed statement borrows a connection, hands it over only after `PooledSessionReset` has run `DISCARD ALL`, which restores every run-time setting, the session role, temporary tables, advisory locks and prepared statements. It runs before the executor sets read-only or opens a transaction, on the primary and on read replicas. A connection that cannot be reset is closed and the statement fails; `ACCESSFLOW_PROXY_SESSION_RESET_ON_BORROW=false` turns the reset off for a PostgreSQL-protocol server without `DISCARD ALL`. **Not covered:** the other dialects have no single statement that does the same, so nothing is reset there. What a submitter can change through the gates on them is narrower: `SET` is refused everywhere as a non-DML statement; MySQL / MariaDB user variables (`SELECT @x := 1`) and named locks (`GET_LOCK`) stay in the session; Oracle `ALTER SESSION` is classified `DDL`, so it needs `can_ddl` and the datasource's review, and `ALTER SESSION SET CURRENT_SCHEMA` then changes what an unqualified name resolves to for later statements on that connection. Schema introspection and the replica health probe borrow connections without the reset; they run only AccessFlow's own statements.

9. **Plaintext credentials never escape pool init** — The decrypted customer-database password is handed to HikariCP at pool creation and the local reference is dropped before `createPool` returns. The `QueryExecutor` never sees plaintext credentials; it acquires connections through `DatasourceConnectionPoolManager.resolve(...)`.

---

## What metadata statements disclose (#1246)

On MySQL and MariaDB a `can_read` grant on a table also lets its holder run `DESCRIBE`, `SHOW COLUMNS`,
`SHOW INDEX` and `SHOW CREATE TABLE` on it, and `SHOW TABLES` on any database. They are governed reads —
gated, reviewed and audited like a `SELECT` — but what they return is the catalogue, not rows, and three
of the usual protections have nothing to act on. Worth knowing before granting:

- **`SHOW CREATE TABLE` returns the whole definition.** That includes the tables and columns its
  foreign keys point at (which the schema browser hides when they fall outside the grant), a view's
  `SELECT` body, the `AUTO_INCREMENT` counter, partition boundaries, and — for a `FEDERATED`, Spider or
  CONNECT table — the `CONNECTION` string, which can embed remote credentials.
- **`SHOW INDEX` returns index cardinality**, a whole-table statistic that row-level security does not
  narrow.
- **Row security and column masks do not apply.** No table row is read, and a mask matches a result
  column by its label — applied here it would blank catalogue columns such as `Type` or `Key`. A column
  *deny*-list does apply: a grant that denies any column of a table refuses every one of these
  statements on it.
- **SQL review rules are not evaluated** ([docs/19-sql-review.md §6](19-sql-review.md)). A
  `protected_table` rule that forces review of `SELECT … FROM payroll` does not fire for
  `DESCRIBE payroll`. To require approval for those, use a routing policy with a `referenced_tables`
  condition, which sees the table either way.
- **A `SHOW TABLES` listing is filtered to what the reader could query**, but it is not limited to
  what the schema browser shows: it includes views, and the tables of any other database the grant
  covers — under a grant with no allow-list, that is every database the datasource account can see,
  system schemas included. A restricted `SHOW TABLES FROM x` also distinguishes a database that does
  not exist (a server error) from one the reader may not see (an empty list).

Where any of that matters, deny the table or the schema, or keep the grant to tables whose definitions
are safe to read.

---

## Audit Log Integrity

The `audit_log` table is tamper-evident. The cryptographic chain (added in V26) makes an edit to a hashed row, the removal of a row that later rows already follow, or a reordering detectable, and deployment-level role separation (V38) is there to keep writes append-only at the database layer, under the conditions given below. What the chain does not show is listed under [What a passing verification does not show](#what-a-passing-verification-does-not-show).

Implemented today:

- Audit writes go through `AuditLogService` (`audit/api/`). Writes are append-only — neither the entity nor the service exposes UPDATE or DELETE.
- User-initiated actions are audited synchronously from controllers so `ip_address` and `user_agent` from the HTTP request are captured on the row. `ip_address` is the first `X-Forwarded-For` value when that is an IP address literal, otherwise the address of the connection, otherwise NULL (`RequestAuditContextArgumentResolver`); the SAML and OAuth2 sign-in handlers do not read the header and record the address of the connection. A name is never resolved, and a value with a prefix length (`10.0.0.1/32`), or an IPv4 address written with leading zeros, is not taken as an address. The port some load balancers add to the value (`203.0.113.5:8080`, `[2001:db8::1]:443`) and the brackets are dropped, as [network zones](#network-zones-1423) drop them. This is the first-hop reading the [routing conditions](#context-aware-routing-conditions-af-446) use, so it is the client's address only behind a proxy that overwrites the header.
- **A request cannot stop its own audit row, or spoil the chain, through its address.** `ip_address` is an `inet` column: PostgreSQL refuses text that is not an address, and keeps one spelling of each address (`0:0:0:0:0:0:0:1` is stored, and read back, as `::1`). `DefaultAuditLogService.record` therefore runs the value of every entry through `AuditIpAddress` before the row is hashed. The HMAC and the insert both get the spelling PostgreSQL prints, with the zone of a scoped IPv6 address (`fe80::1%eth0`) dropped, and a value that is not an address is written as NULL with the rest of the row. `AuditIpAddressIntegrationTest` holds that printing to PostgreSQL's for every arrangement of zero groups. **Rows written before this rule were hashed over the request's text.** Where that text was the address of an IPv6 connection as the backend read it — a request with no `X-Forwarded-For`, or a SAML or OAuth2 sign-in — the row still verifies. The backend read such an address in `java.net`'s spelling: all eight groups and no `::`, so `0:0:0:0:0:0:0:1` for the address PostgreSQL stores as `::1`. That is the one earlier spelling the backend produced itself. When a row does not match as it is read, the verifier compares it once more with its address in that spelling (`AuditChainHasher.verifies`). The two texts name the same address and every other field has to match as stored, so the second comparison accepts no change that the first would report; `AuditIpAddressTest` holds the spelling to the JDK's. A forwarded value in any other spelling PostgreSQL rewrites (`2001:DB8::1`), or with a prefix length (`203.0.113.5/32`), is not tried, and that row still fails verification as `current_hash_mismatch`. The table is append-only, so it stays as it is, and because the verifier reports the first row that fails and checks nothing after it, the rows that follow it in that organization are not verified either.
- **Nor through its text.** `metadata` is `jsonb` and `user_agent` is `text`, and a string can hold two things neither can. PostgreSQL refuses the whole insert for U+0000. A surrogate without its partner is no character: the JDBC driver writes `?` in its place, in this row as in every other, and with one in a metadata member name the row never verified, because member names are sorted before they are hashed and the stored name sorts where `?` does (two names can also become one). Most controllers log a failed audit write and let the action stand, so a U+0000 would cost the row wherever text reaches it that the action itself does not store as it came: the `table` of an effective-access report (the lookup trims it), the `field_ref` of an API-connector classification tag (stored trimmed), the comment on a grant revocation (not stored at all), the `actor` a ticket system names in a status callback (kept nowhere else, and with `bidirectional_sync` the callback approves). `DefaultAuditLogService.record` therefore makes both replacements itself, in the serialized metadata (member names included) and in the user agent, before the row is hashed (`AuditText`): U+FFFD, the Unicode replacement character, for each U+0000, and `?` for each unpaired surrogate. The HMAC then covers the text PostgreSQL returns and the row verifies. A U+0000 is replaced, not removed: the row still shows that the value held something a client does not normally send, and where, and it cannot be read as the clean value. An unpaired surrogate becomes what the driver makes of it in any other column, so an audit row names an object as that object's own row does. A WARN names the row, its action and its organization, never the text. U+FFFD needs a UTF8-encoded database, which is what the `pgvector/pgvector` image of the Compose files creates; nothing checks the encoding at startup. `AuditLogIntegrationTest` holds all of this to a real database.
- **The single sign-on handlers read `User-Agent` ahead of the audit write.** Spring Security's firewall checks a header's value when it is read, not when the request arrives, and throws for one holding a control character other than a tab. Tomcat reads a header as ISO-8859-1, so every byte from 0x80 to 0x9F is one: a crafted value, but also some ordinary UTF-8 text, such as an en dash. A controller gets the header from `RequestAuditContextArgumentResolver` before it runs, so such a request is refused with `400 REQUEST_REJECTED` before it does anything, and nothing of the header is logged or returned ([Requests the HTTP firewall refuses](#requests-the-http-firewall-refuses)). On the OAuth2 and SAML callbacks nothing reads the header before the success handler, and a read that throws next to the audit write, inside the block that logs a failed write and carries on, would let the sign-in complete without its `USER_LOGIN` row. Both handlers read it first, through `SignInUserAgent`. When the firewall refuses the header the sign-in itself is unchanged; its row is written with `user_agent` NULL and `metadata.user_agent_refused = true`, so it cannot be taken for a client that sent none. The handlers neither read the refused text around the firewall nor log it.
- System-driven state transitions are audited by the listeners in `audit/internal/AuditEventListener` — these run after the publishing transaction commits (or at once, for the few events published with no transaction), on a separate thread; `ip_address` / `user_agent` are NULL on those rows by design.
- **Audit actors.** `actor_id` is the authenticated user UUID for human-driven writes and NULL for system actors. The system-actor namespace is partitioned by `metadata.source`: `BOOTSTRAP` for env-driven reconciler writes ([AF-196](https://github.com/bablsoft/accessflow/issues/196)), unset for the existing query-lifecycle / datasource-deactivation listeners. Bootstrap writes also carry `metadata.change_kind` (`CREATE` / `UPDATE`) and a best-effort `metadata.changed_fields` list — encrypted fields (passwords, API keys, client secrets) are excluded from the diff because the persisted view masks them. Bootstrap rows participate in the same per-org HMAC chain as user-driven rows, so a mixed run (admin UI edit → restart with env vars → admin UI edit) verifies end-to-end.
- `metadata` JSONB contains context-specific information but **never** stores query result data (rows returned), passwords, or encryption keys.
- **Request provenance is inside the chain (#874).** `audit.api.AuditMetadataContributor` beans are merged into `metadata` *before* the row is serialised and hashed, so a contributed key is exactly as tamper-evident as an explicit one, and adding keys this way is hash-stable for every historical row (a new column would not be: `AuditChainHasher` canonicalises a fixed ten-field list). Explicit metadata wins on a collision, so `trigger=` is never clobbered; a throwing contributor never loses the row. The `serviceaccounts` contributor stamps every row written on an API-key request with `api_key_id`, `service_account` and, when the request named a human, `on_behalf_of_user_id`. A synchronous null-actor row written inside such a request (e.g. `SQL_REVIEW_BLOCKED`) carries the same keys — they describe the request the system action ran in, not an actor claim. Rows written off the request thread get nothing from the contributor; the query-lifecycle rows carry `on_behalf_of_user_id` explicitly from the request row.
- **HMAC-SHA256 hash chain.** Every new row carries `previous_hash` (the predecessor's `current_hash`, NULL only for the org's first chained row) and `current_hash = HMAC-SHA256(key, canonical(row) ‖ previous_hash)`. The canonical form is a length-prefixed concatenation of `id`, `organization_id`, `actor_id`, `action`, `resource_type`, `resource_id`, normalised JSON metadata, `ip_address`, `user_agent`, and ISO-8601 `created_at` — length-prefixed so the encoding is injective. The key is `AUDIT_HMAC_KEY` (hex-encoded, ≥ 32 bytes); when unset, the audit module derives the key from `ENCRYPTION_KEY` via HKDF-SHA256 with info string `accessflow-audit-hmac-v1` and logs a single WARN. Startup fails if neither key is available.
- **Per-organization insert serialization.** `DefaultAuditLogService.record(...)` takes a Postgres advisory lock (`pg_advisory_xact_lock(orgIdHigh ^ orgIdLow)`) inside the transaction before reading the prior row's hash, so concurrent writes to the same org cannot interleave and break the chain. The lock releases automatically on commit/rollback.
- **Audit rows commit on their own connection.** `record(...)` runs in its own short transaction on the `auditDataSource` pool, never on the caller's JPA connection: the caller's transaction, uncommitted changes and row locks are untouched by an audit write, and the audit row is committed as soon as `record` returns — it **survives a later rollback of the caller** and cannot see the caller's uncommitted rows. The `@Qualifier`s in `AuditDataSourceConfiguration` are what guarantee this (`@Primary` beats parameter-name matching, so an unqualified `DataSource` parameter binds the general pool and the audit commit then commits the caller's transaction); `AuditDataSourceConfigurationIntegrationTest` pins it.
- **Verifier endpoint.** `GET /api/v1/admin/audit-log/verify` (ADMIN only) walks the chain in ASC order, recomputes each row's HMAC, and returns the first row whose recorded `previous_hash` or `current_hash` does not match — see `docs/04-api-spec.md`. The verifier is scoped to the caller's organization. Pre-V26 rows have NULL hashes and are skipped without counting. A row whose `ip_address` carries a netmask is reported as a `current_hash_mismatch` as well. `inet` holds a netmask beside the address and the address is read without it, so the HMAC cannot tell `10.0.0.1/8` from `10.0.0.1`; the netmask length is therefore read with the row, in the same statement (`AuditLogEntity.ipMaskLength`), and `AuditChainHasher.verifies` refuses a row that has one. `record` writes none, and a row written with one before addresses were normalised never verified, so no row that was left alone changes its answer. The verifier does not vouch for a chain read from a table that has row-level security switched on either. Under it a policy decides, statement by statement, which rows a reader is shown, and can change the role the rest of the transaction runs as, so the chain the verifier was shown says nothing about the rows another statement sees. AccessFlow never switches it on for `audit_log`. The verifier therefore asks the catalog whether it is on for the table, whoever is reading (`AuditLogRepository.isRowSecurityEnabled`), after the rows are read and in the same transaction, and if so answers `row_security_enabled` and names no row. The all-organizations sweep learns which organizations exist from the same table, so there it fails as a whole (`AuditChainUnverifiableException`) and the startup verifier logs an error. **The table is not trusted by its name alone.** Application code names it `audit_log`, and PostgreSQL resolves a bare name through the connection's `search_path`. `AuditTable` therefore finds the table on the writer's connection by what only the audit role can give it — an ordinary, permanent table that the writer's own role owns. `record` writes to it by its schema-qualified name, and every row the verifier reads says which relation it came from (`AuditLogEntity.tableOid`, read in the row's own statement): when the name does not lead to that table before the read, or any row came from another relation, it answers `not_the_audit_table`, names no row, and the sweep fails as a whole. The audit pool's role must therefore own the table, as V38 leaves it; where it does not, the backend refuses to start (`AuditTable.requireAtStartup`, on `ApplicationReadyEvent`), because every audit write would fail and most callers only log that.
- **Separate audit-writer DB role.** Issue #67 / V38, made effective by #1420 / V217. A dedicated Postgres role (`AUDIT_DB_USER`, default `accessflow_audit`) owns `audit_log` and is the only principal that can INSERT. The general `DB_USER` keeps SELECT for the admin read endpoint; INSERT/UPDATE/DELETE/TRUNCATE are revoked at the database layer — a compromised general connection cannot rewrite or wipe history. Writes are routed through a separate Hikari pool (`auditDataSource` bean in `audit/internal/config`); reads continue through the primary JPA `DataSource`. V38 aborts startup if the audit role is not provisioned ahead of time (`deploy/postgres-init/01-audit-role.sql` for Compose, the `audit-role-provisioner` initContainer for Helm). **Four conditions make the revoke real**, and all are checked by "Verifying the grants" in [docs/09-deployment.md → audit_log role separation](09-deployment.md#audit_log-role-separation): (1) `DB_USER` is not a member of the audit role — provisioning grants the membership only so a non-superuser can run V38's ownership transfer, and V217 ends it through the provisioned `accessflow_provisioning.release_audit_membership()` function, because a member holds the owner's privileges and can `SET ROLE` to it; deployments provisioned before #1420 keep the membership until upgraded as that section describes. (2) `DB_USER` does not own the `public` schema — a schema's owner may `DROP` any table in it, so provisioning hands the schema to an administrator and leaves `DB_USER` only `CREATE`; where a managed provider does not allow that, `DB_USER` can still drop `audit_log` wholesale (never edit it), which the backend's next audit write exposes. (3) `DB_USER` is not a superuser — PostgreSQL never checks a superuser's privileges. (4) `DB_USER` cannot create a schema — a bare `audit_log` is looked up along the `search_path`, so provisioning gives it neither ownership of the database nor `CREATE` on it (a schema it already owns, and a temporary relation on one of its own sessions, are not taken away by that); the backend also writes to the table by its schema-qualified name and the verifier refuses a read that reached another relation. In the bundled Docker Compose stacks (the zero-config demo and the production-style file) `DB_USER` *is* the image's superuser, so there the database does not enforce the separation; only the application's routing and the HMAC chain apply.

Deferred (tracked as separate GitHub issues):

- Exporting hashes in `GET /admin/audit-log` row responses (the verifier is the canonical tamper-detection surface today).

### What a passing verification does not show

`ok: true` means that the rows with hashes which the application's database connection was shown for one organization form an unbroken chain made with the deployment's HMAC key. It does not mean that the log is complete, that every row the backend tried to write is in it, or that it holds what was first written. A verification passes in each of these cases:

- **Rows missing from the end.** A row's hash covers the rows before it, and nothing covers the last row. When the newest rows of an organization are deleted, or all of them, what is left verifies, and so does a database restored from an older backup. `rows_checked` is lower only until as many rows have been written again: later rows chain on from what is left, so the gap ends up inside a chain that verifies. The all-organizations sweep does not list an organization that has no rows left.
- **Rows that were never written.** Most callers treat an audit write as best-effort: a failed write is logged and the action it describes still happens. Such a row leaves no gap in the chain.
- **Rows without hashes.** A row whose `current_hash` is NULL is skipped and not counted while no row with a hash comes before it, which is how rows written before V26 pass; such a row can also be changed or removed unseen. The verifier cannot tell it from a row added later with no hashes that sorts before the chain's first row, or from the rows of an organization whose hashes were all set to NULL: that organization verifies with `rows_checked` 0, and the next row written starts a new chain. An installation that started on V26 or later has no row without hashes, so there the `rows_checked` of a verification with no window should match the organization's row count (`total_elements` of `GET /admin/audit-log` with no filter), rows written between the two calls aside.
- **A chain computed again with the key.** The hash is an HMAC, so whoever has `AUDIT_HMAC_KEY` (or, where that is unset, the `ENCRYPTION_KEY` it is derived from) and can write to the table can change a row and compute its hash, and every hash after it, again. The backend holds both the key and the audit role's password. The chain can therefore be evidence only of changes made without the key, and is none of what the backend, or someone holding its secrets, wrote.
- **A read the table did not answer.** The verifier reads `audit_log` through the application's own database connection, as the list, the exports and the audit sinks do, and answers for the rows that read returned. Whoever decides what that connection is shown, a database superuser and the table's owner among them, decides what is verified. The verifier looks for two such arrangements: row-level security on the table, and a name that leads its read to another relation than the table the writer writes (`not_the_audit_table`). The list, the exports and the sinks make no such check of their own.

Two smaller things pass as well. In `metadata`, a key whose value is JSON `null` is left out of the hash and a fraction is compared as a double, so adding `"key": null` to a row, or changing a fraction beyond a double's precision, is not seen. And a verification with a `to` bound says nothing about the rows at or after it.

What shows rows that were removed, stripped of their hashes or rewritten is a copy kept outside the database, compared with the table; nothing shows a row that was never written. An [external audit sink](05-backend.md#siem--worm-audit-streaming-628) is sent each row with its `previous_hash` and `current_hash`, a new sink from the first row on, and an `S3_OBJECT_LOCK` sink keeps them under a retention lock. A row reaches a sink some time after it is written (the drain runs every 30 seconds by default, and an `S3_OBJECT_LOCK` sink holds a partial segment for up to `segment_max_age`, 15 minutes by default), so the newest rows may be in no copy yet. AccessFlow does not compare the table with a copy: that comparison, and keeping a row count outside the database to compare `rows_checked` with, is the operator's.

### Compliance reporting & signed exports (AF-459)

The `compliance` module produces pre-built compliance reports and signed exports for audit evidence. It is read-only and gated to the `AUDITOR` (and `ADMIN`) role.

- **Query reports are computed from the immutable `query_snapshots` forensic record** (AF-449) — never from live, mutable query rows — so a report reflects exactly what executed. Two query reports: **classified-data access** (executed queries joined to `data_classification_tag` by datasource + table name, surfacing which queries touched PII/PCI/PHI/GDPR/FINANCIAL/SENSITIVE objects) and a **regulatory audit trail** of DDL/DELETE operations whose approver names are read from the snapshot's embedded review-decision JSON (forensically correct as of execution time). The **deployment-metrics** report (#986) is the exception: it is computed at read time from live `deployment_requests` rows, so an outcome reported after an export changes the numbers a later export of the same period shows — the signature attests to what the export contained at generation time (its `generated_at`), not that the period is closed.
- **Digital signature.** `GET /api/v1/admin/compliance/reports/export?type=…&format=PDF|CSV` renders the report and returns a **detached RSA signature** (`SHA256withRSA`) over the exact delivered bytes, reusing the deployment's JWT RS256 key pair (`security.api.ExportSignatureService`) — no new secret. The signature, its algorithm, and the content SHA-256 are returned as response headers (`X-AccessFlow-Signature`, `X-AccessFlow-Signature-Algorithm`, `X-AccessFlow-Content-SHA256`). `GET /api/v1/admin/compliance/signing-certificate` publishes the PEM public key so an auditor verifies offline: `openssl dgst -sha256 -verify key.pem -signature sig.bin report.pdf`.
- **Hash chained into the audit log.** Every export records a `COMPLIANCE_REPORT_EXPORTED` audit entry (`resource_type=compliance_report`) whose `metadata.content_sha256` and `metadata.signature` capture the exported bytes — so the export's hash is embedded in the tamper-evident HMAC chain and is itself detectable against later edits via the audit verifier. This audit write is **integrity-critical: if it fails, the export fails** (it is not swallowed, unlike the best-effort audit-CSV meta-audit).
- **No new persisted data.** Reports reuse `query_snapshots` (V89) + `data_classification_tag` (V90, whose `idx_dct_org` index was added for this org-wide scan); the only schema change is the `AUDITOR` value added to the `user_role_type` enum (V91). The regulatory audit trail also carries each snapshot's `effective_sql` (V187, #937) — the redacted statement as executed — in its JSON rows and both export formats.

### CSV exports opened in a spreadsheet

People open a CSV export in Excel, LibreOffice or Google Sheets, and a spreadsheet reads a cell that
begins with `=`, `+`, `-` or `@` as a formula. A formula can read other cells and send them
elsewhere through a link, and on a loosely configured installation it can start a program. The
exports carry text that other people wrote: a failed sign-in for a known email address is audited
with whatever `User-Agent` the caller sent, and a result export is a copy of rows from a customer
database.

So every CSV cell is built by one class, `core.api.CsvCell`, and no export has escaping code of its
own. This covers the audit log, the query history, the compliance reports, the weekly dashboard
summary, the attestation evidence, the over-provisioned access report, the query result export and
the result attachment of a recurring query's email.

- **Text gets a single quote in front where it could be read as a formula.** Text is anything a
  person or a customer database supplied: a name, an email address, a comment, statement text, a
  table or operation name, a user agent, a result cell, a result column name. The quote goes in
  front of the cell when its first visible character is `=`, `+`, `-`, `@` or a compatibility form
  of one of them, such as the full-width `＝`. White space, invisible characters and double quotes
  are skipped when looking for that character, because a reader may drop them. `=SUM(A1)` is
  delivered as `'=SUM(A1)` and opens as text. LibreOffice shows the quote; another program may hide
  it.
- **The same check runs after every `;`, tab and line end inside the cell.** A reader does not have
  to separate on commas. One that separates on `;` or on tabs cuts a cell at those characters
  whatever the quoting, and at the line ends inside it too, and what follows then starts a cell of
  its own. So `a;=SUM(A1)` is delivered as `a;'=SUM(A1)`, and a line of statement text that begins
  with `--` as `'--`. A cell that begins with a tab or a line end gets a quote whatever follows.
- **A number stays a number.** A value the application produced itself (a number, a timestamp, an
  id, an enum name) is written as it is. So is a text cell that holds only a plain decimal number,
  such as `-12.50` or `+7`: some engines return numbers as text, and a number cannot run anything.
- **A cell holding `;` or a tab is quoted**, in addition to what RFC 4180 requires (comma, double
  quote, CR, LF), so a reader that separates on commas and on those too keeps the cell whole.
  LibreOffice separates on `,` and `;` by default.

What follows from it:

- **A result export is not an exact copy of such a cell.** `-`, `+1 555 0100`, `@handle` and
  `-- a comment` all arrive with a single quote in front, and so does a later line or `;`-separated
  part that begins that way. A program that reads the file sees the quotes too. The same applies
  inside `metadata_json` of the audit log export. The stored result, the results grid and the PDF
  export are unchanged.
- **A signed export signs the file as delivered.** The writer adds the quotes before the SHA-256
  and the RSA signature are computed, so `X-AccessFlow-Signature` verifies against the downloaded
  bytes and removing a quote invalidates it.
- **It is not reversible.** A cell that already held a single quote in one of those places looks
  the same as a changed one.
- **What it covers, and what it does not.** A reader that separates on commas, on `;` or on tabs is
  covered, and LibreOffice 25.2 was checked with each of the three and with formula evaluation
  switched on. Excel and Google Sheets were not opened. A reader set to separate on another
  character, such as a space, or to use `'` as its text delimiter is not covered. OWASP notes that
  Excel may drop the protection when the file is saved as CSV and opened again. Excel in a locale
  whose list separator is `;` shows each line in one column when the file is opened directly, so
  import it there with the comma chosen as the delimiter.
- **Not covered at all:** `GET /api-requests/{id}/response` returns the stored response of a
  governed API call. AccessFlow did not write that body, so when it is CSV its cells are passed on
  as stored.

---

## HTTPS and Transport Security

- All production deployments must run behind TLS termination (nginx ingress or load balancer).
- The Spring Boot backend sets `server.ssl.enabled=false` by default — TLS is handled at the ingress layer.
- `HttpOnly; Secure; SameSite=Strict` cookies for refresh tokens prevent CSRF and XSS token theft.
- CORS is configured to allow only the configured frontend origin (`accessflow.cors.allowed-origin`, env var `CORS_ALLOWED_ORIGIN`).
  The allowed methods are `GET`, `POST`, `PUT`, `PATCH`, `DELETE` and `OPTIONS`.

---

## Requests the HTTP firewall refuses

Spring Security's `StrictHttpFirewall` refuses a method or URL it does not allow when a request
arrives. A header's value, a header's name and a parameter's name it checks only when something
reads them: it refuses a control character in any of the three, a tab in a header's value
excepted, and a code point Unicode has not assigned. Tomcat reads headers as ISO-8859-1, so every
byte from 0x80 to 0x9F is a control character, and some ordinary UTF-8 text contains one. Left as
it comes, that has four consequences, each closed in one place:

- **A refusal that quotes the request.** The firewall's exception quotes what it refused: a
  header's value, so a credential when the header is `Authorization` or `X-API-Key`. Spring's
  `DEBUG` loggers print that message, and Spring Security's observations mark it on the request's
  trace span, which a tracing backend receives. `ApplicationFirewall`, the `HttpFirewall` bean,
  wraps the strict firewall and throws in its place an exception that says only what was refused:
  *the value of the Authorization header*, never the value, and a header's name only when it is
  an ordinary one (at most 64 letters, digits, hyphens and underscores), which is then not what
  was refused. It logs the same words at `DEBUG`, the one line of the log that says which header
  it was; the answer does not say. A refused URL is another matter. Its path is where the path of any request
  is, in the `http.url` of the request's span and in an access log.
- **An answer that is not one.** Left to itself, Spring Security answers a refusal through the
  container's error page. `/error` needs authentication here, so a refused request was told
  `401`. `SecurityExceptionHandler` is the `RequestRejectedHandler` bean instead and writes
  `400 REQUEST_REJECTED` itself. `GlobalExceptionHandler` gives the same answer when a header is
  read for a controller, where it had been the catch-all's `500` with the exception logged at
  `ERROR`, and `ScimErrorHandler` gives it in the SCIM envelope. Nothing refuses a request once
  part of its answer has gone out; if a filter ever did, `SecurityExceptionHandler` throws, and
  the container appends its error page and ends the connection, where returning would have closed
  a cut answer as if it were whole.
- **A request refused after it was carried out.** Spring MVC reads `Accept` after a controller
  has returned, to choose the form of the answer, and again while it looks for an exception
  handler. Checked only then, a refused value turned a sign-in that had happened, its
  `USER_LOGIN` row written and its refresh cookie set, into an error answer. It reads six more
  headers that late once an answer carries an `ETag`, a `Last-Modified` or a file: `If-Match`,
  `If-None-Match`, `If-Modified-Since`, `If-Unmodified-Since`, `If-Range` and `Range`. No answer
  carries one today, so those values went unchecked and the request was served.
  `ApplicationFirewall` checks all seven when the request arrives, so that the first answer to
  carry one cannot be refused after it was made.
  Every other header the application reads is read in a filter or before the controller runs,
  but for `X-AccessFlow-Application`, which is read while the audit row is written and dropped
  when it is refused ([Calling application](#calling-application-938)).
  `RequestRejectedIntegrationTest` sends the refused byte in each of 32 headers and holds a
  sign-in to *refused with nothing done, or carried out and answered 200*, and sends it in the
  six on a `GET` that answers with a `ResponseEntity`. A new read of a request header after a
  controller has acted would reopen this.
- **An audit row lost.** The single sign-on handlers, under
  [Audit Log Integrity](#audit-log-integrity) above.

A header nothing reads is still never checked: checking every header on arrival would refuse a
request for a cookie or a proxy header the application never looks at. Two endpoints read every
header of a request, so there any header the firewall refuses refuses the request: `/mcp`, whose
transport collects the headers before a tool runs, and the `/ws` handshake, which copies them
before it upgrades the connection. A request refused when it arrives (its method, its URL, one of
the seven headers above) is answered before any security filter has run, so that `400` carries
none of the [security headers](#security-headers) below; one refused later carries them. And
*nothing done* means nothing of what the request asked for: a request that presented an API key
has by then had the key's `last_used_at` stamped and a slot of its rate limit taken, as any
request with that key has.

### A request that is malformed in other ways

The same two things, a `500` and an `ERROR` line quoting the client, were what a request got that
the framework could not take as it came, with no account needed: `GlobalExceptionHandler` had a
catch-all and no case for these. Each is now answered as the client's error
([04-api-spec.md → General](04-api-spec.md#general) lists the answers), and none of them lets the
request write a line of its own into the log at the default level:

- **A body that is no JSON, or holds a value of the wrong kind.** The JSON parser's message quotes
  the value it could not convert, and an escaped line break in the body arrives in it as a line
  break: in the default console format, a line of the client's own in the log. `400`.
- **A multipart body that cannot be parsed.** Spring parses one before it looks for a controller,
  on any path. A part whose `filename*` names a charset is asked for that charset, and the JDK's
  exception is the name, line feed included. `400`. A fault of the server's own (an upload
  directory that is gone, a request record whose constructor throws) ends up in the same
  exceptions, so the handler logs which exceptions were in the chain, never their messages: at
  `DEBUG` when the chain comes down to a parser's verdict on the input (whatever the parser hangs
  under it: a date or an address that does not parse) or to the client going away, at `WARN`
  otherwise.
- **A query string or form body Tomcat cannot read as parameters** (`?a=%zz`, more than 1,000
  parameters). Tomcat's exception quotes the request. It is thrown when the parameters are first
  read, which the actuator does for every request, so `ApplicationFirewall` turns it into the
  refusal above (`400 REQUEST_REJECTED`). A body Tomcat found too large is not a refusal and is
  answered `413`.
- **A method, a content type or an answer format the endpoint does not have, a missing
  parameter.** Whatever Spring itself classes as the client's error (an `ErrorResponse` with a
  4xx status) keeps that status (`405`, `415`, `406`, `400`, `413`) and the headers it
  prescribes; which exception it was is logged at `DEBUG`.
- **A form body sent with `PUT`, `PATCH` or `DELETE`.** Spring's form-content filter read it into
  parameters ahead of the security filters, on any path, and a body it could not decode was thrown
  from there: an `ERROR` line of the container's quoting the character, and a `401` through the
  error page. No endpoint takes such a body, so the filter is off
  (`spring.mvc.formcontent.filter.enabled=false`).
- **A Slack callback whose body is no form.** With a query string on the request Spring hands the
  controller the body as it was sent, and the callback decodes it itself. A body it cannot decode
  is answered like one with a bad signature (`401`).
- **A failed single sign-on.** The failure handlers log the provider's message, which on OAuth2 is
  the `error` and `error_description` of the callback's query and on SAML quotes the posted
  response. The handlers' own line is logged on one line: control characters and line separators
  become `?`, and it is cut at 1,000 characters (`LoggedText`).

Those are fixes at the place each line is written, and the next logger that quotes its input
would reopen them. Two more are made where every line is written
([05-backend.md → Observability and tracing](05-backend.md#observability-and-tracing)):

- **The message of a log line** goes through `LineSafeMessageConverter`. A line break that a
  logger's argument brings is written as an escape, so the argument stays on its line. A line
  break the logger wrote itself, in its format or in a message it built whole, stays a line break
  but every line after the first begins with `    | `. Every other control character but the tab,
  and the characters that reorder how a line reads, are written as escapes. This is what covers
  the loggers nobody here can change. With SAML active, OpenSAML logs attributes of a posted
  response at `ERROR` before the failure handler runs, and an XML attribute can carry a line feed
  (`&#10;`): it passes them as arguments, so they are escaped. With no configuration at all,
  Spring Security's OAuth2 authorize filter logs the provider id of the path at `WARN`, and the
  firewall keeps CR and LF out of a URL but not ESC, vertical tab, form feed or U+0085: escaped.
  Tomcat logs a servlet exception's text in a message it builds whole, and so does Hibernate for
  a database error, which quotes the offending value: a line break in those is marked. The
  application has some fifty statements of the form `log.warn("…: {}", ex.getMessage())`:
  arguments, escaped.
- **The stack trace of a log line** goes through `OneLineThrowableProxyConverter`, which writes a
  line break or other control character inside any exception message as an escape, however deep
  in the cause chain.

What that gives a reader of the plain-text log, and what it does not:

- No text from a request starts at the margin, where an entry starts. A reader that anchors an
  entry at the start of a line (a person, a multi-line rule keyed on the timestamp) cannot be
  shown a forged entry.
- A marked continuation line is still a line. Where a logger built the message whole around a
  client's line break, a consumer that takes every line for a record, or matches an entry
  anywhere in a line, still sees the client's text as one, six columns in. A deployment that
  ships its logs to such a consumer should use a JSON format
  (`ACCESSFLOW_LOGGING_STRUCTURED_FORMAT`), where an entry is one line by construction.
- The stack trace half depends on the pattern. Spring Boot's default patterns name the
  converter; a custom `logging.pattern.console` or `logging.pattern.file` that does not name
  `%lineSafeEx` gets logback's own, and an exception message is printed as it is. The message
  half serves every pattern.
- Zero-width and other format characters are not escaped (they join letters in several
  scripts), so a search for a word can be defeated. A message has no length limit, so text
  padded to the width of a terminal wraps to the start of the next row on screen. The JSON
  formats escape CR, LF and the control characters, but write U+2028 and U+2029 as they are.
- To get logback's own behaviour back: `logging.exception-conversion-word=%wEx`, and a conversion
  rule in a `logback-spring.xml` for each message word the pattern uses.

What is left as it is:

- **`DEBUG`.** With `org.springframework.web` at `DEBUG`, Spring prints the parser's message for an
  unreadable body. Nothing here changes what the framework logs at that level; a line break in it
  is escaped or marked like any other.
- **A read in a Spring Security filter.** The OAuth2 authorize filter reads a parameter itself and
  catches whatever that throws: an undecodable query there is logged by that filter, with the
  firewall's wording and not Tomcat's, and answered through the error page (`401`), as an unknown
  provider id is. A form body too large on a single sign-on callback goes to the error page the
  same way.
- **The `406`.** Spring MVC learns that it cannot write an answer in a form the client accepts
  only once the controller has returned, so the `406` for `Accept: text/plain` on a `POST` comes
  after the request was carried out: a sign-in sent that way writes its `USER_LOGIN` row and sets
  the refresh cookie. Unlike a refused `Accept`, this one passes the firewall, and refusing it
  earlier would take a `produces` on every mapping.

`MalformedRequestIntegrationTest` holds these answers on a real Tomcat, the `406` included; the
`413` and the missing parameter are held by `GlobalExceptionHandlerTest`.

---

## Security Headers

The Spring Boot API sets the following response headers:

```
X-Content-Type-Options: nosniff
X-Frame-Options: DENY
X-XSS-Protection: 1; mode=block
Strict-Transport-Security: max-age=31536000; includeSubDomains
Content-Security-Policy: default-src 'self'
```

---

## Secrets Management

| Secret | How to Supply |
|--------|--------------|
| `ENCRYPTION_KEY` | Environment variable / Kubernetes Secret |
| `JWT_PRIVATE_KEY` | Environment variable / Kubernetes Secret (PEM format) |
| `AUDIT_HMAC_KEY` | Environment variable / Kubernetes Secret (hex, ≥ 32 bytes). Optional — when unset, derived from `ENCRYPTION_KEY` via HKDF-SHA256. |
| `AI_API_KEY` | Environment variable / Kubernetes Secret |
| `DB_PASSWORD` | Environment variable / Kubernetes Secret |
| Customer DB credentials | Stored encrypted in DB; never in env vars. Optionally a secret **reference** resolved from HashiCorp Vault / AWS Secrets Manager / Azure Key Vault at credential-use time (AF-448 — see "External secret stores" above) |
| `ACCESSFLOW_SECRETS_VAULT_TOKEN` / `_APP_ROLE_SECRET_ID`, `ACCESSFLOW_SECRETS_AWS_SECRET_ACCESS_KEY`, `ACCESSFLOW_SECRETS_AZURE_CLIENT_SECRET` | Environment variable / Kubernetes Secret (only when the respective secret-store provider is enabled with explicit credentials; cloud-native identity needs none) |
| SAML keystore password | Environment variable / Kubernetes Secret |

For Kubernetes deployments, all secrets should be injected via `secretKeyRef` in the deployment manifest, not hardcoded in `values.yaml`.

---

## Recommended Customer Database Service Account Setup

```sql
-- PostgreSQL example: minimum privilege service account for AccessFlow
CREATE USER accessflow_svc WITH PASSWORD 'strong_random_password';

-- Read-only access (for datasources where only SELECT is needed)
GRANT CONNECT ON DATABASE app_prod TO accessflow_svc;
GRANT USAGE ON SCHEMA public TO accessflow_svc;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO accessflow_svc;

-- Or for write access (AccessFlow enforces review before any write reaches here)
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO accessflow_svc;

-- Do NOT grant SUPERUSER, CREATEDB, CREATEROLE, or DDL privileges
-- unless can_ddl is intentionally enabled in the datasource config
```
