package com.example.insurance.policyservice.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.insurance.events.EventTypes;
import com.example.insurance.events.payment.PremiumPaid;
import com.example.insurance.policyservice.config.PaymentClientProperties;
import com.example.insurance.policyservice.policy.service.PolicyLifecycleService;
import com.example.insurance.policyservice.policy.service.PremiumDecision;
import com.example.insurance.policyservice.policy.service.PremiumReconciliationJob;
import com.example.insurance.policyservice.policy.service.PremiumSettlementClient;
import com.example.insurance.policyservice.policy.service.ServiceTokens;
import com.example.insurance.policyservice.support.PaymentServiceStub;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The reconciliation job against real policies and the payment-service stub (PLAN 11, ADR-027). An
 * event is "lost" by never being sent and "delayed" by being applied after the job ran, so no test
 * waits for Kafka.
 */
class PremiumReconciliationIT extends AbstractPolicyFlowIT {

  private static final Instant NOW = Instant.now();
  private static final Instant LONG_AGO = NOW.minus(Duration.ofHours(2));

  @Autowired PremiumReconciliationJob job;
  @Autowired PolicyLifecycleService lifecycle;
  @Autowired JdbcTemplate jdbc;
  @Autowired ServiceTokens tokens;

  private Bought policy;

  @BeforeEach
  void aPolicyAwaitingPayment() throws Exception {
    PAYMENTS.up();
    PAYMENTS.clearPremiums();
    saveProfile(customer, PRINCIPAL_DOB, "MALE");
    policy = buyPolicy();
  }

  @AfterEach
  void emptyTheStub() {
    PAYMENTS.up();
    PAYMENTS.clearPremiums();
  }

  @Test
  void aPaidPolicyWhoseEventWasLostIsActivatedAndALateEventChangesNothing() throws Exception {
    listed("SUCCEEDED");

    job.reconcile(NOW);

    assertThat(statusOf(policy.policyId())).isEqualTo("ACTIVE");
    assertThat(answerFor(policy.paymentId())).isEqualTo("COVERED");
    assertThat(PAYMENTS.settled().get(0).authorization())
        .isEqualTo("Bearer " + PaymentServiceStub.TOKEN);

    premiumPaidArrives();
    job.reconcile(NOW);

    assertThat(statusOf(policy.policyId())).isEqualTo("ACTIVE");
    assertThat(events(EventTypes.POLICY_ACTIVATED)).isEqualTo(1);
    assertThat(PAYMENTS.settled()).hasSize(1);
  }

  @Test
  void anUnpaidPolicyKeepsWaiting() throws Exception {
    listed("PENDING");
    job.reconcile(NOW);
    listed("FAILED");
    job.reconcile(NOW);

    assertThat(statusOf(policy.policyId())).isEqualTo("PENDING_PAYMENT");
    assertThat(PAYMENTS.settled()).isEmpty();
  }

  @Test
  void aPremiumPaidAsThePolicyWasCancelledForNonPaymentIsNotCovered() throws Exception {
    assertThat(lifecycle.cancelUnpaid(policy.policyId())).isTrue();
    premiumPaidArrives();
    listed("SUCCEEDED");

    job.reconcile(NOW);

    assertThat(answerFor(policy.paymentId())).isEqualTo("NOT_COVERED");
    assertThat(statusOf(policy.policyId())).isEqualTo("CANCELLED");
    assertThat(events(EventTypes.POLICY_ACTIVATED)).isZero();
  }

  @Test
  void aPremiumPaidAsTheHolderCancelledAPendingPolicyIsNotCovered() throws Exception {
    holderCancels();
    listed("SUCCEEDED");

    job.reconcile(NOW);

    assertThat(answerFor(policy.paymentId())).isEqualTo("NOT_COVERED");
  }

  @Test
  void anUnpaidPremiumOfACancelledPolicyIsClosedWhenTheCancellationWasLost() throws Exception {
    lifecycle.cancelUnpaid(policy.policyId());
    listed("PENDING");

    job.reconcile(NOW);

    assertThat(answerFor(policy.paymentId())).isEqualTo("NOT_COVERED");
  }

  @Test
  void aPolicyCancelledAfterItsCoverStartedKeepsThePlansOwnRefund() throws Exception {
    premiumPaidArrives();
    holderCancels();
    // The plan may refund nothing; the amount must not make this look like an unpaid cancellation.
    jdbc.update("update policies set refund_amount = 0 where id = ?", policy.policyId());
    listed("SUCCEEDED");

    job.reconcile(NOW);

    assertThat(answerFor(policy.paymentId())).isEqualTo("COVERED");
  }

