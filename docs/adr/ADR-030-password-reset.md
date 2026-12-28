# ADR-030: Customer password reset, delivered to a local sandbox only

- **Status:** Accepted (2026-12-27). Amends ADR-007 (refresh tokens carry a password version).
- **Context:** A customer who forgets a password had no way back in. A reset needs a message to the account's email address, and the project sends no real mail. It also must not become a way to find out who has an account, or leave a thief's session alive.

## Decision

1. **Two public endpoints.** `POST /api/v1/auth/password-reset/request` takes an email and answers 202. `POST /api/v1/auth/password-reset/confirm` takes the token and a new password and answers 204. Neither logs the customer in.
2. **The answer never depends on the account.** The request is answered before the account is looked up. One background thread does the lookup and sends the mail, so timing gives nothing away either. Unknown, expired, replaced and used tokens all answer `INVALID_RESET_TOKEN`.
3. **The token.** 32 random bytes, valid for 30 minutes, usable once. Only its SHA-256 hash is stored. There is one row per user, so a new link replaces the previous one. Redeeming locks the row and deletes it, so parallel attempts succeed once. A password that fails validation does not use up the token.
4. **A reset ends every earlier login.** `users.password_version` counts password changes, and each refresh token carries the version its login was checked against. A refresh with an older version is refused. This also covers a login that was checking the old password while the reset was committed, which revoking the stored tokens would miss. Access tokens already issued stay valid until they expire, at most 15 minutes later (ADR-006).
5. **A reset clears a lockout**, because the customer has shown control of the mailbox.
6. **Customers only.** A staff email gets the same 202 and no message. An administrator handles staff access.
7. **Rate limits, per 15 minutes:** 10 requests and 20 confirmations per client address, 3 requests per email. They count unknown emails the same way. They are held in memory for at most 10,000 keys.
8. **Off by default, and never real mail.** `auth.password-reset.delivery` is `disabled` or `sandbox`. When disabled, both endpoints answer 503 `PASSWORD_RESET_UNAVAILABLE` for everyone. In sandbox mode the SMTP host must be `localhost` or the compose service `mailpit`; auth-service refuses to start with any other. There is no setting for SMTP credentials. Mailpit is an opt-in compose profile, published on the loopback address only, and relays nothing.
9. **The token travels in the link's fragment** (`#/reset-password?token=...`), which browsers do not send to servers. It stays out of access logs and referrers.
10. **The mail does not go through the outbox.** An outbox row or a Kafka message would store a working token. A restart loses requests that are still waiting, and the customer asks again.

## Consequences

- A real mail provider needs a code change and a new ADR, not just a setting.
- Someone who knows an email address can use up its 3 requests, or replace a link that has not been used yet. They gain no access. The limit resets after 15 minutes.
- Limits are per instance, as for logins (ADR-009).
- `spring-boot-starter-mail` is a new dependency of auth-service. Spring Boot manages its version.

## Alternatives rejected

- **Answering 202 when delivery is off.** The customer would wait for a message that cannot come. Rejected.
- **Revoking the stored refresh tokens of the user.** It misses a login in progress (point 4). Rejected.
- **Sending through notification-service.** It would put the email address and a working token on a topic. Rejected.
