#!/usr/bin/env bash
# Report the post-deploy outcome of an AccessFlow deployment request. Requires curl + jq.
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
wait_for_verification=false
case "${AF_WAIT_FOR_VERIFICATION:-false}" in
  true | True | TRUE) wait_for_verification=true ;;
esac
if [ "$wait_for_verification" = "true" ]; then
  verification_timeout_s="$(to_seconds "${AF_VERIFICATION_TIMEOUT:-30m}" verification-timeout)"
  interval_s="$(to_seconds "${AF_POLL_INTERVAL:-15s}" poll-interval)"
fi
# Fallback pause between rate-limited attempts when the 429 carries no usable Retry-After.
retry_fallback_s=5

# This step runs under `if: always()` — when the gate step failed before creating a request
# there is nothing to report, and failing here would only bury the real failure.
if [ -z "${AF_REQUEST_ID:-}" ]; then
  echo "::warning::No request-id — the deployment gate never created a request; nothing to report."
  exit 0
fi

outcome="${AF_OUTCOME:-}"
if [ -z "$outcome" ]; then
  case "${AF_JOB_STATUS:-}" in
    success) outcome="SUCCEEDED" ;;
    failure) outcome="FAILED" ;;
    cancelled)
      echo "Job was cancelled — the deployment did not finish; nothing to report."
      exit 0
      ;;
    *)
      echo "::error::Pass job-status (\${{ job.status }}) or an explicit outcome (SUCCEEDED / FAILED / ROLLED_BACK)"
      exit 1
      ;;
  esac
fi
case "$outcome" in
  SUCCEEDED | FAILED | ROLLED_BACK) ;;
  *)
    echo "::error::Invalid outcome '$outcome' — must be SUCCEEDED, FAILED or ROLLED_BACK"
    exit 1
    ;;
esac

body="$(jq -n \
  --arg o "$outcome" \
  --arg d "${AF_DETAIL:-}" \
  '{outcome: $o} + (if $d == "" then {} else {detail: $d} end)')"

# A 429 (per-identity API-key rate limit, #873) is retried honouring Retry-After until
# retry-timeout elapses; every other failure is immediately fatal, as before.
deadline=$(( SECONDS + retry_timeout_s ))
while :; do
  hdr="$(mktemp)"
  resp="$(curl -sS -X POST "${auth[@]}" -H 'Content-Type: application/json' \
    -d "$body" -D "$hdr" -w $'\n%{http_code}' "${base}/deployment-requests/${AF_REQUEST_ID}/outcome")" \
    || { rm -f "$hdr"; echo "::error::AccessFlow API unreachable while reporting the outcome"; exit 1; }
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

# attempt URL — GET it and print "<http_code>\n<retry_after>\n<body>" without failing, so the
# verification poll can decide per code. Code 000 = curl itself failed.
attempt() {
  local resp hdr retry_after
  hdr="$(mktemp)"
  resp="$(curl -sS -X GET "${auth[@]}" -D "$hdr" -w $'\n%{http_code}' "$1")" \
    || { rm -f "$hdr"; printf '000\n\n'; return 0; }
  retry_after="$(sed -n -E 's/^[Rr]etry-[Aa]fter:[[:space:]]*([0-9]+)[[:space:]]*$/\1/p' "$hdr" | tail -n1)"
  rm -f "$hdr"
  printf '%s\n%s\n%s' "${resp##*$'\n'}" "$retry_after" "${resp%$'\n'*}"
}

# problem MESSAGE BODY — emit a workflow error plus the RFC 9457 ProblemDetail.
problem() {
  echo "::error::$1" >&2
  jq -r '"  \(.title // "error"): \(.detail // .message // .)"' <<<"$2" >&2 2>/dev/null \
    || echo "  $2" >&2
}

