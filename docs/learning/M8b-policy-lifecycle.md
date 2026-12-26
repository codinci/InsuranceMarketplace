# M8b: cancellation, refunds, expiry and ShedLock

## What M8b delivers

- **Customer cancellation.** `POST /api/v1/policies/{id}/cancel`. An active policy becomes CANCELLED at once, with cover until the plan's notice period ends. A policy awaiting payment is cancelled with no refund (ADR-021).
- **The refund rule, as data.** `RefundRule` reads the plan's `cancellation` terms from the policy's snapshot: ACACIA refunds the unused days unless six months have passed or a claim was made, BAOBAB never refunds. Same code, different data.
- **A claim counter without a call.** policy-service reads `ClaimSubmitted` from `claim.events` into its own `policy_claims` table.
- **Refunds in payment-service.** `PolicyCancelled` now carries `refundAmount`; payment-service pays it through the mock provider, announces `RefundSucceeded` or `RefundFailed`, and an admin can retry a failed refund.
- **Expiry.** A job expires active policies the day after their end date and sends `PolicyExpired`. claim-service keeps the policy as EXPIRED and still accepts claims for incidents during cover (ADR-022).
- **ShedLock.** policy-service's two scheduled jobs take a database lock, so two instances never run the same job at once.
- **Smoke script:** cancel with a refund that is declined, an admin retry, an expiry, and the new notifications.

## New concepts

**A distributed lock (ShedLock).** `@Scheduled` runs a method on a timer inside one JVM. With two instances of the service there are two timers, so the job runs twice. ShedLock adds a row per job in a `shedlock` table. Before running, an instance tries to update that row to "locked by me until T". Only one update can succeed while the lock is live; the other instance skips its run. In Laravel this is `->onOneServer()` on a scheduled command, which uses the cache as the lock store; here the lock store is the service's own PostgreSQL database.

**`lockAtMostFor` and `lockAtLeastFor`.** The first is a safety net: if the instance holding the lock crashes, the lock frees itself after that time (10 minutes here). The second keeps the lock for a minimum time even if the job finished quickly (30 seconds), so a second instance whose timer fires a moment later does not run the job again straight away.

**Database time and time zones.** We asked ShedLock to use the database's clock (`usingDbTime`) so instances with slightly different clocks still agree. ShedLock then writes UTC times *without* a zone. Our first migration used `TIMESTAMP WITH TIME ZONE`, so PostgreSQL read ShedLock's zone-less UTC "now" as local time in a session on UTC+3 (the business zone). ShedLock's idea of "now" was then three hours behind the real lock times, and a lock that had run out still looked held. The ShedLock test caught it, and ShedLock's documented table uses plain `TIMESTAMP`. The lesson: when two systems exchange times, both must agree on whether a zone is attached.

**Annotations work through a proxy.** `@SchedulerLock` (like `@Transactional`) is applied by Spring wrapping the bean in a proxy. The lock is taken only when the call comes through that proxy, from outside the bean. That is why the tests call `expireDue(day)` directly to test the job's logic without a lock, and call `run()` to test the lock. A method calling another method of the same object skips the proxy; Laravel has no direct equivalent, but it is similar to middleware that only runs on routed requests, not when you call the controller method yourself.

**`Propagation.MANDATORY`.** `RefundService.refund(...)` must run inside a transaction that already exists, the one that also writes the inbox row in `PaymentExpiryService`. `MANDATORY` makes Spring throw if someone calls it without one, instead of quietly starting a new transaction that could commit the refund without the inbox row.

**Money division in `BigDecimal`.** `premium × unusedDays / coverDays` cannot be exact (36500 / 365 is fine, 10000 / 366 is not). `divide(divisor, 2, RoundingMode.HALF_UP)` says how many decimals to keep and how to round; without them, `divide` throws when the result has no exact decimal form. Multiply first, divide last, so the rounding happens once.

