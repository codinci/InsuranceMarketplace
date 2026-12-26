package com.example.insurance.paymentservice.exception;

import org.springframework.http.HttpStatus;

/**
 * Stable error codes (PLAN 14, CLAUDE.md). Clients match on the {@code code} property of the RFC
 * 7807 response, not on the text. Add a code here, never reuse one for a different meaning.
 */
public enum ErrorCode {
  VALIDATION_FAILED(HttpStatus.BAD_REQUEST),
  IDEMPOTENCY_KEY_REQUIRED(HttpStatus.BAD_REQUEST),
  IDEMPOTENCY_KEY_REUSED(HttpStatus.CONFLICT),
  PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND),
  PAYMENT_ALREADY_PAID(HttpStatus.CONFLICT),
  PAYMENT_EXPIRED(HttpStatus.CONFLICT),
  PAYMENT_NOT_PAYABLE(HttpStatus.CONFLICT),
  PREMIUM_NOT_PAID(HttpStatus.CONFLICT),
  PAYOUT_NOT_RETRYABLE(HttpStatus.CONFLICT),
  REFUND_NOT_RETRYABLE(HttpStatus.CONFLICT),
  CONFLICT(HttpStatus.CONFLICT),
  UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE),
  NOT_FOUND(HttpStatus.NOT_FOUND);

  private final HttpStatus status;

  ErrorCode(HttpStatus status) {
    this.status = status;
  }

  public HttpStatus status() {
    return status;
  }
}
