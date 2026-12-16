#!/usr/bin/env bash
# Offline tests for the deployment-gate / deployment-outcome / deployment-verification-sample
# action scripts. Stubs curl with
# fake-curl.sh (canned responses per call, call log) and asserts exit codes, GITHUB_OUTPUT
# contents, and call sequences — no network, no backend. Run locally with:
#   bash .github/actions/tests/deployment-gate-test.sh
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source-path=SCRIPTDIR
# shellcheck source=harness.sh
. "$here/harness.sh"
gate_script="$here/../deployment-gate/deployment-gate.sh"
outcome_script="$here/../deployment-outcome/deployment-outcome.sh"
sample_script="$here/../deployment-verification-sample/deployment-verification-sample.sh"

export AF_ENDPOINT="http://accessflow.test"
export AF_API_KEY="af_test_key"
export AF_PIPELINE_ID="11111111-1111-1111-1111-111111111111"
export AF_VERSION="2.4.1"
export AF_ENVIRONMENT="production"
export AF_RUN_ID="4242"
export AF_RUN_URL="http://ci.test/runs/4242"
export AF_WAIT_TIMEOUT="30s"
export AF_POLL_INTERVAL="0s"

confirm_calls() { calls 'POST .*confirm-execution'; }
submit_calls() { calls 'POST .*/deployment-requests$'; }

scenario "releasable-on-third-poll-confirms-once"
resp 1 202 '{"id":"req-1","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-1","status":"PENDING_REVIEW","releasable":false,"approvals":{"required":1,"granted":0}}'
resp 3 200 '{"request_id":"req-1","status":"APPROVED","releasable":false,"frozen":true,"freeze_reason":"weekend freeze","approvals":{"required":1,"granted":1}}'
resp 4 200 '{"request_id":"req-1","status":"APPROVED","releasable":true,"ai_risk_level":"LOW","approvals":{"required":1,"granted":1}}'
resp 5 200 '{"id":"req-1","status":"EXECUTED"}'
printf '{"changelog": "fix things"}' >"$MOCK_DIR/metadata.json"
AF_COMMIT_SHA="abc1234" AF_JUSTIFICATION="ship it" AF_METADATA_FILE="$MOCK_DIR/metadata.json" \
  run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_output "request-id=req-1"
assert_output "status=EXECUTED"
assert_output "ai-risk-level=LOW"
assert_log_contains "weekend freeze"
# The submit body must use the snake_case wire names the backend binds (SNAKE_CASE Jackson).
assert_body_field 1 '.pipeline_id' "$AF_PIPELINE_ID"
assert_body_field 1 '.environment' "$AF_ENVIRONMENT"
assert_body_field 1 '.version' "$AF_VERSION"
assert_body_field 1 '.external_run_id' "$AF_RUN_ID"
assert_body_field 1 '.run_url' "$AF_RUN_URL"
assert_body_field 1 '.commit_sha' "abc1234"
assert_body_field 1 '.justification' "ship it"
assert_body_field 1 '.metadata.changelog' "fix things"
assert_body_field 1 '.break_glass // "absent"' "absent"

scenario "change-ticket-wait-is-logged"
resp 1 202 '{"id":"req-ct","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-ct","status":"APPROVED","releasable":false,"change_ticket_required":true}'
resp 3 200 '{"request_id":"req-ct","status":"APPROVED","releasable":false,"change_ticket_required":true,"change_ticket":{"system":"SERVICENOW","external_key":"CHG0012345","status":"Assess"}}'
resp 4 200 '{"request_id":"req-ct","status":"APPROVED","releasable":false,"change_ticket_required":true,"change_ticket":{"external_key":"CHG0012346","status":"Closed","decision":"REJECTED"}}'
resp 5 200 '{"request_id":"req-ct","status":"APPROVED","releasable":true,"change_ticket_required":true,"change_ticket":{"external_key":"CHG0012345","status":"Implement","decision":"APPROVED"}}'
resp 6 200 '{"id":"req-ct","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_log_contains "change_ticket=none linked yet"
assert_log_contains "change_ticket=CHG0012345 (Assess)"
assert_log_contains "change_ticket=CHG0012346 (Closed, REJECTED)"