**A parameter object as a record.** The refund rule needs eight inputs. Instead of a method with eight parameters, it takes one `Cancellation` record. Eight values of similar types (three dates in a row) are easy to pass in the wrong order; a record gives the group a name and keeps the call readable. Laravel developers do the same with a small data object instead of a long argument list.

**Parameterised tests.** `@ParameterizedTest` with `@CsvSource` runs one test method once per row of data: request date, effective date, expected refund. It is the JUnit form of a PHPUnit data provider.

**Widening a CHECK constraint with Flyway.** A status or reference type is guarded by a database `CHECK (x IN (...))`. A new value means a new migration that drops the constraint and adds it again with the longer list. The Java enum alone is not enough: the database would reject the row.

**A SpotBugs heuristic.** SpotBugs decides whether a class is "mutable" partly by method names: a method starting with `set` looks like a setter. A private method named `settle` made `PaymentExpiryService` look mutable, and the listener that stores it was flagged. Renaming it was the fix, following the project rule to fix findings rather than suppress them.

## Decisions to remember

- **The service that owns the terms computes the refund.** policy-service has the plan's rule and the claim count; payment-service only moves money and never refunds more than it received.
- **Any submitted claim blocks a refund under `noRefundIfClaims`.** Counting only approved claims would allow a refund and a payout for the same period.
- **CANCELLED now, cover until the notice ends.** No pending state and no second job; claim-service already understood an effective date.
- **The refund travels in the event.** `refundAmount` is an additive field (ADR-020), so the cancellation works while payment-service is down.
- **One refund per policy** by the unique `(reference_type, reference_id)`, and the event id as the idempotency key, the same pattern as payouts.
- **The claim count can lag** by the time an event takes to arrive. Parked at M8b, closed by ADR-028: the count from events can refuse a refund, but only claim-service can confirm one. Both sides take a Postgres advisory lock for the policy (`pg_advisory_xact_lock`), a lock on a number rather than on a row, so a submission and the count cannot overlap. In Laravel terms it is close to `Cache::lock()`, except that the database releases it when the transaction ends.
- **An expired policy still covers its past.** Expiry ends cover for the future; it does not erase it.

## Self-check (answer before M9 starts)

1. A holder of an ACACIA policy that started four months ago cancels today. Their only claim was submitted and then rejected. What refund do they get, why, and which part of the system knows about the claim?
2. `PolicyCancelled` with a refund is delivered to payment-service twice with the same event id, and later once more with a new event id. How many refunds are made, and which mechanism stops each extra one?
3. Why does `RefundService.refund` use `Propagation.MANDATORY`, and what could go wrong with the default `REQUIRED` if someone later called it from a method without a transaction?
4. Two policy-service instances start at the same moment and both run the expiry job at start-up. Walk through what ShedLock does, and say why the tests call `expireDue(day)` for the job's logic but `run()` for the lock.
5. A policy's cover ended yesterday and it is now EXPIRED. The holder files a claim for an incident from last month. Does the in-force check pass, and why was expiry designed that way?

### Owner's answers and verdicts

1. **Answer:** No refund, because the ACACIA rule says under six months and policy-service knows about the claim through the `ClaimSubmitted` consumer.
   **Verdict:** Outcome correct, reason only partly right. The claim is what blocks the refund: `noRefundIfClaims` applies to any submitted claim, rejected or not, and policy-service counts it from `ClaimSubmitted`. The six-month rule runs the other way: `noRefundAfterMonths` stops refunds for requests made on or after six months, so a four-month policy would still be refundable without the claim. Answer points to the claim consumer (`policy_claims`) as the place that knows.
