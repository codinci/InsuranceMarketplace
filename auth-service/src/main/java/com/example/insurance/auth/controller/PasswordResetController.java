package com.example.insurance.auth.controller;

import com.example.insurance.auth.dto.PasswordResetConfirmation;
import com.example.insurance.auth.dto.PasswordResetRequest;
import com.example.insurance.auth.service.PasswordResetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Password recovery for customers (ADR-030). Neither endpoint says whether an account exists. */
@RestController
@RequestMapping("/api/v1/auth/password-reset")
@Tag(name = "Password reset", description = "Recovery of a customer's password by an emailed link.")
public class PasswordResetController {

  private final PasswordResetService passwordReset;

  public PasswordResetController(PasswordResetService passwordReset) {
    this.passwordReset = passwordReset;
  }

  @PostMapping("/request")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      summary = "Ask for a reset link",
      description =
          "The answer is the same whether or not a customer account has this email. A new link "
              + "replaces the previous one. Staff accounts cannot be recovered here.")
  @ApiResponse(responseCode = "202", description = "Accepted. A link is sent if the account exists")
  @ApiResponse(responseCode = "400", description = "Validation failed (code VALIDATION_FAILED)")
  @ApiResponse(responseCode = "429", description = "Too many requests (code RATE_LIMITED)")
  @ApiResponse(
      responseCode = "503",
      description = "Password reset is turned off here (code PASSWORD_RESET_UNAVAILABLE)")
  public void request(@Valid @RequestBody PasswordResetRequest request, HttpServletRequest http) {
    passwordReset.request(request.email(), http.getRemoteAddr());
  }

  @PostMapping("/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      summary = "Set a new password",
      description =
          "Uses up the token, ends every earlier login of the account and clears a lockout. Access "
              + "tokens already issued stay valid until they expire, at most 15 minutes later. It "
              + "does not log in.")
  @ApiResponse(responseCode = "204", description = "Password changed")
  @ApiResponse(
      responseCode = "400",
      description =
          "The token is unknown, expired or already used (code INVALID_RESET_TOKEN), or validation "
              + "failed (code VALIDATION_FAILED), which does not use up the token")
  @ApiResponse(
      responseCode = "409",
      description = "The account changed at the same time (code CONFLICT). The token still works")
  @ApiResponse(responseCode = "429", description = "Too many requests (code RATE_LIMITED)")
  @ApiResponse(
      responseCode = "503",
      description = "Password reset is turned off here (code PASSWORD_RESET_UNAVAILABLE)")
  public void confirm(
      @Valid @RequestBody PasswordResetConfirmation request, HttpServletRequest http) {
    passwordReset.confirm(request.token(), request.newPassword(), http.getRemoteAddr());
  }
}
