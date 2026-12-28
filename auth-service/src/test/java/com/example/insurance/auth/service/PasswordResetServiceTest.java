package com.example.insurance.auth.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.insurance.auth.config.PasswordResetProperties;
import com.example.insurance.auth.config.PasswordResetProperties.Delivery;
import com.example.insurance.auth.exception.ApiException;
import com.example.insurance.auth.exception.ErrorCode;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;

class PasswordResetServiceTest {

  private final PasswordResetTokens tokens = mock(PasswordResetTokens.class);
  private final PasswordResetMailer mailer = mock(PasswordResetMailer.class);
  private final PasswordResetProperties properties =
      new PasswordResetProperties(
          Delivery.SANDBOX,
          "localhost",
          1025,
          "no-reply@example.com",
          URI.create("http://localhost:5173/"),
          Duration.ofMinutes(30),
          Duration.ofMinutes(15),
          1000,
          1000,
          1);
  private final PasswordResetService service =
      new PasswordResetService(
          properties, new PasswordResetRateLimiter(properties), tokens, mailer);

  @AfterEach
  void stop() {
    service.stop();
  }

  @Test
  void aFailedDeliveryIsHiddenAndDoesNotStopTheNextOne() {
    when(tokens.issue(anyString())).thenReturn(Optional.of("raw"));
    doThrow(new MailSendException("refused")).when(mailer).send("a@example.com", "raw");

    assertThatCode(() -> service.request("A@Example.com ", "10.0.0.1")).doesNotThrowAnyException();
    service.request("b@example.com", "10.0.0.1");

    verify(mailer, timeout(5000)).send("b@example.com", "raw");
    verify(mailer).send("a@example.com", "raw");
  }

  @Test
  void theAnswerDoesNotWaitForTheLookupAndAFullQueueIsHiddenToo() {
    CountDownLatch slow = new CountDownLatch(1);
    when(tokens.issue(anyString()))
        .thenAnswer(call -> {
          slow.await();
          return Optional.empty();
        });

    assertThatCode(
            () -> {
              for (int i = 0; i < 150; i++) {
                service.request("a@example.com", "10.0.0.1");
              }
            })
        .doesNotThrowAnyException();
    slow.countDown();
  }

  @Test
  void confirmationsAreLimitedBeforeTheTokenIsRead() {
    service.confirm("raw", "a-long-enough-password", "10.0.0.1");

    assertThatThrownBy(() -> service.confirm("other", "a-long-enough-password", "10.0.0.1"))
        .isInstanceOfSatisfying(
            ApiException.class,
            ex ->
                org.assertj.core.api.Assertions.assertThat(ex.code())
                    .isEqualTo(ErrorCode.RATE_LIMITED));
    verify(tokens, never()).redeem("other", "a-long-enough-password");
  }
}
