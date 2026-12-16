# AccessFlow CI templates

Reusable CI building blocks that wrap the AccessFlow REST API for pipelines, complementing the
[Terraform/OpenTofu provider](../terraform-provider/). All of these authenticate with an
AccessFlow **API key** (`Authorization: ApiKey <af_...>`) issued to a dedicated **service account**
— from the *Service accounts* admin page, or declared in bootstrap config (see
[docs/16-iac.md](../docs/16-iac.md) and [docs/22-service-accounts.md](../docs/22-service-accounts.md))
— and stored as a CI secret.

## GitHub Actions (composite)

Located under [`.github/actions/`](../.github/actions/) so they can be referenced from any repo:

| Action | Reference | Purpose |
|---|---|---|
| Provision datasource | `bablsoft/accessflow/.github/actions/provision-datasource@<ref>` | Idempotently create/update a datasource (by name) |
| Run query | `bablsoft/accessflow/.github/actions/run-query@<ref>` | Submit a query and wait for a terminal status (or, with `execute: "false"`, for approval) |
| Deployment gate | `bablsoft/accessflow/.github/actions/deployment-gate@<ref>` | Gate a deployment on AccessFlow approval (AF-694) |
| Deployment outcome | `bablsoft/accessflow/.github/actions/deployment-outcome@<ref>` | Report the post-deploy outcome (`if: always()`) |
| Deployment verification sample | `bablsoft/accessflow/.github/actions/deployment-verification-sample@<ref>` | Push a canary step / smoke-test result while post-deployment verification is running (#1331) |

See [`examples/github-workflow.yml`](examples/github-workflow.yml),
[`examples/github-deployment-workflow.yml`](examples/github-deployment-workflow.yml) and
[`examples/github-migrations-workflow.yml`](examples/github-migrations-workflow.yml).

## GitLab CI templates

[`gitlab/accessflow.gitlab-ci.yml`](gitlab/accessflow.gitlab-ci.yml) exposes two `extends`-able
hidden jobs — `.accessflow_provision_datasource` and `.accessflow_run_query` — that mirror the
GitHub Actions. `include:` the file and extend a job, setting the `AF_*` variables
(`AF_RETRY_TIMEOUT`, default `2m`, bounds the provision job's 429 retries). The run-query job
publishes the query id as a dotenv artifact (`AF_QUERY_ID`, renamed with `AF_QUERY_ID_NAME`), and `AF_EXECUTE: "false"` stops it at `APPROVED`
without executing — see [Linked query requests](#linked-query-requests-1034).

See [`examples/gitlab-pipeline.yml`](examples/gitlab-pipeline.yml). The deployment-gate hidden
jobs live in a separate file — see the next section.

## Deployment gate (AF-694)

Wraps the deployment-governance machine API (epic AF-682): submit a deployment request
(idempotent on the CI run id), poll `GET /api/v1/deployment-gate` until `releasable: true`,
confirm execution, then — separately — report the outcome. The same flow is available for all
three platforms, plus a raw-`curl` walkthrough for anything else in
[`examples/generic-curl-deployment.md`](examples/generic-curl-deployment.md).

**Fail-closed contract.** A gate `404` (unknown or invisible request), any non-retryable error,
a terminal status (`REJECTED` / `TIMED_OUT` / `CANCELLED` / `FAILED`), or the wait-timeout
elapsing fails the job — nothing is ever released by default. `status: APPROVED` alone is not a
green light: the gate also folds in freeze windows (`frozen`) and deferred releases
(`scheduled_for`). Transient 5xx / network errors are retried until the deadline, and so is a
rate-limited call — every API key is capped per identity (#873), and a `429` at any of the four
beats is retried honouring the server's `Retry-After` header (capped at the remaining deadline;
the fixed interval is the fallback when the header is missing). The `provision-datasource` /
`run-query` wrappers (GitHub and GitLab alike) retry a 429 the same way — see
[Rate limits](#rate-limits) below.

### GitHub Action inputs — `deployment-gate`

| Input | Required | Default | Meaning |
|---|---|---|---|
| `accessflow-url` | yes | — | AccessFlow base URL |
| `api-key` | yes | — | AccessFlow API key (`af_…`) |
| `pipeline-id` | yes | — | Deployment pipeline **UUID** — the trigger API does not resolve names (a trigger-only key cannot list pipelines); copy it from the admin page or Terraform output |
| `version` | yes | — | Version being deployed |
| `environment` | yes | — | Environment name within the pipeline (case-insensitive) |
| `commit-sha` | no | — | Commit SHA (pass `github.sha`) |
| `artifact-ref` | no | — | Artifact reference (image digest, …) |
| `metadata-file` | no | — | Path to a JSON *object* file with release context for the AI analyzer |
| `justification` | no | — | Submission justification |
| `scheduled-for` | no | — | ISO-8601 deferral (mutually exclusive with break-glass) |
| `break-glass` | no | `false` | Emergency bypass — needs a `can_break_glass` grant **and** `allow_break_glass` on the environment; no admin bypass |
| `query-request-ids` | no | — | Comma-separated UUIDs of governed query requests the deployment ships, in execution order (whitespace tolerated) — sent as `query_request_ids` |
| `execute-linked-queries` | no | `false` | `true` sends `{"execute_linked_queries": true}` on confirm, so AccessFlow runs the still-`APPROVED` linked queries in order |
| `wait-timeout` | no | `30m` | Wall-clock budget (`90`, `45s`, `30m`, `2h`) |
| `poll-interval` | no | `15s` | Delay between gate polls |

Outputs: `request-id`, `status` (last observed; `EXECUTED` on success), `ai-risk-level` (when
AI analysis ran), `linked-queries-ready` (the last gate poll's `linked_queries_ready`). The submission passes `external_run_id=${{ github.run_id }}`, so re-running
the workflow re-attaches to the same request instead of duplicating it.

### GitHub Action inputs — `deployment-outcome`

| Input | Required | Default | Meaning |
|---|---|---|---|
| `accessflow-url` | yes | — | AccessFlow base URL |
| `api-key` | yes | — | AccessFlow API key (`af_…`) |
| `request-id` | no | — | The gate step's `request-id` output (empty ⇒ step skips) |
| `job-status` | no | — | Pass `${{ job.status }}`: success→`SUCCEEDED`, failure→`FAILED`, cancelled→skip |
| `outcome` | no | — | Explicit `SUCCEEDED` / `FAILED` / `ROLLED_BACK`; overrides `job-status` |
| `detail` | no | — | Free-form detail (≤ 4000 chars) |
| `retry-timeout` | no | `2m` | How long to keep retrying a rate-limited (`429`) report, honouring `Retry-After` |
| `wait-for-verification` | no | `false` | After a `SUCCEEDED` report, wait for the post-deployment verification verdict (see below) |
| `verification-timeout` | no | `30m` | How long to wait for that verdict |
| `poll-interval` | no | `15s` | Delay between gate polls while waiting |

Outputs: `status`, and `verification-status` (`PASSED` / `SKIPPED` / `FAILED`, or the last seen
`PENDING` / `RUNNING` on a timeout) when waiting. Run it with `if: always()` (composite actions have no post-run hook). A
request the gate never released is skipped without failing; reporting an outcome that
*conflicts* with one already recorded fails (`DEPLOYMENT_OUTCOME_CONFLICT`).

**Waiting for post-deployment verification (epic #1022).** An environment can be configured to
verify a release after it ships: a `SUCCEEDED` report opens a window in which AccessFlow samples
health checks and records a verdict, exposed as `verification_status` on the same gate. Every
outcome wrapper can optionally wait for it — `wait-for-verification` on GitHub,
`AF_WAIT_FOR_VERIFICATION` on GitLab, `waitForVerification` on Azure, section 5 of the curl
walkthrough. It is **off by default**, so existing pipelines are unchanged, and it is fail-closed:
`PASSED` and `SKIPPED` (no checks configured) succeed; `FAILED`, a gate `404`, any non-retryable
error or the verification timeout fail the job, while 5xx / network errors and `429`s are retried.
`FAILED` / `ROLLED_BACK` reports never wait. The poll interval (`poll-interval` /
`AF_POLL_INTERVAL` / `pollInterval`) paces the wait, and the timeout must outlast the environment's
verification window plus one sample interval and a minute — with the `30m` default, an environment
verifying for an hour times out every healthy deploy while still `RUNNING`. Nothing rolls back automatically — if your pipeline
rolls back, report `ROLLED_BACK`, which is accepted after a failed verification.

### Pushing verification samples from the pipeline (#1331)

While a verification window is open, the pipeline can add evidence of its own — "canary step 2 of 4
healthy", a smoke-test result — next to the checks AccessFlow samples. Each wrapper has an
optional sample step: the `deployment-verification-sample` action on GitHub, the
`.accessflow_deployment_verification_sample` hidden job on GitLab, the
[`azure/accessflow-deployment-verification-sample.yml`](azure/accessflow-deployment-verification-sample.yml)
step template on Azure, and section 6 of the curl walkthrough.

| GitHub input | GitLab variable | Azure parameter | Meaning |
|---|---|---|---|
| `request-id` | `AF_REQUEST_ID` (dotenv) | `requestId` (default `$(accessflowRequestId)`) | The gated deployment request (empty ⇒ step skips) |
| `step-key` | `AF_STEP_KEY` | `stepKey` | **Required.** Idempotency key, unique per request — one per canary step or test run (≤ 128 chars: letters, digits, `.` `_` `:` `-`) |
| `passed` | `AF_PASSED` | `passed` | **Required.** `true` / `false` |
| `check-name` | `AF_CHECK_NAME` | `checkName` | Display label (≤ 64 chars, default `pipeline`) |
| `observed-value` | `AF_OBSERVED_VALUE` | `observedValue` | Value shown on the timeline (≤ 255 chars) |
| `detail` | `AF_DETAIL` | `detail` | Free-form detail (≤ 4000 chars) |
| `retry-timeout` | `AF_RETRY_TIMEOUT` | `retryTimeout` | 429 retry budget, default `2m` |
| — | — | `condition` | The step's condition, default `succeeded()` |

- **Order matters.** The window opens on the `SUCCEEDED` outcome report, so a sample step runs
  *after* the outcome step — and before the verdict. A window that is not open yet (`PENDING`) or
  is already closed fails the step; a request whose environment configures no verification
  (`SKIPPED`) is skipped with a warning, so one pipeline can serve verified and unverified
  environments.
- **Retries are safe.** A re-run step with the same `step-key` and result writes nothing; the same
  key with the opposite result fails (`DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT`). Use one key per
  canary step or test run, not per attempt — a request holds at most 500 pushed samples.
- **Azure: report a failed step too.** A template step is skipped when an earlier step failed, so
  give the canary step `continueOnError: true` and a script that sets a variable, then pass
  `passed: $(canaryPassed)` and `condition: always()`. `passed` takes `true` / `false` in any
  case, so a runtime variable works; `condition` (default `succeeded()`) is the step's condition.
- **Failed samples count.** They are counted together against the environment's pipeline failure
  threshold (its own setting, falling back to the checks' failure threshold) and fail the
  verification the moment they reach it — the step still succeeds and reports
  `verification-status` `FAILED` (GitHub output; `accessflowVerificationStatus` variable on
  Azure). A passing sample never ends the window early.
- **Waiting too.** To push samples *and* wait for the verdict on GitHub, report `SUCCEEDED`
  without waiting, push the samples, then run the outcome action again with
  `outcome: SUCCEEDED` and `wait-for-verification: true` — an identical report is a no-op. On
  GitLab and Azure leave the wait off on the outcome job the sample step follows.

### GitLab

[`gitlab/accessflow-deployment.gitlab-ci.yml`](gitlab/accessflow-deployment.gitlab-ci.yml)
exposes `.accessflow_deployment_gate`, `.accessflow_deployment_outcome` and
`.accessflow_deployment_verification_sample`. Variables mirror
the action inputs (`ACCESSFLOW_ENDPOINT`, `ACCESSFLOW_API_KEY`, `AF_PIPELINE_ID`, `AF_VERSION`,
`AF_ENVIRONMENT`, `AF_WAIT_TIMEOUT`, `AF_POLL_INTERVAL`, `AF_RETRY_TIMEOUT` / `AF_WAIT_FOR_VERIFICATION` (default `"false"`) / `AF_VERIFICATION_TIMEOUT` (default `"30m"`) on the outcome job, optional `AF_ARTIFACT_REF` /
`AF_JUSTIFICATION` / `AF_SCHEDULED_FOR` / `AF_METADATA_FILE` / `AF_BREAK_GLASS` / `AF_DETAIL`,
and `AF_QUERY_REQUEST_IDS` / `AF_EXECUTE_LINKED_QUERIES` (default `"false"`) on the gate job;
`commit_sha` and `run_url` come from `$CI_COMMIT_SHA` / `$CI_PIPELINE_URL` automatically);
`external_run_id` is `$CI_PIPELINE_ID`.
The gate job publishes `AF_REQUEST_ID` as a dotenv artifact; GitLab has no job-status input, so
the example wires one outcome job per result (`when: on_failure` for `FAILED`). See
[`examples/gitlab-deployment-pipeline.yml`](examples/gitlab-deployment-pipeline.yml). You can
pre-validate a consumer pipeline with GitLab's own CI Lint (`/-/ci/lint`).

### Azure Pipelines

[`azure/accessflow-deployment.yml`](azure/accessflow-deployment.yml) is a *step* template
(a marketplace extension is deliberately out of scope): parameters mirror the action inputs
(`accessflowUrl`, `apiKeyVariable` — the *name* of the secret variable, default
`accessflow-api-key` — `pipelineId`, `version`, `environment`, `commitSha` — default
`$(Build.SourceVersion)` — `artifactRef`, `justification`, `scheduledFor`, `metadataFile`,
`breakGlass`, `queryRequestIds`, `executeLinkedQueries` — a boolean, default `false` —
`waitTimeout`, `pollInterval`, `retryTimeout`, `reportOutcome`, `waitForVerification` — default
`false` — and `verificationTimeout` — default `30m`), plus `deploySteps` (a
`stepList` run between the gate and the outcome step, so the `condition: always()` outcome
report sees your deployment's job status). `external_run_id` is `$(Build.BuildId)`. See
[`examples/azure-deployment-pipeline.yml`](examples/azure-deployment-pipeline.yml).

### Linked query requests (#1034)

A deployment can carry the governed query requests it ships — typically its database migrations —
so they are reviewed as queries and run by the deployment rather than out of band. Every wrapper
takes the ids (comma-separated UUIDs in execution order; whitespace tolerated, empty entries
dropped) and an opt-in flag:

| | Ids | Run them at confirmation |
|---|---|---|
| GitHub | `query-request-ids` | `execute-linked-queries: "true"` |
| GitLab | `AF_QUERY_REQUEST_IDS` | `AF_EXECUTE_LINKED_QUERIES: "true"` |
| Azure | `queryRequestIds` | `executeLinkedQueries: true` |
| curl | `query_request_ids` (§1) | `{"execute_linked_queries": true}` (§3) |

The gate holds until every linked query is `APPROVED` or `EXECUTED`, and the wrappers log the ids
still pending. With the flag, AccessFlow runs the still-`APPROVED` ones in order when the deployment
is confirmed; one that does not end `EXECUTED` answers `409 DEPLOYMENT_LINKED_QUERY_FAILED` — the
deployment is now `FAILED`, nothing is rolled back — and the job fails with the problem detail.
`409 DEPLOYMENT_CONFIRMATION_IN_PROGRESS` (another confirmation is running them) is retried. With
the flag, a request that turns out to be `EXECUTED` while a linked query is not — someone confirmed
it without the flag, so the migrations never ran — also fails the job rather than releasing.

To submit the queries without running them, use `run-query` with `execute: "false"` (GitLab:
`AF_EXECUTE: "false"`): it waits for `APPROVED`, exits 0 with `status=APPROVED`, and its
`query-id` output (GitLab: the `AF_QUERY_ID` dotenv — give each job its own `AF_QUERY_ID_NAME`,
e.g. `MIGRATION_1_ID`, so several ids reach one gate job as `"$MIGRATION_1_ID,$MIGRATION_2_ID"`)
is what you link. Every query must be a write
or DDL statement on the environment's bound datasource and visible to the triggering key — the
simplest setup uses one key for both (otherwise the triggering key needs `QUERY_VIEW_ALL`). A
deployment links at most 50 queries.
[`examples/github-migrations-workflow.yml`](examples/github-migrations-workflow.yml) is the full
recipe: a matrix over every `.sql` file under `db/migrations/`, the ids collected back in path
order, then the gate with both inputs set.

### Service-account key & secrets

Create a service account for the pipeline (*Security & Access → Identity → Service accounts*, role
**Read-only** for a deployment-gate bot) and issue its key from the account's *API keys* tab — or
declare both through `bootstrap.serviceAccounts` (set `role` explicitly; it defaults to `ADMIN`) —
see [docs/16-iac.md](../docs/16-iac.md). Store the key as a masked/protected CI secret, and rotate it
with the account's **Rotate** action: the old key keeps working for a grace window (default 24 h)
while you swap the secret. Triggering needs a per-pipeline `can_trigger` grant (admins bypass
it; break-glass has **no** admin bypass). The scripts never enable `set -x` and only ever place
the key in the `Authorization` header; on Azure the key is mapped through `env:` rather than
inlined, so it cannot leak into expanded logs.

## Rate limits

Every API key is capped per identity (#873; 120 requests/minute by default, an optional daily
cap, and per-account overrides). Over the cap the API answers `429` with a `Retry-After` header,
and every wrapper here waits it out instead of failing the job — the request never reached the
controller, so a replay is safe:

| Wrapper | Retry budget | Fallback when `Retry-After` is missing |
|---|---|---|
| `run-query` action / `.accessflow_run_query` | `timeout-seconds` / `AF_TIMEOUT_SECONDS` (shared with the status polls) | `poll-interval-seconds` / `AF_POLL_INTERVAL_SECONDS` |
| `provision-datasource` action / `.accessflow_provision_datasource` | `retry-timeout` / `AF_RETRY_TIMEOUT` (default `2m`) | 5 s |
| `deployment-gate` (all three platforms) | `wait-timeout` (shared with the gate polls) | `poll-interval` |
| `deployment-outcome` (all three platforms) | `retry-timeout` (default `2m`) | 5 s |

A `Retry-After` longer than the remaining budget is capped at it, so the job ends in its normal
timeout path. The Terraform provider retries a 429 too (up to five times, honouring `Retry-After`
up to two minutes per wait).

## Notes

- Both `run-query` paths send `X-AccessFlow-CI: true` so context-aware routing policies (AF-446)
  can recognise the CI origin instead of failing closed. Pair with an `AUTO_APPROVE` routing
  policy (or appropriate review plan) for unattended execution.
- `run-query` fails the job on any non-`EXECUTED` terminal status (`REJECTED` / `FAILED` /
  `TIMED_OUT` / `CANCELLED`) or on timeout. With `execute: "false"` (`AF_EXECUTE: "false"`) it
  succeeds at `APPROVED` instead and never calls `/execute`.
- The deployment wrappers also send `X-AccessFlow-CI: true` for consistency, but deployment
  routing uses its own typed conditions — pair the gate with an `AUTO_APPROVE` *deployment*
  routing policy or a review plan on the pipeline/environment.
- Scripts require `curl` and `jq` (preinstalled on GitHub-hosted runners; the GitLab and Azure
  templates install/assume them via `apk` / the ubuntu image).
