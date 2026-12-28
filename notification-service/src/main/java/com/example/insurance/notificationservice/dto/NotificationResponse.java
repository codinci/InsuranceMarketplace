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
    @Schema(description = "When it was added to the inbox.") Instant sentAt,
    @Schema(
            description =
                "When the mail server accepted a short email saying there is news. It does not say the "
                    + "email was delivered or read. Null if no email was sent.",
            types = {"string", "null"},
            format = "date-time")
        Instant emailedAt) {

  public static NotificationResponse of(NotificationLog log, Instant emailedAt) {
    return new NotificationResponse(
        log.getId(), log.getType(), log.getSubject(), log.getBody(), log.getSentAt(), emailedAt);
  }
}
