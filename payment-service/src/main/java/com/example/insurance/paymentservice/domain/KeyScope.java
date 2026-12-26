package com.example.insurance.paymentservice.domain;

/**
 * Who chose a ledger row's idempotency key (ADR-027). A key is unique within its scope, so no
 * caller can take a key this service needs for its own attempts.
 */
public enum KeyScope {
  /** Sent in an {@code Idempotency-Key} header. Only these are looked up to replay an answer. */
  CLIENT,
  /** Made by this service for the first attempt of a payout or refund. */
  INTERNAL
}
