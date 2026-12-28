package com.example.insurance.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Asks for a password reset link.")
public record PasswordResetRequest(
    @Schema(example = "ama@example.com") @NotBlank @Email @Size(max = 254) String email) {}
