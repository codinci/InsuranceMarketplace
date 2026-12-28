package com.example.insurance.notificationservice.dto;

import com.example.insurance.notificationservice.domain.NotificationLog;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "One notification the caller has received.")
public record NotificationResponse(
    UUID id,
    @Schema(description = "The event it is about (docs/events.md).", example = "PremiumPaid")
        String type,
    @Schema(example = "Payment received") String subject,
    @Schema(example = "We received KES 12500.00 for policy POL-1.") String body,
    Instant sentAt) {

  public static NotificationResponse of(NotificationLog log) {
    return new NotificationResponse(
        log.getId(), log.getType(), log.getSubject(), log.getBody(), log.getSentAt());
  }
}
