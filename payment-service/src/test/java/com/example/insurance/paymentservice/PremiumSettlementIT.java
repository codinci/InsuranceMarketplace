package com.example.insurance.paymentservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.insurance.events.EventTypes;
import com.example.insurance.events.policy.PolicyCancelled;
import com.example.insurance.paymentservice.domain.Payment;
import com.example.insurance.paymentservice.domain.PaymentStatus;
import com.example.insurance.paymentservice.dto.PremiumOutcome;
import com.example.insurance.paymentservice.exception.ApiException;
import com.example.insurance.paymentservice.exception.ErrorCode;
import com.example.insurance.paymentservice.provider.MockPaymentProvider;
import com.example.insurance.paymentservice.repository.PaymentRepository;
import com.example.insurance.paymentservice.service.PaymentExpiryService;
import com.example.insurance.paymentservice.service.PaymentService;
import com.example.insurance.paymentservice.service.PremiumSettlementService;
import com.example.insurance.paymentservice.service.RefundService;
import com.example.insurance.paymentservice.support.TestSecurityConfig;
import com.example.insurance.paymentservice.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Settling premiums on policy-service's answer (ADR-027): who may answer, that money moves at most
 * once under repeats and races, and that a failure leaves the premium for the next run.
 * Cancellation events are applied by calling the consumer's service, so their order is chosen, not
 * awaited.
 */
@SpringBootTest(properties = "messaging.outbox.relay-delay-ms=200")
@AutoConfigureMockMvc
@Import(TestSecurityConfig.class)
class PremiumSettlementIT extends AbstractPaymentIT {

  private static final String AMOUNT = "12500.00";
  private static final MockPaymentProvider.Charge DECLINED =
      new MockPaymentProvider.Charge(false, null, MockPaymentProvider.DECLINED);

  @MockitoSpyBean MockPaymentProvider provider;
  @Autowired PaymentRepository payments;
  @Autowired PaymentService paymentService;
  @Autowired PremiumSettlementService settlements;
  @Autowired PaymentExpiryService cancellations;
  @Autowired RefundService refunds;
  @Autowired JdbcTemplate jdbc;

  private final ExecutorService pool = Executors.newFixedThreadPool(8);

  private final UUID policy = UUID.randomUUID();
  private final UUID holder = holderOf(policy);

  @AfterEach
  void stopThreads() {
    pool.shutdownNow();
  }

  @Test
  void onlyPolicyServiceMayListOrSettlePremiums() throws Exception {
    UUID premium = paidPremium();

    for (String token :
        List.of(
            TestTokens.service("claim-service"),
            TestTokens.customer(holder),
            TestTokens.platformAdmin())) {
      assertThat(list(token, null, 10).getResponse().getStatus()).isEqualTo(403);
      assertThat(settle(token, premium, policy, "NOT_COVERED").getResponse().getStatus())
          .isEqualTo(403);
    }
    assertThat(refund()).isNull();
  }

  @Test
  void unsettledPremiumsArePagedByIdAndLeaveTheListOnceAnswered() throws Exception {
    UUID paid = paidPremium();
    UUID otherPolicy = UUID.randomUUID();
    UUID pending = idOf(createIntent(TestTokens.service(), otherPolicy, AMOUNT, newKey()));
    assertThat(listedPremiums()).contains(paid, pending).doesNotHaveDuplicates();

    assertThat(settleStatus(paid, policy, "COVERED")).isEqualTo(204);
    assertThat(settleStatus(pending, otherPolicy, "NOT_COVERED")).isEqualTo(204);

    assertThat(listedPremiums()).doesNotContain(paid, pending);
    assertThat(list(TestTokens.service(), null, 0).getResponse().getStatus()).isEqualTo(400);
  }

  @Test
  void aCoveredPremiumIsKeptEvenIfALaterAnswerSaysOtherwise() throws Exception {
    UUID premium = paidPremium();

    assertThat(settleStatus(premium, policy, "COVERED")).isEqualTo(204);
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);

    assertThat(refund()).isNull();
    assertThat(payments.findById(premium).orElseThrow().getStatus())
        .isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  void anUnpaidPremiumCannotBeCoveredAndAnswersMustNameTheRightPolicy() throws Exception {
    UUID premium = premium();

    MvcResult unpaid = settle(TestTokens.service(), premium, policy, "COVERED");
    assertThat(unpaid.getResponse().getStatus()).isEqualTo(409);
    assertThat(jsonField(unpaid, "$.code")).isEqualTo("PREMIUM_NOT_PAID");
    assertThat(settleStatus(premium, UUID.randomUUID(), "NOT_COVERED")).isEqualTo(404);
    assertThat(settleStatus(UUID.randomUUID(), policy, "NOT_COVERED")).isEqualTo(404);

    assertThat(listedPremiums()).contains(premium);
  }

  @Test
  void anUnpaidPremiumWithoutAPolicyExpiresAndCanNoLongerBePaid() throws Exception {
    UUID premium = premium();

    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);