scenario "rejected-fails-without-confirming"
resp 1 202 '{"id":"req-2","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-2","status":"PENDING_REVIEW","releasable":false}'
resp 3 200 '{"request_id":"req-2","status":"REJECTED","releasable":false}'
run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"
assert_output "status=REJECTED"
assert_log_contains "terminal status REJECTED"

scenario "timeout-fails"
resp 1 202 '{"id":"req-3","status":"PENDING_AI"}'
resp default 200 '{"request_id":"req-3","status":"PENDING_REVIEW","releasable":false}'
AF_WAIT_TIMEOUT="2s" AF_POLL_INTERVAL="1s" run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"
assert_log_contains "Timed out after 2s"

scenario "gate-404-fails-closed"
resp 1 202 '{"id":"req-4","status":"PENDING_AI"}'
resp 2 404 '{"title":"Not Found","detail":"deployment request not found"}'
run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"
assert_log_contains "fail closed"
# The ProblemDetail is echoed under the error line so the failure is debuggable from the log.
assert_log_contains "Not Found: deployment request not found"

scenario "5xx-blip-is-retried"
resp 1 202 '{"id":"req-5","status":"PENDING_AI"}'
resp 2 502 '<html>bad gateway</html>'
resp 3 "EXIT 7"
resp 4 200 '{"request_id":"req-5","status":"APPROVED","releasable":true,"ai_risk_level":"MEDIUM"}'
resp 5 200 '{"id":"req-5","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_output "status=EXECUTED"
assert_output "ai-risk-level=MEDIUM"

scenario "not-releasable-confirm-race-repolls"
resp 1 202 '{"id":"req-6","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-6","status":"APPROVED","releasable":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_NOT_RELEASABLE","currentStatus":"APPROVED"}'
resp 4 200 '{"request_id":"req-6","status":"APPROVED","releasable":false,"frozen":true,"freeze_reason":"incident freeze"}'
resp 5 200 '{"request_id":"req-6","status":"APPROVED","releasable":true}'
resp 6 200 '{"id":"req-6","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 2 "$(confirm_calls)"
assert_output "status=EXECUTED"

scenario "concurrent-confirm-counts-as-success"
resp 1 202 '{"id":"req-7","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-7","status":"APPROVED","releasable":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_REQUEST_INVALID_STATE","currentStatus":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_output "status=EXECUTED"

scenario "idempotent-replay-reports-executed"
resp 1 200 '{"id":"req-8","status":"EXECUTED"}'
resp 2 200 '{"request_id":"req-8","status":"EXECUTED","releasable":false}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"
assert_log_contains "Re-attached to existing deployment request req-8"
assert_output "status=EXECUTED"

# --- 429 handling (#873): every call site retries a rate limit and honours Retry-After. With
# AF_POLL_INTERVAL=0s, a "retrying in 1s" line proves the header beat the fixed interval.

scenario "submit-429-honours-retry-after"
resp 1 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED","retryAfterSeconds":1}'
hdr 1 'Retry-After: 1' 'Content-Type: application/problem+json'
resp 2 202 '{"id":"req-9","status":"PENDING_AI"}'
resp 3 200 '{"request_id":"req-9","status":"APPROVED","releasable":true,"ai_risk_level":"LOW"}'
resp 4 200 '{"id":"req-9","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "submission calls" 2 "$(submit_calls)"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_log_contains "rate limited (HTTP 429), retrying submission in 1s"
assert_output "request-id=req-9"
assert_output "status=EXECUTED"

scenario "gate-poll-429-honours-retry-after"
resp 1 202 '{"id":"req-10","status":"PENDING_AI"}'
resp 2 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
hdr 2 'retry-after: 1'
resp 3 200 '{"request_id":"req-10","status":"APPROVED","releasable":true}'
resp 4 200 '{"id":"req-10","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_output "status=EXECUTED"