# await_verification — poll the fail-closed deployment gate until the post-deployment
# verification (#1025) reaches a verdict. PASSED / SKIPPED succeed, FAILED fails; a 404, any other
# non-retryable 4xx or the verification-timeout elapsing fails too. 5xx / network errors and 429s
# (honouring Retry-After, capped at the deadline) are retried.
await_verification() {
  local deadline=$(( SECONDS + verification_timeout_s )) vstatus="PENDING" resp code retry_after gate
  local detail delay remaining
  echo "Waiting up to ${AF_VERIFICATION_TIMEOUT:-30m} for post-deployment verification of $AF_REQUEST_ID…"
  while [ "$SECONDS" -lt "$deadline" ]; do
    resp="$(attempt "${base}/deployment-gate?request_id=${AF_REQUEST_ID}")"
    code="$(sed -n 1p <<<"$resp")"
    retry_after="$(sed -n 2p <<<"$resp")"
    gate="$(tail -n +3 <<<"$resp")"
    if [ "$code" = "000" ] || [ "$code" -ge 500 ]; then
      echo "  gate unreachable (HTTP ${code}), retrying in ${interval_s}s…"
      sleep "$interval_s"
      continue
    fi
    if [ "$code" = "429" ]; then
      delay="${retry_after:-$interval_s}"
      remaining=$(( deadline - SECONDS ))
      if [ "$delay" -gt "$remaining" ]; then delay=$(( remaining > 0 ? remaining : 0 )); fi
      echo "  rate limited (HTTP 429), retrying in ${delay}s…"
      sleep "$delay"
      continue
    fi
    if [ "$code" = "404" ]; then
      echo "verification-status=$vstatus" >>"$out"
      problem "Deployment gate answered 404 for request ${AF_REQUEST_ID} — fail closed, verification unknown" "$gate"
      exit 1
    fi
    if [ "$code" -ge 400 ]; then
      echo "verification-status=$vstatus" >>"$out"
      problem "Deployment gate returned HTTP ${code} for request ${AF_REQUEST_ID}" "$gate"
      exit 1
    fi
    vstatus="$(jq -r '.verification_status // "PENDING"' <<<"$gate")"
    detail="$(jq -r '.verification_detail // empty' <<<"$gate")"
    case "$vstatus" in
      PASSED | SKIPPED)
        echo "verification-status=$vstatus" >>"$out"
        echo "Post-deployment verification $vstatus for deployment request $AF_REQUEST_ID${detail:+ ($detail)}."
        exit 0
        ;;
      FAILED)
        echo "verification-status=FAILED" >>"$out"
        echo "::error::Post-deployment verification FAILED for deployment request $AF_REQUEST_ID${detail:+: $detail}"
        exit 1
        ;;
    esac
    echo "  verification_status=$vstatus, waiting ${interval_s}s…"
    sleep "$interval_s"
  done
  echo "verification-status=$vstatus" >>"$out"
  if [ "$vstatus" = "PENDING" ]; then
    echo "::error::Timed out after ${AF_VERIFICATION_TIMEOUT:-30m} — verification of $AF_REQUEST_ID never started (status PENDING); was the SUCCEEDED outcome recorded?"
  else
    echo "::error::Timed out after ${AF_VERIFICATION_TIMEOUT:-30m} waiting for post-deployment verification of $AF_REQUEST_ID (last status: $vstatus)"
  fi
  exit 1
}

if [ "$code" = "200" ]; then
  status="$(jq -r '.status' <<<"$payload")"
  echo "status=$status" >>"$out"
  echo "Outcome $outcome reported for deployment request $AF_REQUEST_ID (status: $status)."
  if [ "$wait_for_verification" = "true" ]; then
    if [ "$outcome" = "SUCCEEDED" ]; then
      await_verification
    fi
    # Only a SUCCEEDED report opens a verification window; FAILED / ROLLED_BACK leave it SKIPPED.
    echo "Outcome $outcome — no post-deployment verification to wait for."
  fi
  exit 0
fi

err="$(jq -r '.error // empty' <<<"$payload" 2>/dev/null || true)"
if [ "$code" = "409" ] && [ "$err" = "DEPLOYMENT_REQUEST_INVALID_STATE" ]; then
  # The request never reached EXECUTED (rejected, timed out, cancelled) — the gate already
  # failed the pipeline, so there is no outcome to record.
  echo "::warning::Deployment request $AF_REQUEST_ID was never executed; nothing to report."
  exit 0
fi
echo "::error::AccessFlow API POST ${base}/deployment-requests/${AF_REQUEST_ID}/outcome returned HTTP ${code}" >&2
jq -r '"  \(.title // "error"): \(.detail // .message // .)"' <<<"$payload" >&2 2>/dev/null \
  || echo "  $payload" >&2
exit 1
