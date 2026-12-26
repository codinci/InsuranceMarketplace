package com.example.insurance.policyservice.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.insurance.events.EventTypes;
import com.example.insurance.events.claim.ClaimSubmitted;
import com.example.insurance.policyservice.config.ClaimClientConfig;
import com.example.insurance.policyservice.policy.messaging.Topics;
import com.example.insurance.policyservice.policy.repository.PolicyClaimRepository;
import com.example.insurance.policyservice.policy.service.ServiceTokens;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A refund that depends on claims is decided by claim-service's own count (ADR-028), not by the
 * events that happen to have arrived. The stub plays claim-service; its side of the ordering is
 * covered by claim-service's ClaimEvidenceIT.
 */
class CancellationClaimEvidenceIT extends AbstractPolicyFlowIT {

  @Autowired JdbcTemplate jdbc;
  @Autowired PolicyClaimRepository counted;
  @Autowired ServiceTokens tokens;

  @Autowired
  @Qualifier(ClaimClientConfig.BREAKER)
  CircuitBreaker breaker;

  private UUID policyId;

  @BeforeEach
  void anActivePolicy() throws Exception {
    PAYMENTS.up();
    CLAIMS.up();
    breaker.reset();
    saveProfile(customer, PRINCIPAL_DOB, "MALE");
    policyId = activePolicy();
  }

  @AfterEach
  void claimServiceIsBack() {
    CLAIMS.up();
    breaker.reset();
  }

  @Test
  void aClaimWhoseEventIsDelayedStillStopsTheRefund() throws Exception {
    CLAIMS.submitted(policyId, 1);
    assertThat(counted.countByPolicyId(policyId)).as("the event has not arrived").isZero();

    MvcResult result = cancel();

    assertCancelledWithoutRefund(result);

    // The late event changes nothing: the decision was already right.
    UUID claimId = announceClaim();
    awaitCounted(claimId);
    assertThat(storedRefund()).isEqualByComparingTo("0.00");
    assertThat(cancellationsSent()).isEqualTo(1);
  }

  @Test
  void aClaimSubmittedWhileTheCancellationRunsStopsTheRefund() throws Exception {
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch submitted = new CountDownLatch(1);
    CLAIMS.beforeCounting(
        policyId,
        () -> {
          asked.countDown();
          await(submitted);
        });
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<MvcResult> cancelling = pool.submit(this::cancel);
      await(asked);
      assertThat(statusOf(policyId)).as("nothing is decided yet").isEqualTo("ACTIVE");
      CLAIMS.submitted(policyId, 1);
      submitted.countDown();

      assertCancelledWithoutRefund(cancelling.get(30, TimeUnit.SECONDS));
    } finally {
      submitted.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void aSecondCancellationDuringTheCheckGivesOneRefundDecision() throws Exception {
    // The second request runs from start to finish while the first waits for its claim count.
    MvcResult[] second = new MvcResult[1];
    CLAIMS.beforeCounting(policyId, () -> second[0] = cancelUnchecked());

    MvcResult first = cancel();

    assertThat(second[0].getResponse().getStatus()).isEqualTo(200);
    assertProblem(first, 409, "CONFLICT");
    assertThat(cancellationsSent()).isEqualTo(1);
  }

  @Test
  void anOutageCancelsNothingAndTheRetrySeesClaimsMadeMeanwhile() throws Exception {
    CLAIMS.down();

    assertProblem(cancel(), 503, "CLAIMS_UNAVAILABLE");

    assertThat(statusOf(policyId)).isEqualTo("ACTIVE");
    assertThat(storedRefund()).isNull();
    assertThat(cancellationsSent()).isZero();

    CLAIMS.up();
    CLAIMS.submitted(policyId, 1);
    assertCancelledWithoutRefund(cancel());
    assertThat(cancellationsSent()).isEqualTo(1);
  }

  @Test
  void aRetryAfterAnOutagePaysAValidRefundOnce() throws Exception {
    CLAIMS.down();
    assertProblem(cancel(), 503, "CLAIMS_UNAVAILABLE");
    CLAIMS.up();

    MvcResult result = cancel();

    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(refundOf(result)).isPositive();
    assertProblem(cancel(), 409, "POLICY_NOT_CANCELLABLE");
    assertThat(cancellationsSent()).isEqualTo(1);
  }

  @Test
  void aStalledTokenRefreshCancelsNothingAndTheRetryRefunds() throws Exception {
    tokens.forget();
    PAYMENTS.stallTokens();
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      assertProblem(pool.submit(this::cancel).get(30, TimeUnit.SECONDS), 503, "CLAIMS_UNAVAILABLE");
    } finally {
      PAYMENTS.releaseTokens();
      pool.shutdownNow();
    }
    assertThat(statusOf(policyId)).isEqualTo("ACTIVE");
    assertThat(storedRefund()).isNull();
    assertThat(cancellationsSent()).isZero();
    assertThat(CLAIMS.received(policyId)).isEmpty();

    MvcResult result = cancel();

    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(refundOf(result)).isPositive();
    assertThat(cancellationsSent()).isEqualTo(1);
  }

