package com.example.insurance.paymentservice.repository;

import com.example.insurance.paymentservice.domain.Payment;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

  Optional<Payment> findByIntentKey(String intentKey);

  /** The caller's own payment only: another customer's id finds nothing (IDOR rule, 404). */
  Optional<Payment> findByIdAndHolderUserId(UUID id, UUID holderUserId);

  /** Everything the holder paid or was paid: premiums, claim payouts and refunds. */
  Page<Payment> findByHolderUserId(UUID holderUserId, Pageable pageable);

  List<Payment> findByHolderUserIdAndReferenceId(UUID holderUserId, UUID referenceId);

  Optional<Payment> findByReferenceTypeAndReferenceId(String referenceType, UUID referenceId);

  /**
   * The {@code ForUpdate} reads lock the row until the transaction ends. Every change that moves
   * money starts with one, so the provider is never called twice for the same step (ADR-027).
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.id = :id")
  Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.id = :id and p.holderUserId = :holderUserId")
  Optional<Payment> findOwnForUpdate(
      @Param("id") UUID id, @Param("holderUserId") UUID holderUserId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.referenceType = 'POLICY' and p.referenceId = :policyId")
  Optional<Payment> findPremiumForUpdate(@Param("policyId") UUID policyId);

  /** Premiums policy-service has not answered for yet, by id, after {@code after} (ADR-027). */
  @Query(
      "select p from Payment p where p.referenceType = 'POLICY' and p.settledAt is null"
          + " and p.status <> com.example.insurance.paymentservice.domain.PaymentStatus.EXPIRED"
          + " and p.id > :after order by p.id")
  List<Payment> findUnsettledPremiums(@Param("after") UUID after, Limit limit);
}
