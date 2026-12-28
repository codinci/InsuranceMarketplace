# Architecture decision records

Each decision that is hard to reverse is recorded here, with its context, the decision, and its consequences. The next number is ADR-029. Number 008 was never used; see [ADR-008](ADR-008-unused-number.md).

When an ADR changes an earlier one, the earlier file says so in its status line, and this index shows the amendment.

| ADR | Title | Status |
|---|---|---|
| [001](ADR-001-catalogue-inside-policy-service.md) | The catalogue lives inside policy-service | Accepted (2026-11-20). Implemented from M3a. |
| [002](ADR-002-document-first-catalogue.md) | A plan is a validated, versioned JSON document | Accepted (2026-11-20). Model and validation implemented in M3a; storage, import and publishing in M3b. |
| [003](ADR-003-rating-strategies.md) | Pricing through rating strategies | Accepted (2026-11-20). Implemented in M3a. |
| [004](ADR-004-quality-gates.md) | Quality gates are part of the build | Accepted (2026-11-18). Demonstrated in M0a. The 70% module floor below was raised to 85% by ADR-024 (M9b). |
| [005](ADR-005-event-envelope.md) | Shared event envelope and JSON wire format | Accepted (2026-11-19). Implemented in M0b. |
| [006](ADR-006-jwt-claims-and-token-lifetimes.md) | JWT claims and token lifetimes | Accepted (2026-11-19). Implemented in M1. |
| [007](ADR-007-signing-keys-and-refresh-tokens.md) | Signing keys, refresh tokens and login protection | Accepted (2026-11-19). Implemented in M1. |
| [008](ADR-008-unused-number.md) | Number 008 was not used | Accepted (2026-11-30). Records a gap in the sequence; it makes no technical decision. |
| [009](ADR-009-gateway-rate-limit-and-client-ip.md) | Gateway rate limit, client address and outage behaviour | Accepted (2026-11-20). Implemented in M2. |
| [010](ADR-010-plan-lifecycle.md) | Plan lifecycle, immutability and staff scoping | Accepted (2026-11-21). Implemented in M3b. |
| [011](ADR-011-policy-terms-snapshot.md) | The policy terms snapshot | Accepted (2026-11-21). Implemented in M4a; published in `PolicyActivated` from M4b. |
| [012](ADR-012-field-encryption.md) | Encrypting personal data at rest | Accepted (2026-11-21). Implemented in M4a for the national ID. |
| [013](ADR-013-outbox-inbox-and-topic-keys.md) | Transactional outbox, inbox and topic keys | Accepted (2026-11-21). Implemented in M4b (payment-service and policy-service). Extracted to `common-messaging` in M5a. |
| [014](ADR-014-service-tokens.md) | Service tokens for internal calls | Accepted (2026-11-21). Implemented in M4b. |
| [015](ADR-015-claim-policy-read-model.md) | Policy read model in claim-service | Accepted (2026-11-21). Implemented in M5a. |
| [016](ADR-016-claim-status-machine-and-documents.md) | Claim status machine, automatic rejection and document storage | Accepted (2026-11-21). Implemented in M5b. |
| [017](ADR-017-adjudication-and-staff-access.md) | Adjudication, limit reservation and staff access | Accepted (2026-11-22). Implemented in M6. |
| [018](ADR-018-payout-saga.md) | The claim payout saga | Accepted (2026-11-22). Implemented in M7. |
| [019](ADR-019-dead-letter-replay.md) | Replaying dead letters | Accepted (2026-11-24). Implemented in M8a. |
| [020](ADR-020-notification-service-and-event-recipients.md) | notification-service, and who an event is for | Accepted (2026-11-24). Implemented in M8a. |
| [021](ADR-021-cancellation-and-refunds.md) | Customer cancellation, the refund rule and refunds | Accepted (2026-11-26). Implemented in M8b. ADR-027 adds a full refund for a policy that never took effect. Decision 3 (the claim count) amended by ADR-028. |
| [022](ADR-022-policy-expiry-and-shedlock.md) | Policy expiry and ShedLock for scheduled jobs | Accepted (2026-11-26). Implemented in M8b. |
| [023](ADR-023-security-hardening.md) | Security hardening: error codes, route checks, log safety and public API docs | Accepted (2026-11-29). Implemented in M9a. |
| [024](ADR-024-coverage-floor-and-package-gates.md) | Coverage floor 85% and per-package gates | Accepted (2026-11-29). Implemented in M9b. Amends ADR-004 (the 70% floor). |
| [025](ADR-025-dependency-vulnerability-scan.md) | Dependency vulnerability scan (OWASP) in CI | Accepted (2026-11-29). Implemented in M9b. Fulfils PLAN 16.2 G3 and ADR-004's note that the OWASP check was due before M9. |
| [026](ADR-026-dompurify-scan-exception.md) | Temporary scan exception for DOMPurify in Swagger UI | Accepted (2026-12-26). Expires 2027-01-25. |
| [027](ADR-027-premium-reconciliation.md) | Premium reconciliation | Accepted (2026-12-26). Amends ADR-021 for policies that never took effect. |
| [028](ADR-028-claim-evidence-before-refund.md) | claim-service confirms the claim count before a refund | Accepted (2026-12-26). Amends ADR-021. |
| [029](ADR-029-parallel-ci.md) | CI runs the full gate on parallel runners | Accepted (2026-12-26). Amends ADR-004 (how G3 runs). |
| [030](ADR-030-password-reset.md) | Customer password reset, delivered to a local sandbox only | Accepted (2026-12-27). Amends ADR-007. |
| [031](ADR-031-customer-inbox.md) | Customers read their own notifications | Accepted (2026-12-27). Amends ADR-020. |
| [032](ADR-032-browser-session-cookie.md) | Browser sessions keep the refresh token in an HttpOnly cookie | Accepted (2026-12-28). Amends ADR-007. |
| [033](ADR-033-notification-email.md) | Emails about inbox messages, delivered to a local sandbox only | Accepted (2026-12-28). Amends ADR-020 and ADR-031. |
