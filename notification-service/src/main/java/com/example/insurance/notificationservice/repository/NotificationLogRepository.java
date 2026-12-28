package com.example.insurance.notificationservice.repository;

import com.example.insurance.notificationservice.domain.NotificationLog;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Access to the notification log. */
public interface NotificationLogRepository extends JpaRepository<NotificationLog, UUID> {

  Page<NotificationLog> findByRecipientUserId(UUID recipientUserId, Pageable pageable);

  long countByEventId(UUID eventId);
}
