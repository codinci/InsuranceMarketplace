package com.example.insurance.paymentservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

@Schema(description = "Sent by policy-service (SERVICE token only): what became of the policy.")
public record SettlePremiumRequest(
    @NotNull @Schema(description = "The premium's policy; must match the payment") UUID policyId,
    @NotNull
        @Schema(
            description =
                "COVERED keeps the premium. NOT_COVERED expires an unpaid premium and refunds a paid "
                    + "one in full.")
        PremiumOutcome outcome) {}
