package com.example.insurance.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.insurance.auth.config.PasswordResetProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class PasswordResetRateLimiterTest {

  private final PasswordResetRateLimiter limiter = limiter(3, 2, 2);

  private static PasswordResetRateLimiter limiter(int perIp, int perEmail, int confirmations) {
    return new PasswordResetRateLimiter(
        new PasswordResetProperties(
            null,
            null,
            0,
            null,
            null,
            null,
            Duration.ofMinutes(15),
            perIp,
            perEmail,
            confirmations));
  }

  @Test
  void anEmailIsLimitedAcrossClients() {
    assertThat(limiter.allowRequest("10.0.0.1", "a@example.com")).isTrue();
    assertThat(limiter.allowRequest("10.0.0.2", "a@example.com")).isTrue();
    assertThat(limiter.allowRequest("10.0.0.3", "a@example.com")).isFalse();
  }

  @Test
  void aBlockedClientDoesNotUseUpSomeoneElsesEmailBudget() {
    for (String email : new String[] {"a@example.com", "b@example.com", "c@example.com"}) {
      assertThat(limiter.allowRequest("10.0.0.1", email)).isTrue();
    }
    for (int attempt = 0; attempt < 5; attempt++) {
      assertThat(limiter.allowRequest("10.0.0.1", "victim@example.com")).isFalse();
    }

    assertThat(limiter.allowRequest("10.0.0.2", "victim@example.com")).isTrue();
  }

  @Test
  void confirmationsHaveTheirOwnBudgetPerClient() {
    assertThat(limiter.allowConfirmation("10.0.0.1")).isTrue();
    assertThat(limiter.allowConfirmation("10.0.0.1")).isTrue();
    assertThat(limiter.allowConfirmation("10.0.0.1")).isFalse();
    assertThat(limiter.allowConfirmation("10.0.0.2")).isTrue();
    assertThat(limiter.allowRequest("10.0.0.1", "a@example.com")).isTrue();
  }

  @Test
  void theNumberOfBucketsIsBounded() {
    PasswordResetRateLimiter wide = limiter(Integer.MAX_VALUE, 1, 1);
    for (int i = 0; i < PasswordResetRateLimiter.MAX_BUCKETS + 50; i++) {
      wide.allowRequest("10.0.0.1", i + "@example.com");
    }

    assertThat(wide.size()).isEqualTo(PasswordResetRateLimiter.MAX_BUCKETS);
  }
}
