# 16 — Infrastructure as Code (Terraform / OpenTofu & CI Actions)

AccessFlow ships first-class IaC tooling (AF-452) so a Terraform/GitOps pipeline can manage
governance resources declaratively over the REST API, complementing the env-driven
[`bootstrap` module](09-deployment.md#bootstrap-configuration):

- a **Terraform / OpenTofu provider** (`bablsoft/accessflow`) for datasources, review plans,
  routing / row-security / masking policies, SQL review rulesets and custom rules, AI configs, and
  notification channels;
- reusable **GitHub Actions**, **GitLab CI templates** and an **Azure Pipelines step template**
  that wrap common operations (provision a datasource, submit and await a query, gate a
  deployment on approval and report its outcome — AF-694) for pipelines.

Everything authenticates with an AccessFlow **API key** (`Authorization: ApiKey <af_…>`) issued to
a **service account** — a non-human identity that can never sign in interactively. The key carries
exactly the account's permissions, so give each pipeline an account whose role covers only what it
manages ([22-service-accounts.md](22-service-accounts.md) §3).

---

## Authentication: a service account

A pipeline needs credentials without an interactive login. A **service account** is an
API-key-only user (interactive sign-in — password or SSO — is blocked, #869) created in one of two
ways. Full reference: [22-service-accounts.md](22-service-accounts.md).

**In the admin UI or API (recommended for most pipelines).** *Identity & access → Identity →
Service accounts → Create service account* (or `POST /api/v1/admin/service-accounts`,
`SERVICE_ACCOUNT_MANAGE`), then **Issue key** on its *API keys* tab
(`POST /api/v1/admin/service-accounts/{id}/api-keys`). The plaintext is shown once. These keys can
be **rotated with a grace window** (the old key keeps working, default 24 h,
`ACCESSFLOW_SERVICEACCOUNTS_ROTATION_GRACE`) and **revoked** at once. The same page sets a per-account
rate limit, an MCP tool allow-list, and which humans the account may act for.

**Declaratively through `bootstrap` (when the account must exist before anyone signs in** — e.g.
the Terraform identity that provisions everything else). You supply the raw key from a Secret (only
its hash is stored); it is upserted by `(user, api_key_name)` and rotated in place when it changes —
the same authoritative-upsert semantics as the rest of bootstrap.

```yaml
# Helm values (see charts/accessflow/examples/values-bootstrap-service-account.yaml)
bootstrap:
  enabled: true
  organization: { name: Acme }
  admin: { email: admin@acme.com, displayName: Admin, passwordSecretRef: { name: af-secrets, key: admin-password } }
  serviceAccounts:
    - email: terraform@acme.com
      displayName: Terraform CI
      role: ADMIN                 # always set it (omitted → ADMIN; a later change is re-applied on restart); a CI trigger-only bot needs READONLY
      apiKeyName: terraform
      apiKeySecretRef: { name: af-secrets, key: ci-api-key }   # value is the af_-prefixed token
      # apiKeyExpiresAt: "2027-01-01T00:00:00Z"   # optional; never expires when omitted
```

Or via env (relaxed binding):
`ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_{EMAIL,DISPLAY_NAME,ROLE,API_KEY_NAME,API_KEY,API_KEY_EXPIRES_AT}`.
The upsert is audited (`API_KEY_CREATED` / `API_KEY_UPDATED`, `metadata.source=BOOTSTRAP`); the raw
key never appears in the audit log.

**Who owns what.** A bootstrap account is `managed_by = BOOTSTRAP`: its display name and role are
declared by the spec — applied when the account is created and **re-applied to the existing
account whenever the spec changes**, audited with `changed_fields` — so narrow an account's role by
changing `role` in the spec and restarting; the service-accounts UI refuses the edit
(`409 SERVICE_ACCOUNT_BOOTSTRAP_MANAGED`). A custom role assigned outside the spec is kept, never
reset to the declared system role ([22-service-accounts.md](22-service-accounts.md) §3). Its
description, owner, tool allow-list, rate limits and delegations stay editable in the UI and survive
every restart. Its **declared key can be neither revoked nor rotated** from the UI or API: the
reconciler re-imports it — clearing any revocation — on the next changed reconcile. Rotate a declared
key by changing the Secret and restarting; retire it by removing or renaming it in the spec, or
deactivate the account. Keys issued to a bootstrap account in the UI behave like any other.

**Attributing runs to a person.** A pipeline acting for the human who triggered it may send
`X-AccessFlow-On-Behalf-Of: <email|uuid>`, once that human has consented to this account (admin:
the account's *On-behalf-of principals* tab). It stamps the request and audit rows with the human
and bars them from approving it; it never adds a permission. None of the shipped wrappers send it
today — add the header in a plain `curl` step if you need it.

---

## Terraform / OpenTofu provider

Source of truth: [`terraform-provider/`](../terraform-provider/) in this monorepo. Published at
[registry.terraform.io/providers/bablsoft/accessflow](https://registry.terraform.io/providers/bablsoft/accessflow/latest)
(and the OpenTofu registry as `bablsoft/accessflow`). Works with both OpenTofu (`tofu`) and
Terraform (`terraform`).

```hcl
terraform {
  required_providers {
    accessflow = { source = "bablsoft/accessflow" }
  }
}

provider "accessflow" {
  endpoint = "https://accessflow.example.com" # or ACCESSFLOW_ENDPOINT
  api_key  = var.accessflow_api_key           # or ACCESSFLOW_API_KEY
}

resource "accessflow_review_plan" "standard" {
  name                    = "standard"
  requires_ai_review      = true
  requires_human_approval = true
  min_approvals_required  = 1
  auto_approve_reads      = true
}

resource "accessflow_datasource" "prod" {
  name           = "prod-postgres"
  db_type        = "POSTGRESQL"
  host           = "postgres.prod.internal"
  port           = 5432
  database_name  = "app"
  username       = "af_reader"
  password       = var.prod_db_password # write-only
  ssl_mode       = "REQUIRE"
  review_plan_id = accessflow_review_plan.standard.id
  environment    = "PRODUCTION" # picks the SQL review ruleset below
}

resource "accessflow_routing_policy" "block_deletes" {
  name      = "block-deletes"
  priority  = 100
  action    = "AUTO_REJECT"
  condition = jsonencode({ type = "query_type", any_of = ["DELETE"] })
}

resource "accessflow_sql_review_ruleset" "production" {
  name        = "Production"
  environment = "PRODUCTION" # omit for the org-wide default ruleset
  rules = [
    { rule_id = "missing_limit_on_select", severity = "BLOCK" },
    { rule_id = "protected_table", severity = "BLOCK", params = { globs = ["payroll.*"] } },
  ]
}
```

### Resources & data sources

| Resource | Notes |
|---|---|
| `accessflow_datasource` | Create/read/update/delete + import by UUID |
| `accessflow_review_plan` | Nested `approvers` + `notify_channels` |
| `accessflow_routing_policy` | `condition` is the typed tree as a JSON string |
| `accessflow_row_security_policy` | Nested under a datasource; import `datasource_id/policy_id` |
| `accessflow_masking_policy` | Nested under a datasource; import `datasource_id/policy_id` |
| `accessflow_ai_config` | `api_key` write-only |
| `accessflow_notification_channel` | `config` map; `channel_type` immutable (forces replacement) |
| `accessflow_sql_review_ruleset` | Deterministic SQL review rules; `rules` is a set of `{rule_id, severity, params}`, `environment` omitted = org-wide default |
| `accessflow_sql_review_rule` | Organization-defined SQL review rule (#1010); `condition` is the typed tree as a JSON string, `rule_id` (`custom_…`) is immutable (forces replacement), `enabled` defaults to `true`. Configure it in a ruleset by `rule_id` |
| `accessflow_decision_hook` | External policy decision hook (#945); `secret` write-only (sent on create and only when it changes), `datasource_id` omitted = org-wide default, `timeout_ms` defaults to 2000 |

Data sources: `accessflow_datasource`, `accessflow_review_plan` (look up by `id`).

The provider drives the **existing** REST endpoints (`/datasources`, `/review-plans`,
`/admin/routing-policies`, `/admin/ai-configs`, `/admin/notification-channels`,
`/admin/sql-review-rulesets`, `/admin/sql-review-rules`, `/admin/decision-hooks`, and the nested `/datasources/{id}/{row-security,masking}-policies`) —
no AccessFlow-specific endpoints were added.
Idempotency comes from Terraform state (create → store UUID → read/update/delete by id), matching
the bootstrap reconciler's authoritative-upsert intent.

### Write-only secrets

`password`, `api_key`, and notification-channel `config` values are never returned by the API. The
provider marks them `sensitive` and applies changes, but **cannot detect drift** on them — a manual
change in the UI won't show in `plan`. Treat the HCL as the source of truth and rotate by changing
the value.

### Clearing a nullable datasource field

`PUT /datasources/{id}` is a partial merge — an omitted field keeps its value — so removing an
optional attribute from HCL is not enough on its own for fields the API only unsets through an
explicit flag. The provider handles `environment`: when the planned value is null and the prior
state was set, the update sends `"clear_environment": true`. (`ai_config_id` has the same
`clear_ai_config` flag on the API side, which the provider does not send yet — unset it in the UI.)

### Local development

```bash
cd terraform-provider
make build       # go build
make test        # unit tests (no live stack)
make testacc     # acceptance tests — needs ACCESSFLOW_ENDPOINT + ACCESSFLOW_API_KEY
make docs        # regenerate docs/ via tfplugindocs (needs terraform/tofu on PATH)
```

To try an unreleased build, use a [CLI dev override](https://opentofu.org/docs/cli/config/config-file/#development-overrides)
pointing `bablsoft/accessflow` at the `go install`-ed binary.

---

## Publishing to the registry (operator runbook)

The OpenTofu registry (and registry.terraform.io) ingest **GitHub Releases from a repo named
`NAMESPACE/terraform-provider-NAME`** — a monorepo subdirectory cannot be ingested. So the provider
is developed here and **mirrored to a dedicated `bablsoft/terraform-provider-accessflow` repo** on
release. The mirror is release-output only — never hand-edit it.

**One-time setup (operator):**
1. Create the public repo `bablsoft/terraform-provider-accessflow` (empty).
2. Generate a GPG key for signing; add the **public** key to your OpenTofu registry account.
3. In the **mirror** repo, add secrets `GPG_PRIVATE_KEY` and `PASSPHRASE` (consumed by the mirror's
   committed `.github/workflows/release.yml` → GoReleaser).
4. In **this** repo, add secret `MIRROR_REPO_TOKEN` (a PAT with write access to the mirror).

**Each release:**
1. Push a tag `terraform-provider-vX.Y.Z` to this repo. The
   [`release-terraform-provider.yml`](../.github/workflows/release-terraform-provider.yml) workflow
   git-subtree-splits `terraform-provider/` and pushes it (plus `vX.Y.Z`) to the mirror.
2. The mirror's release workflow runs GoReleaser, producing
   `terraform-provider-accessflow_<VER>_<OS>_<ARCH>.zip`, `_SHA256SUMS`, `_SHA256SUMS.sig`, and
   `_manifest.json`, attached to a GitHub Release.
3. **First release only:** submit the provider via the OpenTofu registry **issue form** (and,
   optionally, registry.terraform.io) and register the GPG key. The submitter must be a **public**
   member of the `bablsoft` org. Subsequent releases are picked up automatically.

> `docs/` is generated — the provider overview (the registry's **Overview** tab and docs landing
> page) is authored in `templates/index.md.tmpl`, and the per-resource pages come from the schema
> `MarkdownDescription`s and `examples/`. Edit the template (never `docs/index.md` directly), run
> `make docs`, and commit the regenerated `docs/` **on `main`** before tagging — never as an
> out-of-band commit on the tag, or the next regeneration silently reverts it.

---

## CI Actions & pipeline templates

Located in [`.github/actions/`](../.github/actions/) and
[`ci-templates/`](../ci-templates/). See [`ci-templates/README.md`](../ci-templates/README.md).

**GitHub** (composite, referenceable from any repo):

```yaml
- id: ds
  uses: bablsoft/accessflow/.github/actions/provision-datasource@v1
  with:
    endpoint: https://accessflow.example.com
    api-key: ${{ secrets.ACCESSFLOW_API_KEY }}
    name: prod-postgres
    db-type: POSTGRESQL
    host: postgres.prod.internal
    port: "5432"
    database-name: app
    username: af_reader
    password: ${{ secrets.PROD_DB_PASSWORD }}
    ssl-mode: REQUIRE
- uses: bablsoft/accessflow/.github/actions/run-query@v1
  with:
    endpoint: https://accessflow.example.com
    api-key: ${{ secrets.ACCESSFLOW_API_KEY }}
    datasource-id: ${{ steps.ds.outputs.id }}
    sql: "SELECT count(*) FROM orders"
```

**GitLab** — `include:` `ci-templates/gitlab/accessflow.gitlab-ci.yml`, then `extends:`
`.accessflow_provision_datasource` / `.accessflow_run_query` with the `AF_*` variables.

`provision-datasource` is idempotent (look up by name → create or update). `run-query` submits with
an `X-AccessFlow-CI: true` header (so context-aware routing policies recognise the CI origin) and
waits for a terminal status, failing the step on anything other than `EXECUTED` (with
`execute: "false"` it succeeds at `APPROVED` instead, without executing — see below). Pair with an
`AUTO_APPROVE` routing policy for unattended execution. Both retry a rate-limited call (HTTP 429,
honouring `Retry-After`) — see the deployment-gate section below for the budgets.

**Deployment gate (AF-694)** — wrappers for the deployment-governance machine API (epic AF-682):

```yaml
- id: gate
  uses: bablsoft/accessflow/.github/actions/deployment-gate@v1
  with:
    accessflow-url: https://accessflow.example.com
    api-key: ${{ secrets.ACCESSFLOW_API_KEY }}
    pipeline-id: 3fa85f64-5717-4562-b3fc-2c963f66afa6   # pipeline UUID (or Terraform output)
    version: ${{ inputs.version }}
    environment: production
- run: ./deploy.sh
- if: always()
  uses: bablsoft/accessflow/.github/actions/deployment-outcome@v1
  with:
    accessflow-url: https://accessflow.example.com
    api-key: ${{ secrets.ACCESSFLOW_API_KEY }}
    request-id: ${{ steps.gate.outputs.request-id }}
    job-status: ${{ job.status }}
```

The gate action submits a deployment request (idempotent on the CI run id), polls the fail-closed
`GET /api/v1/deployment-gate` until `releasable: true`, then confirms execution; a 404, a
terminal status, or the `wait-timeout` fails the job, while transient 5xx / network errors and
rate-limited calls (HTTP 429 — every API key is capped per identity, #873) are retried within
`wait-timeout`, honouring the server's `Retry-After` header; the outcome action retries a 429 for
`retry-timeout` (default `2m`). The same applies to every other wrapper: `run-query` retries a
429 within its `timeout-seconds`, `provision-datasource` for its own `retry-timeout` (default
`2m`), the GitLab hidden jobs mirror both (`AF_TIMEOUT_SECONDS` / `AF_RETRY_TIMEOUT`), and the
Terraform provider's HTTP client replays a rate-limited call up to five times, honouring
`Retry-After` up to two minutes per wait (a longer window — the daily cap — surfaces the 429
immediately rather than stalling an apply). A 429 is answered ahead of the controller, so a
replay never duplicates a side effect. GitLab (`.accessflow_deployment_gate` /
`.accessflow_deployment_outcome` in `ci-templates/gitlab/accessflow-deployment.gitlab-ci.yml`)
and Azure Pipelines (`ci-templates/azure/accessflow-deployment.yml`, a step template with a
`deploySteps` list) mirror the same flow, and
[`ci-templates/examples/generic-curl-deployment.md`](../ci-templates/examples/generic-curl-deployment.md)
documents the raw API sequence for any other CI system. Unlike the admin-CRUD tooling above, the
trigger authorisation is the per-pipeline `can_trigger` grant (admins bypass it) — not
`DEPLOYMENT_PIPELINE_MANAGE`; break-glass additionally needs a `can_break_glass` grant with **no**
admin bypass. Note the pipeline is identified by **UUID**: a trigger-only key cannot list
pipelines to resolve a name.

**Shipping migrations with a deployment (#1034).** The gate wrappers take the governed query
requests a deployment ships — `query-request-ids` (comma-separated UUIDs, in execution order) and
`execute-linked-queries: "true"` on the GitHub action; `AF_QUERY_REQUEST_IDS` /
`AF_EXECUTE_LINKED_QUERIES` on GitLab; `queryRequestIds` / `executeLinkedQueries` on Azure. The gate
holds until every linked query is `APPROVED` or `EXECUTED`, and with the flag AccessFlow runs them, in order, at
confirmation; a linked query that fails fails the deployment and the job. Produce the ids with
`run-query` and `execute: "false"`, which stops at `APPROVED` without executing:

```yaml
- id: read
  run: |
    { echo "sql<<SQL_EOF"; cat db/migrations/V42__add_orders_index.sql; echo; echo "SQL_EOF"; } >>"$GITHUB_OUTPUT"
- id: migration
  uses: bablsoft/accessflow/.github/actions/run-query@v1
  with:
    endpoint: https://accessflow.example.com
    api-key: ${{ secrets.ACCESSFLOW_API_KEY }}
    datasource-id: ${{ vars.PROD_DATASOURCE_ID }}   # the environment's bound datasource
    sql: ${{ steps.read.outputs.sql }}
    execute: "false"
    timeout-seconds: "3600"   # how long a reviewer has to approve it
- id: gate
  uses: bablsoft/accessflow/.github/actions/deployment-gate@v1
  with:
    # … as above …
    query-request-ids: ${{ steps.migration.outputs.query-id }}
    execute-linked-queries: "true"
```

[`ci-templates/examples/github-migrations-workflow.yml`](../ci-templates/examples/github-migrations-workflow.yml)
is the full recipe for a directory of migrations (at most 50 links per deployment). The rules a
link must pass are in [18-deployment-governance.md](18-deployment-governance.md) §2 — visible to the
triggering key, a write or DDL query on the environment's bound datasource — the wrapper
behaviour in §9, and the end-to-end lifecycle in
[§8b](18-deployment-governance.md#8b-linked-database-changes-epic-1029).

**Waiting for post-deployment verification (#1028, epic #1022).** When an environment verifies
releases after they ship, the outcome action can stay on the job until the verdict is in: set
`wait-for-verification: true` (plus optional `verification-timeout`, default `30m`, and
`poll-interval`, default `15s`). After a `SUCCEEDED` report it polls the same gate for
`verification_status` and exposes it as the `verification-status` output — `PASSED` or `SKIPPED`
(the environment has no checks) succeeds; `FAILED`, a gate 404, any non-retryable error or the
timeout fails the step, while 5xx / network errors and 429s are retried. It is off by default, a
`FAILED` / `ROLLED_BACK` report never waits, and nothing is rolled back for you. Set
`verification-timeout` longer than the environment's verification window plus one sample interval. GitLab takes
`AF_WAIT_FOR_VERIFICATION` / `AF_VERIFICATION_TIMEOUT` on `.accessflow_deployment_outcome`, Azure
`waitForVerification` / `verificationTimeout`, and the curl walkthrough has an optional section 5.

**Pushing verification samples from the pipeline (#1331).** While a verification window is open
the pipeline can add evidence of its own — a canary step, a smoke-test result — with the
`deployment-verification-sample` action (`request-id`, a required `step-key` and `passed`, and
optional `check-name` / `observed-value` / `detail` / `retry-timeout`):

```yaml
- name: Report canary step 2 to AccessFlow
  uses: bablsoft/accessflow/.github/actions/deployment-verification-sample@v1
  with:
    accessflow-url: https://accessflow.example.com
    api-key: ${{ secrets.ACCESSFLOW_API_KEY }}
    request-id: ${{ steps.gate.outputs.request-id }}
    step-key: canary-2
    passed: ${{ steps.canary2.outcome == 'success' }}
    observed-value: step 2 of 4
```

Run it **after** the outcome step has reported `SUCCEEDED` — that report opens the window — and
leave `wait-for-verification` off on that outcome step: the wait only returns once the window has
closed, and a sample pushed after that is refused. The
step is idempotent on `step-key`, so a re-run never doubles a sample. Failed samples count
together against the environment's pipeline failure threshold and fail the verification the
moment they reach it; the step itself still succeeds and sets its `verification-status` output to
`FAILED`. A request whose environment has no verification is skipped with a warning; a window
that is not open yet, or already closed, fails the step. To also wait for the verdict, run the
outcome action a second time with `outcome: SUCCEEDED` and `wait-for-verification: true` — an
identical report changes nothing. GitLab has the `.accessflow_deployment_verification_sample`
hidden job (`AF_STEP_KEY`, `AF_PASSED`, …), Azure the
`ci-templates/azure/accessflow-deployment-verification-sample.yml` step template, and the curl
walkthrough an optional section 6.

The governance model behind these wrappers — pipelines, environments, the fail-closed gate
contract, freeze windows, outcome reporting and post-deployment verification — is
[18-deployment-governance.md](18-deployment-governance.md).
