#!/usr/bin/env bash
# Guards the split CI run (ADR-029). Fails unless:
#   - every module in pom.xml, and the root project ".", is in exactly one `modules:` group in ci.yml;
#   - every Dockerfile has the same build stage, so a compose build runs Maven once.
# Usage: scripts/check-ci.sh
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "FAILED: $1" >&2; exit 1; }

expected=$({ echo .; sed -n 's|.*<module>\(.*\)</module>.*|\1|p' pom.xml; } | sort)
covered=$(sed -n 's|^ *modules: "\(.*\)"$|\1|p' .github/workflows/ci.yml | tr ',' '\n' | sort)
[ "$(printf '%s\n' "$expected" | wc -l)" -gt 1 ] || fail "no modules found in pom.xml"
if [ "$expected" != "$covered" ]; then
  diff <(printf '%s\n' "$expected") <(printf '%s\n' "$covered") >&2 || true
  fail "the Maven groups in ci.yml must list every module exactly once (< pom.xml, > ci.yml)"
fi
echo "every module is in exactly one CI group"

reference=""
while IFS= read -r dockerfile; do
  # The build stage is everything before the second FROM.
  stage=$(awk '/^FROM /{n++} n < 2' "$dockerfile")
  [ -n "$reference" ] || reference="$stage"
  [ "$stage" = "$reference" ] || fail "the build stage of $dockerfile differs from the other Dockerfiles"
done < <(find . -name Dockerfile -not -path '*/target/*' -not -path './.git/*' | sort)
[ -n "$reference" ] || fail "no Dockerfile found"
echo "every Dockerfile has the same build stage"
