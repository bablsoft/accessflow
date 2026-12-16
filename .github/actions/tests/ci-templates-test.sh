#!/usr/bin/env bash
# Offline tests for the GitLab and Azure Pipelines CI templates. The inline bash bodies are
# extracted from the YAML (extract-template-scripts.py, PyYAML) and run against the same
# fake-curl double as the action scripts — the templates are otherwise only YAML-parsed, and
# a linter cannot see into a `script:` string, so this is also where they get linted. Run
# locally with:
#   bash .github/actions/tests/ci-templates-test.sh
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source-path=SCRIPTDIR
# shellcheck source=harness.sh
. "$here/harness.sh"

scripts="$tmp/templates"
python3 "$here/extract-template-scripts.py" "$scripts" >/dev/null
if command -v shellcheck >/dev/null; then
  # SC2064: `trap "rm -f $hf"` expands now on purpose — the GitLab bodies run under bash -c '…'
  # and can never contain a single quote. SC2015/SC2016: deliberate one-line idioms there too.
  shellcheck -s bash -e SC2064,SC2015,SC2016 "$scripts"/*.sh
  echo "shellcheck: extracted template scripts are clean"
else
  echo "shellcheck not on PATH — skipping the lint of the extracted template scripts"
fi

export ACCESSFLOW_ENDPOINT="http://accessflow.test"
export ACCESSFLOW_API_KEY="af_test_key"
export AF_PIPELINE_ID="11111111-1111-1111-1111-111111111111"
export AF_VERSION="2.4.1"
export AF_ENVIRONMENT="production"
export AF_WAIT_TIMEOUT="30s"
export AF_POLL_INTERVAL="0s"
export AF_RETRY_TIMEOUT="2m"
export AF_NAME="ci-db"
export AF_DB_TYPE="POSTGRESQL"
export AF_DATASOURCE_ID="22222222-2222-2222-2222-222222222222"
export AF_SQL="SELECT 1"
export AF_TIMEOUT_SECONDS="30"
export AF_POLL_INTERVAL_SECONDS="0"
# GitLab predefined variables the deployment job reads; Azure gets the same through AF_RUN_*.
export CI_PIPELINE_ID="4242"
export CI_PIPELINE_URL="http://gitlab.test/pipelines/4242"
export CI_COMMIT_SHA="abc1234"
export AF_RUN_ID="4242"
export AF_RUN_URL="http://azure.test/builds/4242"

confirm_calls() { calls 'POST .*confirm-execution'; }

# ---------------------------------------------------------------- GitLab: provision / run-query

scenario "gitlab-provision-creates-and-retries-a-429-lookup"
resp 1 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
hdr 1 'Retry-After: 1'
resp 2 200 '{"content":[]}'
resp 3 201 '{"id":"ds-1","name":"ci-db"}'
AF_HOST="db.internal" AF_PORT="5432" AF_AI_ANALYSIS_ENABLED="false" run "$scripts/gitlab-provision-datasource.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "lookup calls" 2 "$(calls 'GET .*/datasources\?size=100$')"
assert_eq "create calls" 1 "$(calls 'POST .*/datasources$')"
assert_log_contains "rate limited (HTTP 429), retrying GET in 1s"
assert_log_contains "Datasource ci-db provisioned: ds-1"
assert_body_field 3 '.name' "ci-db"
assert_body_field 3 '.host' "db.internal"
assert_body_field 3 '.port' "5432"
assert_body_field 3 '.ai_analysis_enabled' "false"

scenario "gitlab-provision-updates-and-retries-a-429-put"
resp 1 200 '{"content":[{"id":"ds-2","name":"ci-db"}]}'
resp 2 429 '{"title":"Too Many Requests"}'
resp 3 200 '{"id":"ds-2","name":"ci-db"}'
AF_RETRY_TIMEOUT="3s" run "$scripts/gitlab-provision-datasource.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "update calls" 2 "$(calls 'PUT .*/datasources/ds-2$')"
# No header → the 5s fallback, capped at the time left before the 3s retry-timeout deadline. A 1s
# timeout raced `date +%s` ticking over during the lookup, which left no time to retry at all.
assert_log_contains "rate limited (HTTP 429), retrying PUT in"
assert_log_not_contains "retrying PUT in 5s"
assert_log_contains "Datasource ci-db provisioned: ds-2"

