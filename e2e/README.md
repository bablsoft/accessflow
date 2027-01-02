# AccessFlow End-to-End Tests

Self-contained Playwright suite. It spins up Postgres + Redis + the AccessFlow
backend + frontend via [`docker-compose.e2e.yml`](docker-compose.e2e.yml), then
drives Chromium against `http://localhost:5173` to exercise the real auth flow.

The backend's [`bootstrap` module](../backend/src/main/java/com/bablsoft/accessflow/bootstrap/internal/)
seeds a deterministic admin on first start (idempotent — re-running compose
without volumes re-seeds it):

| Setting | Value |
|---------|-------|
| Organization | `E2E Test Org` |
| Email | `e2e@accessflow.test` |
| Password | `E2ePassword!123` |
| Role | `ADMIN` |

## Running locally

Requirements: Node 24, Docker (with Compose v2, and 8 GB of memory for its VM on
Docker Desktop — the frontend image build alone peaks above 2.5 GB), and Playwright
browsers (installed on first run).

```bash
cd e2e
npm ci
npx playwright install --with-deps chromium

# Bring the full stack up — builds backend + frontend images from the working
# tree. First run takes ~3-4 min; subsequent runs use cached Docker layers.
npm run stack:up

# Run the suite (Chromium, baseURL=http://localhost:5173)
npm test

# Tear the stack down (drops the Postgres volume so the next run re-seeds)
npm run stack:down
```

Headed mode for debugging:

```bash
npm run test:headed
```

Tail backend / frontend logs while the stack is running:

```bash
npm run stack:logs
```

## How the stack wires together

- **Postgres** (`postgres:18`) on the compose network. Audit role provisioned
  via [`../deploy/postgres-init/01-audit-role.sql`](../deploy/postgres-init/01-audit-role.sql),
  mounted into `/docker-entrypoint-initdb.d/`.
- **Redis** (`redis:8-alpine`) on the compose network.
- **Mailcrab** (`marlonb/mailcrab:v1.10.0`, pinned because later images drop the
  `wget` its healthcheck needs) — SMTP catcher. The backend's
  bootstrap reconciler points system SMTP at `mailcrab:1025`, so any
  transactional email the product sends (today: password-reset emails) is
  captured here instead of leaving the stack. Mailcrab's HTTP/JSON API is
  published on `localhost:1080` so the specs can poll it for the rendered email
  and scrape the one-time token from the URL. Every spec reads the address
  through `mailcrabBase()` in [`helpers/datasources.ts`](helpers/datasources.ts);
  set `E2E_MAILCRAB_BASE` (for example `http://localhost:11080`) when your stack
  publishes Mailcrab on another port.
- **Backend** built from [`../backend/Dockerfile`](../backend/Dockerfile). Boots
  with `ACCESSFLOW_BOOTSTRAP_ENABLED=true`, which makes the bootstrap reconciler
  create the org + admin (and seed system SMTP pointing at Mailcrab) on
  `ApplicationReadyEvent`. Published on `localhost:8080`.
- **Frontend** built from [`../frontend/Dockerfile`](../frontend/Dockerfile),
  served by nginx. Published on `localhost:5173`. Its runtime config defaults
  `apiBaseUrl` to `http://localhost:8080`, which matches the published backend
  port — so the browser talks to the backend directly via CORS.

Every service has a healthcheck and the `npm run stack:up` script passes
`--wait`, so the command does not return until all five are healthy (or fails
fast).

## What the suite tests

`tests/auth.spec.ts` covers three sequenced scenarios:

1. **Login** with the seeded admin → redirected to `/editor` → a protected
   request (`GET /api/v1/users/me`) returns 200.
2. **Transparent refresh on 401** — the access token is intentionally corrupted
   via `window.__authStore.setState({ accessToken: 'broken' })`. The next
   protected request still succeeds because the response interceptor in
   [`frontend/src/api/client.ts`](../frontend/src/api/client.ts) catches the
   401, calls `/auth/refresh` with the HttpOnly cookie, retries, and rotates
   the in-memory token.
3. **Logout** clears the auth store and redirects to `/login`.

`tests/auth-session-expiry.spec.ts` covers the **failure** branch of the same
refresh interceptor — i.e. the case where `/auth/refresh` itself returns 401
because the refresh cookie has been revoked out-of-band (logout from another
tab, admin revocation, cookie eviction, …). The spec logs in, calls
`context.clearCookies()` to drop the `HttpOnly` refresh cookie at the browser
level, corrupts the in-memory access token via `window.__authStore.setState`,
and fires `window.__apiClient.get('/api/v1/me')`. It then asserts that:

1. A **"Session expired"** AntD toast appears (rendered via the
   `messageBridge` set inside `<AntdApp>` by `MessageBridgeBinder`).
2. The `navigationBridge` (bound by `NavigationBridgeBinder`) drives a soft
   React Router navigation to `/login` — no full page reload, so the toast
   portal survives the redirect.
