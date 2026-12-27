# Mini Insurance Platform

Spring Boot microservices for a multi-insurer medical insurance marketplace. Customers browse plans, get a quote, buy a policy, pay premiums, file claims and receive payouts. The platform is split into an API gateway and five services (auth, policy, payment, claim, notification), with shared modules for event contracts, starter code and messaging. The working rules for coding agents, including the quality gates and the domain rules, are in [CLAUDE.md](CLAUDE.md).

## Requirements

- **Java 21** (`java.version` in [pom.xml](pom.xml)). Maven comes with the wrapper (`./mvnw`).
- **Docker**: for the compose stack, for the Testcontainers tests, and for the Hadolint step in [scripts/verify.sh](scripts/verify.sh), which runs `hadolint/hadolint:v2.12.0` in a container.
- **A POSIX shell**: the scripts are bash. Git Bash works on Windows.
- **openssl and curl**: used by `scripts/make-env.sh` and the smoke scripts.

## Setup

```bash
bash scripts/setup-hooks.sh   # sets core.hooksPath to .githooks; the pre-commit hook runs spotless, compile and unit tests of the changed modules
cp .env.example .env          # then replace every value in .env
```

For a throwaway `.env` with fresh random values, run `bash scripts/make-env.sh > .env`. Do not keep those values; see [docs/runbook.md](docs/runbook.md).

`.env` is git-ignored. `.env.example` is committed and lists every variable. The names and purposes are below; never commit real values.

| Variable | Purpose |
|---|---|
| `POSTGRES_PASSWORD` | Password for the Postgres container. |
| `S3_ACCESS_KEY`, `S3_SECRET_KEY` | Credentials for SeaweedFS, which stores claim documents through the S3 API. |
| `GATEWAY_HOST_PORT` | Host port for the API gateway. Defaults to `8080`. |
| `AUTH_JWT_PRIVATE_KEY_BASE64` | auth-service signing key, PKCS#8 DER in base64. The service will not start without it. See the runbook, "Auth-service (M1)". |
| `AUTH_SEED_PLATFORM_ADMIN_EMAIL`, `AUTH_SEED_PLATFORM_ADMIN_PASSWORD` | The first platform admin, created on first start when the email does not exist yet. |
| `REDIS_PASSWORD` | Password for the Redis instance behind the gateway's rate limits. |
| `POLICY_FIELD_KEY_BASE64`, `POLICY_FIELD_KEY_ID` | Key that encrypts national IDs at rest (ADR-012). Losing it makes the stored IDs unreadable. |
| `SERVICE_SECRET_POLICY_SERVICE`, `SERVICE_SECRET_CLAIM_SERVICE` | Shared secrets that policy-service and claim-service use to get SERVICE tokens from auth-service (ADR-014). |

## Running the stack

```bash
docker compose --profile infra up -d          # Postgres, Kafka (KRaft), SeaweedFS, Redis, and the one-shot setup containers
docker compose --profile full up -d --build   # adds the five services and the API gateway
docker compose --profile infra --profile tools up -d   # optional: Kafka UI on 127.0.0.1:8090, alongside the infrastructure
```

The gateway is the only service with a host port for the application. It listens on `http://localhost:${GATEWAY_HOST_PORT:-8080}`. Set `GATEWAY_HOST_PORT` in `.env` if another program uses 8080.

The infrastructure containers also publish ports on `127.0.0.1`: Postgres on `15432`, Kafka on `9094`, and SeaweedFS on `8333`. See [docs/runbook.md](docs/runbook.md) for port conflicts, checks and troubleshooting.

Swagger UI, aggregated through the gateway, is at `http://localhost:${GATEWAY_HOST_PORT:-8080}/swagger-ui.html`. It uses the gateway's host port, so it follows `GATEWAY_HOST_PORT` too.

The catalogue is public: `GET /api/v1/insurers` and `GET /api/v1/plans/**` need no token (see `GatewaySecurityConfig`). Writes need a token.

Two scripts need a running stack:

- `scripts/smoke.sh` registers a customer, buys a policy, pays for it and waits for `ACTIVE`. It reads `AUTH_SEED_PLATFORM_ADMIN_EMAIL` and `AUTH_SEED_PLATFORM_ADMIN_PASSWORD` from `.env`.
- `scripts/load-smoke.sh` runs parallel public reads and checks budgets, not throughput.

## Build, test and quality

```bash
./mvnw -B verify                      # build and all checks for every module
bash scripts/verify.sh                # the full gate, as CI runs it (see below)
./mvnw -pl api-gateway -am verify     # one module and the modules it needs
./mvnw spotless:apply                 # format Java
```