scenario "gitlab-provision-429-past-retry-timeout-fails"
resp default 429 '{"title":"Too Many Requests","detail":"limit is 1 per minute"}'
hdr 1 'Retry-After: 1'
AF_RETRY_TIMEOUT="1s" run "$scripts/gitlab-provision-datasource.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "failed HTTP 429"
assert_log_contains "limit is 1 per minute"

scenario "gitlab-provision-4xx-fails"
resp 1 200 '{"content":[]}'
resp 2 422 '{"title":"Unprocessable","detail":"ai_config_id is required"}'
run "$scripts/gitlab-provision-datasource.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "failed HTTP 422"
assert_log_contains "ai_config_id is required"

scenario "gitlab-query-approved-then-executed"
resp 1 202 '{"id":"q-1","status":"PENDING_AI"}'
resp 2 200 '{"id":"q-1","status":"PENDING_REVIEW"}'
resp 3 200 '{"id":"q-1","status":"APPROVED"}'
resp 4 200 '{"id":"q-1","status":"EXECUTED"}'
AF_JUSTIFICATION="nightly" run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "execute calls" 1 "$(calls 'POST .*/queries/q-1/execute$')"
assert_log_contains "Query q-1 executed"
assert_body_field 1 '.datasource_id' "$AF_DATASOURCE_ID"
assert_body_field 1 '.sql' "$AF_SQL"
assert_body_field 1 '.justification' "nightly"

scenario "gitlab-query-429-at-submit-poll-and-execute"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 202 '{"id":"q-2","status":"PENDING_AI"}'
resp 3 429 '{"title":"Too Many Requests"}'
hdr 3 'retry-after: 1'
resp 4 200 '{"id":"q-2","status":"APPROVED"}'
resp 5 429 '{"title":"Too Many Requests"}'
hdr 5 'Retry-After: 1'
resp 6 200 '{"id":"q-2","status":"EXECUTED"}'
run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "submit calls" 2 "$(calls 'POST .*/queries$')"
assert_eq "execute calls" 2 "$(calls 'POST .*/queries/q-2/execute$')"
assert_log_contains "rate limited (HTTP 429), retrying POST in 1s"
assert_log_contains "rate limited (HTTP 429), retrying GET in 1s"
assert_log_contains "Query q-2 executed"

scenario "gitlab-query-rejected-fails"
resp 1 202 '{"id":"q-3","status":"PENDING_AI"}'
resp 2 200 '{"id":"q-3","status":"REJECTED"}'
run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "Query q-3 ended: REJECTED"

scenario "gitlab-query-execute-false-stops-at-approved"
resp 1 202 '{"id":"q-9","status":"PENDING_AI"}'
resp 2 200 '{"id":"q-9","status":"APPROVED"}'
AF_EXECUTE="false" run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "execute calls" 0 "$(calls 'execute')"
assert_log_contains "Query q-9 approved — not executing"
assert_eq "dotenv artifact" "AF_QUERY_ID=q-9" "$(cat "$MOCK_DIR/accessflow-query.env")"

scenario "gitlab-query-id-name-renames-the-dotenv-variable"
resp 1 202 '{"id":"q-12","status":"PENDING_AI"}'
resp 2 200 '{"id":"q-12","status":"APPROVED"}'
AF_EXECUTE="false" AF_QUERY_ID_NAME="MIGRATION_1_ID" run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "dotenv artifact" "MIGRATION_1_ID=q-12" "$(cat "$MOCK_DIR/accessflow-query.env")"

scenario "gitlab-query-invalid-id-name-fails"
resp 1 202 '{"id":"q-13","status":"PENDING_AI"}'
AF_QUERY_ID_NAME="bad-name" run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "invalid AF_QUERY_ID_NAME bad-name"

scenario "gitlab-query-429-past-the-timeout-fails"
resp default 429 '{"title":"Too Many Requests","detail":"limit is 1 per minute"}'
hdr 1 'Retry-After: 1'
AF_TIMEOUT_SECONDS="1" run "$scripts/gitlab-run-query.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "failed HTTP 429"
assert_log_contains "limit is 1 per minute"

# ---------------------------------------------------------------- GitLab: deployment gate / outcome

scenario "gitlab-gate-releasable-confirms-and-publishes-dotenv"
resp 1 202 '{"id":"req-1","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-1","status":"PENDING_REVIEW","releasable":false}'
resp 3 200 '{"request_id":"req-1","status":"APPROVED","releasable":true}'
resp 4 200 '{"id":"req-1","status":"EXECUTED"}'
run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_eq "dotenv artifact" "AF_REQUEST_ID=req-1" "$(cat "$MOCK_DIR/accessflow-deployment.env")"
assert_body_field 1 '.pipeline_id' "$AF_PIPELINE_ID"
assert_body_field 1 '.external_run_id' "$CI_PIPELINE_ID"
assert_body_field 1 '.run_url' "$CI_PIPELINE_URL"
assert_body_field 1 '.commit_sha' "$CI_COMMIT_SHA"

