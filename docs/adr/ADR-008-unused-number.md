# ADR-008: Number 008 was not used

- **Status:** Accepted (2026-11-30). Records a gap in the sequence; it makes no technical decision.
- **Context:** The ADR files run from ADR-001 to ADR-007, then ADR-009. Nothing in the repository refers to ADR-008, and no document recorded a decision under that number. The parking lot raised the gap at M9a (`docs/parking-lot.md`), and offered two options: restore the decision, or record that the number was left unused.
- **Decision:** The number is left unused. No decision is lost by this gap, because the decisions made around the time of M1 and M2 are recorded in ADR-006 (JWT claims and token lifetimes), ADR-007 (signing keys, refresh tokens and login protection) and ADR-009 (gateway rate limit, client address and outage behaviour).
- **Consequences:**
  - The number 008 is not reused, so any old reference to it is a reference to nothing.
  - The next ADR is ADR-026.
  - `docs/adr/README.md` lists every ADR and marks 008 as unused.
