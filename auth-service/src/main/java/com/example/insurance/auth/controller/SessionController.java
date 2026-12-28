package com.example.insurance.auth.controller;

import com.example.insurance.auth.dto.LoginRequest;
import com.example.insurance.auth.dto.SessionResponse;
import com.example.insurance.auth.dto.TokenResponse;
import com.example.insurance.auth.exception.ApiException;
import com.example.insurance.auth.exception.ErrorCode;
import com.example.insurance.auth.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Login, refresh and logout for a browser app on the same origin as the API (ADR-032). The refresh
 * token travels only in an HttpOnly cookie. API clients keep using {@link AuthController}.
 *
 * <p>A browser adds the cookie by itself, so every call must also carry {@value #MARKER}. A page of
 * another origin cannot send that header without a CORS preflight, which the gateway refuses.
 */
@RestController
@RequestMapping(SessionCookies.PATH)
@Tag(
    name = "Browser session",
    description = "Login that survives a page reload, without exposing the refresh token.")
public class SessionController {

  static final String MARKER = "X-Session-Request";
  private static final String MARKER_HELP =
      "Any value. Shows that the call comes from the app itself.";
  private static final String FETCH_SITE = "Sec-Fetch-Site";

  private final AuthService authService;
  private final SessionCookies cookies;

  SessionController(AuthService authService, SessionCookies cookies) {
    this.authService = authService;
    this.cookies = cookies;
  }

  @PostMapping
  @Operation(
      summary = "Start a browser session",
      description =
          "Logs in like POST /api/v1/auth/login, but puts the refresh token in an HttpOnly cookie "
              + "and leaves it out of the body. A session this browser already had ends.")
  @ApiResponse(responseCode = "200", description = "Logged in, and the cookie is set")
  @ApiResponse(responseCode = "400", description = "Validation failed (code VALIDATION_FAILED)")
  @ApiResponse(
      responseCode = "401",
      description = "Wrong email or password (code INVALID_CREDENTIALS)")
  @ApiResponse(
      responseCode = "403",
      description = "X-Session-Request missing, or a cross-site request (code CSRF_REJECTED)")
  @ApiResponse(
      responseCode = "423",
      description = "Account locked after repeated failures (code ACCOUNT_LOCKED)")
  @ApiResponse(responseCode = "429", description = "Too many attempts (code RATE_LIMITED)")
  public SessionResponse startSession(
      @Parameter(required = true, description = MARKER_HELP)
          @RequestHeader(name = MARKER, required = false)
          String marker,
      @Parameter(hidden = true) @RequestHeader(name = FETCH_SITE, required = false)
          String fetchSite,
      @Parameter(hidden = true) @CookieValue(name = SessionCookies.NAME, required = false)
          String previous,
      @Valid @RequestBody LoginRequest login,
      HttpServletRequest request,
      HttpServletResponse response) {
    requireOwnPage(marker, fetchSite);
    TokenResponse tokens = authService.login(login, request.getRemoteAddr());
    if (previous != null) {
      // Its cookie is about to be replaced, so nobody could end it later.
      authService.logout(previous);
    }
    return answer(tokens, response);
  }

  @PostMapping("/refresh")
  @Operation(
      summary = "Continue a browser session",
      description =
          "Reads the refresh token from the cookie and replaces both tokens. A page calls it when it "
              + "loads and before the access token expires. If the answer is lost, the same cookie "
              + "works again for 30 seconds. Any other reuse ends the session.")
  @ApiResponse(responseCode = "200", description = "New access token, and the cookie is replaced")
  @ApiResponse(
      responseCode = "401",
      description =
          "No cookie, or its token is invalid, expired or reused (INVALID_REFRESH_TOKEN, "
              + "REFRESH_TOKEN_REUSED). The cookie is removed")
  @ApiResponse(
      responseCode = "403",
      description = "X-Session-Request missing, or a cross-site request (code CSRF_REJECTED)")
  public SessionResponse refreshSession(
      @Parameter(required = true, description = MARKER_HELP)
          @RequestHeader(name = MARKER, required = false)
          String marker,
      @Parameter(hidden = true) @RequestHeader(name = FETCH_SITE, required = false)
          String fetchSite,
      @Parameter(hidden = true) @CookieValue(name = SessionCookies.NAME, required = false)
          String refreshToken,
      HttpServletResponse response) {
    requireOwnPage(marker, fetchSite);
    if (refreshToken == null) {
      throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN, "There is no session to continue.");
    }
    TokenResponse tokens;
    try {
      tokens = authService.refreshSession(refreshToken);
    } catch (ApiException ex) {
      response.addHeader(HttpHeaders.SET_COOKIE, cookies.cleared());
      throw ex;
    }
    return answer(tokens, response);
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      summary = "End the browser session",
      description =
          "Revokes the login and removes the cookie. Idempotent: without a session it also returns "
              + "204.")
  @ApiResponse(responseCode = "204", description = "Logged out")
  @ApiResponse(
      responseCode = "403",
      description = "X-Session-Request missing, or a cross-site request (code CSRF_REJECTED)")
  public void endSession(
      @Parameter(required = true, description = MARKER_HELP)
          @RequestHeader(name = MARKER, required = false)
          String marker,
      @Parameter(hidden = true) @RequestHeader(name = FETCH_SITE, required = false)
          String fetchSite,
      @Parameter(hidden = true) @CookieValue(name = SessionCookies.NAME, required = false)
          String refreshToken,
      HttpServletResponse response) {
    requireOwnPage(marker, fetchSite);
    if (refreshToken != null) {
      authService.logout(refreshToken);
    }
    response.addHeader(HttpHeaders.SET_COOKIE, cookies.cleared());
  }

  private SessionResponse answer(TokenResponse tokens, HttpServletResponse response) {
    response.addHeader(HttpHeaders.SET_COOKIE, cookies.holding(tokens.refreshToken()));
    return SessionResponse.of(tokens);
  }

  /** Browsers that send Sec-Fetch-Site also say whether the page is from the same origin. */
  private static void requireOwnPage(String marker, String fetchSite) {
    if (marker == null || (fetchSite != null && !"same-origin".equals(fetchSite))) {
      throw new ApiException(
          ErrorCode.CSRF_REJECTED, "This request must come from the app's own pages.");
    }
  }
}