scenario "gitlab-gate-logs-the-change-ticket-wait"
resp 1 202 '{"id":"req-ct","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-ct","status":"APPROVED","releasable":false,"change_ticket_required":true}'
resp 3 200 '{"request_id":"req-ct","status":"APPROVED","releasable":false,"change_ticket_required":true,"change_ticket":{"external_key":"CHG-7","decision":"REJECTED"}}'
resp 4 200 '{"request_id":"req-ct","status":"APPROVED","releasable":true}'
resp 5 200 '{"id":"req-ct","status":"EXECUTED"}'
run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "change_ticket=none linked yet"
assert_log_contains "change_ticket=CHG-7 REJECTED"

scenario "gitlab-gate-404-fails-closed"
resp 1 202 '{"id":"req-2","status":"PENDING_AI"}'
resp 2 404 '{"title":"Not Found"}'
run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"
assert_log_contains "fail closed"

scenario "gitlab-gate-429-at-submit-poll-and-confirm"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 202 '{"id":"req-3","status":"PENDING_AI"}'
resp 3 429 '{"title":"Too Many Requests"}'
hdr 3 'Retry-After: 1'
resp 4 200 '{"request_id":"req-3","status":"APPROVED","releasable":true}'
resp 5 429 '{"title":"Too Many Requests"}'
hdr 5 'Retry-After: 1'
resp 6 200 '{"request_id":"req-3","status":"APPROVED","releasable":true}'
resp 7 200 '{"id":"req-3","status":"EXECUTED"}'
run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 2 "$(confirm_calls)"
assert_log_contains "rate limited (HTTP 429), retrying submission in 1s"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "confirm rate limited (HTTP 429), retrying in 1s"
assert_log_contains "gate open"

scenario "gitlab-gate-rejected-fails"
resp 1 202 '{"id":"req-4","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-4","status":"REJECTED","releasable":false}'
run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "ended: REJECTED"

scenario "gitlab-gate-sends-linked-ids-and-execute-flag"
resp 1 202 '{"id":"req-l1","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l1","status":"APPROVED","releasable":false,"linked_queries_ready":false,"linked_queries":[{"query_request_id":"id-a","status":"APPROVED"},{"query_request_id":"id-b","status":"PENDING_REVIEW"}]}'
resp 3 200 '{"request_id":"req-l1","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 4 409 '{"title":"Conflict","error":"DEPLOYMENT_CONFIRMATION_IN_PROGRESS"}'
resp 5 200 '{"request_id":"req-l1","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 6 200 '{"id":"req-l1","status":"EXECUTED"}'
AF_QUERY_REQUEST_IDS=" id-a, id-b ,," AF_EXECUTE_LINKED_QUERIES="true" run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_body_field 1 '.query_request_ids | join(",")' "id-a,id-b"
assert_log_contains "linked_queries_pending=id-b=PENDING_REVIEW"
assert_log_contains "another confirmation is running the linked queries"
assert_eq "confirm-execution calls" 2 "$(confirm_calls)"
assert_body_field 4 '.execute_linked_queries' "true"
assert_body_field 6 '.execute_linked_queries' "true"

scenario "gitlab-gate-without-linked-ids-confirms-bodiless"
resp 1 202 '{"id":"req-l2","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l2","status":"APPROVED","releasable":true}'
resp 3 200 '{"id":"req-l2","status":"EXECUTED"}'
run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_body_field 1 '.query_request_ids // "absent"' "absent"
assert_eq "confirm body" absent "$([ -f "$MOCK_DIR/bodies/3" ] && echo present || echo absent)"

scenario "gitlab-gate-executed-without-running-links-fails-closed"
resp 1 200 '{"id":"req-l6","status":"EXECUTED"}'
resp 2 200 '{"request_id":"req-l6","status":"EXECUTED","releasable":false,"linked_queries":[{"query_request_id":"id-a","status":"APPROVED"}]}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="true" run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "linked queries did not run (id-a=APPROVED)"