scenario "confirm-429-repolls-and-confirms-again"
resp 1 202 '{"id":"req-11","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-11","status":"APPROVED","releasable":true}'
resp 3 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
hdr 3 'Retry-After: 1'
resp 4 200 '{"request_id":"req-11","status":"APPROVED","releasable":true}'
resp 5 200 '{"id":"req-11","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 2 "$(confirm_calls)"
assert_log_contains "confirm-execution rate limited (HTTP 429), retrying in 1s"
assert_output "status=EXECUTED"

scenario "gate-429-without-retry-after-uses-the-poll-interval"
resp 1 202 '{"id":"req-12","status":"PENDING_AI"}'
resp 2 429 '{"title":"Too Many Requests"}'
resp 3 200 '{"request_id":"req-12","status":"APPROVED","releasable":true}'
resp 4 200 '{"id":"req-12","status":"EXECUTED"}'
run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "rate limited (HTTP 429), retrying in 0s"
assert_output "status=EXECUTED"

scenario "retry-after-is-capped-by-the-deadline"
resp 1 202 '{"id":"req-13","status":"PENDING_AI"}'
resp 2 429 '{"title":"Too Many Requests"}'
hdr 2 'Retry-After: 600'
resp default 200 '{"request_id":"req-13","status":"PENDING_REVIEW","releasable":false}'
AF_WAIT_TIMEOUT="2s" run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
# SECONDS is whole-second granular, so the capped delay is 1s or 2s — never the header's 600s.
assert_log_contains "rate limited (HTTP 429), retrying in "
assert_log_not_contains "retrying in 600s"
assert_log_contains "Timed out after 2s"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"

scenario "submit-429-past-the-deadline-fails"
resp default 429 '{"title":"Too Many Requests","detail":"limit is 1 per minute"}'
hdr 1 'Retry-After: 1'
AF_WAIT_TIMEOUT="1s" run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "Deployment request submission failed (HTTP 429)"
assert_log_contains "limit is 1 per minute"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"

# --- linked query requests (#1034): ids on submit, execute_linked_queries on confirm.
body_file() { [ -f "$MOCK_DIR/bodies/$1" ] && echo present || echo absent; }

scenario "linked-ids-are-sent"
resp 1 202 '{"id":"req-l1","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l1","status":"APPROVED","releasable":false,"linked_queries_ready":false,"linked_queries":[{"query_request_id":"id-a","sequence_order":0,"status":"APPROVED"},{"query_request_id":"id-b","sequence_order":1,"status":"PENDING_REVIEW"},{"query_request_id":"id-c","sequence_order":2}]}'
resp 3 200 '{"request_id":"req-l1","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 4 200 '{"id":"req-l1","status":"EXECUTED"}'
AF_QUERY_REQUEST_IDS=" id-a , id-b,,
 id-c" run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_body_field 1 '.query_request_ids | length' 3
assert_body_field 1 '.query_request_ids[0]' "id-a"
assert_body_field 1 '.query_request_ids[1]' "id-b"
assert_body_field 1 '.query_request_ids[2]' "id-c"
assert_log_contains "linked_queries_ready=false (waiting on id-b=PENDING_REVIEW, id-c=deleted)"
assert_output "linked-queries-ready=true"
# Without execute-linked-queries the confirm stays bodiless.
assert_eq "confirm body" absent "$(body_file 4)"

scenario "no-linked-ids-omits-field"
resp 1 202 '{"id":"req-l2","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l2","status":"APPROVED","releasable":true,"linked_queries_ready":true,"linked_queries":[]}'
resp 3 200 '{"id":"req-l2","status":"EXECUTED"}'
AF_QUERY_REQUEST_IDS=" , " run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_body_field 1 '.query_request_ids // "absent"' "absent"
assert_eq "confirm body" absent "$(body_file 3)"

scenario "execute-linked-sent-on-confirm"
resp 1 202 '{"id":"req-l3","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l3","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 3 200 '{"id":"req-l3","status":"EXECUTED"}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="true" run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_body_field 3 '.execute_linked_queries' "true"
assert_output "status=EXECUTED"

