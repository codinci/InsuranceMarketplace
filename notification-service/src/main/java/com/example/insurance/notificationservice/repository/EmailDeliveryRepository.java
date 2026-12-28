package com.example.insurance.notificationservice.repository;

import com.example.insurance.notificationservice.domain.EmailDelivery;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** The queue of emails. */
public interface EmailDeliveryRepository extends JpaRepository<EmailDelivery, UUID> {

  /**
   * The next email that is due, locked so that two senders never take the same one. A customer
   * whose address has not arrived yet is passed over: topics are read independently, so a
   * notification can come before the registration.
   */
  @Query(
      value =
          """
          SELECT d.* FROM email_deliveries d
          JOIN customer_contacts c ON c.user_id = d.recipient_user_id
          WHERE d.status = 'PENDING' AND d.next_attempt_at <= :now AND d.expires_at > :now
          ORDER BY d.next_attempt_at, d.notification_id
          LIMIT 1
          FOR UPDATE OF d SKIP LOCKED
          """,
      nativeQuery = true)
  Optional<EmailDelivery> lockNextDue(@Param("now") Instant now);

  /** Gives up on emails that are no longer news. The notifications stay in the inbox. */
  @Modifying
  @Query(
      value =
          """
          UPDATE email_deliveries SET status = 'EXPIRED'
          WHERE status = 'PENDING' AND expires_at <= :now
          """,
      nativeQuery = true)
  int expire(@Param("now") Instant now);
}
