package com.example.insurance.auth.controller;

import com.example.insurance.auth.config.AuthProperties;
import java.time.Duration;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * The refresh cookie of a browser session (ADR-032). Scripts cannot read it, other sites cannot
 * make the browser send it, and it goes to the session endpoints only. It has no expiry, so closing
 * the browser drops it. The token inside expires on the server.
 */
@Component
class SessionCookies {

  static final String NAME = "refresh_session";
  static final String PATH = "/api/v1/auth/session";

  private final boolean secure;

  SessionCookies(AuthProperties properties) {
    this.secure = properties.session().cookieSecure();
  }

  String holding(String refreshToken) {
    return cookie(refreshToken).build().toString();
  }

  String cleared() {
    return cookie("").maxAge(Duration.ZERO).build().toString();
  }

  private ResponseCookie.ResponseCookieBuilder cookie(String value) {
    return ResponseCookie.from(NAME, value)
        .httpOnly(true)
        .secure(secure)
        .sameSite("Strict")
        .path(PATH);
  }
}
