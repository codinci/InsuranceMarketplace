package com.example.insurance.notificationservice.repository;

import com.example.insurance.notificationservice.domain.CustomerContact;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Customers' registered addresses. */
public interface CustomerContactRepository extends JpaRepository<CustomerContact, UUID> {

  /**
   * Keeps the address of a customer not seen before. Reading a registration again changes nothing.
   */
  @Modifying
  @Query(
      value =
          """
          INSERT INTO customer_contacts (user_id, email) VALUES (:userId, :email)
          ON CONFLICT (user_id) DO NOTHING
          """,
      nativeQuery = true)
  int keepIfNew(@Param("userId") UUID userId, @Param("email") String email);
}
