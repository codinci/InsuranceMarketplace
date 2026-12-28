package com.example.insurance.notificationservice.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EmailDeliveryTest {

  private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");

  private static EmailDelivery pending() {
    return EmailDelivery.pending(
        NotificationLog.of(UUID.randomUUID(), "PremiumPaid", UUID.randomUUID(), "S", "B", NOW),
        NOW.plus(Duration.ofHours(24)));
  }

  @Test
  void waitsLongerAfterEachFailureUpToAQuarterOfAnHour() {
    EmailDelivery delivery = pending();
    List<Long> waits = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      delivery.retryLater(NOW);
      waits.add(Duration.between(NOW, delivery.getNextAttemptAt()).toSeconds());
    }
    assertThat(waits.subList(0, 7)).containsExactly(30L, 60L, 120L, 240L, 480L, 900L, 900L);
    assertThat(waits.subList(7, 100)).containsOnly(900L);
    assertThat(delivery.getAttempts()).isEqualTo(100);
    assertThat(delivery.getStatus()).isEqualTo(EmailDelivery.Status.PENDING);
    assertThat(delivery.getSentAt()).isNull();
  }

  @Test
  void isDueAtOnceAndRecordsWhenItWasAccepted() {
    EmailDelivery delivery = pending();
    assertThat(delivery.getNextAttemptAt()).isEqualTo(NOW);

    delivery.markSent(NOW.plusSeconds(5));

    assertThat(delivery.getStatus()).isEqualTo(EmailDelivery.Status.SENT);
    assertThat(delivery.getSentAt()).isEqualTo(NOW.plusSeconds(5));
    assertThat(delivery.getAttempts()).isEqualTo(1);
  }
}
