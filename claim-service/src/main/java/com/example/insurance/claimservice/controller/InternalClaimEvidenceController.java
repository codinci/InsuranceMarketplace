package com.example.insurance.claimservice.controller;

import com.example.insurance.claimservice.dto.ClaimEvidence;
import com.example.insurance.claimservice.service.ClaimEvidenceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Called by policy-service before it refunds a cancelled policy (ADR-028). The security rule in
 * {@code SecurityConfig} admits only the {@code policy-service} SERVICE token (ADR-014). Never
 * routed by the gateway.
 */
@RestController
@RequestMapping("/internal/policies")
@Tag(
    name = "Internal",
    description =
        "Service-to-service endpoints (SERVICE token only). Not published through the gateway.")
public class InternalClaimEvidenceController {

  private final ClaimEvidenceService evidence;

  public InternalClaimEvidenceController(ClaimEvidenceService evidence) {
    this.evidence = evidence;
  }

  @GetMapping("/{policyId}/claim-evidence")
  @SecurityRequirement(name = "bearerAuth")
  @Operation(
      summary = "Count a policy's submitted claims for policy-service",
      description =
          "Waits for a submission in progress on the policy, then counts the claims that passed the"
              + " hard checks. A policy with no claims, or one not known here, has zero. Only the"
              + " policy-service token may call it (ADR-028).")
  @ApiResponse(responseCode = "200", description = "The count")
  @ApiResponse(responseCode = "400", description = "Not a policy id (VALIDATION_FAILED)")
  @ApiResponse(responseCode = "401", description = "No valid token (UNAUTHENTICATED)")
  @ApiResponse(responseCode = "403", description = "Not the policy-service token (FORBIDDEN)")
  public ClaimEvidence claimEvidence(@PathVariable UUID policyId) {
    return evidence.forPolicy(policyId);
  }
}