3. The auth store is fully cleared (`user === null`, `accessToken === null`).

`tests/auth-login-failures.spec.ts` covers the four failure modes of the
login form so regressions in `LoginPage` error rendering or
`authStore.login` error mapping fail loudly:

1. **Empty email** — submitting with the email blank surfaces the AntD
   `Form.Item` "Email is required." error and fires no `POST /auth/login`.
2. **Invalid email format** — `not-an-email` triggers "Enter a valid email
   address." and fires no request.
3. **Wrong password (real 401)** — the seeded admin email plus
   `WrongPassword!` returns 401; the spec asserts the `role="alert"` banner
   with "Invalid email or password.", the `TraceIdFooter` label, that the
   password field is cleared, and that the email is retained.
4. **Server 500 (intercepted)** — `page.route()` injects a 500 with a
   synthetic `application/problem+json` body carrying a known `traceId`.
   The spec asserts the alert banner renders and that
   `TraceIdFooter` shows the truncated trace id.

`tests/auth-forgot-password.spec.ts` covers the password-reset recovery path
end-to-end, including the SMTP send + email scrape via Mailcrab:

1. **Invalid token** — visiting `/reset-password/this-token-does-not-exist`
   renders the generic "This reset link is invalid or has expired." Alert and
   no password form.
2. **Mismatched confirm** — fills `password` and `confirm_password` with
   different values, asserts the inline "Passwords do not match." AntD
   validation error fires, and confirms no `POST /api/v1/auth/password/reset/`
   request leaves the browser.
3. **Happy path** — clicks the *Forgot?* link on `/login`, submits the admin
   email, polls Mailcrab (`GET /api/message/{id}`) for
   the rendered email, extracts the one-time token from the reset URL with
   `/\/reset-password\/([A-Za-z0-9_-]+)/`, sets a new password, asserts the
   "Password updated. Sign in to continue." banner on `/login`, and logs in
   with the new password to confirm it landed.
4. **Replay used token** — consumes a fresh token, then re-visits the same
   URL and asserts the server-rejected (USED, HTTP 422) state renders the
   invalid-link Alert.

A `test.afterAll` mints one final reset token and applies it to put the
admin password back to `E2ePassword!123` so the rest of the suite stays
unaffected.

`tests/auth-invitation.spec.ts` covers the admin → invitee onboarding loop
end-to-end, including the SMTP send + email scrape via Mailcrab:

1. **Invalid token** — visiting `/invite/this-token-does-not-exist` renders the
   error alert and no password form.
2. **Mismatched confirm** — admin invites a fresh address, the spec scrapes the
   token from Mailcrab, opens `/invite/{token}`, fills mismatched passwords, and
   asserts the inline "Passwords do not match." validation fires while no
   `POST /api/v1/auth/invitations/{token}/accept` request leaves the browser.