scenario "gitlab-gate-linked-query-failed-fails"
resp 1 202 '{"id":"req-l3","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l3","status":"APPROVED","releasable":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_LINKED_QUERY_FAILED","detail":"Linked query request id-a (position 0) did not execute: FAILED"}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="true" run "$scripts/gitlab-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_log_contains "deployment request req-l3 is now FAILED: Linked query request id-a (position 0) did not execute: FAILED"

export AF_REQUEST_ID="req-1"

scenario "gitlab-outcome-429-then-200"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
AF_OUTCOME="SUCCEEDED" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "Outcome SUCCEEDED reported for req-1"
assert_body_field 2 '.outcome' "SUCCEEDED"

scenario "gitlab-outcome-never-executed-is-benign"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_REQUEST_INVALID_STATE"}'
AF_OUTCOME="FAILED" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "never executed"

scenario "gitlab-outcome-without-request-id-skips"
AF_REQUEST_ID="" AF_OUTCOME="SUCCEEDED" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"

scenario "gitlab-outcome-default-does-not-wait-for-verification"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
AF_OUTCOME="SUCCEEDED" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 1 "$(calls '.')"

scenario "gitlab-outcome-waits-for-verification-passed"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 503 'unavailable'
resp 3 429 '{"title":"Too Many Requests"}'
hdr 3 'Retry-After: 1'
resp 4 200 '{"request_id":"req-1","status":"EXECUTED","verification_status":"RUNNING"}'
resp 5 200 '{"request_id":"req-1","status":"EXECUTED","verification_status":"PASSED"}'
AF_OUTCOME="SUCCEEDED" AF_WAIT_FOR_VERIFICATION="true" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "gate calls" 4 "$(calls 'GET .*/deployment-gate\?request_id=req-1$')"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "Post-deployment verification PASSED for req-1"

scenario "gitlab-outcome-verification-failed-fails"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 200 '{"request_id":"req-1","status":"FAILED","verification_status":"FAILED","verification_detail":"health check breached"}'
AF_OUTCOME="SUCCEEDED" AF_WAIT_FOR_VERIFICATION="true" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "Post-deployment verification FAILED for req-1: health check breached"

scenario "gitlab-outcome-verification-timeout-fails"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp default 200 '{"request_id":"req-1","status":"EXECUTED","verification_status":"RUNNING"}'
AF_OUTCOME="SUCCEEDED" AF_WAIT_FOR_VERIFICATION="true" AF_VERIFICATION_TIMEOUT="2s" AF_POLL_INTERVAL="1s" \
  run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "Timed out after 2s waiting for post-deployment verification"

scenario "gitlab-outcome-failed-never-waits"
resp 1 200 '{"id":"req-1","status":"FAILED","outcome":"FAILED"}'
AF_OUTCOME="FAILED" AF_WAIT_FOR_VERIFICATION="true" run "$scripts/gitlab-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 1 "$(calls '.')"

# ---------------------------------------------------------------- GitLab: verification sample (#1331)

sample_calls() { calls 'POST .*/deployment-requests/req-1/verification-samples$'; }
export AF_STEP_KEY="canary-2"

scenario "gitlab-sample-429-then-201"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 201 '{"sample":{"id":"s-1"},"verification_status":"RUNNING"}'
AF_PASSED="true" AF_OBSERVED_VALUE="step 2 of 4 healthy" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "sample calls" 2 "$(sample_calls)"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "Verification sample canary-2 (passed: true) recorded for req-1 (verification: RUNNING)"
assert_body_field 2 '.step_key' "canary-2"
assert_body_field 2 '.passed' "true"
assert_body_field 2 '.observed_value' "step 2 of 4 healthy"
assert_body_field 2 'has("check_name") or has("detail")' "false"

scenario "gitlab-sample-replay-and-breach"
resp 1 200 '{"sample":{"id":"s-1"},"verification_status":"FAILED"}'
AF_PASSED="false" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "was already recorded"
assert_log_contains "is FAILED — nothing was rolled back"
assert_body_field 1 '.passed' "false"

scenario "gitlab-sample-window-not-open-fails"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_NOT_RUNNING","verificationStatus":"PASSED"}'
AF_PASSED="true" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "no verification window is open for req-1 (verification: PASSED)"

scenario "gitlab-sample-no-verification-configured-is-benign"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_NOT_RUNNING","verificationStatus":"SKIPPED"}'
AF_PASSED="true" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "sample not recorded"

scenario "gitlab-sample-conflict-and-404-fail"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT"}'
AF_PASSED="true" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "verification sample push failed HTTP 409"

