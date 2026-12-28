package com.example.insurance.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Sets a new password with the token from a reset link.")
public record PasswordResetConfirmation(
    @Schema(description = "The token from the link. It works once.") @NotBlank @Size(max = 100)
        String token,
    @Schema(
            description = "At least 12 and at most 72 characters (72 bytes in UTF-8).",
            example = "correct horse battery")
        @NotBlank
        @Size(min = 12, max = 72)
        String newPassword) {}
