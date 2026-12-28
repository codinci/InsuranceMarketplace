# Data protection

**Status: draft for the owner's review.** This describes what the code does today and lists the decisions still open. It is not legal advice. Before any real customer's personal data is held, the owner must check which data-protection law applies and settle the open points below.

## What personal data the platform holds

| Data | Where | Stored as | Shown to |
|---|---|---|---|
| Email and password | auth-service `users` | Email plain; password as a BCrypt hash (strength 12) | The account holder only (`/auth/me`). Never returned after registration, never logged. |
| First name, last name, date of birth, sex, phone | policy-service `policy_holders` | Plain columns | The holder (own profile), and staff only through the policy and claim data they are allowed to see. |
| National ID | policy-service `policy_holders` | Encrypted at column level, AES-256-GCM with a random IV per value (ADR-012). Key from `POLICY_FIELD_KEY_BASE64`. | Never in a response. Responses show only the last three characters, for example `***567`. |
| Claim details and documents | claim-service and SeaweedFS | Claim text and amounts in the database. Documents in a private bucket under random object keys. | The claim's customer, and staff of the claim's insurer. |
| Payments | payment-service | Amounts, references and the ledger | The customer who paid, and admins of the insurer. |
| Login (refresh token) | auth-service `refresh_tokens`; a browser holds it in the `refresh_session` cookie | SHA-256 hash of the token, valid for 7 days. The cookie is `HttpOnly`, `Secure` and `SameSite=Strict`, and goes to the session endpoints only (ADR-032). Never logged. | API clients get it in the login response. Browser scripts cannot read it. |
| Password reset link | auth-service `password_reset_tokens` | SHA-256 hash of the token, valid for 30 minutes, one per user. The raw token is only in the message, which goes to a local sandbox (ADR-030). Never logged. | The account holder, from their mailbox. |
| Notifications | notification-service | The recipient's user id and the message text. No name, email or national ID (`NotificationLog`). | The customer named in the notification, at `GET /api/v1/notifications`. |
| Address for emails | notification-service `customer_contacts` | Plain; the address the customer registered with, copied from `UserRegistered` (ADR-033). Kept while email is off too. | Nobody. Used only to address an email, never returned, never logged. |

## Protecting the data

- **Encryption at rest:** the national ID only (column level). Other personal columns are not encrypted yet. Full-disk and database-volume encryption are a deployment concern, not built here.
- **Encryption in transit:** the platform's own services talk over the compose network, unencrypted. TLS termination is a deployment concern.
- **Access:** every customer resource is checked against the token's subject (non-owners get 404). Every staff query is scoped to the token's insurer (ADR-017). Routes are listed with their roles in each service's `security/routes.txt`, and protected routes refuse anonymous callers (ADR-023).
- **Documents:** allowlisted types (PDF, JPEG, PNG), magic-byte check, 10 MB cap, random object keys, a private bucket, and download links that expire after five minutes.
- **Logs:** no password, email, national ID, phone or request body is logged. This is tested for registration, login and a profile save (`LogSafetyIT` in auth-service and policy-service), for a browser session's tokens (the same test), for a password reset (`PasswordResetIT`) and for a notification email that fails (`EmailIT`). Exception messages must not contain personal data, because unexpected errors are logged with their stack trace. A document download writes one line with the claim id, document id, actor id and role; the download link is never logged.
- **Emails:** a notification email says which part of the account has news and links to the inbox. It holds no name, number, amount or outcome (ADR-033).
- **Responses:** error responses carry a code and a generic message, never a stack trace or an internal message (ADR-023).

## Retention and deletion (open)

No retention or deletion job exists. Nothing is deleted automatically, and a customer cannot yet ask for their data to be erased. The owner must decide:

1. How long a policy, a claim, its documents and its payments are kept after the policy ends or the claim closes. Insurers usually have a statutory minimum, which must be checked for the markets in scope.
2. What happens to the national ID and the profile when a customer asks for erasure, and how that interacts with the minimum retention above.
3. Whether a backup can keep data after it is deleted from the live system, and for how long.
4. How a customer requests access to or a copy of their data, and within what time.

Until these are decided, retention is "keep everything", and that should be stated to anyone who asks.

## Breaches and incidents (open)

The runbook does not yet describe how to detect and report a personal-data breach. The owner must decide who is notified, and within what time, under the applicable law.
