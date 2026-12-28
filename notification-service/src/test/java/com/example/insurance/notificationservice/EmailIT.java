package com.example.insurance.notificationservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.insurance.events.EventEnvelope;
import com.example.insurance.events.EventTypes;
import com.example.insurance.events.claim.ClaimInfoRequested;
import com.example.insurance.events.payment.PremiumPaid;
import com.example.insurance.events.user.UserRegistered;
import com.example.insurance.messaging.EventJson;
import com.example.insurance.notificationservice.messaging.Topics;
import com.example.insurance.notificationservice.repository.NotificationLogRepository;
import com.example.insurance.notificationservice.service.EmailDeliveryJob;
import com.example.insurance.notificationservice.service.EmailTransport;
import com.example.insurance.notificationservice.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** Emails about inbox messages, through a real mail sandbox (ADR-033). */
@TestPropertySource(
    properties = {"notification.email.delivery=sandbox", "notification.email.send-delay-ms=200"})
class EmailIT extends AbstractNotificationIT {

  // The same image as compose. It keeps mail in memory and relays nothing.
  private static final GenericContainer<?> MAILPIT =
      new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.27.4"))
          .withExposedPorts(1025, 8025);

  static {
    MAILPIT.start();
  }

  @MockitoSpyBean private EmailTransport transport;
  @Autowired private NotificationLogRepository notifications;
  @Autowired private EmailDeliveryJob job;
  @Autowired private JdbcTemplate jdbc;

  private final HttpClient http = HttpClient.newHttpClient();
  private final UUID customer = UUID.randomUUID();
  private final String email = "amina." + customer + "@example.com";

  @DynamicPropertySource
  static void sandbox(DynamicPropertyRegistry registry) {
    registry.add("notification.email.smtp-host", MAILPIT::getHost);
    registry.add("notification.email.smtp-port", () -> MAILPIT.getMappedPort(1025));
  }

  @Test
  void aRegistrationIsEmailedOnceToTheRegisteredAddressAndTheInboxSaysSo() throws Exception {
    UUID eventId = register();
    awaitMail(1);
    publish(Topics.USER_EVENTS, EventTypes.USER_REGISTERED, eventId, customer, registration());
    UUID next = pay();
    awaitMail(2);

    List<String> ids = messageIds();
    assertThat(ids).as("the repeated registration sent nothing").hasSize(2);
    String welcome = mailbox("/api/v1/message/" + ids.get(1));
    assertThat(JsonPath.<String>read(welcome, "$.Subject")).isEqualTo("Your account is ready");
    assertThat(JsonPath.<List<String>>read(welcome, "$.To[*].Address")).containsExactly(email);
    assertThat(JsonPath.<String>read(welcome, "$.MessageID"))
        .isEqualTo(notificationId(eventId) + "@notifications.example.com");
    assertThat(JsonPath.<String>read(welcome, "$.Text"))
        .contains("http://localhost:5173/#/inbox")
        .doesNotContain("Amina", "Otieno", customer.toString());

    await("both emails are recorded", () -> sentCount() == 2);
    String inbox = inbox(customer);
    assertThat(JsonPath.<List<String>>read(inbox, "$.content[*].emailedAt"))
        .hasSize(2)
        .doesNotContainNull();
    assertThat(inbox).doesNotContain(email);
    assertThat(JsonPath.<Integer>read(inbox(UUID.randomUUID()), "$.totalElements")).isZero();
    assertThat(notifications.countByEventId(next)).isEqualTo(1);
  }

  @Test
  void anEmailLeavesOutWhatTheInboxSays() throws Exception {
    register();
    awaitMail(1);
    UUID claim = UUID.randomUUID();
    publish(
        Topics.CLAIM_EVENTS,
        EventTypes.CLAIM_INFO_REQUESTED,
        UUID.randomUUID(),
        claim,
        new ClaimInfoRequested(
            claim,
            "CLM-SECRET-1",
            UUID.randomUUID(),
            customer,
            "Send the biopsy report",
            Instant.now()));
    awaitMail(2);

    String raw = mailbox("/api/v1/message/" + messageIds().get(0) + "/raw");
    assertThat(raw).contains("Subject: An update about your claim");
    assertThat(raw).doesNotContain("CLM-SECRET", "biopsy", "Amina");
    assertThat(inbox(customer)).contains("CLM-SECRET-1").contains("biopsy");
  }

