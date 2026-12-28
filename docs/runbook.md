# Runbook

Operational steps for running the platform locally. Production runbook sections (key rotation, backups) are added in later milestones (PLAN 14); replaying dead letters and retrying payouts are here.

## Start and stop (local)

```bash
cp .env.example .env              # then replace every value; .env is never committed
docker compose --profile infra up -d        # Postgres, Kafka, SeaweedFS and init jobs
docker compose --profile full up -d --build # plus auth-, policy- and payment-service and the API gateway (builds the images)
docker compose --profile tools up -d        # optional: Kafka UI on http://localhost:8090
docker compose ps                           # every service should show "healthy"
docker compose --profile full down          # stop; data volumes are kept
docker compose --profile full down -v       # stop and DELETE all local data
```

Host ports (all bound to 127.0.0.1): Postgres 15432, Kafka 9094 (host listener), SeaweedFS S3 8333, the API gateway on GATEWAY_HOST_PORT (default 8080), Kafka UI 8090. Redis and the services behind the gateway are not published. Inside the compose network, Postgres is still `postgres:5432`.

The gateway's port comes from `.env`. The commands below use `$GATEWAY` for the gateway's address, so set it once per shell, after exporting `.env`:

```bash
set -a; . ./.env; set +a      # exports GATEWAY_HOST_PORT and the other values
GATEWAY="http://localhost:${GATEWAY_HOST_PORT:-8080}"
```

If `GATEWAY_HOST_PORT` is not set, the default 8080 is used. Kafka UI, SeaweedFS and the other infrastructure ports are fixed in `docker-compose.yml`, so they are written as they are.

## Before starting: port conflicts

The compose stack needs ports 15432, 8333 and 9094 free. Port 5432 is not used by compose because a locally installed PostgreSQL often already owns it.

A container left over from an earlier run can hold 8333 too. Find it with `docker ps`, and stop or remove it only after checking that its data is not needed. Old exited containers from the same project show as "orphans" in compose output; leave them unless you want to clean them up, and do not use `--remove-orphans` casually.

## Check the infrastructure

