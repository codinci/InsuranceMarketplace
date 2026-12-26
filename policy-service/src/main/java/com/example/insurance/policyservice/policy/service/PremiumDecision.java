package com.example.insurance.policyservice.policy.service;

/** What reconciliation found for one premium in payment-service (ADR-027). */
public enum PremiumDecision {
  /** The policy took effect: the premium is kept. */
  COVERED,
  /** The policy was cancelled before it took effect: the premium expires, or is refunded. */
  NOT_COVERED,
  /** The policy still awaits payment, or the two services disagree in a way no job may settle. */
  WAIT,
  /** No such policy here: its purchase failed, or has not committed yet. */
  UNKNOWN_POLICY
}