scenario "gitlab-sample-without-request-id-skips"
AF_REQUEST_ID="" AF_PASSED="true" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"

scenario "gitlab-sample-invalid-passed-fails"
AF_PASSED="maybe" run "$scripts/gitlab-deployment-verification-sample.sh"
assert_eq "exit code" 1 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"
assert_log_contains "invalid AF_PASSED"

# ---------------------------------------------------------------- Azure: deployment gate / outcome

scenario "azure-gate-releasable-confirms-and-sets-variable"
resp 1 202 '{"id":"req-5","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-5","status":"APPROVED","releasable":false,"frozen":true}'
resp 3 200 '{"request_id":"req-5","status":"APPROVED","releasable":true}'
resp 4 200 '{"id":"req-5","status":"EXECUTED"}'
AF_BREAK_GLASS="False" run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_log_contains "##vso[task.setvariable variable=accessflowRequestId]req-5"
assert_body_field 1 '.external_run_id' "$AF_RUN_ID"
assert_body_field 1 '.run_url' "$AF_RUN_URL"
assert_body_field 1 '.break_glass // "absent"' "absent"

scenario "azure-gate-429-at-submit-poll-and-confirm"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 202 '{"id":"req-6","status":"PENDING_AI"}'
resp 3 429 '{"title":"Too Many Requests"}'
hdr 3 'Retry-After: 1'
resp 4 200 '{"request_id":"req-6","status":"APPROVED","releasable":true}'
resp 5 429 '{"title":"Too Many Requests"}'
hdr 5 'Retry-After: 1'
resp 6 200 '{"request_id":"req-6","status":"APPROVED","releasable":true}'
resp 7 200 '{"id":"req-6","status":"EXECUTED"}'
run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 2 "$(confirm_calls)"
assert_log_contains "rate limited (HTTP 429), retrying submission in 1s"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "confirm rate limited (HTTP 429), retrying in 1s"

scenario "azure-gate-logs-the-change-ticket-wait"
resp 1 202 '{"id":"req-ct","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-ct","status":"APPROVED","releasable":false,"change_ticket_required":true,"change_ticket":{"external_key":"CHG-8"}}'
resp 3 200 '{"request_id":"req-ct","status":"APPROVED","releasable":true}'
resp 4 200 '{"id":"req-ct","status":"EXECUTED"}'
run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "change_ticket=CHG-8"

scenario "azure-gate-404-fails-closed"
resp 1 202 '{"id":"req-7","status":"PENDING_AI"}'
resp 2 404 '{"title":"Not Found"}'
run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "##vso[task.logissue type=error]"
assert_log_contains "fail closed"

scenario "azure-gate-sends-linked-ids-and-execute-flag-true"
resp 1 202 '{"id":"req-l4","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l4","status":"APPROVED","releasable":false,"linked_queries_ready":false,"linked_queries":[{"query_request_id":"id-a"}]}'
resp 3 200 '{"request_id":"req-l4","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 4 200 '{"id":"req-l4","status":"EXECUTED"}'
# Azure renders a boolean parameter as True.
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="True" run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 0 "$run_rc"
assert_body_field 1 '.query_request_ids | join(",")' "id-a"
assert_log_contains "linked_queries_pending=id-a=deleted"
assert_body_field 4 '.execute_linked_queries' "true"

scenario "azure-gate-execute-false-confirms-bodiless"
resp 1 202 '{"id":"req-l9","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l9","status":"APPROVED","releasable":true}'
resp 3 200 '{"id":"req-l9","status":"EXECUTED","linked_queries":[{"query_request_id":"id-a","status":"APPROVED"}]}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="False" run "$scripts/azure-deployment-gate.sh"
# Without the flag a still-APPROVED link is the pipeline's to run — the confirm succeeds.
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm body" absent "$([ -f "$MOCK_DIR/bodies/3" ] && echo present || echo absent)"

scenario "azure-gate-confirmation-in-progress-then-executed-without-links-fails"
resp 1 202 '{"id":"req-l10","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l10","status":"APPROVED","releasable":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_CONFIRMATION_IN_PROGRESS"}'
resp 4 200 '{"request_id":"req-l10","status":"EXECUTED","linked_queries":[{"query_request_id":"id-a"}]}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="True" run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "another confirmation is running the linked queries"
assert_log_contains "linked queries did not run (id-a=deleted)"

