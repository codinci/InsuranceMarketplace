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

  /** Calls without an answer (no connection or a timeout) that end a run. */
  static final int MAX_UNREACHABLE = 5;

  private enum Result {
    SETTLED,
    LEFT,
    UNREACHABLE
  }

  private final PremiumSettlementClient payments;
  private final PolicyLifecycleService lifecycle;
  private final Clock clock;
  private final Duration orphanAge;

  /** Where a run that stopped early got to; null when the last one saw every premium. */
  private UUID lastTried;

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
   * One pass over the unsettled premiums, from where the last run stopped and round to there again.
   * Returns how many were settled. Tests call it with a chosen instant instead of moving the clock.
   *
   * <p>An answer that times out is skipped. After {@link #MAX_UNREACHABLE} of them the run stops,
   * so an outage costs seconds; the next run goes on with the premium after the last one tried, so
   * premiums that always time out cannot keep the others from their turn.
   */
  public synchronized int reconcile(Instant now) {
    UUID start = lastTried;
    UUID after = start;
    boolean fromTheBeginning = start == null;
    int settled = 0;
    int unreachable = 0;
    try {
      while (true) {
        List<UnsettledPremium> page = payments.unsettled(after, PAGE_SIZE);
        for (UnsettledPremium premium : page) {
          if (fromTheBeginning && start != null && isAfter(premium.paymentId(), start)) {
            lastTried = null;
            return finished(settled);
          }
          Result result = settleOne(premium, now);
          after = premium.paymentId();
          lastTried = after;
          if (result == Result.SETTLED) {
            settled++;
          } else if (result == Result.UNREACHABLE && ++unreachable == MAX_UNREACHABLE) {
            LOG.warn("Premium reconciliation stopped after {} unanswered calls.", unreachable);
            return finished(settled);
          }
        }
        if (page.size() == PAGE_SIZE) {
          continue;
        }
        if (fromTheBeginning) {
          lastTried = null;
          return finished(settled);
        }
        fromTheBeginning = true;
        after = null;
      }
    } catch (RestClientException | IllegalStateException e) {
      LOG.warn("Premium reconciliation stopped early; the next run continues: {}", e.toString());
      return finished(settled);
    }
  }

  private static int finished(int settled) {
    if (settled > 0) {
      LOG.info("Settled {} premiums.", settled);
    }
    return settled;
  }

  /** payment-service's order: a database compares UUIDs as text, Java's own compareTo does not. */
  private static boolean isAfter(UUID id, UUID other) {
    return id.toString().compareTo(other.toString()) > 0;
  }

  /** One failing premium is left for a later run and never ends this one by itself. */
  private Result settleOne(UnsettledPremium premium, Instant now) {
    try {
      PremiumDecision decision =
          lifecycle.reconcilePremium(premium.policyId(), premium.paymentId(), premium.paid());
      if (decision == PremiumDecision.WAIT
          || decision == PremiumDecision.UNKNOWN_POLICY && !isOrphan(premium, now)) {
        return Result.LEFT;
      }
      payments.answer(premium, decision == PremiumDecision.COVERED);
      return Result.SETTLED;
    } catch (ObjectOptimisticLockingFailureException e) {
      LOG.info("Policy {} changed while being reconciled; skipped.", premium.policyId());
    } catch (ResourceAccessException e) {
      LOG.warn("No answer for premium {}: {}", premium.paymentId(), e.toString());
      return Result.UNREACHABLE;
    } catch (RuntimeException e) {
      LOG.error("Premium {} could not be reconciled: {}", premium.paymentId(), e.toString());
    }
    return Result.LEFT;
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
