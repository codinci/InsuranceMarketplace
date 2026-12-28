package com.example.insurance.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** What a browser session may know. The refresh token is only in the cookie (ADR-032). */
@Schema(description = "A new access token. The refresh token is in an HttpOnly cookie.")
public record SessionResponse(
    @Schema(description = "Keep it in memory only.") String accessToken,
    @Schema(example = "Bearer") String tokenType,
    @Schema(description = "Seconds until the access token expires.", example = "900")
        long expiresIn) {

  public static SessionResponse of(TokenResponse tokens) {
    return new SessionResponse(tokens.accessToken(), tokens.tokenType(), tokens.expiresIn());
  }
}
