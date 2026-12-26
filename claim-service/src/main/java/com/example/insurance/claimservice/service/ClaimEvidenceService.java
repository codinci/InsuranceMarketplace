package com.example.insurance.claimservice.service;

import com.example.insurance.claimservice.dto.ClaimEvidence;
import com.example.insurance.claimservice.repository.ClaimRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tells policy-service how many claims a policy has had, at one exact point in the order of
 * submissions (ADR-028). It takes the same per-policy lock as {@link ClaimService#submit}: a
 * submission that already holds the lock is waited for and counted, and a later one comes after
 * this answer.
 */
@Service
public class ClaimEvidenceService {

  /** Stops waiting behind a stuck submission. The caller then gets an error, never a guess. */
  private static final int TIMEOUT_SECONDS = 5;

  private final ClaimRepository claims;

  public ClaimEvidenceService(ClaimRepository claims) {
    this.claims = claims;
  }

  /** The count now. It writes nothing, so asking again is always safe and always current. */
  @Transactional(readOnly = true, timeout = TIMEOUT_SECONDS)
  public ClaimEvidence forPolicy(UUID policyId) {
    claims.lockSubmissions(policyId.toString());
    return new ClaimEvidence(policyId, claims.countAcceptedSubmissions(policyId));
  }
}
