# MCP server and API keys

AccessFlow exposes a **Model Context Protocol (MCP)** server so AI agents — Claude Desktop,
Claude Code, custom LangChain pipelines, and any other MCP-compatible client — can discover
datasources, submit SQL queries against them, monitor the review workflow, and (for reviewers)
record approval decisions. Every submitted query goes through the same review
pipeline as the web UI, with the same AI analysis, approvals and column restrictions.
`get_column_samples` is the exception: it returns masked sample rows without a review.

This document covers:

1. Issuing and revoking API keys.
2. Configuring an MCP client.
3. The full tool surface.
4. Limits, errors, and audit behaviour.

**Whose key?** A key is scoped to one identity and carries exactly its permissions. A person
trying an agent on their own laptop can use a personal key (below). An agent that runs unattended —
a chat-ops bot, a scheduled assistant, a shared team agent — should have a **service account** of
its own, with a narrow role, a tool allow-list and its own rate limit; see
[22-service-accounts.md](22-service-accounts.md) for the full reference.

For the wire-level REST spec see [04-api-spec.md → API Keys](04-api-spec.md#api-keys-meapi-keys).
For Spring-side architecture see [05-backend.md → User API keys (security module)](05-backend.md#user-api-keys-security-module)
and [05-backend.md → MCP server (mcp module)](05-backend.md#mcp-server-mcp-module).

---

## 1. Issue an API key

1. Sign in to AccessFlow.
2. Open **Profile → API keys**.
3. Click **Create API key**, give it a short name (e.g. `claude-desktop`), optionally set an
   expiry (see [Expiry (optional)](#expiry-optional) below), and confirm.
4. **Copy the raw key now** — `af_kQ7…` — and store it somewhere safe. The plaintext is shown
   exactly once; AccessFlow only persists a SHA-256 hash, so neither admins nor the system can
   recover it later. If you lose it, revoke the key and create a new one.

Keys inherit the owning user's role and datasource permissions exactly. A reviewer's key can
review queries; an analyst's key cannot.

### Revocation

Click **Revoke** next to any key in the list. Revocation is immediate — clients using that key
get 401 on the next request. Idempotent: revoking an already-revoked key is a no-op.

### Expiry (optional)

`POST /api/v1/me/api-keys` accepts an optional `expires_at` timestamp. Once it passes, the key stops
authenticating exactly as a revoked one does — 401 on the next request, on `/mcp/**` and on any REST
endpoint. Expiry is checked at every resolve, so nothing has to run for it to take effect. The
profile list shows the key's `expires_at` and marks the row **Expired** once that instant passes.

**Service accounts (#871).** A non-human agent should not borrow a person's key. An admin with
`SERVICE_ACCOUNT_MANAGE` creates a service account (`POST /api/v1/admin/service-accounts` —
`principal_type = SERVICE_ACCOUNT`, no interactive sign-in, default role `READONLY`) and issues,
rotates and revokes its keys on its behalf under `/api/v1/admin/service-accounts/{id}/api-keys`.
Rotation issues the replacement and lets the old key keep working for a grace window
(`ACCESSFLOW_SERVICEACCOUNTS_ROTATION_GRACE`, default 24 h), so a running agent is never cut off
mid-session. The account's `mcp_tool_allow_list` limits which of the tools below its key may
call: `NULL` allows every tool, `[]` none. It is enforced on every `tools/call` since #872 — see
[§4](#4-limits-errors-and-audit). Keys declared in bootstrap YAML cannot be revoked or rotated from
either surface — rotate the secret at the source and restart. Full contract:
[04-api-spec.md → Service Accounts](04-api-spec.md#service-accounts-adminservice-accounts-service_account_manage-871).

The **Create API key** form carries an optional **Expires** field, a date-and-time picker whose
past dates and hours are greyed out. Leave it empty and the key never expires, and revoking it is
then the only way to cut it off.

`expires_at` can also be set on the request body directly, or declaratively on a bootstrap service
account (`apiKeyExpiresAt`). Neither of those paths range-checks the value — only the picker does —
so an instant already in the past mints a key that is dead on arrival.

---

## 2. Point an MCP client at AccessFlow

The server runs at `POST <accessflow base url>/mcp` using the stateless Streamable HTTP
transport from Spring AI 2.0. The same auth header works for `/mcp/**` and any REST endpoint:

```
X-API-Key: af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX
```

(or, equivalently: `Authorization: ApiKey af_…`).

`/mcp` is served by the **backend**. A reverse proxy or ingress in front of AccessFlow needs a rule that
sends it there, next to `/api/` and `/ws`; the Helm chart's default paths do not include it, and the
frontend answers `/mcp` with an error page. On the demo compose stack use `http://localhost:8080/mcp`.

A service account's key may add a second header naming the human the agent is acting **for**
(#874):

```
X-API-Key: af_kQ7abcdeXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX
X-AccessFlow-On-Behalf-Of: alice@example.com      # or her user uuid
```

It is attribution, not authority: the agent keeps exactly its own permissions, the human must have
consented first (`POST /api/v1/me/service-account-delegations`, or an admin on their behalf under
`/admin/service-accounts/{id}/delegated-principals`), every submission and audit row is stamped with
the human, and the human can then no longer approve what the agent submitted for them. An unknown,
un-consenting or foreign name is a loud `403 ON_BEHALF_OF_NOT_PERMITTED` — never silently ignored.
Details under [Limits, errors, and audit](#4-limits-errors-and-audit).

### Claude Code

```bash
claude mcp add --transport http accessflow https://accessflow.example.com/mcp \
  --header "X-API-Key: af_kQ7…"
```

That stores the key in plain text in your personal Claude Code settings. Or commit a project `.mcp.json` that reads the key from an environment variable:

```json
{
  "mcpServers": {
    "accessflow": {
      "type": "http",
      "url": "https://accessflow.example.com/mcp",
      "headers": {
        "X-API-Key": "${ACCESSFLOW_AGENT_KEY}"
      }
    }
  }
}
```

### Claude Desktop

Add the server under **Customize → Connectors → Add custom connector**, with the `/mcp` URL and
`X-API-Key` as a request header
([connector docs](https://claude.com/docs/connectors/custom/add-unlisted)). Claude calls a connector
from Anthropic's network, so the AccessFlow URL must be reachable from the public internet on port 443.

### Smoke test with curl

```bash
curl -s -X POST https://accessflow.example.com/mcp \
  -H "X-API-Key: af_…" \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}' | jq .
```

You should see all thirteen tools listed — for every key, including a service account whose
allow-list excludes most of them (see §4). The stateless transport answers `400` unless `Accept`
names both `application/json` and `text/event-stream`; real MCP clients send both.

---

## 3. Tools

### Read / discovery

| Tool | Args | Returns |
|------|------|---------|
| `list_datasources` | `page?`, `size?` | Paginated list of datasources the caller can query (`id`, `name`, `db_type`, `host`, `database_name`, `active`). Admins see all org datasources. |
| `get_datasource_schema` | `datasourceId` | `{ schemas: [{ name, tables: [{ name, columns: [{ name, type, nullable, primaryKey }] }] }] }`. Use this to discover what tables and columns exist before writing SQL. Non-admin callers see only the tables their grant's allow-list covers, without denied columns (#936). |
| `list_my_queries` | `status?`, `datasourceId?`, `queryType?`, `page?`, `size?` | Caller's own queries (newest first). `status` is forced to the caller's history regardless of args — admins still see all submitters' queries via the REST endpoint, not this tool. |
| `get_query_status` | `queryId` | Full detail: status, AI risk, review decisions, execution outcome. Submitter-or-admin only. |
| `get_query_result` | `queryId` | Rows + columns (as JSON strings) for an `EXECUTED` `SELECT` — which includes a MySQL / MariaDB metadata statement (`SHOW TABLES`, `SHOW COLUMNS`, `SHOW INDEX`, `SHOW CREATE TABLE`, `DESCRIBE`; #1246), submitted through `submit_query` like any read. Returns `invalid_state` if the query is the wrong type or not executed yet. |
| `validate_sql` | `datasourceId`, `sql` | Parse-only check against the datasource's engine — **no AI cost, no execution**. Returns `{ valid, queryType, referencedTables, hasWhereClause, hasLimitClause, unknownTables, schemaChecked, parseError }`. Parse errors come back as `valid: false` + `parseError` (data, not an MCP error). `unknownTables` are referenced tables absent from the schema you can see — tables outside your grant count as absent (#936); `hasWhereClause` is also `true` for an UPDATE / DELETE that names its records in the engine's own way, such as Redis keys (#1434). `schemaChecked` is `false` when the database was unreachable (mismatch skipped). Use it to sanity-check a draft before `submit_query`. |
| `get_column_samples` | `datasourceId`, `schema?`, `table`, `limit?` | Bounded sample rows (default 50, max 200) with the **same row-level security and column masking** as a governed read — masked columns carry the masked value, never the raw one (`restricted` flags them). Requires read access to the table; `not_found` for an unknown or forbidden table; `permission_denied` when the table has a column denied to the caller. |
| `get_audit_log` | `action?`, `resourceType?`, `from?`, `to?`, `page?`, `size?` | The **caller's own** audit entries (newest first), scoped to the caller + their organisation — never another user's activity. `from`/`to` are ISO-8601 instants; `resourceType` accepts the enum name (`QUERY_REQUEST`) or db value (`query_request`); `action` is an `AuditAction`. |

### Workflow

| Tool | Args | Notes |
|------|------|-------|
| `submit_query` | `datasourceId`, `sql`, `justification?` | Submits a SQL query for review. Returns `{ queryRequestId, status: "PENDING_AI" }`. The query proceeds through AI analysis and the datasource's configured review workflow. Permission and parse errors come back as [structured errors](#4-limits-errors-and-audit). |
| `execute_query` | `queryId` | Runs an `APPROVED` query — approval does not execute a query by itself — and returns `{ queryRequestId, status, rowsAffected, durationMs }`, where `status` is `EXECUTED` or `FAILED`. A run that starts and then fails is a normal result with `FAILED`, not an MCP error: the database refused the statement, it timed out, the datasource is unreachable, or a data budget is used up. Submitter or admin only; the same path as `POST /api/v1/queries/{id}/execute`. Fetch a `SELECT`'s rows with `get_query_result` afterwards. |
| `cancel_query` | `queryId` | Cancels a `PENDING_AI` or `PENDING_REVIEW` query. Submitter only. |

### Reviewer-only

| Tool | Args | Notes |
|------|------|-------|
| `list_pending_reviews` | `page?`, `size?` | Queries at a stage the caller is eligible to approve. Excludes the caller's own submissions. `permission_denied` for non-reviewers. |
| `review_query` | `queryId`, `decision`, `comment?` | `decision` ∈ `APPROVED` / `REJECTED` / `REQUESTED_CHANGES`. Self-approval is blocked by the service layer — attempting it returns `permission_denied`. `comment` is capped at 4000 chars. |

---

## 4. Limits, errors, and audit

- **Pagination:** all `*_page` tools default to `page=0, size=20`, capped at `size=100`.
- **Authentication:** every MCP call requires a valid, non-revoked, unexpired API key (or a
  JWT). 401 if missing/invalid; the connection itself is not pre-authenticated since the
  transport is stateless.
- **Authorization:** all guards run inside the underlying service. Specifically:
  - `submit_query` enforces `canRead` / `canWrite` / `canDdl` on the datasource permission.
  - `get_query_result` requires `SELECT` + `EXECUTED`.
  - `execute_query` delegates to `QueryLifecycleService.execute`, which requires the caller to be
    the submitter (or an admin) and the query to be `APPROVED`, and refuses a recurring series or
    one of its occurrences. It is the command the REST endpoint issues, so everything a manual
    execution enforces there is enforced here too. A run that starts and then fails, for any
    of the reasons listed for the tool above, comes back as `status: FAILED` and is final; a query that can no longer be parsed or row-filtered is raised as a tool
    error instead and stays `APPROVED`, as on the REST endpoint (422). The execution is claimed
    before it runs (#1375), so an agent that retries cannot run a query twice: a call that
    overlaps a running execution is refused (the REST endpoint's 409
    `QUERY_EXECUTION_IN_PROGRESS`), and one that arrives after it finished finds the query no
    longer `APPROVED`.
  - `review_query` enforces stage eligibility + the "no self-approval" rule — which, since #874,
    also refuses the human a query was submitted *on behalf of*.
  - `get_column_samples` runs through the same governed read path as the schema explorer (AF-443):
    it applies the caller's row-level security predicates and column masks and enforces `canRead` +
    the schema/table allow-list, so a masked column never returns a raw value. It also spends the
    caller's data-volume budget (#942): the sample is capped at the allowance left, and an exhausted
    budget refuses it with a tool error, since a preview has no review to escalate to.
  - `get_audit_log` is always scoped to the caller (`actorId` is forced to the calling user) and the
    caller's organisation — it never returns another user's activity, even for an admin key.
  - `validate_sql` only parses; it never executes or runs AI analysis. It needs the datasource to be
    visible to the caller (to pick the engine dialect) and reuses the schema introspection the caller
    is already permitted to read for its best-effort mismatch check.
- **Network zones (#1423).** When the organization ties datasources to networks, a tool call is
  judged by the address the agent connects from, like any API request: a datasource, query or
  result outside that network's zone answers *not found*, and an execution there runs nothing.
  See [07-security.md → Network zones](07-security.md#network-zones-1423).
- **Tool allow-list (#872).** A service account's `mcp_tool_allow_list` (set from
  `/admin/service-accounts`, #871 — since #875 a checkbox list on the account's **MCP tools**
  tab, built from `GET /admin/service-accounts/mcp-tools`, which serves this enum's wire names)
  decides which tools its key may *invoke*. It is enforced at
  invocation by a decorator around every registered tool — `GuardedToolCallback` consults
  `ServiceAccountToolPolicyService` on the request thread before the tool body runs, so no tool
  (including one added later) can be reached past it. Decision order: a name outside the thirteen-tool
  catalog is denied for everyone; a person (no service-account row) and a service account with a
  `NULL` list are allowed every tool; `[]` allows none; otherwise the tool must be listed. The
  usual permission checks then still run inside the tool — the allow-list can only *narrow* what
  the account's role and grants already permit, never widen it.
  **`tools/list` still advertises all thirteen tools to every caller.** The stateless server's list
  handler cannot see who is asking, so the allow-list is an enforcement boundary, not a discovery
  filter — the MCP tools tab in the admin UI states the same: an agent limited to `["list_datasources", "validate_sql"]` still *sees* `submit_query`
  and, if it tries it, gets the structured `permission_denied` below without the service ever being
  invoked. The server `instructions` tell the model to report such a denial rather than retry it.
  **Upgrading to a release that has `execute_query` (#1376).** The list names what is *allowed*,
  so a caller without one gains every tool a release adds: people, and service accounts whose
  list is `NULL` (*Every tool*), can call `execute_query` as soon as the upgrade lands. It grants
  no new permission — the same key could already run its own approved query through
  `POST /api/v1/queries/{id}/execute`, and approval is as required as before — but an agent
  confined to its MCP tools had no way to issue that call, so in practice such an agent can now
  run what it submitted instead of waiting for a person to do it. A service account with an
  explicit list does **not** gain the tool; add `execute_query` to the list if that agent should
  finish the flow itself. To keep a `NULL`-list account exactly as it was, pin an explicit list
  before upgrading: on its **MCP tools** tab choose *Only the selected tools* and tick the ones
  it needs, or send them as `mcp_tool_allow_list` on `PUT /api/v1/admin/service-accounts/{id}`
  ([22-service-accounts.md §5](22-service-accounts.md#5-mcp-tool-allow-list)). A person's key
  cannot be restricted this way.
- **Rate limits (#873).** Every API-key-authenticated `POST /mcp` counts against the calling
  identity's per-minute / per-day cap — the service account's `rate_limit_per_minute` /
  `rate_limit_per_day` when set (`/admin/service-accounts`), otherwise the deployment defaults
  (`ACCESSFLOW_SERVICEACCOUNTS_RATE_LIMIT_REQUESTS_PER_MINUTE`, 120; `…_PER_DAY`, 0 = unlimited).
  Over the cap the *transport* answers `HTTP 429` with an RFC 9457 `ProblemDetail`
  (`error: SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED`, `limit`, `retryAfterSeconds`) and a `Retry-After`
  header — not a JSON-RPC error, because the filter runs before the MCP handler. Clients should
  back off for `Retry-After` seconds and resend the same request. The limiter fails open when
  Redis is unavailable, so a Redis blip never stalls an agent.
- **On-behalf-of (#874).** `X-AccessFlow-On-Behalf-Of` on `POST /mcp` is resolved by the same
  filter, before the JSON-RPC handler: the named human must be an active person of the agent's
  organisation holding a live delegated-principal grant for that service account, otherwise the
  transport answers `HTTP 403 ON_BEHALF_OF_NOT_PERMITTED` (`reason=not_permitted`; a JWT session
  sending it gets `reason=not_api_key`). It changes **nothing** about what the agent may do — the
  permission set stays the key owner's — it only records whom the agent acted for:
  `submit_query` stamps the query's `on_behalf_of_user_id`, and every audit row the request writes
  carries `on_behalf_of_user_id`, `api_key_id` and `service_account` in its metadata, inside the
  tamper-evident chain. Because `/mcp` multiplexes every tool through one endpoint, the decision
  tool is refused at invocation instead of at the transport: **`review_query` returns the structured
  `permission_denied` whenever a principal is present** — an agent may submit *for* a human, never
  vote *as* one.
- **Calling application (#938).** `submit_query` records the calling application on the query like
  the REST endpoint does: the `application_name` stored on the agent's API key (trusted), else an
  `X-AccessFlow-Application` header sent on `POST /mcp` (untrusted), and every audit row the request
  writes carries `application_name` / `application_name_source` in its metadata. Name the key after
  the agent (`application_name` on `POST /me/api-keys` or the service-account key endpoints) so its
  activity is filterable on the audit log without any client-side change.
- **Errors:** a tool that fails answers HTTP 200 with `isError: true`, and the text of the first
  content item is a JSON object with exactly two fields, `code` and `message`:

  ```json
  {
    "jsonrpc": "2.0",
    "id": 1,
    "result": {
      "content": [
        { "type": "text", "text": "{\"code\":\"not_found\",\"message\":\"Query request not found\"}" }
      ],
      "isError": true
    }
  }
  ```

  Branch on `code`. `message` is for people, and its wording can change. It uses the key owner's
  saved language, else `Accept-Language`, else English; the refusal to review your own query is English only.

  | Code | When |
  |------|------|
  | `permission_denied` | The caller lacks the grant or the role, did not submit the query, or is not allowed to review it (their own query, or not an approver at this stage). Also a list too long to filter by the caller's network zone, and a tool outside the caller's allow-list (the message names the tool). |
  | `not_found` | Unknown id, or the resource is in another organisation or outside the caller's network zone. A caller with no grant at all on a datasource gets this code for it, not `permission_denied`. |
  | `invalid_state` | The request is valid but not possible right now: wrong query status or type, an execution already running, a daily query quota used up. For the tools that read a datasource directly, also an inactive or unreachable datasource, a missing driver, a secret store that does not answer, a timeout, or a data budget used up; `execute_query` reports those as `status: FAILED` instead. |
  | `validation_failed` | The SQL cannot be parsed or row-filtered, it changes rows in a way the datasource's data change ledger cannot record and the datasource refuses that, or an argument has an unknown value or the wrong format. |
  | `internal_error` | Anything unexpected. The message is always generic; the details are in the server log. |

  Three answers look different:
  - **Allow-list and on-behalf-of denials** carry the same `permission_denied` JSON but
    `isError: false`, because the tool never ran. Check `code` as well as `isError`.
  - **Arguments that break the tool's input schema** (a missing required argument, text where a
    number is expected) are refused by the MCP library before the tool runs: `isError: true` with a
    plain-text message and no code.
  - **An unknown tool name** is a JSON-RPC error (`-32602`), not a tool result.
- **Audit:** MCP-driven submissions and review decisions hit the same audit log entries as the
  web UI — `submit_query` writes `QUERY_SUBMITTED` itself (`metadata.channel = "mcp"`; no client
  IP / user agent, because the tool layer has no `RequestAuditContext` the way a controller does —
  fixed in #874, before which the MCP path wrote no submission row at all) and `review_query`
  records the decision row like the REST endpoint, likewise without IP / user agent. `execute_query`
  writes nothing itself: the lifecycle service records `QUERY_EXECUTED` / `QUERY_FAILED` with the
  caller as actor, exactly as it does for the REST endpoint. On an API-key request every row also carries the request provenance
  (`api_key_id`, `service_account`, `on_behalf_of_user_id` when named). No new audit action
  types are introduced.
- **Notifications:** the same notification fanout applies — review queue events, query-status
  changes, etc.