2. **Answer:** One refund. A repeat of the same event id is stopped by `inbox.alreadyApplied(eventId)` in `onPolicyCancelled`, and the inbox row is written in the same transaction as the refund. A new event id is stopped by the unique `(reference_type, reference_id)` constraint.
   **Verdict:** Correct on the outcome and the same-id mechanism. Refined on the second: a new event id is normally stopped by the application check in `RefundService.refund`, which looks for an existing REFUND for the policy and returns with a warning before inserting. The unique constraint is the database backstop for two transactions racing past that check, and its violation rolls the second one back. The inbox row sharing the transaction means an event is recorded only when its refund commits.
3. **Answer:** `MANDATORY` makes Spring throw when there is no transaction, so the refund cannot commit on its own. With `REQUIRED` a caller without a transaction would get a new one, and the refund row, ledger row and outbox event would commit without the inbox row. A redelivery would find no inbox entry, but the unique refund row would block a second refund.
   **Verdict:** Correct. The code writes the refund row, the ledger row (`attempt` writes it through `PaymentTransaction`) and the outbox event in the caller's transaction, as the answer says. The point is that the inbox row and the refund must commit together. The unique refund row is what stops a double refund in the half-committed case, not the inbox row, so the inbox row only stops a replay from being processed a second time.
4. **Answer:** Both instances reach `run()`, which carries `@SchedulerLock`. Each tries to update the row for that job in `shedlock`, using the database clock. One update succeeds while the lock is live and the other skips its run. The lock stays held for 30 seconds after the job ends, so a late runner doesn't rerun it. If the winner crashes, the lock frees itself after 10 minutes. The lock is taken only on calls through the Spring proxy, from outside the bean, which is why the tests call both methods.
   **Verdict:** Correct. Checked in code: `run()` is annotated `lockAtMostFor = "PT10M"` and `lockAtLeastFor = "PT30S"`, `SchedulingConfig` uses `usingDbTime()`, and the tests call `expireDue` for the logic and `run()` for the lock. The conditional update on the shared row is what makes one instance win.
5. **Answer:** The in-force check passes, as long as the incident falls between cover start and cover end. Expiry ends cover for the future but does not erase the past.
   **Verdict:** Correct. `HardChecks.policyInForce` accepts EXPIRED policies for incidents from `coverStart` up to and including `coverEnd`, and the code comment says so. The check is only one of the hard checks, so the filing deadline is still tested separately.

All five answers are in and checked. The self-check for M8b is complete.

## Later addition: premium reconciliation (ADR-027)

Events can be lost, and two things can happen at once. A job now compares the premiums in payment-service with the policies in policy-service every five minutes and repairs what does not match.

**Reconciliation.** Events keep two services in step from moment to moment. Reconciliation checks the result from time to time, without assuming that every event arrived. It must be safe to run at any moment and any number of times, so each step first looks at what is already true. In Laravel this would be a scheduled command that compares local orders with the payment provider's list.

**Pessimistic locking.** `@Version` (optimistic locking) lets two transactions work at the same time and makes the second one fail when it saves. That is too late when the work in between pays out money. `@Lock(PESSIMISTIC_WRITE)` makes the read a `SELECT ... FOR UPDATE`: the second transaction waits at the read, then sees what the first one did. Eloquent calls it `lockForUpdate()`. Use the optimistic kind when a clash is rare and harmless to repeat, and the pessimistic kind when the step must not start twice.

**Keyset pagination.** The job reads pages with `id > last seen id` instead of a page number. Settled premiums leave the list while the job is reading it, so page 2 by number would skip rows. Laravel's `chunkById` exists for the same reason.

**Testing a race without luck.** `PremiumSettlementIT` holds a payment open with a `CountDownLatch`, a gate that one thread opens for another. It checks that the refund decision waits, then opens the gate. The order is chosen by the test, not by timing.

Self-check:

1. A holder cancels a policy that awaits payment, while their payment is being processed. Which service notices that the money must go back, and why can payment-service not decide that from `PolicyCancelled`?
2. The job activates a policy and then crashes before it tells payment-service. What does the next run do, and why is there only one `PolicyActivated`?
3. Why must a premium without a policy be an hour old before it is refunded?
