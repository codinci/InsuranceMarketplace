package com.example.insurance.policyservice.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.example.insurance.policyservice.config.ClaimClientConfig;
import com.example.insurance.policyservice.config.ClaimClientProperties;
import com.example.insurance.policyservice.config.ServiceAuthProperties;
import com.example.insurance.policyservice.exception.ApiException;
import com.example.insurance.policyservice.exception.ErrorCode;
import com.example.insurance.policyservice.policy.service.ClaimEvidenceClient;
import com.example.insurance.policyservice.policy.service.ServiceTokens;
import com.example.insurance.policyservice.support.ClaimServiceStub;
import com.example.insurance.policyservice.support.PaymentServiceStub;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The claim-service client against an HTTP stub (ADR-028). Every way of not getting a clear count
 * must end in CLAIMS_UNAVAILABLE, never in zero.
 */
class ClaimEvidenceClientTest {

  private static final UUID POLICY = UUID.fromString("5f0c2f1e-1111-4222-8333-944455556666");

  private final ClaimServiceStub stub = ClaimServiceStub.start();
  private final PaymentServiceStub auth = PaymentServiceStub.start();
  private final ClaimClientConfig config = new ClaimClientConfig();

  private CircuitBreaker breaker;
  private ClaimEvidenceClient client;

  @BeforeEach
  void client() {
    ClaimClientProperties properties =
        new ClaimClientProperties(
            URI.create(stub.baseUrl()),
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            3,
            Duration.ofMillis(10));
    breaker = config.claimCircuitBreaker();
    ServiceTokens tokens =
        new ServiceTokens(
            new ServiceAuthProperties(
                URI.create(auth.baseUrl() + "/internal/service-token"),
                "policy-service",
                "test-only-secret",
                Duration.ofSeconds(1),
                Duration.ofMillis(200)),
            Clock.systemUTC());
    client = new ClaimEvidenceClient(properties, tokens, breaker, config.claimRetry(properties));
  }

  @AfterEach
  void stopStubs() {
    stub.stop();
    auth.stop();
  }

  @Test
  void theCountIsAskedForWithTheServiceToken() {
    stub.submitted(POLICY, 2);

    assertThat(client.submittedClaims(POLICY)).isEqualTo(2);
    assertThat(stub.received(POLICY))
        .containsExactly(
            new ClaimServiceStub.Received("Bearer " + PaymentServiceStub.TOKEN, POLICY));
  }

  @Test
  void aShortOutageIsRetriedAndTheLatestCountIsUsed() {
    stub.failNext(2, 503);
    stub.submitted(POLICY, 1);

    assertThat(client.submittedClaims(POLICY)).isEqualTo(1);
    assertThat(stub.received(POLICY)).hasSize(3);
  }

  @Test
  void aRejectedTokenIsReplacedOnTheRetry() {
    stub.failNext(1, 401);

    assertThat(client.submittedClaims(POLICY)).isZero();
    assertThat(auth.tokenRequests()).isEqualTo(2);
  }

  @Test
  void anOutageIsNeverReadAsNoClaimsAndOpensTheBreaker() {
    stub.down();
    assertUnavailable();
    assertThat(stub.received(POLICY)).hasSize(3);
    assertUnavailable();
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    int callsSoFar = stub.received(POLICY).size();

    assertUnavailable();
    assertThat(stub.received(POLICY)).hasSize(callsSoFar);
  }

  @Test
  void aStalledCountIsAskedForAgain() {
    CountDownLatch never = new CountDownLatch(1);
    stub.beforeCounting(
        POLICY,
        () -> {
          try {
            never.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    stub.submitted(POLICY, 1);

    assertThat(client.submittedClaims(POLICY)).isEqualTo(1);
    assertThat(stub.received(POLICY)).hasSize(2);
  }

  @Test
  void aStalledTokenRefreshFailsInTimeAndTheNextCallRecovers() {
    auth.stallTokens();

    assertTimeout(Duration.ofSeconds(10), this::assertUnavailable);
    assertThat(auth.tokenRequests()).as("a stall is retried").isEqualTo(3);
    assertThat(stub.received(POLICY)).as("no question is sent without a token").isEmpty();

    auth.releaseTokens();
    stub.submitted(POLICY, 1);
    assertThat(client.submittedClaims(POLICY)).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(ints = {403, 404})
  void aRefusalIsNotRetriedAndNotReadAsNoClaims(int status) {
    stub.failNext(1, status);

    assertUnavailable();
    assertThat(stub.received(POLICY)).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "null",
        "not json",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\"}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":-1}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":null}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":0.5}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":0.0}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":-0.5}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":\"0\"}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":\"\"}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":false}",
        "{\"policyId\":\"5f0c2f1e-1111-4222-8333-944455556666\",\"submittedClaims\":18446744073709551616}",
        "{\"policyId\":\"00000000-0000-4000-8000-000000000001\",\"submittedClaims\":0}"
      })
  void anUnusableAnswerIsNotReadAsNoClaims(String body) {
    stub.answerWith(body);

    assertUnavailable();
  }

  private void assertUnavailable() {
    assertThatThrownBy(() -> client.submittedClaims(POLICY))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CLAIMS_UNAVAILABLE));
  }
}
