#!/usr/bin/env bash
# A load smoke test (PLAN 18, M9b): parallel public reads through the gateway against a running stack.
# It checks budgets, not throughput. Usage: scripts/load-smoke.sh [base-url]
# (default: the gateway's host port from GATEWAY_HOST_PORT or .env, or 8080)
#
# The gateway rate-limits each client IP to 2 requests a second, with bursts of 100 (ADR-009). A burst of
# parallel requests from one machine therefore gets some 429 answers, and those are the limiter doing its
# job, so they are counted, not failed. The budgets are:
#   - no 5xx answer and no connection failure (the gateway and the services stay up under load);
#   - every answer is a 200 or a 429 (nothing else reaches the client);
#   - the 95th percentile latency of all answers is under LOAD_P95_MS (default 1000 ms);
#   - at least one 200, so the load really reached the service.
set -euo pipefail
cd "$(dirname "$0")/.."

# The port, in the order docker compose uses: the caller's GATEWAY_HOST_PORT, then .env, then 8080.
if [ -z "${GATEWAY_HOST_PORT:-}" ] && [ -f .env ]; then
  GATEWAY_HOST_PORT=$(set -a; . ./.env; printf '%s' "${GATEWAY_HOST_PORT:-}")
fi
BASE="${1:-http://localhost:${GATEWAY_HOST_PORT:-8080}}"
REQUESTS="${LOAD_REQUESTS:-200}"
PARALLEL="${LOAD_PARALLEL:-20}"
P95_BUDGET_MS="${LOAD_P95_MS:-1000}"
URL="$BASE/api/v1/insurers"

step() { printf '\n== %s\n' "$1"; }
fail() { echo "FAILED: $1" >&2; exit 1; }

step "load smoke: $REQUESTS requests, $PARALLEL in parallel, against $URL"
results=$(mktemp)
trap 'rm -f "$results"' EXIT

# One line per request: "<status> <seconds>". A connection failure gives status 000.
seq "$REQUESTS" | xargs -P "$PARALLEL" -I{} \
  curl -s -o /dev/null --max-time 10 -w '%{http_code} %{time_total}\n' "$URL" > "$results" || true

total=$(wc -l < "$results" | tr -d ' ')
ok=$(awk '$1 == 200' "$results" | wc -l | tr -d ' ')
limited=$(awk '$1 == 429' "$results" | wc -l | tr -d ' ')
server_errors=$(awk '$1 >= 500 || $1 == 0' "$results" | wc -l | tr -d ' ')
unexpected=$(awk '$1 != 200 && $1 != 429 && $1 != 0 && $1 < 500' "$results" | wc -l | tr -d ' ')
p95_ms=$(awk '{ printf "%d\n", $2 * 1000 }' "$results" | sort -n | awk -v n="$total" '{ a[NR] = $1 } END { if (NR > 0) { i = int(NR * 0.95); if (i < 1) i = 1; print a[i] } else print 0 }')

echo "answers: $total (200: $ok, 429 rate-limited: $limited, 5xx or no answer: $server_errors, other: $unexpected)"
echo "p95 latency: ${p95_ms} ms (budget ${P95_BUDGET_MS} ms)"

[ "$total" -eq "$REQUESTS" ] || fail "only $total of $REQUESTS requests were answered"
[ "$server_errors" -eq 0 ] || fail "$server_errors requests got a 5xx or no answer"
[ "$unexpected" -eq 0 ] || fail "$unexpected requests got a status other than 200 or 429"
[ "$ok" -ge 1 ] || fail "no request was served (all were rate-limited)"
[ "$p95_ms" -le "$P95_BUDGET_MS" ] || fail "p95 latency ${p95_ms} ms is over the ${P95_BUDGET_MS} ms budget"

echo "load-smoke.sh: all budgets met"
