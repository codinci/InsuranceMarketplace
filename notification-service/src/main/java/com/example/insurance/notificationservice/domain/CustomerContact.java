package com.example.insurance.notificationservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * Where a customer's emails go: the address they registered with, from {@code UserRegistered}
 * (ADR-033). Personal data: it is read only to send an email, and never logged or returned.
 */
@Entity
@Table(name = "customer_contacts")
public class CustomerContact {

  @Id
  @Column(name = "user_id")
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String email;

  protected CustomerContact() {
    // For JPA. Rows are written by CustomerContactRepository.keepIfNew.
  }

  public UUID getUserId() {
    return userId;
  }

  public String getEmail() {
    return email;
  }
}