`scripts/verify.sh` runs, in order: a check of the CI setup and Hadolint on each Dockerfile, the Maven build (`clean verify`), the OWASP dependency scan (only when `NVD_API_KEY` is set; CI fails without it), the full compose stack with `smoke.sh`, and `load-smoke.sh`. It needs Docker and enough memory for the full stack.

The build enforces these gates, all in the root [pom.xml](pom.xml):

- **Formatting and static analysis**: Spotless (google-java-format), Checkstyle (`config/checkstyle.xml`), SpotBugs and the Maven Enforcer.
- **Coverage (JaCoCo)**: each module's line coverage must be at least **85%** (`coverage.line.minimum`, ADR-024; this raised the 70% floor of ADR-004). The `rules`, `rating`, `statemachine` and `adjudication` packages, wherever a module has them, must reach at least **90% line** and **85% branch** coverage.
- **Dependency scan (OWASP dependency-check 13.0.0)**: runs under `-Powasp`. Fails at CVSS **7** or higher. Suppressions are in `config/owasp-suppressions.xml` (ADR-025).

CI runs the same stages of `scripts/verify.sh` on separate runners, with the `NVD_API_KEY` repository secret for the scan (see `.github/workflows/ci.yml` and [ADR-029](docs/adr/ADR-029-parallel-ci.md)). The check `Full gate (scripts/verify.sh)` passes only when every stage did.

## Services and architecture

| Module | Role | Published port | Produces | Consumes |
|---|---|---|---|---|
| `api-gateway` | Spring Cloud Gateway: routes, JWT checks, rate limits, CORS, aggregated Swagger. `/internal/**` is never routed. | `127.0.0.1:${GATEWAY_HOST_PORT:-8080}` | none | none |
| `auth-service` | Registration, login, refresh tokens, JWKS, staff accounts, service tokens. | not published | `user.events` (`UserRegistered`) | none |
| `policy-service` | Catalogue (insurers, plans, import), quotes, policies, expiry, unpaid-policy and premium reconciliation jobs. | not published | `policy.events` (`PolicyActivated`, `PolicyCancelled`, `PolicyExpired`) | `payment.events` (`PremiumPaid`, `PremiumFailed`), `claim.events` (`ClaimSubmitted`) |
| `payment-service` | Mock checkout, premiums, payouts and refunds, through a mock provider. | not published | `payment.events` (`PremiumPaid`, `PremiumFailed`, `PayoutSucceeded`, `PayoutFailed`, `RefundSucceeded`, `RefundFailed`) | `policy.events` (`PolicyCancelled`), `claim.events` (`ClaimApproved`) |
| `claim-service` | Claim drafts, documents, automatic checks, adjudication, the payout outcome. | not published | `claim.events` (`ClaimSubmitted`, `ClaimInfoRequested`, `ClaimApproved`, `ClaimRejected`) | `policy.events` (`PolicyActivated`, `PolicyCancelled`), `payment.events` (`PayoutSucceeded`, `PayoutFailed`) |
| `notification-service` | Writes a notification log row for each event it can address. No public API. | not published | none | all four topics |
| `common-events` | Event envelope and payload records (ADR-005). No runtime code. | n/a | n/a | n/a |
| `common-starter` | Shared error format, correlation IDs, logging, role constants. No domain code. | n/a | n/a | n/a |
| `common-messaging` | Transactional outbox, inbox, relay and dead-letter replay (ADR-013, ADR-019). Each service keeps its own tables. | n/a | n/a | n/a |
| `infra-tests` | Test-only Testcontainers smoke tests for Postgres, Kafka and SeaweedFS. No production code. | n/a | n/a | n/a |

Topics are keyed by aggregate id. Each topic has a `.DLT` dead-letter topic. Payload schemas are in [docs/events.md](docs/events.md).

The repository layout, top two levels:

```
api-gateway/           gateway service (Dockerfile)
auth-service/          identity and tokens (Dockerfile)
policy-service/        catalogue, quotes, policies (Dockerfile)
payment-service/       premiums, payouts, refunds (Dockerfile)
claim-service/         claims and adjudication (Dockerfile)
notification-service/  notification log (Dockerfile)
common-events/         event contracts
common-starter/        cross-cutting starter code
common-messaging/      outbox, inbox, relay, dead letters
infra-tests/           Testcontainers infrastructure tests
docs/                  adr/, learning/, openapi/, runbook.md, events.md, catalogue-schema.md, error-codes.md
scripts/               setup-hooks.sh, make-env.sh, verify.sh, check-ci.sh, smoke.sh, load-smoke.sh, hooks/
config/                checkstyle.xml, owasp-suppressions.xml, postgres/ (init SQL)
.githooks/             pre-commit hook, enabled by scripts/setup-hooks.sh
.github/workflows/     ci.yml
docker-compose.yml     profiles: infra, full, tools
```

