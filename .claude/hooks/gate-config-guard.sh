#!/usr/bin/env bash
# gate-config-guard.sh — PreToolUse (Write|Edit) on the files that DEFINE a quality gate.
#
# The cheapest way to turn a red check green is to edit the check: drop a Checkstyle module,
# switch an ESLint rule off, lower a coverage threshold, relax `strict`. Each of those passes CI
# and reads as routine config churn in review. This hook makes the edit visible at the moment it
# happens. It never blocks — changing a gate is sometimes the task — it asks for the reason.
#
# Two kinds of file:
#   whole-file gates  every edit is an edit to the gate (checkstyle.xml, ESLint, golangci)
#   mixed files       only some lines are the gate (pom.xml, vite.config.ts, tsconfig) — matched
#                     on the edited fragment for an Edit, and on old-vs-new gate lines for a Write
#
# See .claude/hooks/README.md

set -uo pipefail
. "$(dirname "$0")/_common.sh"

# Keep the raw payload: _common.sh exposes the new text only, and a mixed-file Edit that REMOVES
# a gate line shows up in old_string, not new_string.
RAW=""
[ ! -t 0 ] && RAW="$(cat)"
hook_read_target "$@" <<EOF
$RAW
EOF

OLD=""; IS_WRITE=0
if [ -n "$RAW" ] && command -v jq >/dev/null 2>&1; then
  OLD="$(printf '%s' "$RAW" | jq -r '.tool_input.old_string // empty' 2>/dev/null)"
  HAS_CONTENT="$(printf '%s' "$RAW" | jq -r '.tool_input | has("content")' 2>/dev/null)"
  [ "$HAS_CONTENT" = "true" ] && IS_WRITE=1
fi

GATE=""      # what the file gates, for the message
LINES_RE=""  # mixed files only: the lines that are the gate

case "$REL" in
  backend/checkstyle.xml)
    GATE="the Checkstyle rules every \`mvn verify\` enforces" ;;
  frontend/eslint.config.*)
    GATE="the ESLint rules behind \`npm run lint\`" ;;
  terraform-provider/.golangci.yml)
    GATE="the golangci-lint set behind \`make lint\`" ;;
  frontend/tsconfig*.json|e2e/tsconfig*.json)
    GATE="the TypeScript strictness \`typecheck\` and \`build\` enforce"
    LINES_RE='"(strict[A-Za-z]*|no[A-Z][A-Za-z]*|skipLibCheck|allowJs|checkJs|exactOptionalPropertyTypes|useUnknownInCatchVariables|exclude)"' ;;
  frontend/vite.config.ts)
    GATE="the frontend coverage thresholds"
    LINES_RE='thresholds|(lines|functions|statements|branches):[[:space:]]*[0-9]' ;;
  backend/pom.xml|engines/*/pom.xml)
    GATE="the Maven gates (Checkstyle, Spotless, tests, coverage)"
    LINES_RE='failsOnError|violationSeverity|includeTestSourceDirectory|testFailureIgnore|skipTests|maven\.test\.skip|<skip>|(checkstyle|spotless|jacoco)[A-Za-z.]*[sS]kip|<minimum>|COVEREDRATIO' ;;
  *) exit 0 ;;
esac

gate_lines() { printf '%s' "$1" | grep -E "$LINES_RE" | sed -E 's/^[[:space:]]+//;s/[[:space:]]+$//' | sort || true; }

TOUCHED=0
if [ -z "$LINES_RE" ]; then
  TOUCHED=1
elif [ "$IS_WRITE" = 1 ]; then
  # A whole-file Write always contains the gate lines; only a difference is interesting.
  if [ -f "$TARGET" ]; then
    [ "$(gate_lines "$(cat "$TARGET")")" != "$(gate_lines "$CONTENT")" ] && TOUCHED=1
  fi
else
  [ -n "$(gate_lines "$CONTENT")$(gate_lines "$OLD")" ] && TOUCHED=1
fi

[ "$TOUCHED" = 1 ] && warn "this edit changes $GATE. If a check is failing, fix the code, not the gate. If changing the gate IS the task, say so and why in the commit message and the PR description — a relaxed gate otherwise reads as routine config churn in review."

hook_finish "gate-config-guard" "Reference: .claude/hooks/README.md"
