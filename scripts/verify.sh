#!/usr/bin/env bash
# The full gate (G2, PLAN 16.2). Run from anywhere; it changes to the repo root.
# A step that cannot run is a failure, never a silent skip.
#
# Usage: scripts/verify.sh                  everything, in order. This is the gate to run before calling work done.
#        scripts/verify.sh maven MODULES    the Maven gate for a comma-separated list of modules
#        scripts/verify.sh scan | static | smoke
# CI runs the stages on separate runners (ADR-029); together they are the same gate.
set -euo pipefail
cd "$(dirname "$0")/.."

HADOLINT_IMAGE="hadolint/hadolint:v2.12.0"

step() { printf '\n== %s\n' "$1"; }

# Retry only image downloads, never a failed check or an application start.
pull_with_retry() {
  local attempt output status
  for attempt in 1 2 3; do
    if output=$("$@" 2>&1); then
      return 0
    else
      status=$?
    fi
    printf '%s\n' "$output" >&2
    if [ "$attempt" -eq 3 ] || ! grep -Eiq '(502 Bad Gateway|503 Service Unavailable|504 Gateway Time-out|504 Gateway Timeout)|connection reset by peer|i/o timeout|TLS handshake timeout' <<< "$output"; then
      return "$status"
    fi
    echo "Transient image pull failure. Retrying in $((attempt * 5)) seconds." >&2
    sleep "$((attempt * 5))"
  done
}

static_stage() {
  step "CI covers every module, and the Dockerfiles share one build stage"
  bash scripts/check-ci.sh

  step "Hadolint on every Dockerfile"
  if [ "${CI:-}" = true ] && ! docker image inspect "$HADOLINT_IMAGE" >/dev/null 2>&1; then
    pull_with_retry docker pull --quiet "$HADOLINT_IMAGE"
  fi
  while IFS= read -r dockerfile; do
    echo "linting ${dockerfile}"
    docker run --rm -i "${HADOLINT_IMAGE}" < "${dockerfile}"
  done < <(find . -name Dockerfile -not -path '*/target/*' -not -path './.git/*' | sort)
}

maven_all() {
  step "Maven: format, style, static analysis, architecture, tests, coverage"
  ./mvnw -B clean verify
}

# The same Maven gate for some modules. The common modules they depend on are installed first without their
# checks: the group that lists a common module is the one that checks it.
maven_modules() {
  local modules="$1"
  step "Maven: common modules for the group (no checks here)"
  ./mvnw -B install -pl common-events,common-starter,common-messaging -am \
    -DskipTests -Dspotless.check.skip -Dcheckstyle.skip -Dspotbugs.skip -Djacoco.skip
  step "Maven: format, style, static analysis, architecture, tests, coverage for ${modules}"
  ./mvnw -B clean verify -pl "${modules}"
}

scan_stage() {
  step "Dependency vulnerability scan (OWASP, ADR-025)"
  # Needs the NVD data, which downloads slowly without a key, so it runs only where NVD_API_KEY is set (CI does).
  # A missing key is said out loud here, not passed over silently.
  if [ -n "${NVD_API_KEY:-}" ]; then
    if [ "${1:-}" = "package-first" ]; then
      # On its own runner nothing is built yet, and the scan resolves the modules from their jars.
      ./mvnw -B package -DskipTests
    fi
    ./mvnw -B -Powasp org.owasp:dependency-check-maven:13.0.0:aggregate
  elif [ "${CI:-}" = "true" ]; then
    echo "the dependency scan cannot run in CI without the NVD_API_KEY repository secret" >&2
    exit 1
  else
    echo "OWASP scan skipped locally: NVD_API_KEY is not set. CI runs it and fails without the key."
  fi
}

openapi_note() {
  step "OpenAPI diff"
  # Enforced inside the Maven build: each service's OpenApiSnapshotIT compares its generated spec with
  # docs/openapi/<service>.json.
  echo "covered by OpenApiSnapshotIT in the Maven step above (auth-service, policy-service, payment-service, claim-service, notification-service)"
}

smoke_stage() {
  step "End-to-end smoke script"
  # Builds and starts the full compose stack, runs the journey through the gateway, and stops the stack again if
  # this script started it (M4b). Without a .env (CI, a fresh clone) a throwaway one is generated first.
  if [ ! -f .env ]; then
    echo "no .env found: writing a throwaway one with random secrets (scripts/make-env.sh)"
    bash scripts/make-env.sh > .env
  fi
  if [ "${CI:-}" = true ]; then
    pull_with_retry docker compose --profile full pull --quiet --ignore-buildable --policy missing
  fi
  already_running=$(docker compose --profile full ps -q api-gateway 2>/dev/null || true)
  if [ -z "${already_running}" ]; then
    trap 'docker compose --profile full down' EXIT
  fi
  docker compose --profile full up -d --build
  # Not `up --wait`: it treats the one-shot setup containers (topics, bucket) that exit 0 as failures. The gateway
  # starts only after every service is healthy, so its health stands for the whole stack.
  health=""
  for _ in $(seq 1 120); do
    gateway=$(docker compose --profile full ps -q api-gateway)
    health=$(docker inspect -f '{{.State.Health.Status}}' "${gateway}" 2>/dev/null || true)
    [ "${health}" = "healthy" ] && break
    sleep 3
  done
  if [ "${health}" != "healthy" ]; then
    echo "the stack did not become healthy in 6 minutes" >&2
    docker compose --profile full ps >&2
    exit 1
  fi
  # Ask compose where this stack's gateway is published, so no request ever goes to another program on a default port.
  gateway_address=$(docker compose --profile full port api-gateway 8080)
  if [ -z "${gateway_address}" ]; then
    echo "the gateway publishes no host port" >&2
    exit 1
  fi
  bash scripts/smoke.sh "http://${gateway_address}"

  step "Load smoke (budgets, not throughput)"
  bash scripts/load-smoke.sh "http://${gateway_address}"
}

case "${1:-all}" in
  all)
    static_stage
    maven_all
    scan_stage
    openapi_note
    smoke_stage
    printf '\nverify.sh: all applicable gates passed\n'
    exit 0
    ;;
  maven)
    maven_modules "${2:?usage: scripts/verify.sh maven MODULE[,MODULE...]}"
    ;;
  scan) scan_stage package-first ;;
  static) static_stage ;;
  smoke) smoke_stage ;;
  *)
    echo "unknown stage: $1 (use maven, scan, static or smoke, or no argument for the full gate)" >&2
    exit 2
    ;;
esac
printf '\nverify.sh: stage %s passed (the full gate is every stage)\n' "$1"
