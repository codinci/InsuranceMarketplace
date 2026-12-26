package com.example.insurance.policyservice.policy.service;

import com.example.insurance.policyservice.policy.service.PremiumSettlementClient.UnsettledPremium;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/**
 * Compares payment-service's unsettled premiums with this service's policies (PLAN 11, ADR-027), so
 * a lost or late event cannot leave a customer who paid without cover or a refund. Each premium is
 * handled on its own and every step can be repeated, so a run that stops half-way is finished by
 * the next one.
 */
@Component
public class PremiumReconciliationJob {

  private static final Logger LOG = LoggerFactory.getLogger(PremiumReconciliationJob.class);
  private static final int PAGE_SIZE = 100;

  private final PremiumSettlementClient payments;
  private final PolicyLifecycleService lifecycle;
  private final Clock clock;
  private final Duration orphanAge;

  public PremiumReconciliationJob(
      PremiumSettlementClient payments,
      PolicyLifecycleService lifecycle,
      Clock clock,
      @Value("${policy.reconciliation.orphan-age:PT1H}") Duration orphanAge) {
    this.payments = payments;
    this.lifecycle = lifecycle;
    this.clock = clock;
    this.orphanAge = orphanAge;
  }

  @Scheduled(fixedDelayString = "${policy.reconciliation.check-delay-ms:300000}")
  @SchedulerLock(
      name = "premium-reconciliation-job",
      lockAtMostFor = "PT10M",
      lockAtLeastFor = "PT30S")
  public void run() {
    reconcile(clock.instant());
  }

  /**
   * One pass over every unsettled premium. Returns how many were settled. Tests call it with a
   * chosen instant instead of moving the clock.
   */
  public int reconcile(Instant now) {
    int settled = 0;
    UUID after = null;
    try {
      while (true) {
        List<UnsettledPremium> page = payments.unsettled(after, PAGE_SIZE);
        for (UnsettledPremium premium : page) {
          if (settleOne(premium, now)) {
            settled++;
          }
          after = premium.paymentId();
        }
        if (page.size() < PAGE_SIZE) {
          break;
        }
      }
    } catch (RestClientException | IllegalStateException e) {
      LOG.warn("Premium reconciliation stopped early; the next run continues: {}", e.toString());
    }
    if (settled > 0) {
      LOG.info("Settled {} premiums.", settled);
    }
    return settled;
  }

  /** One failing premium is left for the next run; only an unreachable service ends this one. */
  private boolean settleOne(UnsettledPremium premium, Instant now) {
    try {
      PremiumDecision decision =
          lifecycle.reconcilePremium(premium.policyId(), premium.paymentId(), premium.paid());
      if (decision == PremiumDecision.WAIT
          || decision == PremiumDecision.UNKNOWN_POLICY && !isOrphan(premium, now)) {
        return false;
      }
      payments.answer(premium, decision == PremiumDecision.COVERED);
      return true;
    } catch (ObjectOptimisticLockingFailureException e) {
      LOG.info("Policy {} changed while being reconciled; skipped.", premium.policyId());
    } catch (ResourceAccessException e) {
      throw e;
    } catch (RuntimeException e) {
      LOG.error("Premium {} could not be reconciled: {}", premium.paymentId(), e.toString());
    }
    return false;
  }

  /**
   * A purchase creates its premium just before it commits, so a young premium without a policy may
   * still get one. After {@code orphanAge} the purchase has certainly failed.
   */
  private boolean isOrphan(UnsettledPremium premium, Instant now) {
    if (premium.createdAt().isAfter(now.minus(orphanAge))) {
      return false;
    }
    LOG.warn("Premium {} has no policy {}.", premium.paymentId(), premium.policyId());
    return true;
  }
}