## Key design decisions

The ADRs are in [docs/adr](docs/adr). Each is listed here with its title.

| ADR | Decision |
|---|---|
| [001](docs/adr/ADR-001-catalogue-inside-policy-service.md) | The catalogue lives inside policy-service. |
| [002](docs/adr/ADR-002-document-first-catalogue.md) | A plan is a validated, versioned JSON document. |
| [003](docs/adr/ADR-003-rating-strategies.md) | Pricing through rating strategies. |
| [004](docs/adr/ADR-004-quality-gates.md) | Quality gates are part of the build. |
| [005](docs/adr/ADR-005-event-envelope.md) | Shared event envelope and JSON wire format. |
| [006](docs/adr/ADR-006-jwt-claims-and-token-lifetimes.md) | JWT claims and token lifetimes. |
| [007](docs/adr/ADR-007-signing-keys-and-refresh-tokens.md) | Signing keys, refresh tokens and login protection. |
| [008](docs/adr/ADR-008-unused-number.md) | Number 008 was never used; the sequence has a gap here. |
| [009](docs/adr/ADR-009-gateway-rate-limit-and-client-ip.md) | Gateway rate limit, client address and outage behaviour. |
| [010](docs/adr/ADR-010-plan-lifecycle.md) | Plan lifecycle, immutability and staff scoping. |
| [011](docs/adr/ADR-011-policy-terms-snapshot.md) | The policy terms snapshot. |
| [012](docs/adr/ADR-012-field-encryption.md) | Encrypting personal data at rest. |
| [013](docs/adr/ADR-013-outbox-inbox-and-topic-keys.md) | Transactional outbox, inbox and topic keys. |
| [014](docs/adr/ADR-014-service-tokens.md) | Service tokens for internal calls. |
| [015](docs/adr/ADR-015-claim-policy-read-model.md) | Policy read model in claim-service. |
| [016](docs/adr/ADR-016-claim-status-machine-and-documents.md) | Claim status machine, automatic rejection and document storage. |
| [017](docs/adr/ADR-017-adjudication-and-staff-access.md) | Adjudication, limit reservation and staff access. |
| [018](docs/adr/ADR-018-payout-saga.md) | The claim payout saga (choreographed with events). |
| [019](docs/adr/ADR-019-dead-letter-replay.md) | Replaying dead letters. |
| [020](docs/adr/ADR-020-notification-service-and-event-recipients.md) | notification-service, and who an event is for. |
| [021](docs/adr/ADR-021-cancellation-and-refunds.md) | Customer cancellation, the refund rule and refunds. |
| [022](docs/adr/ADR-022-policy-expiry-and-shedlock.md) | Policy expiry and ShedLock for scheduled jobs. |
| [023](docs/adr/ADR-023-security-hardening.md) | Security hardening: error codes, route checks, log safety and public API docs. |
| [024](docs/adr/ADR-024-coverage-floor-and-package-gates.md) | Coverage floor 85% and per-package gates. Amends ADR-004. |
| [025](docs/adr/ADR-025-dependency-vulnerability-scan.md) | Dependency vulnerability scan (OWASP) in CI. |
| [026](docs/adr/ADR-026-dompurify-scan-exception.md) | Temporary scan exception for DOMPurify in Swagger UI. |
| [027](docs/adr/ADR-027-premium-reconciliation.md) | Premium reconciliation between policy-service and payment-service. |
| [028](docs/adr/ADR-028-claim-evidence-before-refund.md) | claim-service confirms the claim count before a refund. Amends ADR-021. |

Outbox and inbox are in [`common-messaging`](common-messaging/src/main/java/com/example/insurance/messaging). Service tokens are in auth-service's `ServiceTokenService`. ShedLock guards policy-service's scheduled jobs (`SchedulingConfig`). The payout saga is choreographed between payment-service and claim-service, with no synchronous call between them.

## Status

