package com.example.insurance.notificationservice.messaging;

import com.example.insurance.events.EventEnvelope;
import com.example.insurance.events.EventTypes;
import com.example.insurance.events.user.UserRegistered;
import com.example.insurance.messaging.EventJson;
import com.example.insurance.notificationservice.service.CustomerContactService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Keeps each customer's registered address (ADR-033). It reads {@code user.events} under its own
 * consumer group, from the beginning, so it also sees registrations that the notification listener
 * applied before this one existed. Other event types are that listener's concern.
 */
@Component
public class CustomerContactListener {

  private final CustomerContactService contacts;

  public CustomerContactListener(CustomerContactService contacts) {
    this.contacts = contacts;
  }

  @KafkaListener(
      topics = Topics.USER_EVENTS,
      groupId = "${spring.kafka.consumer.group-id}-contacts")
  public void onEvent(String message) {
    if (!EventTypes.USER_REGISTERED.equals(EventJson.typeOf(message))) {
      return;
    }
    EventEnvelope<UserRegistered> event = EventJson.envelope(message, UserRegistered.class);
    contacts.remember(event.payload());
  }
}