  @Test
  void aMessageThatComesBeforeTheRegistrationIsEmailedOnceTheAddressIsKnown() throws Exception {
    UUID payment = pay();
    await("the inbox message", () -> notifications.countByEventId(payment) == 1);
    job.sendDue();
    assertThat(jdbc.queryForMap(DELIVERY, notificationId(payment)))
        .containsEntry("status", "PENDING")
        .as("waiting for the address is not a failed attempt")
        .containsEntry("attempts", 0);

    register();

    awaitMail(2);
  }

  @Test
  void aMailServerThatIsDownDelaysTheEmailButNotTheInbox() throws Exception {
    AtomicBoolean down = new AtomicBoolean(true);
    doAnswer(
            call -> {
              if (down.get()) {
                throw new MailSendException("Could not reach " + email);
              }
              return call.callRealMethod();
            })
        .when(transport)
        .send(any(), anyString(), eq(email));
    ListAppender<ILoggingEvent> log = new ListAppender<>();
    log.start();
    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    root.addAppender(log);
    try {
      UUID eventId = register();
      await("the inbox message", () -> notifications.countByEventId(eventId) == 1);
      UUID id = notificationId(eventId);
      await("a failed attempt", () -> attempts(id) == 1);
      String inbox = inbox(customer);
      assertThat(JsonPath.<List<String>>read(inbox, "$.content[*].subject")).hasSize(1);
      assertThat(JsonPath.<Object>read(inbox, "$.content[0].emailedAt")).isNull();
      assertThat(messageIds()).isEmpty();

      down.set(false);
      job.sendDue();
      assertThat(messageIds()).as("not before the wait is over").isEmpty();
      jdbc.update(
          "UPDATE email_deliveries SET next_attempt_at = now() WHERE notification_id = ?", id);

      awaitMail(1);
      await("the email is recorded", () -> sentCount() == 1);
      assertThat(attempts(id)).isEqualTo(2);
    } finally {
      root.detachAppender(log);
    }
    assertThat(log.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .anyMatch(line -> line.contains("was not sent (attempt 1, MailSendException)"))
        .noneMatch(line -> line.contains("@example.com"));
    assertThat(log.list).noneMatch(event -> event.getThrowableProxy() != null);
  }

  @Test
  void anEmailThatIsNoLongerNewsIsGivenUpAndStaysInTheInbox() throws Exception {
    UUID payment = pay();
    await("the inbox message", () -> notifications.countByEventId(payment) == 1);
    UUID id = notificationId(payment);
    jdbc.update("UPDATE email_deliveries SET expires_at = now() WHERE notification_id = ?", id);

    await(
        "the email is given up",
        () -> "EXPIRED".equals(jdbc.queryForMap(DELIVERY, id).get("status")));
    register();

    awaitMail(1);
    assertThat(JsonPath.<Integer>read(inbox(customer), "$.totalElements")).isEqualTo(2);
  }

  @Test
  void anExistingCustomerIsNeitherWelcomedNorEmailedAgainButTheirNextMessageIs() throws Exception {
    // As after an upgrade: the registration was applied before this service kept addresses, and
    // auth-service announces it again with the same event id.
    UUID known = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO processed_events (event_id, consumer, processed_at) VALUES (?, 'it', now())",
        known);
    // And a customer from before the outbox: a new event about an old registration.
    UUID older = UUID.randomUUID();
    String olderEmail = "older." + older + "@example.com";

    publish(Topics.USER_EVENTS, EventTypes.USER_REGISTERED, known, customer, registration());
    UUID olderEvent = UUID.randomUUID();
    publishRaw(
        Topics.USER_EVENTS,
        older.toString(),
        EventJson.write(
            new EventEnvelope<>(
                olderEvent,
                EventTypes.USER_REGISTERED,
                1,
                Instant.now().minus(Duration.ofDays(30)),
                older.toString(),
                null,
                "none",
                new UserRegistered(older, olderEmail, "Old", "Customer"))));
    await("the older customer's message", () -> notifications.countByEventId(olderEvent) == 1);
    UUID payment = pay();

    awaitMail(1);
    assertThat(
            JsonPath.<String>read(mailbox("/api/v1/message/" + messageIds().get(0)), "$.Subject"))
        .isEqualTo("An update about your payment");
    assertThat(notifications.countByEventId(known)).isZero();
    assertThat(notifications.countByEventId(payment)).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM email_deliveries WHERE recipient_user_id = ?",
                Integer.class,
                older))
        .as("old news is not emailed")
        .isZero();
  }

  @Test
  void sendersThatRunAtTheSameTimeSendEachEmailOnce() throws Exception {
    for (int i = 0; i < 10; i++) {
      pay();
    }
    await("ten queued emails", () -> queuedCount() == 10);
    register();

    try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
      while (sentCount() < 11) {
        List<Future<Object>> runs =
            pool.invokeAll(
                java.util.Collections.nCopies(4, Executors.callable(() -> job.sendDue())));
        for (Future<Object> run : runs) {
          run.get();
        }
        Thread.sleep(50);
      }
    }

    assertThat(messageIds()).hasSize(11);
  }

  private static final String DELIVERY =
      "SELECT status, attempts FROM email_deliveries WHERE notification_id = ?";

  private UserRegistered registration() {
    return new UserRegistered(customer, email, "Amina", "Otieno");
  }

  private UUID register() throws Exception {
    UUID eventId = UUID.randomUUID();
    publish(Topics.USER_EVENTS, EventTypes.USER_REGISTERED, eventId, customer, registration());
    return eventId;
  }

  private UUID pay() throws Exception {
    UUID eventId = UUID.randomUUID();
    UUID policy = UUID.randomUUID();
    publish(
        Topics.PAYMENT_EVENTS,
        EventTypes.PREMIUM_PAID,
        eventId,
        policy,
        new PremiumPaid(
            UUID.randomUUID(),
            policy,
            "POL-IT-9",
            customer,
            new BigDecimal("12500.00"),
            "KES",
            "mock-1"));
    return eventId;
  }

  private UUID notificationId(UUID eventId) {
    return jdbc.queryForObject(
        "SELECT id FROM notification_log WHERE event_id = ?", UUID.class, eventId);
  }

  private int attempts(UUID notificationId) {
    return (Integer) jdbc.queryForMap(DELIVERY, notificationId).get("attempts");
  }

  private int sentCount() {
    return count("status = 'SENT'");
  }

  private int queuedCount() {
    return count("status = 'PENDING'");
  }

  private int count(String condition) {
    return Objects.requireNonNull(
        jdbc.queryForObject(
            "SELECT count(*) FROM email_deliveries WHERE recipient_user_id = ? AND " + condition,
            Integer.class,
            customer));
  }

  private String inbox(UUID user) throws Exception {
    return mockMvc
        .perform(
            get("/api/v1/notifications")
                .header("Authorization", "Bearer " + TestTokens.customer(user)))
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private void awaitMail(int count) throws Exception {
    await(count + " emails to this customer", () -> messageIds().size() >= count);
    assertThat(messageIds()).hasSize(count);
  }

  /** The customer's emails, newest first. */
  private List<String> messageIds() {
    String query = URLEncoder.encode("to:\"" + email + "\"", StandardCharsets.UTF_8);
    return JsonPath.read(mailbox("/api/v1/search?query=" + query), "$.messages[*].ID");
  }

  private String mailbox(String path) {
    URI uri = URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path);
    try {
      return http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString())
          .body();
    } catch (java.io.IOException ex) {
      throw new java.io.UncheckedIOException(ex);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(ex);
    }
  }
}
