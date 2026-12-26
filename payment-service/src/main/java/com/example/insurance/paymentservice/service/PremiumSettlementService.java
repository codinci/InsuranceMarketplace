package com.example.insurance.paymentservice.service;

import com.example.insurance.paymentservice.domain.Payment;
import com.example.insurance.paymentservice.domain.PaymentStatus;
import com.example.insurance.paymentservice.dto.PremiumOutcome;
import com.example.insurance.paymentservice.dto.UnsettledPremium;
import com.example.insurance.paymentservice.exception.ApiException;
import com.example.insurance.paymentservice.exception.ErrorCode;
import com.example.insurance.paymentservice.repository.PaymentRepository;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Closes premiums whose events were lost or raced (PLAN 11, ADR-027). policy-service asks for the
 * unsettled premiums, compares them with its policies and answers for each one. This service never
 * guesses: it moves money only on that answer.
 */
@Service
public class PremiumSettlementService {

  private static final Logger LOG = LoggerFactory.getLogger(PremiumSettlementService.class);

  /** Sorts before every real id, so it starts the first page. */
  private static final UUID START = new UUID(0L, 0L);

  private final PaymentRepository payments;
  private final RefundService refunds;
  private final Clock clock;

  public PremiumSettlementService(PaymentRepository payments, RefundService refunds, Clock clock) {
    this.payments = payments;
    this.refunds = refunds;
    this.clock = clock;
  }

  /** The next unsettled premiums in id order, after {@code after} (null for the first page). */
  @Transactional(readOnly = true)
  public List<UnsettledPremium> unsettled(UUID after, int limit) {
    return payments.findUnsettledPremiums(after == null ? START : after, Limit.of(limit)).stream()
        .map(UnsettledPremium::of)
        .toList();
  }

  /**
   * Applies policy-service's answer once. The row lock makes parallel answers, a payment and a
   * cancellation event wait for each other, so the status read here is the latest one: a premium
   * paid after policy-service listed it is refunded, not expired. A repeat changes nothing.
   */
  @Transactional
  public void applyOutcome(UUID paymentId, UUID policyId, PremiumOutcome outcome) {
    Payment premium =
        payments
            .findByIdForUpdate(paymentId)
            .filter(found -> !found.paysOut() && found.getReferenceId().equals(policyId))
            .orElseThrow(() -> new ApiException(ErrorCode.PAYMENT_NOT_FOUND, "No such premium."));
    if (premium.isSettled()) {
      return;
    }
    if (outcome == PremiumOutcome.COVERED) {
      if (premium.getStatus() != PaymentStatus.SUCCEEDED) {
        throw new ApiException(
            ErrorCode.PREMIUM_NOT_PAID,
            "A premium that was not paid cannot be settled as covered.");
      }
      premium.settle(clock.instant());
    } else if (premium.getStatus() == PaymentStatus.SUCCEEDED) {
      LOG.warn(
          "Premium {} was paid for policy {}, which never took effect; refunding it.",
          paymentId,
          policyId);
      refunds.refundInFull("unsettled-premium:" + paymentId, premium);
      premium.settle(clock.instant());
    } else if (premium.isPayable()) {
      premium.expire(clock.instant());
    }
  }
}
