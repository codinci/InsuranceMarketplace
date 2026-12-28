package com.example.insurance.notificationservice.service;

import com.example.insurance.events.EventEnvelope;
import com.example.insurance.messaging.Inbox;
import com.example.insurance.notificationservice.config.EmailProperties;
import com.example.insurance.notificationservice.domain.EmailDelivery;
import com.example.insurance.notificationservice.domain.NotificationLog;
import com.example.insurance.notificationservice.dto.NotificationResponse;
import com.example.insurance.notificationservice.repository.EmailDeliveryRepository;
import com.example.insurance.notificationservice.repository.NotificationLogRepository;
import com.example.insurance.notificationservice.web.PageResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns one event into at most one notification. The inbox record, the log row and the queued email
 * commit together, so a redelivered event does nothing (ADR-013). The email itself is sent later,
 * by {@link EmailDeliveryJob} (ADR-033).
 */
@Service
public class NotificationService {

  private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);

  private final NotificationLogRepository notifications;
  private final EmailDeliveryRepository emails;
  private final EmailProperties emailProperties;
  private final Inbox inbox;
  private final Clock clock;

  public NotificationService(
      NotificationLogRepository notifications,
      EmailDeliveryRepository emails,
      EmailProperties emailProperties,
      Inbox inbox,
      Clock clock) {
    this.notifications = notifications;
    this.emails = emails;
    this.emailProperties = emailProperties;
    this.inbox = inbox;
    this.clock = clock;
  }

  /** One page of what this user was told, newest first. The id breaks ties between equal times. */
  @Transactional(readOnly = true)
  public PageResponse<NotificationResponse> inbox(UUID recipientUserId, int page, int size) {
    Page<NotificationLog> found =
        notifications.findByRecipientUserId(
            recipientUserId,
            PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "sentAt", "id")));
    Map<UUID, Instant> emailedAt =
        emails.findAllById(found.map(NotificationLog::getId)).stream()
            .filter(email -> email.getSentAt() != null)
            .collect(Collectors.toMap(EmailDelivery::getNotificationId, EmailDelivery::getSentAt));
    return PageResponse.of(found, log -> NotificationResponse.of(log, emailedAt.get(log.getId())));
  }

  @Transactional
  public void onEvent(EventEnvelope<?> event) {
    if (inbox.alreadyApplied(event.eventId())) {
      return;
    }
    Optional<NotificationTemplates.Rendered> rendered = NotificationTemplates.render(event);
    if (rendered.isPresent()) {
      NotificationTemplates.Rendered message = rendered.get();
      NotificationLog saved =
          notifications.save(
              NotificationLog.of(
                  event.eventId(),
                  event.type(),
                  message.recipientUserId(),
                  message.subject(),
                  message.body(),
                  clock.instant()));
      queueEmail(saved, event.occurredAt());
      LOG.info(
          "Notification {} for {} added to the inbox of user {}.",
          saved.getId(),
          event.type(),
          message.recipientUserId());
    } else {
      LOG.warn("Event {} ({}) names no recipient; no notification.", event.eventId(), event.type());
    }
    inbox.markApplied(event.eventId());
  }

  /**
   * Old events reach the inbox only: a replay of history must not become a burst of stale emails.
   */
  private void queueEmail(NotificationLog notification, Instant occurredAt) {
    if (!emailProperties.enabled()) {
      return;
    }
    Instant expiresAt = occurredAt.plus(emailProperties.maxAge());
    if (expiresAt.isAfter(clock.instant())) {
      emails.save(EmailDelivery.pending(notification, expiresAt));
    }
  }
}
