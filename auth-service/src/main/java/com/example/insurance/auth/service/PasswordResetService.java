package com.example.insurance.auth.service;

import com.example.insurance.auth.config.PasswordResetProperties;
import com.example.insurance.auth.exception.ApiException;
import com.example.insurance.auth.exception.ErrorCode;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Password recovery (ADR-030). A request is answered before the account is looked up, so neither
 * the answer nor its timing says whether the account exists. The lookup and the mail run on one
 * background thread. A restart loses waiting requests, and the customer asks again: the raw token
 * is never written anywhere it could be resumed from.
 */
@Service
public class PasswordResetService {

  private static final Logger LOG = LoggerFactory.getLogger(PasswordResetService.class);
  private static final int MAX_WAITING = 100;

  private final PasswordResetProperties properties;
  private final PasswordResetRateLimiter rateLimiter;
  private final PasswordResetTokens tokens;
  private final PasswordResetMailer mailer;
  private final ThreadPoolExecutor worker =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(MAX_WAITING),
          Thread.ofPlatform().name("password-reset").daemon().factory());

  public PasswordResetService(
      PasswordResetProperties properties,
      PasswordResetRateLimiter rateLimiter,
      PasswordResetTokens tokens,
      PasswordResetMailer mailer) {
    this.properties = properties;
    this.rateLimiter = rateLimiter;
    this.tokens = tokens;
    this.mailer = mailer;
  }

  public void request(String requestedEmail, String clientIp) {
    checkEnabled();
    String email = UserSummaries.normaliseEmail(requestedEmail);
    if (!rateLimiter.allowRequest(clientIp, email)) {
      throw rateLimited();
    }
    try {
      worker.execute(() -> sendLink(email));
    } catch (RejectedExecutionException ex) {
      LOG.warn("A password reset request was dropped because too many are waiting.");
    }
  }

  public void confirm(String rawToken, String newPassword, String clientIp) {
    checkEnabled();
    if (!rateLimiter.allowConfirmation(clientIp)) {
      throw rateLimited();
    }
    // Before the token is touched, so a password that is too long does not use it up.
    AuthService.checkPasswordLength(newPassword);
    tokens.redeem(rawToken, newPassword);
  }

  @PreDestroy
  void stop() {
    worker.shutdownNow();
  }

  private void sendLink(String email) {
    try {
      tokens.issue(email).ifPresent(rawToken -> mailer.send(email, rawToken));
    } catch (RuntimeException ex) {
      // Mail exceptions can name the recipient, so only the type is logged.
      LOG.warn("A password reset link could not be sent ({}).", ex.getClass().getSimpleName());
    }
  }

  private void checkEnabled() {
    if (!properties.enabled()) {
      throw new ApiException(
          ErrorCode.PASSWORD_RESET_UNAVAILABLE, "Password reset is not available.");
    }
  }

  private static ApiException rateLimited() {
    return new ApiException(
        ErrorCode.RATE_LIMITED, "Too many password reset attempts. Wait and try again.");
  }
}
