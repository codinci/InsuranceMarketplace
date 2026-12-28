# ADR-032: Browser sessions keep the refresh token in an HttpOnly cookie

- **Status:** Accepted (2026-12-28). Amends ADR-007 (refresh tokens could only travel in a JSON body).
- **Context:** The frontend kept both tokens in memory, so reloading the page signed the customer out. Keeping the refresh token in `localStorage` would let any injected script steal a login that lasts for days. A cookie that scripts cannot read solves that, but the browser then sends it by itself, which opens the door to cross-site request forgery (CSRF).

## Decision

1. **Three new endpoints, next to the old ones.** `POST /api/v1/auth/session` logs in, `POST /api/v1/auth/session/refresh` continues the session and `DELETE /api/v1/auth/session` logs out. The body carries only the access token. `/login`, `/refresh` and `/logout` keep their JSON contract for API clients and never set or read a cookie.
2. **The cookie** is `refresh_session`: `HttpOnly`, `Secure`, `SameSite=Strict`, no `Domain`, and `Path=/api/v1/auth/session`, so no other endpoint or service receives it. It has no expiry date, so it goes when the browser closes its session. The token inside still expires on the server after 7 days without a refresh.
3. **CSRF: a header that another site cannot send.** Every session endpoint, login included, needs `X-Session-Request` with any value. A page of another origin can only send it after a CORS preflight, and the gateway does not list the header, not even for an allowed origin. If the browser sends `Sec-Fetch-Site`, it must be `same-origin`. Otherwise the answer is 403 `CSRF_REJECTED` and nothing changes. `SameSite=Strict` is a second layer.
4. **The app and the API share one origin.** The gateway allows no credentials over CORS. In development, the frontend's dev server proxies `/api`.
5. **A lost answer may be retried for 30 seconds.** A page reloaded during a refresh never stores the new cookie. Under ADR-007 its next request would count as reuse and end the session. So a browser session records which token replaced which (`refresh_tokens.replaced_by`). The old token is accepted again while its replacement is unused and at most 30 seconds old. The unused replacement is revoked, so one token of the login works at any time. If both copies are in use, the next refresh of the revoked one ends the login.
6. **All other reuse still ends the login**, as in ADR-007. `/refresh` for API clients has no retry window.
7. **Refresh and logout of one login take turns.** Both lock the login's oldest token row first. A logout therefore also revokes a token that a parallel refresh was issuing.
8. **One session per browser.** Logging in revokes the login whose cookie it replaces. A failed login leaves it alone. When a refresh fails, the answer removes the cookie.
9. **`AUTH_SESSION_COOKIE_SECURE`** is `true` by default. Chrome and Firefox accept a `Secure` cookie on `http://localhost`. It may be turned off for local development in a browser that does not.

## Consequences

- An injected script can still act while the page is open, as before. It can no longer take the login away with it.
- The endpoints work for a same-origin frontend only. A frontend on another origin needs a new decision about CORS credentials and `SameSite`.
- A thief who copies the cookie and uses it within 30 seconds of a refresh, before the browser does, gets a token. The browser's next refresh then ends the login for both. Before, that attempt would have ended it at once.
- Another subdomain of the same site could set a cookie with the same name for the parent domain. A `__Host-` name would prevent it, but needs `Path=/`, which sends the token to every service. Do not host untrusted content on a sibling subdomain.
- Some browsers restore session cookies when they reopen their last windows. On a shared computer, signing out is what ends the session.
- Access tokens stay valid until they expire after a logout, at most 15 minutes (ADR-006).

## Alternatives rejected

- **The refresh token in `localStorage` or `sessionStorage`.** Readable by any script on the page. Rejected.
- **A cookie on the existing `/login` and `/refresh`.** One endpoint would have two contracts, and API clients would get a cookie they do not expect. Rejected.
- **A CSRF token.** It needs another value to issue, store and renew. The header gives the same protection for a same-origin app. Rejected.
- **An access token in a cookie.** Every service would need CSRF protection. Rejected.
