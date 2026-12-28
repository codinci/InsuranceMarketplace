package com.example.insurance.notificationservice.service;

import com.example.insurance.notificationservice.config.EmailProperties;
import com.example.insurance.notificationservice.domain.CustomerContact;
import com.example.insurance.notificationservice.domain.EmailDelivery;
import com.example.insurance.notificationservice.domain.NotificationLog;
import com.example.insurance.notificationservice.repository.CustomerContactRepository;
import com.example.insurance.notificationservice.repository.EmailDeliveryRepository;
import com.example.insurance.notificationservice.repository.NotificationLogRepository;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Sends the queued emails (ADR-033). Each email has its own transaction, which holds the row's lock
 * while the mail server is asked. A crash between the server's answer and the commit repeats that
 * one email and never loses it.
 */
@Component
public class EmailDeliveryJob {

  private static final int BATCH_SIZE = 50;
  private static final Logger LOG = LoggerFactory.getLogger(EmailDeliveryJob.class);

  private final EmailProperties properties;
  private final EmailDeliveryRepository deliveries;
  private final CustomerContactRepository contacts;
  private final NotificationLogRepository notifications;
  private final EmailTransport transport;
  private final TransactionOperations transactions;
  private final Clock clock;

  public EmailDeliveryJob(
      EmailProperties properties,
      EmailDeliveryRepository deliveries,
      CustomerContactRepository contacts,
      NotificationLogRepository notifications,
      EmailTransport transport,
      TransactionOperations transactions,
      Clock clock) {
    this.properties = properties;
    this.deliveries = deliveries;
    this.contacts = contacts;
    this.notifications = notifications;
    this.transport = transport;
    this.transactions = transactions;
    this.clock = clock;
  }

  /** Stops at the first failure: the mail server is probably down, and every try costs seconds. */
  @Scheduled(fixedDelayString = "${notification.email.send-delay-ms:2000}")
  public void sendDue() {
    if (!properties.enabled()) {
      return;
    }
    Integer expired = transactions.execute(status -> deliveries.expire(clock.instant()));
    if (expired != null && expired > 0) {
      LOG.warn("Gave up on {} emails that were too old to send.", expired);
    }
    for (int i = 0; i < BATCH_SIZE; i++) {
      if (!Boolean.TRUE.equals(transactions.execute(status -> sendNext()))) {
        return;
      }
    }
  }

  /** True if an email was sent, so there may be more. */
  private boolean sendNext() {
    Optional<EmailDelivery> due = deliveries.lockNextDue(clock.instant());
    if (due.isEmpty()) {
      return false;
    }
    EmailDelivery delivery = due.get();
    NotificationLog notification =
        notifications.findById(delivery.getNotificationId()).orElseThrow();
    CustomerContact contact = contacts.findById(delivery.getRecipientUserId()).orElseThrow();
    try {
      transport.send(notification.getId(), notification.getType(), contact.getEmail());
    } catch (MailException ex) {
      delivery.retryLater(clock.instant());
      // Mail exceptions can name the recipient, so only the type is logged.
      LOG.warn(
          "The email for notification {} was not sent (attempt {}, {}). Next try at {}.",
          notification.getId(),
          delivery.getAttempts(),
          ex.getClass().getSimpleName(),
          delivery.getNextAttemptAt());
      return false;
    }
    delivery.markSent(clock.instant());
    return true;
  }
}
