# Error codes

Every error response is RFC 7807 `application/problem+json` with a stable `code` property. Clients match on `code`, never on `detail`, which is for people and may change. Validation failures also carry `errors`, a list of `{field, message}` (or `{code, path, message}` for plan documents).

Codes are never reused for a different meaning. A new code needs an entry here and in the enum of the service that raises it. Each service has a test that fails if an enum constant is missing from this file.

## Shared codes (common-starter)

These come from `CommonErrorHandler` and `ServletSecurityProblems`, so every servlet service answers them the same way. A service's own handler runs first, so a service can still give a more specific code.

| Code | HTTP | Meaning |
|---|---|---|
| `INTERNAL_ERROR` | 500 | An unexpected failure. The detail is generic. The cause is logged with the correlation id, not returned. |
| `VALIDATION_FAILED` | 400 | The request is malformed or does not match its parameters. |
| `MISSING_PART` | 400 | A multipart request is missing a required part. |
| `NOT_FOUND` | 404 | No route or resource at this path. |
| `METHOD_NOT_ALLOWED` | 405 | The HTTP method is not supported on this path. |
| `NOT_ACCEPTABLE` | 406 | The response type asked for is not available. The API returns `application/json`. |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | The request body's content type is not supported. |
| `UNAUTHENTICATED` | 401 | No valid token was sent. |
| `FORBIDDEN` | 403 | The token is valid but its role does not allow this action. |
| `CONFLICT` | 409 | Two requests raced on the same record. The caller can retry. |

## auth-service

| Code | HTTP | Meaning |
|---|---|---|
| `VALIDATION_FAILED` | 400 | A field is missing or invalid. `errors` names the fields. |
| `INVALID_CREDENTIALS` | 401 | Wrong email or password. The same answer for unknown emails. |
| `ACCOUNT_LOCKED` | 423 | Too many failed logins. The account is locked for a while. |
| `RATE_LIMITED` | 429 | Too many attempts from this client or for this email. Retry later. |
| `EMAIL_TAKEN` | 409 | An account already exists for this email. |
| `CONFLICT` | 409 | A registration or update raced with another. Retry. |
| `INVALID_REFRESH_TOKEN` | 401 | The refresh token is unknown, expired or revoked, or the password was reset after that login. |
| `REFRESH_TOKEN_REUSED` | 401 | A rotated refresh token was used again. The whole token family is revoked. |
| `CSRF_REJECTED` | 403 | A browser session request came without the `X-Session-Request` header or from another site. |
| `UNAUTHENTICATED` | 401 | No valid token. |
| `FORBIDDEN` | 403 | Not allowed for this role. |
| `INSURER_SCOPE_VIOLATION` | 403 | A staff user tried to act for another insurer. |
| `INSURER_REQUIRED` | 400 | An insurer admin or adjuster was created without an insurer. |
| `INVALID_SERVICE_CREDENTIALS` | 401 | The service-to-service secret is wrong. |
| `INVALID_RESET_TOKEN` | 400 | The password reset token is unknown, expired, replaced or already used. The same answer for all four. |
| `PASSWORD_RESET_UNAVAILABLE` | 503 | Password reset is turned off in this environment. The same answer for every email. |

## policy-service

| Code | HTTP | Meaning |
|---|---|---|
| `VALIDATION_FAILED` | 400 | The request is malformed. |
| `PLATFORM_ADMIN_REQUIRED` | 403 | Only a platform admin may do this (insurer admins may not). |
| `NOT_FOUND` | 404 | No such resource. |
| `INSURER_NOT_FOUND` | 404 | No insurer with this id or code. |
| `PLAN_NOT_FOUND` | 404 | No plan with this id. |
| `PROFILE_NOT_FOUND` | 404 | The customer has no profile yet. |
| `QUOTE_NOT_FOUND` | 404 | No quote with this id for this customer. |
| `POLICY_NOT_FOUND` | 404 | No policy with this id for this customer. |
| `INSURER_CODE_TAKEN` | 409 | Another insurer already uses this code. |
| `PLAN_VERSION_IMMUTABLE` | 409 | A published plan version cannot change. Create a new version. |
| `PLAN_NOT_DRAFT` | 409 | Only a draft plan can be changed or published. |
| `PLAN_NOT_PUBLISHED` | 409 | The plan must be published first. |
| `NEWER_VERSION_PUBLISHED` | 409 | A newer version of this plan is already published. |
| `PROFILE_REQUIRED` | 409 | Complete your profile before you quote or buy. |
| `QUOTE_NOT_OPEN` | 409 | The quote has already been bought. |
| `QUOTE_EXPIRED` | 409 | The quote is past its validity. Get a new one. |
| `POLICY_NOT_CANCELLABLE` | 409 | The policy is already cancelled or expired. |
| `CONFLICT` | 409 | A record was changed at the same time. Retry. |
| `START_DATE_OUT_OF_RANGE` | 422 | The start date is outside the plan's allowed window. |
| `NOT_ELIGIBLE` | 422 | The holder or a member does not meet the plan's eligibility rules. |
| `MODULE_SELECTION_INVALID` | 422 | The chosen optional modules are not allowed together. |
| `MEMBERS_DIFFER_FROM_QUOTE` | 422 | The members at purchase differ from the quote. Get a new quote. |
| `PRINCIPAL_NOT_HOLDER` | 422 | The principal member must be the policy holder. |
| `DECLARATION_REQUIRED` | 422 | A required health declaration is missing. |
| `NOTICE_PAST_END` | 422 | The cancellation notice would end after the cover ends. |
| `PLAN_INVALID` | 422 | A plan document fails the schema or the semantic rules. `errors` lists each violation. |
| `INSURER_MISMATCH` | 422 | The plan document names a different insurer from the one it is imported for. |
| `PLAN_TOO_LARGE` | 413 | The plan document is over 256 KB. |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | Send the plan document as JSON. |
| `PAYMENT_UNAVAILABLE` | 503 | payment-service is not reachable. Try again shortly. |
| `CLAIMS_UNAVAILABLE` | 503 | The refund depends on the policy's claims and claim-service cannot confirm them. Nothing was cancelled. Try again shortly. |