  @Test
  void aPremiumWithoutAPolicyIsClosedOnlyOnceItsPurchaseHasCertainlyFailed() {
    UUID young = UUID.randomUUID();
    UUID old = UUID.randomUUID();
    PAYMENTS.unsettled(young, UUID.randomUUID(), "SUCCEEDED", NOW.minus(Duration.ofMinutes(59)));
    PAYMENTS.unsettled(old, UUID.randomUUID(), "SUCCEEDED", NOW.minus(Duration.ofMinutes(61)));

    job.reconcile(NOW);

    assertThat(answerFor(old)).isEqualTo("NOT_COVERED");
    assertThat(PAYMENTS.settled()).hasSize(1);

    job.reconcile(NOW.plus(Duration.ofMinutes(2)));

    assertThat(answerFor(young)).isEqualTo("NOT_COVERED");
  }

  @Test
  void aPremiumThatDoesNotMatchItsPolicyIsNeverSettled() throws Exception {
    PAYMENTS.unsettled(UUID.randomUUID(), policy.policyId(), "SUCCEEDED", LONG_AGO);
    premiumPaidArrives();
    listed("PENDING");

    job.reconcile(NOW);

    assertThat(PAYMENTS.settled()).isEmpty();
    assertThat(statusOf(policy.policyId())).isEqualTo("ACTIVE");
  }

  @Test
  void anOutageChangesNothingAndTheNextRunFinishes() throws Exception {
    listed("SUCCEEDED");
    PAYMENTS.down();

    assertThat(job.reconcile(NOW)).isZero();
    assertThat(statusOf(policy.policyId())).isEqualTo("PENDING_PAYMENT");

    PAYMENTS.up();
    job.reconcile(NOW);
    assertThat(statusOf(policy.policyId())).isEqualTo("ACTIVE");
  }

  @Test
  void aFailedAnswerIsRepeatedWithoutActivatingTwiceAndDoesNotHoldUpTheRest() throws Exception {
    listed("SUCCEEDED");
    PAYMENTS.refuseToSettle(policy.paymentId());
    UUID first = new UUID(0L, 1L);
    UUID last = new UUID(-1L, -1L);
    PAYMENTS.unsettled(first, UUID.randomUUID(), "PENDING", LONG_AGO);
    PAYMENTS.unsettled(last, UUID.randomUUID(), "PENDING", LONG_AGO);

    job.reconcile(NOW);

    assertThat(statusOf(policy.policyId())).isEqualTo("ACTIVE");
    assertThat(PAYMENTS.settled())
        .extracting(PaymentServiceStub.Settled::paymentId)
        .containsExactly(first, last);

    PAYMENTS.acceptSettlements();
    job.reconcile(NOW);

    assertThat(answerFor(policy.paymentId())).isEqualTo("COVERED");
    assertThat(events(EventTypes.POLICY_ACTIVATED)).isEqualTo(1);
  }

  @Test
  void aPremiumThatAlwaysTimesOutDoesNotHoldUpTheOnesAfterIt() throws Exception {
    UUID stuck = new UUID(0L, 1L);
    PAYMENTS.unsettled(stuck, UUID.randomUUID(), "SUCCEEDED", LONG_AGO);
    PAYMENTS.neverAnswer(stuck);
    listed("SUCCEEDED");

    assertThat(impatientJob().reconcile(NOW)).isEqualTo(1);

    assertThat(answerFor(policy.paymentId())).isEqualTo("COVERED");
    assertThat(statusOf(policy.policyId())).isEqualTo("ACTIVE");
    assertThat(PAYMENTS.silentCalls()).isEqualTo(1);
  }

  @Test
  void manyTimeoutsEndTheRunButTheNextRunsReachEveryoneElse() {
    List<UUID> stuck = new ArrayList<>();
    for (int i = 1; i <= 7; i++) {
      UUID id = new UUID(0L, i);
      stuck.add(id);
      PAYMENTS.unsettled(id, UUID.randomUUID(), "SUCCEEDED", LONG_AGO);
      PAYMENTS.neverAnswer(id);
    }
    UUID last = new UUID(-1L, -1L);
    PAYMENTS.unsettled(last, UUID.randomUUID(), "SUCCEEDED", LONG_AGO);
    PremiumReconciliationJob impatient = impatientJob();

    // Bounded: five calls without an answer, then no more.
    assertThat(impatient.reconcile(NOW)).isZero();
    assertThat(PAYMENTS.silentCalls()).isEqualTo(5);
    assertThat(PAYMENTS.settled()).isEmpty();

    // Goes on with the sixth and seventh, reaches the healthy one, then starts again.
    assertThat(impatient.reconcile(NOW)).isEqualTo(1);
    assertThat(answerFor(last)).isEqualTo("NOT_COVERED");
    assertThat(PAYMENTS.silentCalls()).isEqualTo(10);

    // The skipped ones are not forgotten: they are settled once they answer.
    PAYMENTS.clearPremiums();
    stuck.forEach(id -> PAYMENTS.unsettled(id, UUID.randomUUID(), "SUCCEEDED", LONG_AGO));
    assertThat(impatient.reconcile(NOW)).isEqualTo(7);
  }

