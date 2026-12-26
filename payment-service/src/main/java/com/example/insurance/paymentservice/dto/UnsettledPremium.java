package com.example.insurance.paymentservice.dto;

import com.example.insurance.paymentservice.domain.Payment;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "A premium whose policy's fate payment-service does not know yet.")
public record UnsettledPremium(
    UUID paymentId,
    UUID policyId,
    @Schema(description = "PENDING, FAILED or SUCCEEDED", example = "SUCCEEDED") String status,
    Instant createdAt) {

  public static UnsettledPremium of(Payment premium) {
    return new UnsettledPremium(
        premium.getId(),
        premium.getReferenceId(),
        premium.getStatus().name(),
        premium.getCreatedAt());
  }
}