    MvcResult late = pay(TestTokens.customer(holder), premium, newKey(), null);
    assertThat(jsonField(late, "$.code")).isEqualTo("PAYMENT_EXPIRED");
    assertThat(refund()).isNull();
  }

  @Test
  void aPaidPremiumWithoutCoverIsRefundedInFullOnceHoweverOftenItIsAsked() throws Exception {
    UUID premium = paidPremium();

    for (int i = 0; i < 3; i++) {
      assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    }
    cancelled(PolicyCancelled.REASON_UNPAID, null);

    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(refund().getAmount()).isEqualByComparingTo(AMOUNT);
    assertRefundAttempts(1);
    assertThat(refundEvents(EventTypes.REFUND_SUCCEEDED)).isEqualTo(1);
  }

  @Test
  void anUnpaidCancellationRefundsAPremiumPaidJustBeforeItAndReconciliationAddsNothing()
      throws Exception {
    UUID premium = paidPremium();
    UUID eventId = UUID.randomUUID();

    cancelled(eventId, PolicyCancelled.REASON_UNPAID, null);
    cancelled(eventId, PolicyCancelled.REASON_UNPAID, null);
    cancelled(PolicyCancelled.REASON_UNPAID, null);
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);

    assertThat(refund().getAmount()).isEqualByComparingTo(AMOUNT);
    assertRefundAttempts(1);
    assertThat(listedPremiums()).doesNotContain(premium);
  }

  @Test
  void aCustomerCancellationWithoutARefundWaitsForPolicyServicesAnswer() throws Exception {
    UUID premium = paidPremium();

    cancelled(PolicyCancelled.REASON_CUSTOMER, new BigDecimal("0.00"));
    assertThat(refund()).isNull();
    assertThat(listedPremiums()).contains(premium);

    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    assertThat(refund().getAmount()).isEqualByComparingTo(AMOUNT);
  }

  @Test
  void parallelAnswersAndCancellationsAskTheProviderForOneRefund() throws Exception {
    UUID premium = paidPremium();
    doAnswer(
            call -> {
              // Long enough that every other thread arrives while the first refund is under way.
              Thread.sleep(300);
              return call.callRealMethod();
            })
        .when(provider)
        .refund(eq(holder), any(), any());

    List<Callable<Void>> calls = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      calls.add(() -> {
        settlements.applyOutcome(premium, policy, PremiumOutcome.NOT_COVERED);
        return null;
      });
      calls.add(() -> {
        cancelled(PolicyCancelled.REASON_UNPAID, null);
        return null;
      });
    }
    for (Future<Void> done : pool.invokeAll(calls)) {
      done.get(30, TimeUnit.SECONDS);
    }

    assertRefundAttempts(1);
    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  void aPaymentUnderWayWhenThePolicyIsGoneIsRefundedNotLost() throws Exception {
    UUID premium = premium();
    CountDownLatch charging = new CountDownLatch(1);
    CountDownLatch finishCharge = new CountDownLatch(1);
    doAnswer(
            call -> {
              charging.countDown();
              assertThat(finishCharge.await(30, TimeUnit.SECONDS)).isTrue();
              return call.callRealMethod();
            })
        .when(provider)
        .charge(any(), any(), anyBoolean());

    Future<?> paying = pool.submit(() -> paymentService.pay(holder, premium, newKey(), false));
    assertThat(charging.await(30, TimeUnit.SECONDS)).isTrue();
    Future<?> settling =
        pool.submit(() -> settlements.applyOutcome(premium, policy, PremiumOutcome.NOT_COVERED));
    // The answer has to wait: the customer's money may be on its way.
    assertThatThrownBy(() -> settling.get(500, TimeUnit.MILLISECONDS))
        .isInstanceOf(TimeoutException.class);
    finishCharge.countDown();
    paying.get(30, TimeUnit.SECONDS);
    settling.get(30, TimeUnit.SECONDS);

    assertThat(payments.findById(premium).orElseThrow().getStatus())
        .isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  void aProviderCrashRollsEverythingBackAndTheNextAnswerRefunds() throws Exception {
    UUID premium = paidPremium();
    doThrow(new IllegalStateException("provider unreachable"))
        .when(provider)
        .refund(eq(holder), any(), any());

    assertThatThrownBy(() -> settlements.applyOutcome(premium, policy, PremiumOutcome.NOT_COVERED))
        .isInstanceOf(IllegalStateException.class);
    assertThat(refund()).isNull();
    assertThat(listedPremiums()).contains(premium);

    reset(provider);
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  void aCustomerKeyEqualToTheRefundsOwnKeyCannotBlockTheRefundOrLoseItsReplay() throws Exception {
    UUID premium = premium();
    String taken = "unsettled-premium:" + premium;
    String customer = TestTokens.customer(holder);
    assertThat(jsonField(pay(customer, premium, taken, null), "$.status")).isEqualTo("SUCCEEDED");

    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);

    assertRefundAttempts(1);
    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(transactions.countByPaymentId(refund().getId())).isEqualTo(1);
    // The customer's key still replays the customer's own attempt, and nothing else.
    assertThat(jsonField(pay(customer, premium, taken, null), "$.id"))
        .isEqualTo(premium.toString());
    assertThat(transactions.countByPaymentId(premium)).isEqualTo(1);
    UUID otherPolicy = UUID.randomUUID();
    UUID other = idOf(createIntent(TestTokens.service(), otherPolicy, AMOUNT, newKey()));
    MvcResult reused = pay(TestTokens.customer(holderOf(otherPolicy)), other, taken, null);
    assertThat(jsonField(reused, "$.code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
  }

  @Test
  void aDeclinedRefundIsLeftToAnAdminAndParallelRetriesPayItOnce() throws Exception {
    UUID premium = paidPremium();
    doReturn(DECLINED).when(provider).refund(eq(holder), any(), any());
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    assertThat(settleStatus(premium, policy, "NOT_COVERED")).isEqualTo(204);
    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.FAILED);
    assertRefundAttempts(1);
    assertThat(refundEvents(EventTypes.REFUND_FAILED)).isEqualTo(1);

    reset(provider);
    UUID refundId = refund().getId();
    List<Callable<Boolean>> retries = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      retries.add(() -> {
        try {
          refunds.retry(null, refundId, newKey());
          return true;
        } catch (ApiException e) {
          assertThat(e.code()).isEqualTo(ErrorCode.REFUND_NOT_RETRYABLE);
          return false;
        }
      });
    }
    int paid = 0;
    for (Future<Boolean> retry : pool.invokeAll(retries)) {
      paid += retry.get(30, TimeUnit.SECONDS) ? 1 : 0;
    }

    assertThat(paid).isEqualTo(1);
    assertRefundAttempts(1);
    assertThat(refund().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  void aRefundOrPayoutIsNotAPremium() throws Exception {
    UUID premium = paidPremium();
    settleStatus(premium, policy, "NOT_COVERED");

    assertThat(settleStatus(refund().getId(), policy, "NOT_COVERED")).isEqualTo(404);
    assertThat(listedPremiums()).doesNotContain(refund().getId());
    verify(provider, never()).payout(any(), any(), any());
  }

  private UUID premium() throws Exception {
    return idOf(createIntent(TestTokens.service(), policy, AMOUNT, policy.toString()));
  }

  private UUID paidPremium() throws Exception {
    UUID premium = premium();
    assertThat(jsonField(pay(TestTokens.customer(holder), premium, newKey(), null), "$.status"))
        .isEqualTo("SUCCEEDED");
    return premium;
  }

  private void cancelled(String reason, BigDecimal refund) {
    cancelled(UUID.randomUUID(), reason, refund);
  }

  private void cancelled(UUID eventId, String reason, BigDecimal refund) {
    cancellations.onPolicyCancelled(
        eventId,
        new PolicyCancelled(
            policy, "POL-TEST", holder, 2, reason, LocalDate.of(2026, 12, 1), refund));
  }

  private MvcResult list(String token, UUID after, int limit) throws Exception {
    var request =
        get("/internal/payments/premiums/unsettled")
            .param("limit", String.valueOf(limit))
            .header("Authorization", "Bearer " + token);
    if (after != null) {
      request.param("after", after.toString());
    }
    return mockMvc.perform(request).andReturn();
  }

  /** Every listed premium, read in pages of two as the job reads pages of a hundred. */
  private List<UUID> listedPremiums() throws Exception {
    List<UUID> found = new ArrayList<>();
    while (true) {
      UUID after = found.isEmpty() ? null : found.get(found.size() - 1);
      List<String> page =
          JsonPath.read(body(list(TestTokens.service(), after, 2)), "$[*].paymentId");
      if (page.isEmpty()) {
        // UUID's own order is signed; the API's is by text, so compare as the database does.
        assertThat(found.stream().map(UUID::toString).toList()).isSorted();
        return found;
      }
      page.forEach(id -> found.add(UUID.fromString(id)));
    }
  }

  private MvcResult settle(String token, UUID premium, UUID policyId, String outcome)
      throws Exception {
    return mockMvc
        .perform(
            put("/internal/payments/premiums/{id}/settlement", premium)
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .content("{\"policyId\":\"" + policyId + "\",\"outcome\":\"" + outcome + "\"}"))
        .andReturn();
  }

  private int settleStatus(UUID premium, UUID policyId, String outcome) throws Exception {
    return settle(TestTokens.service(), premium, policyId, outcome).getResponse().getStatus();
  }

  private Payment refund() {
    return payments
        .findByReferenceTypeAndReferenceId(Payment.REFERENCE_REFUND, policy)
        .orElse(null);
  }

  /** Calls to the provider since the spy was last reset. */
  private void assertRefundAttempts(int expected) {
    verify(provider, times(expected)).refund(eq(holder), any(), any());
  }

  private int refundEvents(String type) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from outbox_events where message_key = ? and event_type = ?",
            Integer.class,
            policy.toString(),
            type);
    return count == null ? 0 : count;
  }
}
