package com.example.insurance.claimservice.dto;

import java.util.UUID;

/**
 * What claim-service knows about claims on a policy (ADR-028). {@code submittedClaims} counts every
 * claim that passed the hard checks and was announced with {@code ClaimSubmitted}, whatever
 * happened to it afterwards.
 */
public record ClaimEvidence(UUID policyId, long submittedClaims) {}
