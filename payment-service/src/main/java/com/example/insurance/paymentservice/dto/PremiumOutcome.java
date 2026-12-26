package com.example.insurance.paymentservice.dto;

/** What became of the policy a premium was for (ADR-027). Only policy-service knows. */
public enum PremiumOutcome {
  /** The policy took effect, so the premium was earned. */
  COVERED,
  /** The policy was cancelled before it took effect, or was never saved: nothing was bought. */
  NOT_COVERED
}
