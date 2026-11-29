# ADR-024: coverage floor 85% and per-package gates

- **Status:** Accepted (2026-11-29). Implemented in M9b. Amends ADR-004 (the 70% floor).
- **Context:** ADR-004 set a 70% line floor for each module and promised to raise it by ADR as the code matured. PLAN 16.1 names the packages that carry the money and the rules (`rules`, `statemachine`, `adjudication`, and `rating`), which need stronger gates. At the start of M9b every module was above 85% line coverage, the lowest being common-messaging at 85.9%, and the packages named above were all above 95% line.

## Decision

1. **The module floor is 85% line coverage** (`coverage.line.minimum` in the parent POM). A module that drops below it fails `verify`.
2. **Per package, 90% line and 85% branch** on every package named `rules`, `statemachine`, `adjudication` or `rating`, wherever a module has one. The JaCoCo check applies the rule to each matching package separately. A module without one of these packages simply does not match.
3. **Limits are never lowered.** A change that lowers one needs its own ADR.

## Consequences

- common-messaging has 0.9 points of margin. Its uncovered lines are mostly the auto-configuration wiring, which needs a Spring context test to cover. That is parked (`docs/parking-lot.md`) rather than written to a number.
- A regression in the money-bearing packages fails the build even when the module total is still high.

## Alternatives rejected

- **A single 90% module floor.** It would force tests on wiring code to meet a number and do nothing for the packages that matter most.
- **Branch coverage on modules.** Several modules are low on branches for reasons that are not risks (generated glue, defensive `else` arms). The branch gate stays on the four packages where a missed branch is a missed rule.