On Git Bash, prefix `docker compose exec` commands that use absolute paths with `MSYS_NO_PATHCONV=1`. Without it, Git Bash rewrites `/opt/kafka/...` into a Windows path and the command fails.

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U insurance -d postgres -At -c 'select datname from pg_database order by 1'   # five service databases
MSYS_NO_PATHCONV=1 docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list               # eight topics
curl -s http://localhost:8333/                                                # SeaweedFS S3 answers
```

## Memory

Measured in M0b with the `infra` profile and the M0b hello-service running (retired at M2). The estimate in PLAN 15 was 4-4.5 GB for the whole stack.

Reading taken at M0b on a single development machine (`docker stats --no-stream`, the `infra` profile plus the M0b hello-service, all idle after startup):

| Container | Memory used | Limit in compose |
|---|---|---|
| kafka (KRaft, 8 topics) | 397 MiB | 768 MiB |
| hello-service (retired at M2; Spring Boot 4, `-Xmx256m`) | 147 MiB | 384 MiB |
| seaweedfs | 62 MiB | 512 MiB |
| postgres (5 databases) | 37 MiB | 256 MiB |
| **Total** | **about 644 MiB** | |

Reading taken at M4b with the `full` profile, idle after a smoke run (`docker stats --no-stream`): api-gateway 246 MiB, auth-service 331 MiB, policy-service 382 MiB, payment-service 304 MiB, kafka 414 MiB, seaweedfs 122 MiB, postgres 89 MiB, redis 15 MiB, about 1.9 GiB in all. policy-service was close to its 384 MiB limit, so its limit is now 512 MiB (heap unchanged at 256m). No container was killed for memory.

Extrapolation (rough): six Spring services at about 150 MiB each, plus Kafka, Postgres and SeaweedFS, comes to about 1.5 GiB at idle. Real services with JPA and Kafka clients will use more, so budget 2-3 GiB under load. That is well below the 4-4.5 GB estimate in PLAN 15. Recalibrate with the auth-service reading at M1, when the first real service exists.

## Auth-service (M1)

**Signing key (ADR-007).** The service will not start without `AUTH_JWT_PRIVATE_KEY_BASE64` in `.env`. Generate it once and keep it in the password manager as well, because losing it signs every user out:

```bash
TMPK=$(mktemp)
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMPK"
openssl pkcs8 -topk8 -nocrypt -in "$TMPK" -outform DER | base64 -w0   # paste the one-line result after the = sign
rm -f "$TMPK"
```

**First platform admin.** Set `AUTH_SEED_PLATFORM_ADMIN_EMAIL` and `AUTH_SEED_PLATFORM_ADMIN_PASSWORD` (at least 12 characters) before the first start. The account is created only if that email does not exist yet, so restarts never change its password. To change the password, sign in as that admin and use a future password-change endpoint, or stop the service and update the account in the database.

**Check the service:**

```bash
docker compose --profile full up -d --build api-gateway   # also starts redis and auth-service (depends_on)
curl -s "$GATEWAY/actuator/health"
curl -s "$GATEWAY/.well-known/jwks.json"                 # the public key, kid "auth-key-1"
scripts/smoke.sh                                         # register, login, refresh, reuse, staff, JWKS
```

Swagger UI, aggregated through the gateway (lists the auth-service API): `$GATEWAY/swagger-ui.html`.

**Rotate the signing key (overlap, ADR-007):**
1. Generate a new key (above) and give it a new `AUTH_JWT_KEY_ID`, for example `auth-key-2`.
2. Publish the old public key for verification only. Its base64 X.509 public key is `openssl pkey -in old.pem -pubout -outform DER | base64 -w0`. Set `AUTH_JWT_ADDITIONAL_PUBLIC_KEYS_0_KEY_ID=auth-key-1` and `AUTH_JWT_ADDITIONAL_PUBLIC_KEYS_0_PUBLIC_KEY_BASE64=<that value>`.
3. Set the new `AUTH_JWT_PRIVATE_KEY_BASE64` and `AUTH_JWT_KEY_ID`, then restart auth-service.
4. Wait at least 15 minutes (the access-token lifetime), then remove the overlap variables and restart again.

**Run the auth tests and the contract check:** `./mvnw -pl auth-service -am verify`. The OpenAPI snapshot test compares the generated spec with `docs/openapi/auth-service.json`. When an API change is intended, regenerate it with `OPENAPI_UPDATE=1 ./mvnw -pl auth-service -am verify`, review the diff, and commit the file.

## Catalogue and onboarding an insurer (M3b)

policy-service seeds two fictional insurers (ACACIA, BAOBAB) with two plans each on start. Browse them without a token:

```bash
curl -s "$GATEWAY/api/v1/insurers"
curl -s "$GATEWAY/api/v1/insurers/ACACIA/plans"
curl -s "$GATEWAY/api/v1/plans?size=100"    # every insurer's plans on sale, in one list
```

**Onboard an insurer with a plan document** (docs/catalogue-schema.md, "Importing and publishing"). `$TOKEN` is a platform admin's access token from `/api/v1/auth/login`:

1. Write the plan document, with fictional names and figures only. Never copy brochure text into the repository.
2. Create the insurer: `curl -s -X POST "$GATEWAY/api/v1/admin/insurers" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"code":"NEWCO","name":"New Co"}'`. Note the returned `id`.
3. Dry run until it passes: `curl -s -X POST "$GATEWAY/api/v1/admin/insurers/$ID/plans/import?dryRun=true" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' --data-binary @plan.json`. A 422 lists every problem in `errors`.
4. Import without `dryRun`, then publish: `curl -s -X POST "$GATEWAY/api/v1/admin/plans/$PLAN_ID/publish" -H "Authorization: Bearer $TOKEN"`.
5. Create the insurer's first admin in auth-service (`POST /api/v1/admin/users` with `"role":"ADMIN"` and `"insurerId": "$ID"`). That admin manages the insurer's plans from then on.

To make a plan part of the local seed instead, add it under `policy-service/src/main/resources/catalogue-seed/<insurer>/` together with an expected-premium case in `seed-premiums.json`; the build fails otherwise.