| Milestone | Scope | Status | ADR |
|---|---|---|---|
| M0a | Build, quality gates, CI | Done (CI run 44454301711 on main). Self-check answers not recorded in the learning note. | ADR-004 |
| M0b | Local infrastructure, event envelope, correlation IDs | Done. Self-check answers not recorded in the learning note. | ADR-005 |
| M1 | auth-service | Done | ADR-006, ADR-007 |
| M2 | API gateway | Done | ADR-009 |
| M3a | Catalogue model and rating engine | Done | ADR-002, ADR-003 |
| M3b | Catalogue API and seeds | Done | ADR-010 |
| M4a | Profiles, quotes, buying a policy | Done | ADR-011, ADR-012 |
| M4b | Mock checkout, outbox and inbox, service tokens, policy activation | Done | ADR-013, ADR-014 |
| M5a | Claim-service policy read model, `common-messaging` | Done | ADR-015 |
| M5b | Claims: drafts, documents, automatic checks, submission | Done | ADR-016 |
| M6 | Adjudication: review queue, limits, co-pay, decision events | Done | ADR-017 |
| M7 | Payout saga through the mock provider | Done | ADR-018 |
| M8a | notification-service, dead-letter replay | Done | ADR-019, ADR-020 |
| M8b | Cancellation, refunds, policy expiry, ShedLock | Done | ADR-021, ADR-022 |
| M9a | Security hardening | Done | ADR-023 |
| M9b | Quality gates: coverage floor, package gates, dependency scan, load smoke | Done (PR #9) | ADR-024, ADR-025 |

Every milestone has at least one ADR. The status reflects what is merged to `main`.

## Reviewer guide

Start with these files. Each one holds logic that the tests check in detail.

1. **Claim lifecycle.** [`ClaimStateMachine`](claim-service/src/main/java/com/example/insurance/claimservice/statemachine/ClaimStateMachine.java) is the only place a claim status changes, and every change writes `ClaimStatusHistory`. Then read `service/ClaimService`, `service/ReviewService`, `service/ApprovalService`, and the `rules` and `adjudication` packages. Check the approval threshold and that staff queries are scoped by `insurerId` (`StaffClaimController`).
2. **Payout saga.** payment-service's [`PayoutService`](payment-service/src/main/java/com/example/insurance/paymentservice/service/PayoutService.java) and [`ClaimEventListener`](payment-service/src/main/java/com/example/insurance/paymentservice/messaging/ClaimEventListener.java), and claim-service's [`PayoutOutcomeService`](claim-service/src/main/java/com/example/insurance/claimservice/service/PayoutOutcomeService.java) and [`PaymentEventListener`](claim-service/src/main/java/com/example/insurance/claimservice/messaging/PaymentEventListener.java). Check that a claim has one payout row (ADR-018) and that a retry adds a ledger row, not a second payout.
3. **Auth and JWT.** auth-service's [`TokenService`](auth-service/src/main/java/com/example/insurance/auth/service/TokenService.java), [`ServiceTokenService`](auth-service/src/main/java/com/example/insurance/auth/service/ServiceTokenService.java) and [`RefreshTokenService`](auth-service/src/main/java/com/example/insurance/auth/service/RefreshTokenService.java). At the edge, [`GatewaySecurityConfig`](api-gateway/src/main/java/com/example/insurance/gateway/config/GatewaySecurityConfig.java) lists the public paths and requires authentication for everything else. [`InternalPathBlockFilter`](api-gateway/src/main/java/com/example/insurance/gateway/filter/InternalPathBlockFilter.java) hides `/internal/**`.
4. **Event flow between policy and payment.** policy-service's [`PaymentEventListener`](policy-service/src/main/java/com/example/insurance/policyservice/policy/messaging/PaymentEventListener.java) and payment-service's [`PolicyEventListener`](payment-service/src/main/java/com/example/insurance/paymentservice/messaging/PolicyEventListener.java). The shared pieces are [`OutboxRelay`](common-messaging/src/main/java/com/example/insurance/messaging/OutboxRelay.java) and `Inbox`.

What to check first in a review:

- Money is `BigDecimal`, `NUMERIC(19,2)`, KES, HALF_UP. Amounts are computed on the server and never taken from the client.
- Every customer resource check returns 404 to a non-owner, and each has a test.
- Every staff query is scoped by the token's `insurerId`, and each staff endpoint has a cross-insurer test.
- A new event goes through the outbox, and its consumer records the `eventId` in the inbox.
- A new endpoint has an `@Operation`, its `@ApiResponse`s and a security requirement, and a line in that service's `src/test/resources/security/routes.txt`, which its `RouteAccessIT` checks against the real route table.

## Documentation

- [docs/runbook.md](docs/runbook.md): ports, checks, keys, troubleshooting, and the per-milestone operating notes.
- [docs/events.md](docs/events.md): the envelope, topics, and every event payload.
- [docs/catalogue-schema.md](docs/catalogue-schema.md): the plan document schema, its validation rules and the import API.
- [docs/error-codes.md](docs/error-codes.md): every stable error `code`.
- `docs/openapi/`: the generated OpenAPI snapshots for auth, policy, payment and claim services.
