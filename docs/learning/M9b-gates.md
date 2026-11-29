# M9b: quality gates (coverage floor, package gates, dependency scan, load smoke)

## What M9b delivers

- **A higher coverage floor.** Every module must reach 85% line coverage (was 70%, ADR-024).
- **Stronger gates on the money-bearing packages.** `rules`, `statemachine`, `adjudication` and `rating` must reach 90% line and 85% branch, wherever a module has them.
- **A dependency vulnerability scan** in CI, failing at CVSS 7 or higher (ADR-025). It needs a repository secret, `NVD_API_KEY`.
- **A load smoke test** against the running stack, checking budgets rather than throughput (`scripts/load-smoke.sh`).

## New concepts

**`BUNDLE` and `PACKAGE` rules.** A JaCoCo rule has an element: `BUNDLE` is the whole module, and `PACKAGE` applies the limits to each matching package on its own. The module floor was a `BUNDLE` rule. The package gate is a `PACKAGE` rule with `<includes>` patterns, so a package that matches is held to its own figure, and a big well-covered package cannot hide a small badly covered one. In Laravel terms, the module floor is a project-wide coverage threshold, and the package rule is a per-directory threshold.

**Branch coverage is a different measure from line coverage.** A line is covered if it ran. A branch is covered if each arm of an `if` or `switch` ran. A method can have every line covered and still miss the arm where a rule says "refuse". That is why the money-bearing packages carry a branch gate and the rest of the code does not.

**Checking a rule without rerunning the tests.** `./mvnw jacoco:check@jacoco-check` runs the check execution against the coverage data already on disk. It reads the rule configuration from the execution, which a plain `jacoco:check` call would not. The check verifies that the rules parse and that the current figures pass. It does not prove that a `PACKAGE` pattern matched a package, so the CI run is the evidence for that.

**A scan that can be skipped is not a gate.** The verify script says a step that cannot run is a failure. The dependency scan is the one step that needs a secret, so it prints a skip locally, where a developer has no key, and fails in CI, where the key is required. The check is keyed on `CI=true`, which GitHub Actions sets for every job. A scan that silently passes when its key is missing gives the same false comfort as having no scan.

**Vulnerability scores.** A CVE has a CVSS score from 0 to 10. A threshold of 7 means "high or critical". The scan reports findings against the dependency tree the build resolves, so a vulnerable library that is only in the test scope still appears; that is intended, because test tooling runs in CI.

**A load smoke test measures budgets, not capacity.** The question is "does the system keep answering sensibly under a burst?", not "how many requests per second can it take?". The gateway rate-limits each client IP, so a burst from one machine gets 429s. A 429 is correct behaviour, so the budgets count it as success and fail only on 5xx responses, connection failures, unexpected statuses, or a p95 latency above the budget. A capacity test needs its own environment and is parked.

**Percentiles from raw timings.** The p95 is the value below which 95% of the answers fall. The script sorts the latencies and takes the value at position `ceil(0.95 × n)` (computed with `int`). With 200 answers, that is the 190th value. Averages hide a slow tail; the percentile does not.

## Decisions to remember

- **CI-only scan with a required key.** The owner creates `NVD_API_KEY`. Until then CI fails by design.
- **The gateway keeps its default rate limit.** The load test works with the limiter, not around it. No compose setting was added to lift the limit for the test, so the test exercises the real configuration.
- **The coverage floor is 85%, not 90%.** A module-wide 90% would push tests onto wiring code. The gate that matters is per package.

## Self-check (answer before M9 is closed)

1. A `PACKAGE` rule's `includes` lists `com.example.insurance.*.rules`. Which packages does it match, and why does a module with no `rules` package not fail it?
2. A method has every line covered, but one `if` arm never runs. Which of the two gates catches that, and why does the module's line figure not?
3. The NVD key is missing in CI. Walk through what `verify.sh` does, and why it is not enough to print a warning.
4. The load smoke gets 150 answers that are 429 and 50 that are 200. Does it pass, and what would make it fail?
5. The gateway's rate limit is 2 requests a second. Why did the load test keep the default rather than lift it for the test run, and what does that choice make the test prove?
