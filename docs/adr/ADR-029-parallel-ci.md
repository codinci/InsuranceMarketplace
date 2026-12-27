# ADR-029: CI runs the full gate on parallel runners

- **Status:** Accepted (2026-12-26). Amends ADR-004: what G3 checks is unchanged, how it runs is not.
- **Context:** CI ran `scripts/verify.sh` as one job. Six successful runs took 896 seconds on average. The goal is half of that, 448 seconds or less, without dropping a check.

## Where the time went

Timings from the logs of those six runs (51948949644, 51964321394, 51964832224, 51969850918, 51972087612, 51974965001):

| Part | Seconds |
|---|---|
| Maven `clean verify`, all modules in sequence | 522 (average) |
| Compose build, start, smoke and load | 329 (average) |
| Everything else, with the OWASP scan at about 20 | 45 (average) |
| policy-service, claim-service, auth-service, payment-service | 93, 87, 71, 66 |
| common-messaging, notification-service, infra-tests, api-gateway | 51, 50, 39, 35 |
| common-events, common-starter | 16, 11 |

Most of a module's time is its integration tests, which wait for containers and contexts. In the run whose compose log was read (51964321394), the image build took about 90 seconds: six Dockerfiles each ran their own Maven build at once and downloaded the same dependencies six times.

## Decision

1. **`scripts/verify.sh` has stages.** With no argument it runs all of them in order and is still the local gate. CI calls `maven`, `static`, `scan` and `smoke` on separate runners.
2. **Three Maven groups,** balanced by the times above at about 170 to 176 seconds each. Each installs the unchecked common modules first, then runs the unchanged `clean verify` on its own modules. Coverage is measured per module, so splitting the modules changes no threshold.
3. **One build stage in every Dockerfile.** The stages are byte-identical, so BuildKit runs Maven once for all six images. The smoke test still builds and runs the real Dockerfiles.
4. **No artifacts pass between jobs.** Nothing waits for an upload, and no file that could hold a secret leaves a runner. Only the scan job receives `NVD_API_KEY`.
5. **The required check keeps its name.** `Full gate (scripts/verify.sh)` is now a job that needs all the others and runs with `if: always()`. Any result other than `success` fails it, including skipped and cancelled. Without `always()` a failed stage would skip it, and GitHub counts a skipped required check as passed.
6. **`scripts/check-ci.sh` guards the split.** It fails when a module is in no group or in two, or when the build stages differ.

## Consequences

- The smoke job is now the longest one, so it sets the total. More Maven groups would not make CI faster.
- CI uses more runner minutes: the setup is repeated, and each job is rounded up to a whole minute when billed. Standard runners are free for public repositories. If that changes, two Maven groups cost less.
- A failing build no longer stops early. The other stages finish, so one run shows every failure and uses more minutes.
- Building one service's image now packages all six. Building them all together is cheaper than before.
- Each Maven group has its own dependency cache. The first run after a POM change downloads more and is slower.

## Measured result

The first successful [parallel run](https://github.com/codinci/InsuranceMarketplace/actions/runs/52053130262) on commit `65722f5` took **4m 45s** from the first job's first log line to the final required check's last line. This includes the wait for the final check to start. The six earlier full gates had a median of 14m 56s. This sample was 68% faster, below the 7m 28s target. Repeat the measurement across successful runs to assess the median.

All seven jobs passed. The Maven groups ran 446, 222 and 150 tests respectively, matching the 818 tests in [the earlier combined run](https://github.com/codinci/InsuranceMarketplace/actions/runs/51974965001), with none skipped. The scan generated the OWASP report and the load test met its budgets.

Smoke and load took 4m 24s. The longest Maven group took 3m 43s. Adding up all seven jobs gives 15m 42s of logged runner time before billing adjustments. The jobs overlap, so this total measures resource use separately from elapsed time.

The first attempted parallel run failed when a quote test crossed midnight in Nairobi. Policy integration tests now share a fixed business date with their fixtures. Production clocks are unchanged.

## Alternatives rejected

- **`mvn -T` on one runner.** The integration tests start their own containers and compete for the same processors and memory, and the smoke test would still wait for Maven.
- **Build the jars once and pass them to the smoke job.** It adds a job that others wait for, and the build stage of the real Dockerfiles would no longer be tested.
- **Split the smoke script over several stacks.** Its steps build on each other, and each stack needs more than a minute to start.
