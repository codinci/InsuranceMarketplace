# ADR-027: premium reconciliation

- **Status:** Accepted (2026-12-26). Amends ADR-021 for policies that never took effect.
- **Context:** PLAN 11 asks for a job that compares policies awaiting payment with payment-service, for the case where a customer pays but the event is lost. It was never built. Three related gaps were parked: a premium paid as its policy is cancelled for non-payment, a premium paid as its holder cancels, and a premium whose purchase failed just before its commit. In each case payment-service kept the money and only a log line said so.

## Decision

1. **policy-service drives, payment-service moves the money.** Only policy-service knows whether a policy took effect. Its job asks payment-service for unsettled premiums, compares each with its own policies and sends an answer. It already has a SERVICE token and an address for payment-service, so no new credentials or calls in the other direction are needed, and neither service reads the other's database.
2. **Every premium gets one answer, stored as `payments.settled_at`.** `GET /internal/payments/premiums/unsettled` lists the premiums without one, in id order, in pages. `PUT /internal/payments/premiums/{id}/settlement` records it. `COVERED` keeps the premium. `NOT_COVERED` expires an unpaid premium and refunds a paid one in full. Only the `policy-service` token may call either, because an answer can start a refund.
3. **How an answer is chosen:**

   | Policy | Premium paid | Premium unpaid |
   |---|---|---|
   | Awaiting payment | Activate it, then `COVERED` | Wait |
   | Cancelled before it took effect | `NOT_COVERED` | `NOT_COVERED` |
   | Active, expired, or cancelled after it took effect | `COVERED` | Log a warning, do nothing |
   | Not found, premium older than one hour | `NOT_COVERED` | `NOT_COVERED` |
   | Not found, premium younger | Wait | Wait |

   A premium whose id is not the one on the policy is logged and never settled.
4. **"Before it took effect" is read from `policyVersion`.** A purchase is version 1 and every change adds one, so a cancelled policy at version 2 was cancelled straight from PENDING_PAYMENT. The refund amount cannot tell: it is also zero when the plan refunds nothing.
5. **The refund is the whole premium,** not the plan's rule. There was no cover, so there is nothing to keep. ADR-021's rule still applies to policies that took effect.
6. **An `UNPAID` cancellation refunds at once.** That event is unambiguous, so payment-service does not wait for the job. A `CUSTOMER` cancellation with a zero refund is ambiguous and waits.
7. **Money moves at most once.** Paying, settling, applying a cancellation and retrying a refund each lock the payment row first, so they run one after another and each sees the last one's result. The unique `(reference_type, reference_id)` still allows one refund per policy. The refund's key is derived from the premium id. Callers choose their own `Idempotency-Key`, and could have used that same text, so ledger keys are unique per `key_scope`: `CLIENT` for keys from a header, `INTERNAL` for keys this service makes. Only `CLIENT` keys are looked up to replay an answer. The `PUT` is idempotent on that id, so it takes no `Idempotency-Key` header.
8. **An orphan must be an hour old.** The premium is created seconds before the purchase commits, so a young one may still get its policy. The age is `policy.reconciliation.orphan-age`.
9. **The job runs every five minutes under ShedLock** (ADR-022). Activation commits before the answer is sent. A run that stops in between is finished by the next one, which finds the policy active and answers `COVERED`. One failing premium does not hold up the rest, also when its call times out. Five calls without an answer end the run, so an outage costs seconds. The next run goes on after the last premium tried and comes round to the start, so premiums that always time out cannot starve the others. That position is kept in memory: a restart begins at the first premium again. The calls use their own client without the purchase circuit breaker, so a failing job cannot block purchases.

## Consequences

- Existing premiums have no answer yet, so the first run goes through all of them. Paid premiums stranded before this change are repaired then.
- A lost `PremiumPaid` delays cover by about five minutes instead of leading to a cancellation.
- A refund the provider declines counts as settled. It is `FAILED`, `RefundFailed` was sent, and an admin retries it (ADR-021).
- A policy's `refundAmount` still shows what the plan's rule gave. A full refund for a policy without cover is visible in the customer's payments.
- If `policy_db` is restored from an old backup, policies missing from it look like failed purchases. Only premiums not yet settled are at risk. The runbook says what to do first.
- Holding a row lock during the provider call is fine for the mock. A slow real provider would need a two-step flow (record the attempt, call, record the result) and must receive an idempotency key.

## Alternatives rejected

- **payment-service asks policy-service.** It would need its own service credentials and a call in the opposite direction, so each service would depend on the other being up.
- **Poll each PENDING_PAYMENT policy's payment.** It repairs lost events, but never sees orphans or premiums of cancelled policies.
- **Send the events again.** An event sent again can be lost again, and an orphan has no policy to react to it.
- **Reactivate a cancelled policy when its payment turns up.** The customer was told it was cancelled and may have bought another. A cancellation is final (PLAN 7).
- **A new field in `PolicyCancelled` saying whether there was cover.** It would speed up one case, but the job is needed anyway for lost events, and the event shape is expensive to change (PLAN 20.6).
