package com.example.insurance.paymentservice.repository;

import com.example.insurance.paymentservice.domain.PaymentTransaction;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, UUID> {

  /**
   * The attempt a caller made with this key, to replay its answer. This service's own keys are not
   * found, even when the text is the same (ADR-027).
   */
  @Query(
      "select t from PaymentTransaction t where t.idempotencyKey = :key"
          + " and t.keyScope = com.example.insurance.paymentservice.domain.KeyScope.CLIENT")
  Optional<PaymentTransaction> findByClientKey(@Param("key") String key);

  long countByPaymentId(UUID paymentId);
}
