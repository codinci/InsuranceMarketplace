# Insurance Marketplace

[![CI](https://github.com/codinci/InsuranceMarketplace/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/codinci/InsuranceMarketplace/actions/workflows/ci.yml)

A **Java 21 and Spring Boot backend** for browsing medical insurance plans, buying cover and settling claims across multiple insurers. Customers can request quotes, pay premiums and upload claim documents. Adjusters review claims against the terms in force when the customer bought the policy.

[Run locally](#run-locally) · [Follow a claim](#from-approval-to-payout) · [Explore the API](docs/openapi/) · [Read the design decisions](docs/adr/README.md)

**Demo scope.** The catalogue contains four plans from two fictional insurers. Amounts are in Kenyan shillings (KES). A mock provider handles payments, payouts and refunds. Customers read notifications in an inbox API. Password reset links and short emails about new notifications are off by default and go to an optional local mailbox, never to a real one. The project exposes REST APIs and Swagger UI.

## What happens when two claims compete for the same limit?

A family has used KES 500 of a KES 3,000 annual benefit. Two adjusters simultaneously approve claims for KES 2,000 each. Only KES 2,500 remains.

The claim service reserves the benefit in the same transaction as the approval. If another approval changes the balance first, the service retries against the updated balance. **The service approves KES 2,000 for one claim and KES 500 for the other.** The family stays within its limit.

The [concurrent approval test](claim-service/src/test/java/com/example/insurance/claimservice/ConcurrentApprovalIT.java) exercises this scenario over eight rounds. The [locking test](claim-service/src/test/java/com/example/insurance/claimservice/UtilisationLockingIT.java) forces a conflicting update and verifies that the database rejects it.

## Run locally

Use Docker with Compose v2, Git, Bash, OpenSSL and curl. Docker builds the applications. For Maven commands on the host, install JDK 21 and use the included wrapper.

```bash
git clone https://github.com/codinci/InsuranceMarketplace.git
cd InsuranceMarketplace
test -f .env || bash scripts/make-env.sh > .env
docker compose --profile full up -d --build --wait
```

The first build downloads images and Java dependencies. The [environment generator](scripts/make-env.sh) creates local credentials and keys. See [the configuration template](.env.example) for every variable. Keep `.env` private and retain it while reusing the database volumes. Replacing the field encryption key makes existing national IDs unreadable.

### Try the public catalogue

```bash
curl -fsS http://localhost:8080/api/v1/insurers
curl -fsS http://localhost:8080/api/v1/insurers/ACACIA/plans
```

The first request lists **ACACIA** and **BAOBAB**. The second lists Acacia's **STANDARD** and **PREMIER** plans. Neither requires a token. Open [Swagger UI](http://localhost:8080/webjars/swagger-ui/index.html) to explore the authentication, policy, payment and claim APIs.

If port 8080 is unavailable, set `GATEWAY_HOST_PORT=18081` in `.env`, repeat the Compose command and use port 18081 in the URLs above. PostgreSQL, Kafka and SeaweedFS also use local ports 15432, 9094 and 8333. See the [runbook](docs/runbook.md) for configuration and troubleshooting.

### Exercise the customer journey

Run the [end-to-end test](scripts/smoke.sh) on a disposable local stack. It uses GNU `date`, available on Linux and in Git Bash on Windows. The script creates test records and temporarily stops or restarts services to exercise failure recovery.

```bash
bash scripts/smoke.sh
```

The test registers a customer, buys and activates a policy, uploads a claim document and exercises staff review, payouts, refunds and notifications. For the successful claim path, it publishes a separate policy activation with earlier cover dates so the waiting period has elapsed. A successful run ends with `smoke.sh: all steps passed`.

To stop the stack and keep its data for the next run, use the following command.

```bash
docker compose --profile full down
```

## From approval to payout

The gateway handles public HTTP traffic. Five Spring Boot services own separate PostgreSQL databases. Kafka carries business events between services. The diagram follows an approved claim through a successful payout.

```mermaid
sequenceDiagram
    actor A as Adjuster
    participant G as API gateway
    participant C as Claim service
    participant K as Kafka
    participant P as Payment service
    participant N as Notification service
    A->>G: Approve claim
    G->>C: Forward request with JWT
    C->>C: Check insurer and authority, reserve benefit, record approval
    C-->>K: ClaimApproved
    K-->>P: ClaimApproved
    P->>P: Record payout and mock provider result
    P-->>K: PayoutSucceeded
    K-->>C: PayoutSucceeded
    C->>C: Mark claim PAID
    K-->>N: PayoutSucceeded
    N->>N: Log notification
```

Each producer records outgoing events alongside its business changes in a transactional outbox. A relay publishes them to Kafka. Consumers use an inbox to recognise repeated deliveries. If a payout fails, the claim keeps its benefit reservation and an administrator can retry the same payout. Each attempt has its own ledger entry.

[Event contracts](docs/events.md) · [Outbox and inbox](docs/adr/ADR-013-outbox-inbox-and-topic-keys.md) · [Payout design](docs/adr/ADR-018-payout-saga.md) · [Payout tests](payment-service/src/test/java/com/example/insurance/paymentservice/PayoutFlowIT.java)

### Service map

| Component | Responsibility |
| --- | --- |
| [API gateway](api-gateway/) | Spring Cloud Gateway routes, JWT checks, Redis rate limits and aggregated API docs. Blocks `/internal/**`. |
| [Auth](auth-service/) | Registration, password reset, staff accounts, access tokens, refresh token rotation and service identity. |
| [Policy](policy-service/) | Plan imports, pricing, quotes, purchases, cancellation, expiry and premium reconciliation. |
| [Claim](claim-service/) | Eligibility checks, documents in SeaweedFS through the S3 API, staff decisions and benefit balances. |
| [Payment](payment-service/) | Premium collection, payouts, refunds, idempotency and the transaction ledger. |
| [Notification](notification-service/) | Event-driven notifications in an inbox where customers read their own, with optional emails to a local mailbox. |

## Engineering decisions worth exploring

| Question | Design and evidence |
| --- | --- |
| How can insurers offer different pricing models? | [Acacia Standard](policy-service/src/main/resources/catalogue-seed/acacia/standard.v1.json) prices members by age band. [Baobab Family](policy-service/src/main/resources/catalogue-seed/baobab/family.v1.json) uses family-size tiers. Both use the same [validated JSON format](docs/catalogue-schema.md). |
| What if an insurer changes a plan after purchase? | Each policy stores a [snapshot of the purchased terms](docs/adr/ADR-011-policy-terms-snapshot.md). Claim checks use that version of the benefits, limits and waiting periods. |
| What if a premium succeeds but the activation event never arrives? | A [reconciliation job](docs/adr/ADR-027-premium-reconciliation.md) compares payment and policy records through an internal API. It can activate a pending policy or refund a payment for cover that never took effect. [Recovery tests](policy-service/src/test/java/com/example/insurance/policyservice/policy/PremiumReconciliationIT.java) |
| Can a delayed claim event cause an incorrect refund? | When eligibility depends on having no claims, the policy service [confirms the count with the claim service](docs/adr/ADR-028-claim-evidence-before-refund.md). If it cannot confirm eligibility, cancellation returns HTTP 503 and the policy stays active. [Cancellation tests](policy-service/src/test/java/com/example/insurance/policyservice/policy/CancellationClaimEvidenceIT.java) |

## Testing and continuous integration

```bash
bash scripts/setup-hooks.sh            # Optional pre-commit checks
./mvnw -pl claim-service -am verify    # Claim service and its dependencies
./mvnw clean verify                    # All modules, including Testcontainers tests
bash scripts/verify.sh                 # Full local checks, Compose smoke and load tests
```

The [Maven build](pom.xml) runs Spotless, Checkstyle, SpotBugs, ArchUnit, unit and integration tests, and OpenAPI snapshot checks. JaCoCo enforces **85% line coverage per module** and **90% line / 85% branch coverage** for `rating`, `rules`, `adjudication` and `statemachine` packages.

[GitHub Actions](.github/workflows/ci.yml) splits Maven verification across three runners and runs Dockerfile linting, OWASP dependency scanning and full-stack tests in parallel. The local script skips OWASP without `NVD_API_KEY`. CI fails if the key is missing. The [load test](scripts/load-smoke.sh) checks latency and response codes under a burst of catalogue requests. It allows rate-limited responses, so it does not establish production capacity.

**CI performance.** The previous six-run median was 14m 56s. Two successful parallel runs took [4m 45s](https://github.com/codinci/InsuranceMarketplace/actions/runs/52053130262) and [4m 39s](https://github.com/codinci/InsuranceMarketplace/actions/runs/52054400786), each with 818 tests and zero skips. That reduced median elapsed time by **68.5%** in this sample. Parallel jobs use multiple runners at once. [Measurement and trade-offs](docs/adr/ADR-029-parallel-ci.md)

## Documentation and limitations

- [API contracts](docs/openapi/) and [error codes](docs/error-codes.md) for client developers.
- [Operations runbook](docs/runbook.md) for service configuration, recovery and dead-letter replay.
- [Data protection](docs/data-protection.md) and [open engineering work](docs/parking-lot.md) for deployment considerations.

Use fictional data for local demonstrations. Before a public deployment, the project still needs a real payment integration, a real email provider, separate database credentials per service and access controls for the API documentation.