3. **Happy path** — two browser contexts (admin + invitee). Admin logs in, opens
   the **Invite via email** modal, sends an invitation for a per-run unique
   address, and asserts that it is listed on the **Invitations** tab. The spec pulls
   the token from Mailcrab, the invitee context visits `/invite/{token}`,
   asserts the preview greeting renders ("You have been invited to E2E Test Org
   as ANALYST"), sets a new password, gets redirected to `/login`, and finally
   logs in as the brand-new user to confirm it lands on `/editor`.
4. **Replay accepted token** — re-visits the same token after acceptance and
   asserts the server-rejected (`INVITATION_ALREADY_ACCEPTED`, HTTP 422) state
   renders the error alert.

Test scenarios are kept isolated by using `invitee-${randomUUID()}@e2e.local` as
the invited address so CI retries and partial re-runs don't trip the
`DUPLICATE_PENDING_INVITATION` (409) or `EMAIL_ALREADY_EXISTS` (409) guards.
Tests 3 and 4 share the captured token via a module-scoped `let`, which is
safe because `fullyParallel` is off — a file's tests always run in order on
one worker (only distinct files run concurrently).

`tests/datasource-create-wizard.spec.ts` drives the five-step datasource
creation wizard:

1. Logs in as the seeded admin and opens `/datasources/new` via the
   **Add datasource** button on the list page.
2. Picks the bundled **PostgreSQL** option (asserting the `Bundled` badge).
3. Asserts the connection form is pre-filled with port `5432` and SSL mode
   `VERIFY_FULL`, then switches SSL mode to `DISABLE` so the bare `postgres:18`
   container (no TLS configured) accepts the JDBC handshake.
4. Fills name / host / database / username / password targeting the compose
   network's own Postgres (`postgres:5432/accessflow`).
5. Clicks **Save and test**, then **Test connection**, and asserts the success
   Alert shows a real `Connected · {ms} ms` latency.
6. Clicks **Next**, then **Save and continue** on the Configuration step.
7. On the Access step, picks a review plan and grants an analyst (both created
   through the API first), checking that the *no plan* and *nobody has access*
   warnings go away.
8. Clicks **Save and finish** and asserts the wizard lands on
   `/datasources/{id}/settings` with the *Datasource created* toast and
   *Permissions · 1*, and that the analyst's datasource list contains it.

The second test in the file fills the same form from a `postgres://` connection string (#1442): the
string picks PostgreSQL and fills every field but the name, the input is emptied, and the connection test passes.

`tests/datasource-duplicate.spec.ts` (#1444) covers copying a datasource into the wizard:

1. **From the settings page** — **Duplicate** opens the wizard with the source's connection, a
   "(copy)" name and an empty password. Saving without a password sends nothing. With one, the
   connection test passes and the copy ends up with the source's limits and environment.
2. **From the type step** — picking a datasource under *Copy an existing datasource* fills in the
   connection step, and the browser's Back asks before it drops the copy.
3. **An unknown source** — a message, and a button that leads to the empty wizard.

`tests/datasource-list.spec.ts` (AF-271) locks down the three regression-prone
interactions on `/datasources`:

1. **Search narrows by name** — seeds two datasources whose names embed a
   `ALPHA`/`BRAVO` suffix, asserts both cards render, types `ALPHA` into the
   search box and asserts only one card stays visible. Filter is client-side,
   no network wait. A `zzz-no-match-zzz` fill then proves the empty branch
   fires (the page reuses the empty-state copy for "filter matches nothing").
2. **Delete via settings page** — clicks the BRAVO card → settings → the
   page-level **Soft-delete datasource** button, confirms the `Modal.confirm`
   dialog (scoping the OK click to the dialog because the page-level button
   shares the same label), and asserts the spec lands back on `/datasources`
   with the *Datasource deactivated* toast and the BRAVO card's pill flipped
   to **inactive**. ALPHA must still show **active**.
3. **Empty state** — stubs the `GET /api/v1/datasources` response with
   `page.route()` to return an empty page (mirrors the pattern in
   `query-list.spec.ts`) and asserts the empty-state copy renders with no
   cards visible.

The issue body asks for a fourth case — "delete a datasource that has queries
against it → backend 409 → error toast" — but the backend's
`DatasourceAdminServiceImpl.deactivate()` always returns 204 (no
dependent-query guard). That case is intentionally dropped; see the top-of-file
comment in the spec.

`tests/query-submit.spec.ts` covers the core "pick datasource → write SQL →
submit" loop on `/editor` against the real backend. The spec uses the shared
`createPostgresDatasource` helper in [`helpers/datasources.ts`](helpers/datasources.ts)
to seed the datasource over REST (the wizard spec already covers the UI
flow — re-driving it here would just retest the wizard). Four serial tests:

1. **Happy path** — picks the seeded datasource, waits for the schema
   introspection response, types `SELECT 1` into CodeMirror (with a
   trailing `Escape` to dismiss any autocomplete popup), fills the
   justification, clicks **Submit for review**, and asserts the
   `Query submitted · …` toast renders *before* the URL flips to
   `/queries/<uuid>` (the toast unmounts on navigation).
2. **Empty SQL** — Submit is disabled until at least one character is
   typed; clearing the editor disables it again.
3. **Malformed SQL** (`SELEC 1`) — the backend returns 422 with
   `error: 'INVALID_SQL'`, the editor surfaces the generic
   *Could not submit query* toast, and the URL stays on `/editor`.
   Inline gutter / line-column rendering (the literal #264 ask) is a
   separate frontend feature not yet shipped — the assertion gets
   updated when that lands.
4. **Empty datasource list** — `page.route` stubs `GET /api/v1/datasources`
   with an empty page, then asserts the editor renders the empty-state
   copy and no Submit button.

The Analyze button is gated by `ai_analysis_enabled && ai_config_id` on
the datasource; the e2e stack has no AI provider wired in, so the spec
deliberately doesn't exercise it.

`tests/query-execute.spec.ts` (AF-267) closes the happy-path loop from
**submit → review → approve → execute → render results** plus two failure
modes. `beforeAll` invites a per-run unique second admin so the approver
differs from the submitter (`DefaultReviewService` rejects self-approval).
Three serial tests:

1. **Happy path** — two browser contexts. Submitter logs in as the bootstrap
   admin, picks the seeded datasource, submits `SELECT 1, 2, 3`. Approver
   logs in (separate context), navigates to `/reviews`, locates the card by
   full UUID, clicks **Approve**, and asserts the *Approved · forwarded to
   execution* toast. Submitter reloads, asserts the status pill flips to
   `APPROVED`, clicks **Execute now**, and asserts the *Query executed*
   toast, the `EXECUTED` status pill, the **Results** card, exactly three
   column headers, and one row containing `[1, 2, 3]`.
2. **Deleted datasource → FAILED** — creates a throwaway datasource,
   submits + approves via API, then `DELETE`s the datasource (soft delete
   sets `active=false`). Clicking **Execute now** sends the lifecycle
   service down its catch branch (`DatasourceUnavailableException`), which
   marks the query `FAILED` and returns 202 with `status: FAILED`. The
   spec asserts the *Execution failed* toast and the `FAILED` status pill.
3. **Statement timeout → FAILED** — submits `SELECT pg_sleep(5)` against
   the seeded datasource and approves via API. The e2e compose file pins
   `ACCESSFLOW_PROXY_EXECUTION_STATEMENT_TIMEOUT` to `PT3S` (the default is
   30s), so the sleep is cancelled at ~3s. Postgres surfaces SQLState
   `57014`, which `SqlExceptionTranslator` maps to
   `QueryExecutionTimeoutException`; the lifecycle service catches it the
   same way and marks the query `FAILED`.

The `PT3S` proxy timeout override only affects the lifecycle service's
execute path. None of the other specs run SQL through the proxy, so the
override is invisible to them. If you add a new spec that executes a
long-running SQL statement against the seeded datasource, bear this
cap in mind.

`tests/query-execute-complex-sql.spec.ts` (AF-595) drives a battery of
**sophisticated SQL** against the seeded Postgres through the full
submit → approve → execute pipeline, covering the write path and
failure-prone statements the trivial-`SELECT` `query-execute.spec.ts`
doesn't. `beforeAll` provisions a per-run second admin (self-approval is
blocked), a one-stage `ADMIN` review plan, a Postgres datasource, and a
uniquely-named scratch table (`af595_<hex>`) via an approved `CREATE
TABLE` — so re-runs against the long-lived DB never collide, and
`afterAll` drops the scratch objects + datasource. Most cases run through
the API helpers (`runApproved` composes `submitQueryViaApi` →
`waitForQueryStatus` → `approveQueryViaApi` → `executeQueryViaApi`); two
representative flows are UI-driven. Seven serial tests:

1. **Multi-row INSERT** (UI) — `INSERT … VALUES (…),(…),(…)` executes and
   the **Execution result** card renders the `rows affected` value `3`.
2. **`BEGIN;…COMMIT;` DML batch** (API) — an `INSERT`/`UPDATE`/`DELETE`
   envelope runs atomically; a follow-up `SELECT` confirms exactly the
   committed end-state survives.
3. **`UPDATE` / `DELETE` with `WHERE`** (API) — asserts the affected-row
   counts (2 and 1).
4. **Stored function** (API) — an approved `CREATE FUNCTION` then
   `SELECT fn(21)` returns `42`; a `CALL` statement is asserted to be
   rejected `422 INVALID_SQL` (CALL classifies as an unsupported query
   type — a documented proxy gap, not widened by this issue).
5. **CTE + `JOIN` SELECT** (UI) — a `WITH … JOIN …` query renders the
   **Results** table with three columns and three rows.
6. **Execution-time failures** (API) — a duplicate-PK `INSERT` and a
   divide-by-zero both land in `FAILED` (HTTP 202, no 500, no stuck row)
   with a non-empty `error_message`.
7. **Parse / validation rejections** (API) — unparseable SQL and a
   disallowed `SELECT 1; DROP TABLE x;` multi-statement each return
   `422 INVALID_SQL` (the editor-inline surfacing of the same 422 is
   already covered by `query-submit.spec.ts`).

`tests/auth-guard-roles.spec.ts` (AF-288) locks down the React
[`AuthGuard`](../frontend/src/components/common/AuthGuard.tsx) — the only thing
keeping non-admins out of admin pages on the client. `beforeAll` invites a
per-run unique ANALYST user (the realistic non-admin / non-reviewer role) via
the admin invitation API + Mailcrab + the public accept endpoint, so each test
starts from a known role state in a fresh Playwright context. The scenarios:

1. **Anonymous → /login** — no session; visiting `/editor` waits for the URL
   to flip to `/login` and asserts the form rendered (catches the case where
   the SPA navigates but the LoginPage fails to mount). An unknown path does
   the same.
2. **ANALYST → /admin/users and /reviews show the no-access screen** — UI-login
   as the invited analyst, open each page (guarded by `requirePermission`), and
   assert the "You don't have access to this page" heading at the URL that was
   asked for.
3. **Unknown path** — signed in, the "Page not found" heading renders at that
   URL, and its button opens the command palette.
4. **Missing query** — `/queries/<random uuid>` shows the wording every detail
   page uses for an item that does not exist or is not visible.
5. **ADMIN reaches all three** — UI-login as the bootstrap admin, navigate to
   `/editor`, `/reviews`, and `/admin/users` in sequence; assert each URL
   stays and the route-specific `<h1>` ("SQL editor", "Review queue",
   "Users") renders.

Backend RBAC (403 on the admin endpoints when called with a non-admin token)
is covered indirectly by `admin-users-invitations.spec.ts`,
`admin-users-crud.spec.ts`, and `reviews-self-approval-blocked.spec.ts` — this
spec stays single-purpose on the React guard.

`tests/admin-users-invitations.spec.ts` walks an invitation through its
lifecycle on the **Invitations** tab of `/admin/users` (invite, resend, revoke,
accept) and revokes two selected ones at once. `tests/admin-default-groups.spec.ts`
(#1493) turns on **Default for new users** on a group, invites someone, and finds
them among its members. Both are in `SERIAL_SPECS`; the second because a default
group is joined by every user that another spec creates.

**Deployment governance** (epic AF-682) is covered by six specs, all seeding
their pipeline through the real admin API and cleaning it up in `afterAll`:

`tests/deployment-pipelines.spec.ts` drives pipeline administration at
`/admin/deployment-pipelines` — create a pipeline through the UI and land in
its settings, add an environment and a user permission grant on the settings
tabs, delete a pipeline from the list.

`tests/deployment-freeze-windows.spec.ts` drives the **Freeze windows** tab of
the pipeline settings page — creating a recurring weekly window and rendering
the week strip, editing a window's behavior to auto-reject, and the
client-side guard that rejects a one-off window whose end precedes its start.

`tests/deployment-review.spec.ts` covers the end-to-end governed release. It
provisions a **second, non-admin user** as the submitter (invite → Mailcrab →
accept), because admins bypass the `can_trigger` check and the self-approval
ban means the submitter and the reviewer must differ. That user is a
**REVIEWER**, deliberately: the decision endpoints are gated on
`PERM_DEPLOYMENT_REVIEW`, so an ANALYST would be turned away at method
security and never reach the provenance check — holding the permission and
still being refused is the guarantee worth asserting. The spec then covers:

1. **CI trigger → approve → gate** — the submitter mints a personal API key
   and triggers a deployment with `X-API-Key` (the real machine path through
   `ApiKeyAuthenticationFilter`, not a bearer JWT). The gate answers
   `releasable: false` while review is pending, an admin approves on the
   **Deployments** tab of the review queue (`/reviews?tab=deployments`, #772),
   and the gate flips to `releasable: true`.
2. **Detail page** — the decision, the releasability banner, and the
   `1 of 1 approvals` card render on `/deployments/{id}`.
3. **Submitter visibility** — the submitter sees their own deployment in
   `/deployments` and gets the cancel action, never the reviewer buttons.
4. **The machine contract** — the submitter's own approve attempt is a 409;
   after approval the pipeline calls `confirm-execution` (→ `EXECUTED`) and
   reports `ROLLED_BACK`. Repeating the same outcome is idempotent, a
   different one is `409 DEPLOYMENT_OUTCOME_CONFLICT`, the rollback opens a
   follow-up review the submitter cannot acknowledge
   (`409 DEPLOYMENT_ROLLBACK_REVIEW_SELF_ACKNOWLEDGE`), and an admin closes it
   from the **Rollbacks** tab of the review queue (`/reviews?tab=rollbacks`).

`tests/deployment-versions.spec.ts` covers the version matrix (#743) — drift
badges, the tag and behind-only filters, the environment history drawer, the
standalone per-pipeline route, a tag round trip through the admin editor, and
the reverted badge. Its environment names *and* tags carry the run stamp: the
org-wide matrix is shared, so an unstamped tag would pull in rows from any
concurrently-running spec.

`tests/deployment-routing-policies.spec.ts` drives the **Routing policies** tab
and then closes the loop on what a policy actually does: an `AUTO_APPROVE`
policy created in the modal approves the next deployment, editing it to
`AUTO_REJECT` rejects the next one, disabling it hands the deployment back to
the environment's review gate, the full typed condition set renders and
round-trips into the edit modal, a duplicate priority is refused with the
server's own 409 detail, and the policy is finally re-scoped global and
deleted. Two constraints shape it: `priority` is unique per organization
across scoped *and* global policies (so every policy takes its priority from
`nextFreeRoutingPriorityViaApi`, never the modal's default 100), and
`deployment_routing_policies` has no FK on `pipeline_id` (so `afterAll`
deletes policies *before* the pipeline, or they are orphaned and hold their
priorities against every later run). It never leaves an enabled global policy
behind — that would decide deployments belonging to every other spec.

`tests/deployment-ci-snippet.spec.ts` covers the **CI setup** panel, but
deliberately does not re-snapshot the four snippets — `CiSnippetPanel.test.tsx`
already asserts every distinctive line. It asserts the two things only a live
stack can show: that `apiBaseUrl()` resolves to the real backend in all four
platform snippets (the panel uses the served runtime config, never
`window.location.origin`, because the SPA origin has no `/api` proxy), and that
the documented curl request actually works — including the
`Authorization: ApiKey …` scheme, which the other deploygov specs never
exercise because they all send `X-API-Key`.

Shared seeding lives in [`helpers/deployments.ts`](helpers/deployments.ts)
(pipeline / environment / grant creation, trigger, status polling, gate read,
confirm-execution, outcome reporting, rollback-review listing and
acknowledgement, plus routing-policy listing / creation / deletion and the
next-free-priority lookup); `createApiKeyViaApi` is in
[`helpers/datasources.ts`](helpers/datasources.ts) with the rest of the
`*ViaApi` layer.

`tests/auth-setup-wizard.spec.ts` runs against a **separate variant stack**
(`docker-compose.e2e.setup.yml` on ports 5174/8081) that boots WITHOUT a
pre-seeded admin (`ACCESSFLOW_BOOTSTRAP_ENABLED=false`). The frontend's
`GET /api/v1/auth/setup-status` then reports `setup_required: true`, so a
visit to `/` redirects to the first-run wizard. The spec drives the wizard
end-to-end:

1. **Redirect** — visiting `/` lands the user on `/setup`.
2. **Inline validation** — submitting step 1 with a 7-character password
   surfaces the AntD "Password must be 8–128 characters." error and fires
   no `POST /api/v1/auth/setup`.
3. **Account step advances only** — fixing the password and clicking
   **Continue** reveals step 2 (governance domains) and still fires no
   `POST /api/v1/auth/setup`. Since AF-898 that request is one-shot and has
   to carry the domain answer, so nothing is created here.
4. **Domain selection creates the admin** — both switches default to off;
   turning both on and clicking **Create admin** creates the org + admin
   (the variant stack's first), authenticates the browser, and reveals
   step 3 (governance preset). **Skip — databases only** is the same submit with both
   flags false, and **Back** returns to step 1 with the typed values intact.
5. **Governance preset (#1437)** — nothing is preselected and **Apply and
   continue** is disabled. Choosing *Small team* shows its four objects.
   `page.route()` mocks a 500 on the apply: the banner renders and both
   buttons stay usable. With the mock removed, the real apply reveals step 4
   (SMTP). The stack has no AI provider, so this also shows that the
   wizard works without one (part of #580).
6. **SMTP host required** — clicking **Save & finish** with the host field
   blank surfaces the inline "SMTP host is required." error and fires no
   `PUT /api/v1/admin/system-smtp`.
7. **Server-side failure → banner + retry** — `page.route()` mocks the PUT
   to return a 422 ProblemDetail; the spec asserts the AntD alert renders
   with the mocked title and that the **Skip for now** button remains
   enabled (the "user can retry or skip" branch from the issue spec).
8. **Real Save → /queries** — un-routing the mock and clicking
   **Save & finish** with a legitimate host persists the SMTP row, navigates
   to `/queries`, and a follow-up `window.__apiClient.get('/api/v1/me')`
   call returns 200 with the brand-new admin email and `role: 'ADMIN'`.
9. **Onboarding checklist** — the widget on `/queries` shows `1/5`: the three
   database-governance steps plus one per domain opted into in step 2, with
   the review-plan step done by the preset.
10. **Preset objects exist** — `/admin/governance-presets` shows every
    *Small team* item as already existing.

This is the only spec that runs against a stack *without* the seeded admin —
keep it separate from the rest of the suite.

`tests/auth-saml-login.spec.ts` runs against a **third variant stack**
([`docker-compose.e2e.sso.yml`](docker-compose.e2e.sso.yml) on ports 5175 /
8082 / 8085) that boots the same seeded admin **plus** a
[`kristophjunge/test-saml-idp`](https://github.com/kristophjunge/docker-test-saml-idp)
container (SimpleSAMLphp). The backend's `ACCESSFLOW_BOOTSTRAP_SAML_*` env
vars point at the IdP — the [`SamlReconciler`](../backend/src/main/java/com/bablsoft/accessflow/bootstrap/internal/reconcile/SamlReconciler.java)
upserts the row on `ApplicationReadyEvent`, so `GET /api/v1/auth/saml/enabled`
reports `true` and the LoginPage renders the **Continue with SAML SSO**
button. SimpleSAMLphp's `SIMPLESAMLPHP_BASEURLPATH` is set to the absolute
URL `http://localhost:8085/simplesaml/` so the metadata it emits is
browser-followable from the host, even though the backend fetches it via the
docker-network alias `saml-idp:8080`. Demo IdP users are baked into the
image:

| Username | Password   | Email               |
|----------|-----------|----------------------|
| `user1`  | `user1pass` | `user1@example.com` |
| `user2`  | `user2pass` | `user2@example.com` |

The spec drives three scenarios:

1. **Happy path** — clicks **Continue with SAML SSO**, completes the IdP
   login as `user1`, and asserts the browser lands on `/editor` with a
   JIT-provisioned user (`auth_provider: 'SAML'`) from
   `GET /api/v1/me`.
2. **Wrong IdP password** — submits the IdP form with a wrong password and
   asserts the browser stays on the IdP origin (never reaches the AccessFlow
   callback).
3. **Server-side SAML rejection** — direct-visits
   `/auth/saml/callback?error=SAML_SIGNATURE_INVALID` (and
   `?error=SAML_LOGIN_FAILED`) to exercise the
   [`SamlCallbackPage`](../frontend/src/pages/auth/SamlCallbackPage.tsx)
   error-rendering branch the [`SamlLoginFailureHandler`](../backend/src/main/java/com/bablsoft/accessflow/security/internal/saml/SamlLoginFailureHandler.java)
   produces when Spring SAML rejects the response.

`tests/no-ai-lifecycle.spec.ts` (#580) runs on the setup-wizard stack, because
it is the only one without an AI configuration. It drives a query from the editor
through review to execution and asserts that the analysis shows as skipped,
that the reviewer's dashboard shows no risk level, and that no server
error or failed AI call happens on the way. It reuses the admin the wizard spec created, or completes the
first-run setup itself when it runs alone. The reviewer comes from
`createUserViaApi`: this stack has no Mailcrab to accept an invitation from.

### Running the setup-stack specs

The variant stack is managed automatically by Playwright's
`globalSetup`/`globalTeardown` in `playwright.setup.config.ts`, so a single
command drives the whole thing:

```bash
cd e2e
npm run test:setup
```

If you want to drive the variant stack yourself (debugging, or running with
`test:headed` against `--config=playwright.setup.config.ts`):

```bash
npm run stack:setup:up    # builds + brings the variant stack up
npm run stack:setup:logs  # tail logs
npm run stack:setup:down  # tear down, drop the Postgres volume
```

The variant stack uses **different host ports** from the main stack (5174 for
the frontend, 8081 for the backend) so both can coexist if you want to run
both suites locally without bouncing one. Mailcrab is omitted from the
variant — the wizard's SMTP step persists the row but does not dial out.

### Running the SAML SSO spec

The SSO-variant stack is also managed via Playwright's
`globalSetup`/`globalTeardown` in
[`playwright.sso.config.ts`](playwright.sso.config.ts):

```bash
cd e2e
npm run test:sso
```

To drive the variant stack yourself (debugging, or `test:headed` against
`--config=playwright.sso.config.ts`):

```bash
npm run stack:sso:up    # builds + brings the SSO variant up (frontend 5175,
                        # backend 8082, mock IdP 8085)
npm run stack:sso:logs  # tail logs (backend + IdP + frontend + postgres + redis)
npm run stack:sso:down  # tear down, drop the Postgres volume
```

Distinct host ports (5175 / 8082 / 8085) and a distinct compose project
name (`accessflow-e2e-sso`) so this variant can coexist with the main
(5173 / 8080) and setup-wizard (5174 / 8081) stacks.

## Accessibility checks

`tests/a11y.spec.ts` (#1514) opens the main screens in the light and the dark theme
and scans each with [axe](https://github.com/dequelabs/axe-core) against WCAG 2.2
level AA. `tests/a11y-keyboard.spec.ts` submits, approves and rejects a query and
starts a datasource with the keyboard alone. Both run in the `parallel` project.

To scan one screen, filter by its name in the `SCREENS` list. Run it in `e2e/` with the
main stack up (`npm run stack:up`):

```bash
npx playwright test --project=parallel a11y.spec.ts -g "/queries/:id"
```

A failure prints one line for each offending element, with axe's advice under it:

```
color-contrast — Elements must meet minimum color contrast ratio thresholds — .muted
    Element has insufficient color contrast of 3.9 (foreground color: …); …
```

That is the rule, what it asks for, and a selector for the element. Every rule is
explained in [axe's rule list](https://github.com/dequelabs/axe-core/blob/develop/doc/rule-descriptions.md).

`icon-button-name` is the one check of our own. An Ant Design icon is an image with an
English name, so axe accepts an icon-only button without an `aria-label`, which a screen
reader would call "moon" or "ellipsis".

**Fix the violation; do not exclude it.** An exclusion is acceptable only for a defect
in Ant Design's own markup that app code cannot reach (link the upstream issue) or in
the vendored charts. It goes in `A11Y_EXCLUSIONS` in [`helpers/a11y.ts`](helpers/a11y.ts)
with the rule, the selector and a one-line reason; one that only a single scan needs is
passed to it as `extraExclusions`, in the same shape. Never switch a rule off.

axe finds only part of what can go wrong. It does not know whether a label makes sense
or whether a control works from the keyboard, so the checklist in
[`frontend-a11y.md`](../.claude/patterns/frontend-a11y.md) still applies.

## Adding new specs

Drop a new `*.spec.ts` under `tests/`. The main suite is split into two
Playwright projects (see `playwright.config.ts`):

- **`parallel`** — the default. Files run concurrently across workers
  (`npm run test:parallel`, `E2E_WORKERS` overrides the worker count; the CI
  job pins 3). `fullyParallel` stays off, so tests *within* a file still run
  in order and `describe.serial` chains keep working. Every spec here must
  isolate itself: `Date.now()`/`randomUUID()`-suffixed resource names,
  run-unique invitee emails, per-file `afterAll` cleanup — and it must
  **never call `purgeMailcrab`** (the mailbox is shared; recipient-filtered
  `waitForInviteToken` needs no purge when recipients are unique).
- **`serial`** — one file at a time, after the parallel leg (`npm test`
  chains the two invocations). A spec belongs here when it mutates state the
  whole stack shares: org-singleton config rows (SMTP, languages, SAML/OAuth2/
  SCIM/Slack/Langfuse), the seeded admin's credentials (password, TOTP), or
  when it asserts on org-wide aggregates (audit log, dashboards, anomaly
  lists) that concurrent writers would corrupt. Add the file to
  `SERIAL_SPECS` in `playwright.config.ts`.

Log in through `helpers/login.ts` (`login(page)` / `login(page, email,
password)`) — it authenticates via the API and boots the SPA off the refresh
cookie, skipping the /login form. Only specs whose subject *is* the login or
credential flow drive the real form.

UI preferences follow a user between browser contexts, so `login` keeps the shared
admin's out of the server: a sidebar section opened by one such spec does not
appear in another. Signing in through the /login form is not isolated this way.
`preferences-sync.spec.ts` covers the real thing with a user of its own.

A new route or dialog also gets a row in `tests/a11y.spec.ts` — see
[Accessibility checks](#accessibility-checks).

If you need a fresh database between specs, tear the stack down and bring it
back up between runs. Prefer a fresh database (`npm run stack:down &&
npm run stack:up`) after a couple of full local runs in any case: every run
leaves datasources/plans/users behind, and once lists grow past a page (or an
AntD Select starts virtualizing its options) specs that pick their fixtures
out of shared dropdowns and tables start failing for reasons that have
nothing to do with your change. CI always starts from an empty database.

Specs that need a different stack belong in their own variant config:

- **No-admin, no-AI stack** — `playwright.setup.config.ts`
  (`auth-setup-wizard.spec.ts`, then `no-ai-lifecycle.spec.ts`).
- **Mock SAML IdP stack** — `playwright.sso.config.ts` (today only
  `auth-saml-login.spec.ts`).

When you add another spec to one of these, update the variant config's
`testMatch` AND the main `playwright.config.ts` `testIgnore`. The variant
stacks rebuild on every `npm run test:setup` / `npm run test:sso` because
`globalTeardown` runs `down -v`.

## CI

The suite runs in the `e2e` job of [`.github/workflows/ci.yml`](../.github/workflows/ci.yml)
whenever a PR touches `e2e/**`, `frontend/**`, or `backend/**`. The job is a
**three-leg matrix** — one runner per stack, in parallel: `npm test` against
the main stack (the parallel project on `E2E_WORKERS: 3` workers, then the
serial project on one), `npm run test:setup` against the setup-variant stack,
and `npm run test:sso` against the SSO-variant stack (the variants manage
their own stacks via their configs' `globalSetup`/`globalTeardown`). The job
is part of the `CI Gate` aggregate, so it must be green for the gate to pass.

## Website screenshots

`screenshots/capture.ts` seeds an invented company and writes every image in
`website/images/docs/`. It is not a test. `screenshots/docker-compose.screenshots.yml` gives the
stack its names and lets you choose the images. Use the images of the release you are documenting:
for one that is not published yet, build them instead (see below), or the corner shows `v0.0.0`.

```bash
cd e2e
export CAPTURE_BACKEND_IMAGE=ghcr.io/bablsoft/accessflow-backend:2.10.0
export CAPTURE_FRONTEND_IMAGE=ghcr.io/bablsoft/accessflow-frontend:2.10.0
export CAPTURE_ENCRYPTION_KEY=$(openssl rand -hex 32)
export CAPTURE_JWT_PRIVATE_KEY="$(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null)"
export E2E_COMPOSE_PROJECT=afshots
C="docker compose -p afshots -f docker-compose.e2e.yml -f screenshots/docker-compose.screenshots.yml"
eval "$C up -d --wait --no-build"
npx tsx screenshots/capture.ts
eval "$C down -v"
```

- Before a release is published, build its images under tags of their own and use `--build` in
  place of `--no-build`: `CAPTURE_APP_VERSION=2.11.0`,
  `CAPTURE_BACKEND_IMAGE=accessflow-backend:capture`,
  `CAPTURE_FRONTEND_IMAGE=accessflow-frontend:capture`.
- Afterwards, look at every image and compare it with its description:
  `node screenshots/list-alt-texts.mjs` prints each image with the alt texts and captions that use it.
- The names are fixed, so every full run needs a fresh stack (`down -v` first).
- `ONLY=dashboard,editor` limits the run to some screens. `SEED_ONLY=1` seeds, prints the ids and
  stops; with those exported, several `ONLY=…` runs can work side by side.
- If ports 5173, 8080 or 1080 are taken, remap them in one more compose file and set
  `E2E_API_BASE`, `E2E_MAILCRAB_BASE` and
  `CAPTURE_HOST_RULES="MAP localhost:5173 127.0.0.1:25173, MAP localhost:8080 127.0.0.1:28080"`.
  The images then still show the default addresses.
