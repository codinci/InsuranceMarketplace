package com.example.insurance.notificationservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * The email about one notification (ADR-033). The notification's id is the key, so a notification
 * has at most one email. It is written with the notification and sent later, so a mail server that
 * is down never holds up the inbox.
 */
@Entity
@Table(name = "email_deliveries")
public class EmailDelivery {

  private static final Duration FIRST_RETRY = Duration.ofSeconds(30);
  private static final Duration LONGEST_RETRY = Duration.ofMinutes(15);

  /** Where the email stands. */
  public enum Status {
    PENDING,
    /** The mail server accepted it. Whether it reached the mailbox is not known. */
    SENT,
    /** Given up: it could not be sent while it was still news. */
    EXPIRED
  }

  @Id
  @Column(name = "notification_id")
  private UUID notificationId;

  @Column(name = "recipient_user_id", nullable = false, updatable = false)
  private UUID recipientUserId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Status status;

  @Column(nullable = false)
  private int attempts;

  @Column(name = "next_attempt_at", nullable = false)
  private Instant nextAttemptAt;

  @Column(name = "expires_at", nullable = false, updatable = false)
  private Instant expiresAt;

  @Column(name = "sent_at")
  private Instant sentAt;

  protected EmailDelivery() {
    // For JPA.
  }

  public static EmailDelivery pending(NotificationLog notification, Instant expiresAt) {
    EmailDelivery delivery = new EmailDelivery();
    delivery.notificationId = notification.getId();
    delivery.recipientUserId = notification.getRecipientUserId();
    delivery.status = Status.PENDING;
    delivery.nextAttemptAt = notification.getSentAt();
    delivery.expiresAt = expiresAt;
    return delivery;
  }

  public void markSent(Instant now) {
    attempts++;
    status = Status.SENT;
    sentAt = now;
  }

  /**
   * Waits 30 seconds after the first failure and twice as long after each next one, up to 15
   * minutes.
   */
  public void retryLater(Instant now) {
    Duration wait = FIRST_RETRY.multipliedBy(1L << Math.min(attempts, 10));
    attempts++;
    nextAttemptAt = now.plus(wait.compareTo(LONGEST_RETRY) > 0 ? LONGEST_RETRY : wait);
  }

  public UUID getNotificationId() {
    return notificationId;
  }

  public UUID getRecipientUserId() {
    return recipientUserId;
  }

  public Status getStatus() {
    return status;
  }

  public int getAttempts() {
    return attempts;
  }

  public Instant getNextAttemptAt() {
    return nextAttemptAt;
  }

  /** When the mail server accepted the email; null if it has not. */
  public Instant getSentAt() {
    return sentAt;
  }
}
