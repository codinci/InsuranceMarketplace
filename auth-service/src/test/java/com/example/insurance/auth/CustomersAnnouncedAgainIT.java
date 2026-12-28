package com.example.insurance.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.insurance.events.EventEnvelope;
import com.example.insurance.events.user.UserRegistered;
import com.example.insurance.messaging.EventJson;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Migration V5 (ADR-033), on a database that already has customers. It runs in its own schema. */
class CustomersAnnouncedAgainIT extends AbstractAuthIT {

  private static final String SCHEMA = "announce_again";
  private static final String REGISTERED = "2026-10-05 09:30:00.123456+00";

  @Test
  void everyCustomerIsAnnouncedOnceMoreWithoutANewEventForThoseAnnouncedBefore() {
    DriverManagerDataSource database =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl()
                + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")
                + "currentSchema="
                + SCHEMA,
            POSTGRES.getUsername(),
            POSTGRES.getPassword());
    Flyway.configure().dataSource(database).schemas(SCHEMA).target("4").load().migrate();
    JdbcTemplate jdbc = new JdbcTemplate(database);
    UUID announced = user(jdbc, "announced@example.com", "CUSTOMER");
    UUID early = user(jdbc, "early@example.com", "CUSTOMER");
    user(jdbc, "staff@example.com", "ADMIN");
    UUID eventId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO outbox_events (event_id, topic, message_key, event_type, payload, created_at,"
            + " published_at) VALUES (?, 'user.events', ?, 'UserRegistered', '{}', now(), now())",
        eventId,
        announced.toString());

    Flyway.configure().dataSource(database).schemas(SCHEMA).target("5").load().migrate();

    List<Map<String, Object>> waiting =
        jdbc.queryForList("SELECT * FROM outbox_events WHERE published_at IS NULL");
    assertThat(waiting)
        .extracting(row -> row.get("message_key"))
        .containsExactlyInAnyOrder(announced.toString(), early.toString());
    assertThat(waiting).extracting(row -> row.get("event_id")).contains(eventId);

    Map<String, Object> added =
        waiting.stream()
            .filter(row -> row.get("message_key").equals(early.toString()))
            .findFirst()
            .orElseThrow();
    assertThat(added).containsEntry("topic", "user.events");
    assertThat(added).containsEntry("event_type", "UserRegistered");
    EventEnvelope<UserRegistered> event =
        EventJson.envelope((String) added.get("payload"), UserRegistered.class);
    assertThat(event)
        .isEqualTo(
            new EventEnvelope<>(
                (UUID) added.get("event_id"),
                "UserRegistered",
                UserRegistered.VERSION,
                Instant.parse("2026-10-05T09:30:00.123456Z"),
                early.toString(),
                null,
                "none",
                new UserRegistered(early, "early@example.com", "Amina", "O\"Tieno")));
  }

  private static UUID user(JdbcTemplate jdbc, String email, String role) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, first_name, last_name, created_at)"
            + " VALUES (?, ?, 'x', 'Amina', 'O\"Tieno', ?::timestamptz)",
        id,
        email,
        REGISTERED);
    jdbc.update("INSERT INTO user_roles (user_id, role) VALUES (?, ?)", id, role);
    return id;
  }
}
