# ADR-028: claim-service confirms the claim count before a refund

- **Status:** Accepted (2026-12-26). Amends ADR-021, decision 3.
- **Context:** Under `noRefundIfClaims`, a cancellation refunds nothing once a claim was submitted. policy-service took the count from its own `policy_claims` table, fed by `ClaimSubmitted` events. The table lags by the time an event takes to arrive, and by much more when Kafka or the relay is down. A claim submitted just before a cancellation could be missed, and the refund was then paid. ADR-021 accepted this and parked it.

## Decision

1. **claim-service answers, because it owns the claims.** policy-service calls `GET /internal/policies/{policyId}/claim-evidence` and gets `{policyId, submittedClaims}`. No service reads another's database.
2. **What counts is unchanged:** every claim that passed the hard checks and was announced with `ClaimSubmitted`, including one rejected or withdrawn later. Drafts and claims the hard checks rejected at submission do not count.
3. **A lock gives the order, not timing.** An accepted submission and the count both take the same Postgres advisory lock, keyed by policy id and held until their transaction ends. So each submission falls on one side of the count:
   - It took the lock first. The count waits for it to commit and includes it. The refund is zero.
   - The count took the lock first. The submission comes after the cancellation's decision. The refund stands, and the claim is checked like any other.
4. **The local count can only rule a refund out.** Every row in `policy_claims` is a real claim, so one row is enough to refuse. Zero rows prove nothing, so claim-service is asked. It is asked only when the answer matters: the policy is active, the snapshot has `noRefundIfClaims`, and the rule would otherwise pay.
5. **No clear answer means no cancellation.** A timeout, an error, a refused token or an unusable body gives 503 `CLAIMS_UNAVAILABLE`. The policy stays ACTIVE, no event is written and no refund is made. The holder tries again. A usable count is a whole number, zero or more; anything else, such as `0.5`, is refused and never rounded. The call has short timeouts, three attempts and its own circuit breaker. Fetching the service token has the same limits, and so has waiting for another caller's fetch.
6. **Asking is safe to repeat.** The count writes nothing in claim-service, so a retry leaves nothing behind and always gets the current number. An answer is never stored for a later attempt, because claims may arrive in between.
7. **One cancellation wins.** The `@Version` column on the policy refuses a second cancellation that ran at the same time (409 `CONFLICT`). The status, the refund and the `PolicyCancelled` row still commit together, and payment-service still allows one refund per policy.
8. **Only policy-service may ask.** claim-service's `/internal/**` needs a SERVICE token whose subject is `policy-service` (ADR-014). The gateway does not route it.

## Cover for earlier incidents

Nothing changes here. A holder can still claim after cancelling, for an incident before `cancelEffectiveDate`, and keep the refund. The refund pays back the days after that date; the claim is for a day before it. The terms still come from the snapshot taken at purchase.

## Consequences

- Cancelling a plan with `noRefundIfClaims` now needs claim-service, and auth-service when no token is cached. Other cancellations do not. If an outage lasts past midnight, the retry has a later request date, so the effective date moves and the refund is smaller; at the `noRefundAfterMonths` limit it can become zero.
- The cancellation holds a database connection during the call, as a purchase does during its payment call: usually milliseconds, about ten seconds when claim-service or auth-service accepts calls but does not answer, and about twenty if both are slow. The circuit breaker then fails later calls at once.
- **Deploy claim-service first.** Until it has the endpoint, the affected cancellations answer 503. All its instances must run this version before policy-service relies on the count, because an older instance submits claims without the lock.
- No migration and no event change. An advisory lock was chosen because claim-service may have no row for the policy yet: a claim can be submitted through the policy-service fallback before `PolicyActivated` arrives.
- A submission that lands after the count but before policy-service commits is ordered after the cancellation, although claim-service still sees the policy as ACTIVE until `PolicyCancelled` arrives. With `noticeDays` 0, a claim for an incident on the cancellation day can pass in that time. That lag of the read model existed before and is parked.

## Alternatives rejected

- **Wait a few seconds before refunding.** It narrows the gap but does not close it: an outage outlasts any wait.
- **Cancel at once and settle the refund later.** The cancellation would survive a claim-service outage, but it needs a new refund state, a job, a new event and a response with no refund amount.
- **A hold in claim-service that blocks submissions during a cancellation.** A crash would leave the hold in place, and releasing it by a timeout could let a claim through at the wrong moment.
- **claim-service reverses the refund when a late claim appears.** Money already paid would have to be taken back.
