package com.example.insurance.paymentservice.controller;

import com.example.insurance.paymentservice.dto.CreateIntentRequest;
import com.example.insurance.paymentservice.dto.PaymentResponse;
import com.example.insurance.paymentservice.dto.SettlePremiumRequest;
import com.example.insurance.paymentservice.dto.UnsettledPremium;
import com.example.insurance.paymentservice.service.PaymentService;
import com.example.insurance.paymentservice.service.PremiumSettlementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Called by policy-service with a SERVICE token (ADR-014). Never routed by the gateway, so a
 * customer cannot reach it.
 */
@RestController
@RequestMapping("/internal/payments")
@Tag(
    name = "Internal",
    description =
        "Service-to-service endpoints (SERVICE token only). Not published through the gateway.")
public class InternalPaymentController {

  private final PaymentService payments;
  private final PremiumSettlementService settlements;

  public InternalPaymentController(PaymentService payments, PremiumSettlementService settlements) {
    this.payments = payments;
    this.settlements = settlements;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @SecurityRequirement(name = "bearerAuth")
  @Operation(
      summary = "Create the premium for a policy",
      description =
          "Idempotent on the Idempotency-Key header. policy-service sends the policy id, so a retried "
              + "purchase gets the same payment back.")
  @ApiResponse(responseCode = "201", description = "Payment created, or the earlier one returned")
  @ApiResponse(
      responseCode = "400",
      description =
          "Missing Idempotency-Key (IDEMPOTENCY_KEY_REQUIRED) or invalid body (VALIDATION_FAILED)")
  @ApiResponse(responseCode = "401", description = "No valid token (UNAUTHENTICATED)")
  @ApiResponse(responseCode = "403", description = "Not a SERVICE token (FORBIDDEN)")
  @ApiResponse(
      responseCode = "409",
      description = "The key was used for a different request (IDEMPOTENCY_KEY_REUSED)")
  public PaymentResponse create(
      @RequestHeader(name = IdempotencyKeys.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody CreateIntentRequest request) {
    return payments.createIntent(IdempotencyKeys.require(idempotencyKey), request);
  }

  @GetMapping("/premiums/unsettled")
  @SecurityRequirement(name = "bearerAuth")
  @Operation(
      summary = "List premiums whose policy's fate is not known here",
      description =
          "For policy-service's reconciliation job (ADR-027). Ordered by payment id; pass the last id "
              + "as `after` for the next page. Expired premiums are not listed.")
  @ApiResponse(responseCode = "200", description = "The next premiums; empty at the end")
  @ApiResponse(responseCode = "400", description = "Invalid after or limit (VALIDATION_FAILED)")
  @ApiResponse(responseCode = "401", description = "No valid token (UNAUTHENTICATED)")
  @ApiResponse(responseCode = "403", description = "Not the policy-service token (FORBIDDEN)")
  public List<UnsettledPremium> unsettledPremiums(
      @RequestParam(required = false) UUID after,
      @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit) {
    return settlements.unsettled(after, limit);
  }

  @PutMapping("/premiums/{id}/settlement")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @SecurityRequirement(name = "bearerAuth")
  @Operation(
      summary = "Say what became of a premium's policy",
      description =
          "Idempotent on the payment id, so it needs no Idempotency-Key: a repeat changes nothing. "
              + "COVERED keeps the premium. NOT_COVERED expires an unpaid premium or refunds a paid "
              + "one in full, once (ADR-027).")
  @ApiResponse(responseCode = "204", description = "Applied, now or by an earlier request")
  @ApiResponse(responseCode = "400", description = "Invalid id or body (VALIDATION_FAILED)")
  @ApiResponse(responseCode = "401", description = "No valid token (UNAUTHENTICATED)")
  @ApiResponse(responseCode = "403", description = "Not the policy-service token (FORBIDDEN)")
  @ApiResponse(
      responseCode = "404",
      description = "No premium with this id for this policy (PAYMENT_NOT_FOUND)")
  @ApiResponse(
      responseCode = "409",
      description =
          "COVERED for a premium that was not paid (PREMIUM_NOT_PAID), or a concurrent change "
              + "(CONFLICT)")
  public void settlePremium(
      @PathVariable UUID id, @Valid @RequestBody SettlePremiumRequest request) {
    settlements.applyOutcome(id, request.policyId(), request.outcome());
  }
}
