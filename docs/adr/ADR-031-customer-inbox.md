# ADR-031: Customers read their own notifications

- **Status:** Accepted (2026-12-27). Amends ADR-020 point 4 (notification-service had no public API). Points 2 and 5 amended by ADR-033 (`emailedAt`).
- **Context:** notification-service records what each customer was told, but only its database could show it. The frontend needs an inbox.

## Decision

1. **One read endpoint:** `GET /api/v1/notifications?page=&size=`, newest first, in the page format of the other lists. The gateway routes it to notification-service.
2. **The recipient comes only from the token's subject.** No parameter names a user, so there is no other customer's record to ask for. The response leaves out the recipient, the event id and the channel.
3. **`CUSTOMER` only.** Staff and `SERVICE` tokens get 403.
4. **notification-service checks tokens itself**, against auth-service's published keys, like the other services (ADR-006).
5. **No new data.** It reads the existing `notification_log`, whose index already covers recipient and time. Read and unread state is not stored.

## Consequences

- notification-service now has a security configuration, an OpenAPI contract and a route list to maintain.
- Messages from before this change appear in the inbox as well.