scenario "azure-gate-linked-query-failed-fails"
resp 1 202 '{"id":"req-l5","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l5","status":"APPROVED","releasable":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_LINKED_QUERY_FAILED","detail":"Linked query request id-a (position 0) did not execute: FAILED"}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="True" run "$scripts/azure-deployment-gate.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "##vso[task.logissue type=error]a linked query did not execute — deployment request req-l5 is now FAILED"

scenario "azure-outcome-429-then-200-maps-job-status"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 200 '{"id":"req-1","status":"EXECUTED","outcome":"FAILED"}'
AGENT_JOBSTATUS="Failed" run "$scripts/azure-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "Outcome FAILED reported for req-1"
assert_body_field 2 '.outcome' "FAILED"

scenario "azure-outcome-unexpanded-macro-skips"
# Azure leaves the macro literal when the gate step never set the variable.
# shellcheck disable=SC2016
AF_REQUEST_ID='$(accessflowRequestId)' AGENT_JOBSTATUS="Succeeded" run "$scripts/azure-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"
assert_log_contains "never created a request"

scenario "azure-outcome-default-does-not-wait-for-verification"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
AF_WAIT_FOR_VERIFICATION="False" AGENT_JOBSTATUS="Succeeded" run "$scripts/azure-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 1 "$(calls '.')"

scenario "azure-outcome-waits-for-verification-skipped"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 200 '{"request_id":"req-1","status":"EXECUTED","verification_status":"SKIPPED","verification_detail":"no verification configured"}'
AF_WAIT_FOR_VERIFICATION="True" AGENT_JOBSTATUS="Succeeded" run "$scripts/azure-deployment-outcome.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "Post-deployment verification SKIPPED for req-1 (no verification configured)"

scenario "azure-outcome-verification-failed-fails"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 200 '{"request_id":"req-1","status":"EXECUTED","verification_status":"RUNNING"}'
resp 3 200 '{"request_id":"req-1","status":"FAILED","verification_status":"FAILED","verification_detail":"p99 latency breached"}'
AF_WAIT_FOR_VERIFICATION="True" AGENT_JOBSTATUS="Succeeded" run "$scripts/azure-deployment-outcome.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "##vso[task.logissue type=error]post-deployment verification FAILED for req-1: p99 latency breached"

scenario "azure-outcome-verification-gate-404-fails-closed"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 404 '{"title":"Not Found"}'
AF_WAIT_FOR_VERIFICATION="True" AGENT_JOBSTATUS="Succeeded" run "$scripts/azure-deployment-outcome.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "fail closed"


# ---------------------------------------------------------------- Azure: verification sample (#1331)

scenario "azure-sample-429-then-201-sets-the-variable"
resp 1 429 '{"title":"Too Many Requests"}'
hdr 1 'Retry-After: 1'
resp 2 201 '{"sample":{"id":"s-1"},"verification_status":"RUNNING"}'
# Azure renders a boolean parameter as True / False.
AF_PASSED="True" AF_CHECK_NAME="canary" run "$scripts/azure-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "sample calls" 2 "$(sample_calls)"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "##vso[task.setvariable variable=accessflowVerificationStatus]RUNNING"
assert_body_field 2 '.passed' "true"
assert_body_field 2 '.check_name' "canary"

scenario "azure-sample-breach-warns-but-succeeds"
resp 1 201 '{"sample":{"id":"s-1"},"verification_status":"FAILED"}'
AF_PASSED="False" run "$scripts/azure-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "##vso[task.logissue type=warning]post-deployment verification of req-1 is FAILED"
assert_body_field 1 '.passed' "false"

scenario "azure-sample-window-not-open-fails"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_NOT_RUNNING","verificationStatus":"PENDING"}'
AF_PASSED="True" run "$scripts/azure-deployment-verification-sample.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "##vso[task.logissue type=error]no verification window is open for req-1 (verification: PENDING)"

scenario "azure-sample-no-verification-configured-is-benign"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_NOT_RUNNING","verificationStatus":"SKIPPED"}'
AF_PASSED="True" run "$scripts/azure-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "##vso[task.setvariable variable=accessflowVerificationStatus]SKIPPED"

scenario "azure-sample-404-fails-closed"
resp 1 404 '{"title":"Not Found"}'
AF_PASSED="True" run "$scripts/azure-deployment-verification-sample.sh"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "##vso[task.logissue type=error]verification sample push failed HTTP 404"

scenario "azure-sample-unexpanded-macro-skips"
# shellcheck disable=SC2016
AF_REQUEST_ID='$(accessflowRequestId)' AF_PASSED="True" run "$scripts/azure-deployment-verification-sample.sh"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"

report "CI template script"