## claim-service

| Code | HTTP | Meaning |
|---|---|---|
| `VALIDATION_FAILED` | 400 | The request is malformed. |
| `NOT_FOUND` | 404 | No such resource. |
| `POLICY_NOT_FOUND` | 404 | No policy with this id for this customer. |
| `CLAIM_NOT_FOUND` | 404 | No claim with this id visible to the caller. |
| `DOCUMENT_NOT_FOUND` | 404 | No document with this id on the claim. |
| `CONFLICT` | 409 | A claim was changed at the same time. Retry. |
| `CLAIM_NOT_EDITABLE` | 409 | Only a draft claim can be edited. |
| `INVALID_TRANSITION` | 409 | The claim cannot move to that status from its current one. |
| `POLICY_UNUSABLE` | 409 | The policy's terms are not available, so the claim cannot be checked. |
| `DOCUMENT_LIMIT_REACHED` | 409 | The claim already has the maximum number of documents. |
| `POLICY_UNAVAILABLE` | 503 | policy-service is not reachable. Try again shortly. |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | Send the request as JSON or the expected upload type. |
| `DOCUMENT_TYPE_NOT_ALLOWED` | 415 | Only PDF, JPEG and PNG documents are accepted. |
| `DOCUMENT_TOO_LARGE` | 413 | A document is over 10 MB. |
| `DOCUMENT_CONTENT_MISMATCH` | 422 | The file content does not match its declared type. |
| `STAFF_SCOPE_MISSING` | 403 | The staff account is not tied to an insurer, so it cannot act on claims. |
| `SELF_REVIEW_NOT_ALLOWED` | 403 | A staff member cannot review their own claim. |
| `ADMIN_APPROVAL_REQUIRED` | 403 | The amount is above the adjuster limit. Only an admin may approve it. |
| `APPROVAL_EXCEEDS_PAYABLE` | 422 | The approved amount is more than the payable amount. |
| `PARTIAL_APPROVAL_REASON_REQUIRED` | 422 | A partial approval needs a reason. |
| `COUNT_LIMIT_REACHED` | 422 | The plan's count limit for this benefit is used up. |
| `LIMIT_EXHAUSTED` | 422 | The plan's amount limit for this benefit is used up. |

## payment-service

| Code | HTTP | Meaning |
|---|---|---|
| `VALIDATION_FAILED` | 400 | The request is malformed. |
| `IDEMPOTENCY_KEY_REQUIRED` | 400 | This endpoint needs an `Idempotency-Key` header. |
| `IDEMPOTENCY_KEY_REUSED` | 409 | The same key was used with a different request. |
| `PAYMENT_NOT_FOUND` | 404 | No payment with this id visible to the caller. |
| `NOT_FOUND` | 404 | No such resource. |
| `PAYMENT_ALREADY_PAID` | 409 | The premium is already paid. |
| `PAYMENT_EXPIRED` | 409 | The premium was cancelled for non-payment, so it can no longer be paid. |
| `PREMIUM_NOT_PAID` | 409 | Internal only: policy-service reported cover for a premium that was not paid. |
| `PAYMENT_NOT_PAYABLE` | 409 | This is a payout or refund, so there is nothing for the holder to pay. |
| `PAYOUT_NOT_RETRYABLE` | 409 | Only a failed payout can be retried. |
| `REFUND_NOT_RETRYABLE` | 409 | Only a failed refund can be retried. |
| `CONFLICT` | 409 | A payment was changed at the same time. Retry with the same key. |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | Send the request as JSON. |
