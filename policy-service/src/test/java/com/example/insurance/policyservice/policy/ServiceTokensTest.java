package com.example.insurance.policyservice.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.example.insurance.policyservice.config.ServiceAuthProperties;
import com.example.insurance.policyservice.policy.service.PaymentClient;
import com.example.insurance.policyservice.policy.service.ServiceTokens;
import com.example.insurance.policyservice.support.PaymentServiceStub;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A stalled auth-service must fail every caller in bounded time, not queue them up (ADR-028). */
class ServiceTokensTest {

  private static final int CALLERS = 8;

  private final PaymentServiceStub auth = PaymentServiceStub.start();
  private final ExecutorService pool = Executors.newFixedThreadPool(CALLERS);
  private final ServiceTokens tokens =
      new ServiceTokens(
          new ServiceAuthProperties(
              URI.create(auth.baseUrl() + "/internal/service-token"),
              "policy-service",
              "test-only-secret",
              Duration.ofMillis(500),
              Duration.ofMillis(500)),
          Clock.systemUTC());

  @AfterEach
  void stop() {
    auth.stop();
    pool.shutdownNow();
  }

  @Test
  void everyCallerFailsInTimeWhileTheRefreshIsStalledAndRecoversAfter() throws Exception {
    auth.stallTokens();
    List<Future<String>> callers = new ArrayList<>();
    for (int i = 0; i < CALLERS; i++) {
      callers.add(pool.submit(tokens::token));
    }

    for (Future<String> caller : callers) {
      assertThatThrownBy(() -> caller.get(10, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class)
          .satisfies(e -> assertThat(PaymentClient.isTransient(e.getCause())).isTrue());
    }
    assertThat(auth.tokenRequests()).as("some gave up waiting their turn").isLessThan(CALLERS);

    auth.releaseTokens();
    assertThat(tokens.token()).isEqualTo(PaymentServiceStub.TOKEN);
  }

  @Test
  void droppingATokenDoesNotWaitForAStalledRefresh() throws Exception {
    auth.stallTokens();
    Future<String> caller = pool.submit(tokens::token);
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (auth.tokenRequests() == 0 && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }

    assertTimeout(Duration.ofMillis(400), tokens::forget);
    auth.releaseTokens();
    caller.cancel(true);
  }
}
