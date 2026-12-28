# ADR-033: Emails about inbox messages, delivered to a local sandbox only

- **Status:** Accepted (2026-12-28). Amends ADR-020 (points 4 and 6) and ADR-031 (points 2 and 5).
- **Context:** Customers only learn about a change to their cover, claims or payments when they open the inbox. Email is the first and, for now, the only channel outside it. The project sends no real mail (ADR-030). The inbox has to keep working when a mail server does not.

## Decision

1. **The inbox stays the record; an email only points to it.** Every notification is written to the inbox as before. If email is on, an `email_deliveries` row is written in the same transaction, and a job sends it afterwards. The mail server is never contacted while an event is being applied.
2. **An email carries no details.** It says which part of the account has news (account, policy, payment or claim) and links to the inbox. It leaves out the inbox text, the outcome, amounts, policy and claim numbers and the customer's name. Mail is not private, this is medical insurance, and nobody has confirmed that a registered address belongs to the customer.
3. **The address comes from `UserRegistered`.** notification-service keeps it in `customer_contacts`. It is never logged and no endpoint returns it. It is stored while email is off as well, because Kafka may no longer hold the registration when email is turned on.
4. **A second listener reads the addresses,** under its own consumer group (`notification-service-contacts`), from the beginning of `user.events`. It therefore also sees registrations that were applied before this change.
5. **Order does not matter.** Topics are read independently, so a payment message can arrive before the registration. Its email waits until the address is known. Waiting is not a failed attempt.
6. **Existing customers are announced once more.** Migration V5 in auth-service puts their registrations back in the outbox. An event that was published before keeps its id, so the inbox skips it and only the address is new. A customer from before auth-service had an outbox gets a first event with the real registration time. They find one welcome message in the inbox, without an email.
7. **Retries.** A failed email is tried again after 30 seconds, then after twice as long each time, up to 15 minutes. Each run stops at the first failure. An email that is not accepted within 24 hours of its event is given up (`EXPIRED`), and older events are never emailed, so reading a topic's history or replaying dead letters does not send stale mail.
8. **At most one email per notification, with one exception.** The notification's id is the key of its email, and two senders cannot lock the same row. If the service stops after the mail server accepted a message but before that is recorded, the message is sent again with the same `Message-ID`.
9. **The inbox API says what is known.** `emailedAt` is the time the mail server accepted the email, or null. It does not claim that the email was delivered or read.
10. **Off by default, and never real mail.** `notification.email.delivery` is `disabled` or `sandbox`, with the rules of ADR-030: the SMTP host must be `localhost` or `mailpit`, the service refuses to start with any other, and there is no setting for credentials. Turning email on affects new notifications only.

Password reset links stay in auth-service. ADR-030 explains why their tokens must not pass through a topic.

## Consequences

- notification-service now holds personal data: one email address per customer (docs/data-protection.md).
- Customers cannot choose which emails they get, and addresses are not verified. Both are needed before a real provider, which also needs a code change and a new ADR.
- An address cannot be changed today. If that is added, auth-service must publish the change.
- Upgrade within Kafka's retention period (7 days by default): if notification-service follows auth-service later than that, the repeated registrations may be gone.
- `spring-boot-starter-mail` is a new dependency of notification-service. Spring Boot manages its version.

## Alternatives rejected

- **Sending while the event is applied.** A slow mail server would hold up the inbox, and a rollback after sending would send twice. Rejected.
- **Asking auth-service for the address.** It adds an internal endpoint that returns personal data and a runtime dependency, for something the event already carries. Rejected.
- **Putting the address in every event.** It spreads personal data across topics (ADR-020). Rejected.
- **Sending the inbox text.** It would put claim outcomes and an adjuster's questions into mail. Rejected.
- **SMS.** Out of scope for now.
