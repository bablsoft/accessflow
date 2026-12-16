#!/usr/bin/env bash
# Push one pipeline verification sample to an AccessFlow deployment request (#1331).
# Requires curl + jq.
set -euo pipefail

: "${AF_ENDPOINT:?accessflow-url is required}"
: "${AF_API_KEY:?api-key is required}"

base="${AF_ENDPOINT%/}/api/v1"
auth=(-H "Authorization: ApiKey ${AF_API_KEY}" -H "X-AccessFlow-CI: true")
out="${GITHUB_OUTPUT:-/dev/stdout}"

# to_seconds VALUE NAME — parse "90" / "45s" / "30m" / "2h" into seconds.
to_seconds() {
  local v="$1" name="$2"
  if [[ "$v" =~ ^([0-9]+)([smh]?)$ ]]; then
    local n="${BASH_REMATCH[1]}"
    case "${BASH_REMATCH[2]}" in
      h) echo $(( n * 3600 )) ;;
      m) echo $(( n * 60 )) ;;
      *) echo "$n" ;;
    esac
  else
    echo "::error::Invalid ${name} '${v}' — use a number with an optional s/m/h suffix (e.g. 90, 45s, 30m, 2h)" >&2
    return 1
  fi
}

retry_timeout_s="$(to_seconds "${AF_RETRY_TIMEOUT:-2m}" retry-timeout)"
# Fallback pause between rate-limited attempts when the 429 carries no usable Retry-After.
retry_fallback_s=5

# When the gate step failed before creating a request there is nothing to sample, and failing
# here would only bury the real failure.
if [ -z "${AF_REQUEST_ID:-}" ]; then
  echo "::warning::No request-id — the deployment gate never created a request; no sample to push."
  exit 0
fi
if [ -z "${AF_STEP_KEY:-}" ]; then
  echo "::error::step-key is required — one idempotency key per canary step or test run"
  exit 1
fi
case "${AF_PASSED:-}" in
  true | True | TRUE) passed=true ;;
  false | False | FALSE) passed=false ;;
  *)
    echo "::error::Invalid passed '${AF_PASSED:-}' — must be true or false"
    exit 1
    ;;
esac

body="$(jq -n \
  --arg k "$AF_STEP_KEY" \
  --argjson p "$passed" \
  --arg c "${AF_CHECK_NAME:-}" \
  --arg o "${AF_OBSERVED_VALUE:-}" \
  --arg d "${AF_DETAIL:-}" \
  '{step_key: $k, passed: $p}
   + (if $c == "" then {} else {check_name: $c} end)
   + (if $o == "" then {} else {observed_value: $o} end)
   + (if $d == "" then {} else {detail: $d} end)')"

url="${base}/deployment-requests/${AF_REQUEST_ID}/verification-samples"
# A 429 (per-identity API-key rate limit, #873) is retried honouring Retry-After until
# retry-timeout elapses; every other failure is immediately fatal.
deadline=$(( SECONDS + retry_timeout_s ))
while :; do
  hdr="$(mktemp)"
  resp="$(curl -sS -X POST "${auth[@]}" -H 'Content-Type: application/json' \
    -d "$body" -D "$hdr" -w $'\n%{http_code}' "$url")" \
    || { rm -f "$hdr"; echo "::error::AccessFlow API unreachable while pushing the verification sample"; exit 1; }
  code="${resp##*$'\n'}"
  payload="${resp%$'\n'*}"
  retry_after="$(sed -n -E 's/^[Rr]etry-[Aa]fter:[[:space:]]*([0-9]+)[[:space:]]*$/\1/p' "$hdr" | tail -n1)"
  rm -f "$hdr"
  if [ "$code" = "429" ] && [ "$SECONDS" -lt "$deadline" ]; then
    delay="${retry_after:-$retry_fallback_s}"
    remaining=$(( deadline - SECONDS ))
    if [ "$delay" -gt "$remaining" ]; then delay="$remaining"; fi
    echo "  rate limited (HTTP 429), retrying in ${delay}s…"
    sleep "$delay"
    continue
  fi
  break
done

if [ "$code" = "201" ] || [ "$code" = "200" ]; then
  vstatus="$(jq -r '.verification_status // "RUNNING"' <<<"$payload")"
  echo "verification-status=$vstatus" >>"$out"
  if [ "$code" = "200" ]; then
    echo "Verification sample $AF_STEP_KEY was already recorded for deployment request $AF_REQUEST_ID (verification: $vstatus)."
  else
    echo "Verification sample $AF_STEP_KEY (passed: $passed) recorded for deployment request $AF_REQUEST_ID (verification: $vstatus)."
  fi
  if [ "$vstatus" = "FAILED" ]; then
    echo "::warning::Post-deployment verification of $AF_REQUEST_ID is FAILED — nothing was rolled back; report ROLLED_BACK once you have rolled back."
  fi
  exit 0
fi

err="$(jq -r '.error // empty' <<<"$payload" 2>/dev/null || true)"
if [ "$code" = "409" ] && [ "$err" = "DEPLOYMENT_VERIFICATION_NOT_RUNNING" ]; then
  vstatus="$(jq -r '.verificationStatus // empty' <<<"$payload" 2>/dev/null || true)"
  if [ "$vstatus" = "SKIPPED" ]; then
    # The environment configures no verification — there is no window to add a sample to.
    echo "verification-status=SKIPPED" >>"$out"
    echo "::warning::Deployment request $AF_REQUEST_ID has no post-deployment verification (SKIPPED); sample not recorded."
    exit 0
  fi
  echo "::error::No verification window is open for deployment request $AF_REQUEST_ID (verification: ${vstatus:-unknown}) — push samples after the SUCCEEDED outcome report and before the verdict" >&2
  exit 1
fi
echo "::error::AccessFlow API POST ${url} returned HTTP ${code}" >&2
jq -r '"  \(.title // "error"): \(.detail // .message // .)"' <<<"$payload" >&2 2>/dev/null \
  || echo "  $payload" >&2
exit 1