  @Test
  void everyPageIsRead() {
    for (int i = 0; i < 205; i++) {
      PAYMENTS.unsettled(UUID.randomUUID(), UUID.randomUUID(), "PENDING", LONG_AGO);
    }

    assertThat(job.reconcile(NOW)).isEqualTo(205);
  }

  /** The event, the job and the unpaid deadline all at once: exactly one of them decides. */
  @RepeatedTest(5)
  void reconciliationTheEventAndTheUnpaidJobLeaveOneOutcome() throws Exception {
    List<Callable<Object>> racers = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      racers.add(() -> lifecycle.reconcilePremium(policy.policyId(), policy.paymentId(), true));
      racers.add(() -> lifecycle.cancelUnpaid(policy.policyId()));
      racers.add(() -> {
        premiumPaidArrives();
        return null;
      });
    }
    ExecutorService pool = Executors.newFixedThreadPool(racers.size());
    try {
      for (Future<Object> racer : pool.invokeAll(racers)) {
        try {
          racer.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
          // The loser of a race fails cleanly; Kafka or the next run repeats it.
          assertThat(e.getCause()).isInstanceOf(OptimisticLockingFailureException.class);
        }
      }
    } finally {
      pool.shutdownNow();
    }

    int activated = events(EventTypes.POLICY_ACTIVATED);
    int cancelled = events(EventTypes.POLICY_CANCELLED);
    assertThat(activated + cancelled).isEqualTo(1);
    assertThat(statusOf(policy.policyId())).isEqualTo(activated == 1 ? "ACTIVE" : "CANCELLED");
    // Whoever won, the money follows the policy.
    assertThat(lifecycle.reconcilePremium(policy.policyId(), policy.paymentId(), true))
        .isEqualTo(activated == 1 ? PremiumDecision.COVERED : PremiumDecision.NOT_COVERED);
  }

  @Test
  void whileAnotherInstanceHoldsTheLockTheJobDoesNothing() {
    PAYMENTS.unsettled(UUID.randomUUID(), UUID.randomUUID(), "PENDING", LONG_AGO);
    lockUntil("1 hour");
    job.run();
    assertThat(PAYMENTS.settled()).isEmpty();

    lockUntil("-1 second");
    job.run();
    assertThat(PAYMENTS.settled()).hasSize(1);
  }

  /** The job with a short read timeout, so a call without an answer costs half a second. */
  private PremiumReconciliationJob impatientJob() {
    PaymentClientProperties properties =
        new PaymentClientProperties(
            URI.create(PAYMENTS.baseUrl()),
            Duration.ofSeconds(1),
            Duration.ofMillis(500),
            1,
            Duration.ofMillis(10));
    return new PremiumReconciliationJob(
        new PremiumSettlementClient(properties, tokens),
        lifecycle,
        Clock.systemUTC(),
        Duration.ofHours(1));
  }

  private void lockUntil(String interval) {
    jdbc.update(
        "insert into shedlock (name, lock_until, locked_at, locked_by)"
            + " values ('premium-reconciliation-job',"
            + " timezone('utc', now()) + cast(? as interval), timezone('utc', now()), 'other')"
            + " on conflict (name) do update set lock_until = excluded.lock_until",
        interval);
  }

  /** payment-service lists this policy's premium with {@code status}. */
  private void listed(String status) {
    PAYMENTS.unsettled(policy.paymentId(), policy.policyId(), status, LONG_AGO);
  }

  /** What the Kafka listener does with {@code PremiumPaid}, at the moment the test chooses. */
  private void premiumPaidArrives() {
    lifecycle.onPremiumPaid(
        UUID.randomUUID(),
        new PremiumPaid(
            policy.paymentId(),
            policy.policyId(),
            policy.policyNumber(),
            customerId,
            new BigDecimal("50175.00"),
            "KES",
            "MOCK-1"));
  }

  private void holderCancels() throws Exception {
    var result =
        mockMvc
            .perform(withToken(post("/api/v1/policies/" + policy.policyId() + "/cancel"), customer))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
  }

  private static String answerFor(UUID paymentId) {
    return PAYMENTS.settled().stream()
        .filter(settled -> settled.paymentId().equals(paymentId))
        .map(settled -> JsonPath.<String>read(settled.body(), "$.outcome"))
        .findFirst()
        .orElse(null);
  }

  private int events(String type) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from outbox_events where message_key = ? and event_type = ?",
            Integer.class,
            policy.policyId().toString(),
            type);
    return count == null ? 0 : count;
  }
}