scenario "linked-query-failed-409-fails-job"
resp 1 202 '{"id":"req-l4","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l4","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_LINKED_QUERY_FAILED","detail":"Linked query request id-b (position 1) did not execute: FAILED","queryRequestId":"id-b","sequenceOrder":1,"queryStatus":"FAILED"}'
AF_QUERY_REQUEST_IDS="id-a,id-b" AF_EXECUTE_LINKED_QUERIES="true" run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 1 "$(confirm_calls)"
assert_eq "outcome calls" 0 "$(calls 'POST .*/outcome$')"
assert_log_contains "deployment request req-l4 is now FAILED"
assert_log_contains "Conflict: Linked query request id-b (position 1) did not execute: FAILED"
assert_output "status=FAILED"

scenario "execute-linked-executed-without-running-links-fails-closed"
# Someone confirmed without the flag: the request is EXECUTED but a migration never ran.
resp 1 200 '{"id":"req-l6","status":"EXECUTED"}'
resp 2 200 '{"request_id":"req-l6","status":"EXECUTED","releasable":false,"linked_queries_ready":true,"linked_queries":[{"query_request_id":"id-a","status":"EXECUTED"},{"query_request_id":"id-b","status":"APPROVED"}]}'
AF_QUERY_REQUEST_IDS="id-a,id-b" AF_EXECUTE_LINKED_QUERIES="true" run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "confirm-execution calls" 0 "$(confirm_calls)"
assert_log_contains "linked queries did not run (id-b=APPROVED)"

scenario "execute-linked-idempotent-200-without-running-links-fails-closed"
resp 1 202 '{"id":"req-l7","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l7","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 3 200 '{"id":"req-l7","status":"EXECUTED","linked_queries":[{"query_request_id":"id-a","status":"APPROVED"}]}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="true" run "$gate_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "linked queries did not run (id-a=APPROVED)"

scenario "execute-linked-concurrent-confirm-rechecks-links"
resp 1 202 '{"id":"req-l8","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l8","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_REQUEST_INVALID_STATE","currentStatus":"EXECUTED"}'
resp 4 200 '{"request_id":"req-l8","status":"EXECUTED","releasable":false,"linked_queries_ready":true,"linked_queries":[{"query_request_id":"id-a","status":"EXECUTED"}]}'
AF_QUERY_REQUEST_IDS="id-a" AF_EXECUTE_LINKED_QUERIES="true" run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "confirmed concurrently, re-polling to check the linked queries"
assert_output "status=EXECUTED"

scenario "confirmation-in-progress-409-repolls"
resp 1 202 '{"id":"req-l5","status":"PENDING_AI"}'
resp 2 200 '{"request_id":"req-l5","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 3 409 '{"title":"Conflict","error":"DEPLOYMENT_CONFIRMATION_IN_PROGRESS"}'
resp 4 200 '{"request_id":"req-l5","status":"APPROVED","releasable":true,"linked_queries_ready":true}'
resp 5 200 '{"id":"req-l5","status":"EXECUTED"}'
AF_EXECUTE_LINKED_QUERIES="true" run "$gate_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "confirm-execution calls" 2 "$(confirm_calls)"
assert_log_contains "another confirmation is running the linked queries"
assert_output "status=EXECUTED"

export AF_REQUEST_ID="req-1"

scenario "outcome-success-maps-job-status"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_output "status=EXECUTED"
assert_log_contains "Outcome SUCCEEDED reported"

scenario "outcome-never-executed-is-benign"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_REQUEST_INVALID_STATE","currentStatus":"REJECTED"}'
AF_JOB_STATUS="failure" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "never executed"

scenario "outcome-429-then-200-honours-retry-after"
resp 1 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
hdr 1 'Retry-After: 1'
resp 2 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_log_contains "Outcome SUCCEEDED reported"
assert_output "status=EXECUTED"

scenario "outcome-429-past-retry-timeout-fails"
resp default 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
AF_RETRY_TIMEOUT="1s" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "returned HTTP 429"
assert_log_contains "Too Many Requests"