  @Test
  void aClaimAlreadyCountedHereNeedsNoCall() throws Exception {
    awaitCounted(announceClaim());
    CLAIMS.down();

    assertCancelledWithoutRefund(cancel());
    assertThat(CLAIMS.received(policyId)).isEmpty();
  }

  @Test
  void aPlanWhoseRefundIgnoresClaimsIsCancelledDuringAnOutage() throws Exception {
    planId =
        publishedPlan(
            insurerId,
            planJson(
                "acacia-standard.v1.json", insurerCode, version(2).andThen(claimsDoNotMatter())));
    policyId = activePolicy();
    CLAIMS.down();

    MvcResult result = cancel();

    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(refundOf(result)).isPositive();
    assertThat(CLAIMS.received(policyId)).isEmpty();
  }

  @Test
  void aRefundAlreadyRuledOutByTimeNeedsNoCall() throws Exception {
    jdbc.update(
        "update policies set start_date = ?, end_date = ? where id = ?",
        TODAY.minusMonths(6),
        TODAY.minusMonths(6).plusYears(1).minusDays(1),
        policyId);
    CLAIMS.down();

    assertCancelledWithoutRefund(cancel());
    assertThat(CLAIMS.received(policyId)).isEmpty();
  }

  private static Consumer<JsonNode> claimsDoNotMatter() {
    return plan ->
        ((ObjectNode) plan.get("plan").get("cancellation").get("refund"))
            .put("noRefundIfClaims", false);
  }

  private UUID activePolicy() throws Exception {
    Bought bought = buyPolicy();
    pay(bought);
    return bought.policyId();
  }

  private MvcResult cancel() throws Exception {
    return mockMvc
        .perform(withToken(post("/api/v1/policies/" + policyId + "/cancel"), customer))
        .andReturn();
  }

  private MvcResult cancelUnchecked() {
    try {
      return cancel();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private void assertCancelledWithoutRefund(MvcResult result) throws Exception {
    assertThat(result.getResponse().getStatus())
        .as(result.getResponse().getContentAsString())
        .isEqualTo(200);
    assertThat((String) read(result, "$.status")).isEqualTo("CANCELLED");
    assertThat(refundOf(result)).isEqualByComparingTo("0.00");
  }

  private static BigDecimal refundOf(MvcResult result) throws Exception {
    Object refund = read(result, "$.refundAmount");
    return new BigDecimal(refund.toString());
  }

  private BigDecimal storedRefund() {
    return jdbc.queryForObject(
        "select refund_amount from policies where id = ?", BigDecimal.class, policyId);
  }

  /** PolicyCancelled rows in the outbox: at most one refund instruction may ever leave here. */
  private int cancellationsSent() {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from outbox_events where event_type = ? and message_key = ?",
            Integer.class,
            EventTypes.POLICY_CANCELLED,
            policyId.toString());
    return count == null ? 0 : count;
  }

  private UUID announceClaim() throws Exception {
    UUID claimId = UUID.randomUUID();
    publish(
        Topics.CLAIM_EVENTS,
        claimId.toString(),
        EventTypes.CLAIM_SUBMITTED,
        UUID.randomUUID(),
        insurerId,
        new ClaimSubmitted(
            claimId,
            "CLM-TEST-1",
            policyId,
            customerId,
            "m1",
            "OUTPATIENT",
            "OP-CONSULT",
            "ILLNESS",
            TODAY,
            new BigDecimal("1500.00"),
            "KES",
            Instant.now()));
    return claimId;
  }

  private void awaitCounted(UUID claimId) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!counted.existsById(claimId) && System.nanoTime() < deadline) {
      Thread.sleep(200);
    }
    assertThat(counted.existsById(claimId)).isTrue();
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