**Change a published plan:** import the same document with the next `version` number and publish it. The old version is retired automatically; its terms never change.

## Policies and the field encryption key (M4a)

policy-service encrypts the national ID with a key from `.env` (D37, ADR-012) and refuses to start without it. Generate one per environment and never commit it:

```bash
echo "POLICY_FIELD_KEY_BASE64=$(openssl rand -base64 32)" >> .env
echo "POLICY_FIELD_KEY_ID=policy-key-1" >> .env
```

Keep the key with the data: losing it makes the stored national IDs unreadable. Changing it needs a rotation (ADR-012), not a simple replacement.

Buying a policy locally (`$TOKEN` is a customer's access token): `PUT /api/v1/me/profile`, then `POST /api/v1/quotes` with a plan id from `GET /api/v1/insurers/ACACIA/plans`, then `POST /api/v1/policies` with the quote id. `scripts/smoke.sh` runs this flow. The policy stays `PENDING_PAYMENT` until it is paid (next section).

## Payments, events and service tokens (M4b)

**The flow.** `POST /api/v1/policies` creates the policy and, in the same request, its premium in payment-service (`paymentId` in the response). The customer pays with `POST /api/v1/payments/{paymentId}/pay` and an `Idempotency-Key` header; the mock provider succeeds unless the body is `{"simulate":"FAIL"}`. payment-service publishes `PremiumPaid` on `payment.events`, policy-service activates the policy and publishes `PolicyActivated` on `policy.events`. Activation is asynchronous: poll `GET /api/v1/policies/{id}`, it normally takes one to two seconds. A policy unpaid after 24 hours is cancelled (`PolicyCancelled`, reason `UNPAID`) and its payment expires.

**Listing payments.** A customer reads every premium, claim payout and refund of theirs at `GET /api/v1/payments/mine?page=0&size=20`, newest first. `GET /api/v1/payments?referenceId=<policy or claim id>` still returns the payments of one policy or claim.

**Service secret (ADR-014).** policy-service gets a short-lived `SERVICE` token from auth-service with a shared secret. Both read `SERVICE_SECRET_POLICY_SERVICE` from `.env`; set it once to a long random value:

```bash
echo "SERVICE_SECRET_POLICY_SERVICE=$(openssl rand -hex 24)" >> .env
```

Without it, auth-service refuses the token request and every purchase answers 503 `PAYMENT_UNAVAILABLE`. To change it, update `.env` and restart both services; tokens already issued stay valid for at most five minutes.

**A throwaway `.env`.** `bash scripts/make-env.sh > .env` writes one with fresh random values (CI uses it). Never use it for anything you keep: a new signing key signs every user out, and a new field key makes stored national IDs unreadable.

**Look at the events.** Kafka UI (`docker compose --profile tools up -d`, http://localhost:8090), or from the shell:

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic policy.events --from-beginning --timeout-ms 8000
```

Use `payment.events` for the payment side and `<topic>.DLT` for messages a consumer gave up on. Unsent events wait in each service's `outbox_events` table (`published_at` is null); applied ones are in `processed_events`.

**Replaying a dead letter** (ADR-019). Fix the cause first: a message that still fails goes straight back to the DLT. Then start the service that owns the failed consumer once with the dead-letter topics to replay, for example `docker compose run --rm -e MESSAGING_DLT_REPLAY_TOPICS=payment.events.DLT policy-service` (several topics are comma-separated; `MESSAGING_DLT_REPLAY_MAX` limits how many per topic, default 100). The log says `Replayed N message(s) from <topic>`. Each message goes back to its original topic with its key, once: a second run finds nothing new. The inbox makes a replay of an already applied event harmless. Remove the variable afterwards; without it a start never replays anything. To replay the same messages again on purpose, reset the offsets of the group `<service>-dlt-replay`.

**The full gate starts the stack.** `scripts/verify.sh` builds the images, starts the `full` profile, waits until the gateway is healthy and runs `scripts/smoke.sh`. If the stack was not running before, it is stopped again at the end (data volumes are kept).

## Claims: the policy read model (M5a)

**The secret.** claim-service gets its own SERVICE token from auth-service, with `SERVICE_SECRET_CLAIM_SERVICE` from `.env`. Set it once, the same way as the policy secret:

```bash
echo "SERVICE_SECRET_CLAIM_SERVICE=$(openssl rand -hex 24)" >> .env
```

Without it, the fallback answers 503 `POLICY_UNAVAILABLE` whenever the read model does not have the policy. The read model itself does not need it.

**Where a policy is answered from.** `GET /api/v1/claims/policies` lists only what the read model holds (activated or cancelled policies). `GET /api/v1/claims/policies/{id}` answers from the read model, or asks policy-service when the event has not arrived yet.

**If a bought policy is missing from the claim list.** Check, in order: that `policy.events` has the `PolicyActivated` message for it (Kafka UI or the console consumer above); that claim-service has not moved it to `policy.events.DLT` (an unknown type); that the message is not older than the stored version (the log says "not newer than version"); and the consumer group `claim-service` lag. A policy that is still `PENDING_PAYMENT` is not expected in the list.

**A 503 with Retry-After: 30.** policy-service did not answer (down, timing out, or refusing the token). The circuit breaker opens after repeated failures and stays open for 30 seconds, so customers get the fast 503 until it closes again. The log line "policy-service lookup failed" shows the cause.

## Claims and documents (M5b)

**Storage.** Claim documents live in the private `insurance-documents` bucket on SeaweedFS, under random keys (`claims/<uuid>`). claim-service uses `S3_ACCESS_KEY` and `S3_SECRET_KEY` from `.env`, the same pair the bucket is created with, and refuses to start without them. Uploads go to `http://seaweedfs:8333` on the compose network. Download links are presigned against `CLAIM_STORAGE_PUBLIC_ENDPOINT` (the host's `localhost:8333` by default) and expire after five minutes.

**Limits.** A document is 10 MB at most and must be a PDF, JPEG or PNG whose first bytes match its declared type. A claim holds at most 10 documents, and only a draft takes new ones.

**A claim the checks reject.** `POST /api/v1/claims/{id}/submit` runs the hard checks at once. A failing claim is `REJECTED` with `rejectionReason` set to the first failing rule (for example `POLICY_IN_FORCE`, `WAITING_PERIOD_ELAPSED` or `REQUIRED_DOCUMENTS`). The response lists every check. The history shows the rejection with the actor `SYSTEM`. Nothing is sent to `claim.events` for a rejected claim.

**Looking at a submission.** The accepted claims appear on `claim.events` as `ClaimSubmitted`, after the outbox relay has sent them. Unsent rows wait in `outbox_events` as before.

**Orphaned documents.** If the database write fails after an upload, the object stays in the bucket with no row pointing at it. Nothing reads it; the lifecycle job (M8) will remove such objects.

## Reviewing claims (M6)

**Who can do what.** An adjuster or an insurer admin works on the claims of the insurer in their token. A platform admin (an ADMIN with no insurer) works on every insurer's. The queue is `GET /api/v1/claims/queue`, flagged claims first. A claim of another insurer answers 404, like one that does not exist. An adjuster token with no `insurerId` is refused with `STAFF_SCOPE_MISSING`; create staff through the admin endpoint with an insurer. Nobody reviews a claim they filed themselves.

**The thresholds are configuration** in claim-service, set by environment variables or properties: `claim.review.approval-threshold` (KES 50,000: above it only an admin approves), `claim.review.high-amount-flag` (KES 100,000), `claim.review.early-cover-days` (30), `claim.review.frequent-claims-count` (3) and `claim.review.frequent-claims-days` (30). Changing one needs a restart.

**What approval does.** `POST /api/v1/claims/{id}/approve` evaluates the policy's limits again, refuses more than the payable amount, and reserves the approved amount in the same transaction as the status change. The body is optional: leave the amount out to approve the full payable amount. A smaller amount needs a reason.

**Refusals you may see.** `COUNT_LIMIT_REACHED` and `LIMIT_EXHAUSTED` (422): nothing can be paid under the limits, so reject the claim with a reason. `ADMIN_APPROVAL_REQUIRED` (403): the amount is above the threshold. `CONFLICT` (409): another approval changed the same limit at the same moment; retry.

**The audit log.** Every staff action writes one structured line on the logger named `audit`, with `action`, `outcome` (`SUCCESS`, `REFUSED` or `ERROR`), `code`, `claimId`, `actorId`, `role` and `insurerId`. It never holds names, the reviewer's typed text or request bodies. Find a refused action with `docker compose logs claim-service | grep '"logger_name":"audit"'`.

**Limits on the totals.** Running totals are in `benefit_utilisation` and what each claim reserved is in `claim_reservations` (claim_db). A reservation stays in place while a claim is PAYOUT_FAILED, because the money is still owed (ADR-018). `UtilisationService.release` can give a reservation back, but nothing calls it yet; it is parked.

## Password reset (ADR-030)

**It is off by default.** Both endpoints answer 503 `PASSWORD_RESET_UNAVAILABLE`. To try it locally, set `AUTH_PASSWORD_RESET_DELIVERY=sandbox` in `.env` and start the stack with the mail profile:

```bash
docker compose --profile full --profile mail up -d
```

Ask for a link, then open the mailbox at http://localhost:18025 (`MAILPIT_HOST_PORT` changes the port). Use fictional addresses. Mailpit keeps mail in memory and forwards nothing. The link opens the frontend at `AUTH_PASSWORD_RESET_LINK` (default `http://localhost:5173/`).

**auth-service does not start and names `auth.password-reset`.** The mail host must be `localhost` or `mailpit`, and the link must be a plain web address. This is deliberate: no setting can send real mail.

**No message arrived.** The answer is 202 whether or not a customer has that email, so check the address first. Staff accounts get no message. `A password reset link could not be sent` in the auth-service log means Mailpit is not reachable; start the mail profile and ask again. An email can ask three times in 15 minutes.

**After a reset** every earlier login ends when its access token expires, at most 15 minutes later.

## Browser sessions (ADR-032)

A frontend on the gateway's origin logs in at `POST /api/v1/auth/session`. The refresh token is only in the `refresh_session` cookie, and the page gets a new access token from `POST /api/v1/auth/session/refresh` when it loads. API clients keep using `/login`, `/refresh` and `/logout`.

**Try it.** curl needs the header that a browser app sends:

```bash
curl -s -c jar.txt -X POST "$GATEWAY/api/v1/auth/session" -H 'X-Session-Request: 1' -H 'Content-Type: application/json' -d '{"email":"...","password":"..."}'
curl -s -b jar.txt -c jar.txt -X POST "$GATEWAY/api/v1/auth/session/refresh" -H 'X-Session-Request: 1'
curl -s -b jar.txt -X DELETE "$GATEWAY/api/v1/auth/session" -H 'X-Session-Request: 1'; rm jar.txt
```

The cookie is `Secure`. Use `http://localhost`, not `127.0.0.1`, when the client insists on that.

**A reload signs the customer out, locally.** The browser did not keep the cookie. Open the app at `http://localhost`, not at an address of the network. If the browser refuses `Secure` cookies on localhost, as Safari may, set `AUTH_SESSION_COOKIE_SECURE=false` in `.env` and recreate auth-service. Never do that on a deployed system.

**403 `CSRF_REJECTED`.** The call came without `X-Session-Request` or from another origin. The frontend must be served from the same origin as `/api`, or proxy it. Listing the origin in `GATEWAY_CORS_ALLOWED_ORIGINS` does not help, by design.

**Upgrading.** Deploy auth-service and the gateway before a frontend that uses these endpoints. Migration V4 adds one empty column, and existing logins continue.

## Payouts (M7)

**The flow.** Approving a claim leaves it PAYOUT_PENDING. payment-service pays it through the mock provider and claim-service moves it to PAID, normally within one or two seconds. If the claim stays PAYOUT_PENDING, check that payment-service is running and look in `claim.events.DLT` and `payment.events.DLT`.

**Find a payout.** As an admin (an insurer admin sees their own insurer's, a platform admin sees all): `GET /api/v1/payments/payouts?claimId=<claim id>`. To find claims whose payout failed: `GET /api/v1/claims/queue?status=PAYOUT_FAILED`.

**Retry a failed payout.** `POST /api/v1/payments/{paymentId}/retry-payout` with an `Idempotency-Key` header (a new value for each attempt; repeating a value returns the first result). Only a payout in FAILED can be retried (`PAYOUT_NOT_RETRYABLE`, 409). A successful retry moves the claim to PAID. A payout of another insurer answers 404. Adjusters cannot retry.

**The mock provider and failures.** payment-service property `payments.mock.payout-decline-payees` (environment variable `PAYMENTS_MOCK_PAYOUT_DECLINE_PAYEES`, comma-separated holder ids) makes the mock decline payouts to those customers. It is empty in normal use. The smoke script sets it for one customer to prove the failure and retry path, then clears it.

**Replaying a dead letter.** As for premiums (see Payments above): fix the cause, then run the replay for the service that failed (ADR-019). The inbox and the unique payout row make a repeat harmless.

## Notifications and email (M8a, ADR-033)

**What it does.** notification-service reads `user.events`, `policy.events`, `payment.events` and `claim.events` and writes one row per event in `notification_log` (database `notification_db`). That row is the customer's inbox message. A customer reads their own notifications at `GET /api/v1/notifications?page=0&size=20` through the gateway, newest first (ADR-031). Staff have no inbox.

**Look at what was sent:**

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U insurance -d notification_db -c "SELECT type, recipient_user_id, subject, sent_at FROM notification_log ORDER BY sent_at DESC LIMIT 20"
```

**If a customer says they got nothing.** Check, in order: that the event exists on its topic (see "Look at the events" above); that `docker compose logs notification-service` has a line `Notification ... added to the inbox of user ...` for it; a line `names no recipient` means the event is from before M8a and has no holder id (nothing to send); the `<topic>.DLT` topic for a message the service gave up on, then replay it (ADR-019). An event applied twice shows once in `notification_log`, because the event id is unique.

**A new consumer reads history.** On first start, notification-service reads each topic from the beginning, so it adds an inbox message for every old event that names a customer. Events from before M8a are skipped. Events older than 24 hours are never emailed.

**Email is off by default.** The inbox works the same either way. To try it locally, set `NOTIFICATION_EMAIL_DELIVERY=sandbox` in `.env` and start the stack with the mail profile:

```bash
docker compose --profile full --profile mail up -d
```

Emails go to the Mailpit mailbox at http://localhost:18025, as password reset links do, and nowhere else. Use fictional addresses. Each one says which part of the account has news and links to the inbox at `NOTIFICATION_EMAIL_LINK` (default `http://localhost:5173/`). Only messages that reach the inbox after email was turned on are emailed.

**Look at the emails.** `SENT` means the mail server accepted it, not that anyone received it. `EXPIRED` means it could not be sent within 24 hours of its event.

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U insurance -d notification_db -c "SELECT n.type, d.status, d.attempts, d.next_attempt_at, d.sent_at FROM email_deliveries d JOIN notification_log n ON n.id = d.notification_id ORDER BY n.sent_at DESC LIMIT 20"
```

**An email stays `PENDING`.** With attempts, the mail server refused it or is down: the log has `The email for notification ... was not sent` with the kind of failure. Start the mail profile; the next try comes within 15 minutes. With no attempts, the customer's address is missing. Look for their id in `customer_contacts`, for a `no address` line in the log, and for their registration in `user.events` or `user.events.DLT`.

**notification-service does not start and names `notification.email`.** The mail host must be `localhost` or `mailpit`, and the link must be a plain web address. This is deliberate: no setting can send real mail.

**Upgrading a stack that has customers.** On its first start after the upgrade, auth-service sends every customer's registration once more, so that notification-service learns the addresses. Nobody is emailed about it. Upgrade both services together: Kafka keeps these events for 7 days by default.

## Cancellation, refunds and expiry (M8b)

**Cancel a policy.** The holder calls `POST /api/v1/policies/{id}/cancel`. An active policy becomes CANCELLED at once, with cover until the plan's notice period ends (`cancelEffectiveDate`, the first day without cover) and a `refundAmount` from the plan's rule. A policy awaiting payment is cancelled with no refund. A second cancellation answers 409 `POLICY_NOT_CANCELLABLE`; a notice period that would end after the cover answers 422 `NOTICE_PAST_END`.

**Why a refund is zero.** The rule is data in the plan (`cancellation.refund`, copied into the policy's terms): `NONE` never refunds; `PRO_RATA` refunds the unused days unless the request came `noRefundAfterMonths` or more after the start, or `noRefundIfClaims` is set and a claim was submitted. policy-service asks claim-service for the count when the holder cancels (ADR-028). The claims it has heard of through events are in `policy_claims` (database `policy_db`); a very recent one may arrive there after the cancellation:

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U insurance -d policy_db -c "SELECT claim_id, submitted_at FROM policy_claims WHERE policy_id = '<policy id>'"
```

**Find and retry a refund.** As an admin: `GET /api/v1/payments/refunds?policyId=<policy id>`, then `POST /api/v1/payments/{paymentId}/retry-refund` with an `Idempotency-Key` header. Only a FAILED refund can be retried (`REFUND_NOT_RETRYABLE`, 409); another insurer's refund answers 404. payment-service property `payments.mock.refund-decline-holders` (environment variable `PAYMENTS_MOCK_REFUND_DECLINE_HOLDERS`) makes the mock decline refunds to those holders; it is empty in normal use and the smoke script sets it for one customer.

**Expiry.** The expiry job in policy-service expires ACTIVE policies the day after their end date and sends `PolicyExpired`. It runs at start-up and then every `POLICY_EXPIRY_CHECK_DELAY_MS` milliseconds (default one hour). claim-service keeps an expired policy and accepts claims for incidents during its cover.

**A customer paid but has no cover and no refund (ADR-027).** The reconciliation job in policy-service repairs this by itself. It runs at start-up and then every `POLICY_RECONCILIATION_CHECK_DELAY_MS` milliseconds (default five minutes), so first wait for one run. A premium without a policy is left alone until it is `POLICY_RECONCILIATION_ORPHAN_AGE` old (default `PT1H`). Keep that far longer than a purchase can take: a shorter value could refund a purchase that is still being saved. To list the paid premiums nobody has answered for:

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U insurance -d payment_db -c "SELECT id, reference_id, created_at FROM payments WHERE reference_type = 'POLICY' AND status = 'SUCCEEDED' AND settled_at IS NULL ORDER BY created_at"
```

If a row stays there, look in the policy-service log for its id. `stopped early` means payment-service or auth-service could not be reached. `No answer for premium` means that one call timed out; after five of them the run stops, and the next run goes on from there. `could not be reconciled` names the error. `is not the one policy`, or `was listed as unpaid` run after run, means the two databases disagree; the job never moves money then, so a person has to decide. A refund the provider declined is settled as far as this job is concerned: retry it as an admin, as above.

**Before restoring `policy_db` from a backup, stop policy-service** and set `POLICY_RECONCILIATION_CHECK_DELAY_MS` and `POLICY_RECONCILIATION_ORPHAN_AGE` high enough to investigate first. Policies missing from the backup look like failed purchases, and their unsettled premiums would be refunded.

**Scheduled jobs and ShedLock (ADR-022).** The unpaid-policy, expiry and premium reconciliation jobs take a lock in the `shedlock` table of `policy_db` before they run, so with two policy-service instances only one runs a job at a time. To see who holds a lock:

```bash
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U insurance -d policy_db -c "SELECT name, lock_until, locked_at, locked_by FROM shedlock"
```

Times are UTC. A lock frees itself at `lock_until` (at most ten minutes after a crash), so a stuck row needs no manual fix.

## Security checks (M9a)

**API docs are public (ADR-023).** Swagger UI and the OpenAPI specs are served in every environment, so a reviewer can read the API by running it. A real deployment that wants them hidden needs a change to the security configuration and the gateway's `permitAll` rules. That switch is not built yet.

**Find where an error code is defined.** Each service's `ErrorCode` enum lists its own codes, and `docs/error-codes.md` lists every code and its meaning. Framework failures (malformed JSON, an unknown path, a wrong method) use the shared codes listed under "Shared codes" in that file, from `CommonErrorHandler` in common-starter.

**Check which routes need a token.** Each service's `src/test/resources/security/routes.txt` lists every route with the roles allowed, and `RouteAccessIT` fails when that list and the app disagree. When you add an endpoint, add its line to the file in the same change.

**Find document downloads in the logs.** Each download writes one line on the `audit` logger with `event=document_download`, the claim id, the document id, the actor id and the role. The download link is never logged, so the line is safe to keep.

**Logs never carry personal data (tested).** A national ID, phone, password, email or request body must not appear in a log line. `LogSafetyIT` checks registration, login and a profile save. Keep personal data out of exception messages too, because an unexpected error is logged with its stack trace.

## Quality gates (M9b)

**CI runs the gate in parallel (ADR-029).** `scripts/verify.sh` with no argument runs everything in order; run that locally. CI runs its stages on separate runners: `verify.sh maven <modules>`, `verify.sh static`, `verify.sh scan` and `verify.sh smoke`. When `Full gate (scripts/verify.sh)` fails, its log names the stage; open that job for the cause. After adding a module, add it to one `modules:` group in `.github/workflows/ci.yml` and to the build stage of every Dockerfile; `scripts/check-ci.sh` fails while a module is in no group or the build stages differ. `verify.sh maven` installs the common modules' snapshot jars into the local Maven repository.

**Coverage (ADR-024).** Every module must reach 85% line coverage. The `rules`, `statemachine`, `adjudication` and `rating` packages must reach 90% line and 85% branch. A failure names the module or package and the figure. To see the numbers, open `<module>/target/site/jacoco/index.html` after `./mvnw verify`.

**Dependency scan (ADR-025).** `scripts/verify.sh` runs the OWASP scan when `NVD_API_KEY` is set. CI needs that key as a repository secret named `NVD_API_KEY`; without it the CI run fails by design. Locally, without the key, the scan is skipped with a message. The scan fails at CVSS 7 or higher. A finding is fixed by upgrading the dependency. If it does not apply, add a suppression to `config/owasp-suppressions.xml` with the CVE id, the reason and the decision-maker, and record it in an ADR.

**Load smoke.** `scripts/load-smoke.sh` runs after the smoke script against the running stack. It sends 200 parallel reads to the catalogue through the gateway and checks budgets: no 5xx or connection failure, only 200 and 429 answers, a p95 latency under 1000 ms, and at least one 200. A 429 is the gateway's rate limit (2 requests a second, bursts of 100) working as designed. It calls the port in `GATEWAY_HOST_PORT` (from the environment, then `.env`, then 8080); `verify.sh` passes the address compose published. To change the budgets for one run, set `LOAD_REQUESTS`, `LOAD_PARALLEL` or `LOAD_P95_MS`.

## Troubleshooting

- **A service shows "unhealthy" or "starting" for a long time:** `docker compose logs <service>`. Kafka and SeaweedFS can take 30-60 seconds on first start.
- **`port is already allocated`:** another container holds the port. `docker ps --format '{{.Names}} {{.Ports}}'` shows which one.
- **Kafka topics missing:** the `kafka-topics` job runs once. Check its output with `docker compose logs kafka-topics`. policy-service and payment-service start only after it has finished.
- **Purchase answers 503 `PAYMENT_UNAVAILABLE`:** payment-service is down, or auth-service refused the service token (check `SERVICE_SECRET_POLICY_SERVICE`). After several failures the circuit breaker stays open for 30 seconds and purchases fail at once; they recover on their own once payment-service is back. Nothing is saved and the quote stays open.
- **A cancellation answers 503 `CLAIMS_UNAVAILABLE`:** the plan refunds only when there are no claims, and claim-service or the service token is unavailable. Nothing was cancelled. Bring claim-service back and cancel again; the circuit breaker recovers within 30 seconds. When upgrading, deploy claim-service before policy-service.
- **A paid policy stays `PENDING_PAYMENT`:** check `docker compose logs policy-service` for a warning about the `PremiumPaid` event, then the `payment.events.DLT` topic and the payment-service `outbox_events` table.
- **Disk full:** Docker keeps images and build cache. `docker system df` shows usage. Prune only after checking which images other projects use.