scenario "outcome-conflict-fails"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_OUTCOME_CONFLICT"}'
AF_OUTCOME="ROLLED_BACK" run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "HTTP 409"

scenario "outcome-without-request-id-skips"
AF_REQUEST_ID="" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "never created a request"

scenario "outcome-cancelled-job-skips"
AF_JOB_STATUS="cancelled" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 0 "$(grep -c '' "$MOCK_DIR/calls.log" 2>/dev/null || echo 0)"

# --- wait-for-verification (#1028): opt-in, fail-closed poll of the gate after a SUCCEEDED report.
gate_calls() { calls 'GET .*/deployment-gate\?request_id=req-1$'; }

scenario "verification-default-off-makes-no-gate-call"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 1 "$(grep -c '' "$MOCK_DIR/calls.log")"
assert_eq "verification-status lines" 0 "$(grep -c '^verification-status=' "$GITHUB_OUTPUT" || true)"

scenario "verification-passed-succeeds"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"RUNNING"}'
resp 3 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"PASSED"}'
AF_WAIT_FOR_VERIFICATION="true" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "gate calls" 2 "$(gate_calls)"
assert_output "status=EXECUTED"
assert_output "verification-status=PASSED"
assert_log_contains "verification_status=RUNNING"

scenario "verification-skipped-succeeds"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"SKIPPED","verification_detail":"no verification configured"}'
AF_WAIT_FOR_VERIFICATION="true" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_output "verification-status=SKIPPED"
assert_log_contains "no verification configured"

scenario "verification-failed-fails"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"RUNNING"}'
resp 3 200 '{"request_id":"req-1","status":"FAILED","releasable":false,"verification_status":"FAILED","verification_detail":"check error-rate breached 3/3"}'
AF_WAIT_FOR_VERIFICATION="true" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_output "verification-status=FAILED"
assert_log_contains "::error::Post-deployment verification FAILED for deployment request req-1: check error-rate breached 3/3"

scenario "verification-timeout-fails"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp default 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"RUNNING"}'
AF_WAIT_FOR_VERIFICATION="true" AF_VERIFICATION_TIMEOUT="2s" AF_POLL_INTERVAL="1s" AF_JOB_STATUS="success" \
  run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_output "verification-status=RUNNING"
assert_log_contains "Timed out after 2s waiting for post-deployment verification"

scenario "verification-pending-timeout-explains"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp default 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"PENDING"}'
AF_WAIT_FOR_VERIFICATION="true" AF_VERIFICATION_TIMEOUT="1s" AF_POLL_INTERVAL="1s" AF_JOB_STATUS="success" \
  run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "never started"

scenario "verification-5xx-blip-retried"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 502 '<html>bad gateway</html>'
resp 3 "EXIT 7"
resp 4 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"PASSED"}'
AF_WAIT_FOR_VERIFICATION="true" AF_POLL_INTERVAL="0s" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "gate calls" 3 "$(gate_calls)"
assert_output "verification-status=PASSED"

scenario "verification-429-honours-retry-after"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 429 '{"title":"Too Many Requests"}'
hdr 2 'Retry-After: 1'
resp 3 200 '{"request_id":"req-1","status":"EXECUTED","releasable":false,"verification_status":"PASSED"}'
AF_WAIT_FOR_VERIFICATION="true" AF_POLL_INTERVAL="0s" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"
assert_output "verification-status=PASSED"

scenario "verification-gate-404-fails-closed"
resp 1 200 '{"id":"req-1","status":"EXECUTED","outcome":"SUCCEEDED"}'
resp 2 404 '{"title":"Not Found","detail":"deployment request not found"}'
AF_WAIT_FOR_VERIFICATION="true" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "fail closed"
assert_log_contains "Not Found: deployment request not found"

scenario "verification-not-waited-when-outcome-failed"
resp 1 200 '{"id":"req-1","status":"FAILED","outcome":"FAILED"}'
AF_WAIT_FOR_VERIFICATION="true" AF_JOB_STATUS="failure" run "$outcome_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "gate calls" 0 "$(gate_calls)"
assert_log_contains "no post-deployment verification to wait for"

scenario "verification-invalid-timeout-fails"
AF_WAIT_FOR_VERIFICATION="true" AF_VERIFICATION_TIMEOUT="soon" AF_JOB_STATUS="success" run "$outcome_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "Invalid verification-timeout"

# --- pipeline-pushed verification samples (#1331): idempotent on step-key, fail-closed.
sample_calls() { calls 'POST .*/deployment-requests/req-1/verification-samples$'; }
sample_json() { printf '{"sample":{"id":"s-1","step_key":"canary-2","source":"PIPELINE"},"verification_status":"%s"}' "$1"; }
export AF_STEP_KEY="canary-2"

scenario "sample-created-201"
resp 1 201 "$(sample_json RUNNING)"
AF_PASSED="true" AF_CHECK_NAME="canary" AF_OBSERVED_VALUE="step 2 of 4 healthy" AF_DETAIL="error rate 0.1%" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "sample calls" 1 "$(sample_calls)"
assert_body_field 1 '.step_key' "canary-2"
assert_body_field 1 '.passed' "true"
assert_body_field 1 '.check_name' "canary"
assert_body_field 1 '.observed_value' "step 2 of 4 healthy"
assert_body_field 1 '.detail' "error rate 0.1%"
assert_output "verification-status=RUNNING"
assert_log_contains "Verification sample canary-2 (passed: true) recorded"

scenario "sample-optional-fields-are-omitted"
resp 1 201 "$(sample_json RUNNING)"
AF_PASSED="False" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_body_field 1 '.passed' "false"
assert_body_field 1 'has("check_name") or has("observed_value") or has("detail")' "false"

scenario "sample-replay-200-is-a-no-op"
resp 1 200 "$(sample_json RUNNING)"
AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_log_contains "was already recorded"

scenario "sample-breach-warns-but-succeeds"
resp 1 201 "$(sample_json FAILED)"
AF_PASSED="false" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_output "verification-status=FAILED"
assert_log_contains "is FAILED — nothing was rolled back"

scenario "sample-429-then-201-honours-retry-after"
resp 1 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
hdr 1 'Retry-After: 1'
resp 2 201 "$(sample_json RUNNING)"
AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "sample calls" 2 "$(sample_calls)"
assert_log_contains "rate limited (HTTP 429), retrying in 1s"

scenario "sample-429-past-retry-timeout-fails"
resp default 429 '{"title":"Too Many Requests","error":"SERVICE_ACCOUNT_RATE_LIMIT_EXCEEDED"}'
AF_RETRY_TIMEOUT="1s" AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "returned HTTP 429"

scenario "sample-conflict-409-fails"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT","stepKey":"canary-2"}'
AF_PASSED="false" run "$sample_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "HTTP 409"

scenario "sample-window-not-open-409-fails"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_NOT_RUNNING","verificationStatus":"PENDING"}'
AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "No verification window is open"
assert_log_contains "verification: PENDING"

scenario "sample-no-verification-configured-is-benign"
resp 1 409 '{"title":"Conflict","error":"DEPLOYMENT_VERIFICATION_NOT_RUNNING","verificationStatus":"SKIPPED"}'
AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_output "verification-status=SKIPPED"
assert_log_contains "sample not recorded"

scenario "sample-404-fails-closed"
resp 1 404 '{"title":"Not Found","detail":"deployment request not found"}'
AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 1 "$run_rc"
assert_log_contains "Not Found: deployment request not found"

scenario "sample-without-request-id-skips"
AF_REQUEST_ID="" AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 0 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"
assert_log_contains "never created a request"

scenario "sample-invalid-passed-fails-before-any-call"
AF_PASSED="maybe" run "$sample_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"
assert_log_contains "Invalid passed"

scenario "sample-missing-step-key-fails-before-any-call"
AF_STEP_KEY="" AF_PASSED="true" run "$sample_script"
assert_eq "exit code" 1 "$run_rc"
assert_eq "curl calls" 0 "$(calls '.')"
assert_log_contains "step-key is required"

report "deployment action script"
