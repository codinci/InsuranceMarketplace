package com.example.insurance.notificationservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.example.insurance.notificationservice.domain.NotificationLog;
import com.example.insurance.notificationservice.repository.NotificationLogRepository;
import com.example.insurance.notificationservice.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

/** The customer inbox (ADR-031): whose it is, its order, its pages and its limits. */
class InboxIT extends AbstractNotificationIT {

  private static final String INBOX = "/api/v1/notifications";
  private static final Instant START = Instant.parse("2026-12-01T08:00:00Z");

  @Autowired private NotificationLogRepository notifications;

  @Test
  void aCustomerSeesOnlyTheirOwnNotificationsNewestFirst() throws Exception {
    UUID mine = UUID.randomUUID();
    UUID someoneElse = UUID.randomUUID();
    save(mine, "older", START);
    save(someoneElse, "private", START.plusSeconds(1));
    save(mine, "newer", START.plusSeconds(2));

    String body = body(inbox(TestTokens.customer(mine), ""));

    assertThat(JsonPath.<List<String>>read(body, "$.content[*].subject"))
        .containsExactly("newer", "older");
    assertThat(JsonPath.<Integer>read(body, "$.totalElements")).isEqualTo(2);
    assertThat(JsonPath.<java.util.Map<String, Object>>read(body, "$.content[0]"))
        .as("no internal ids or recipient")
        .containsOnlyKeys("id", "type", "subject", "body", "sentAt", "emailedAt")
        .containsEntry("emailedAt", null);
  }

  @Test
  void aParameterNamingAnotherUserChangesNothing() throws Exception {
    UUID victim = UUID.randomUUID();
    save(victim, "private", START);

    for (String name : List.of("recipientUserId", "userId", "holderUserId", "sub")) {
      String body = body(inbox(TestTokens.customer(UUID.randomUUID()), "?" + name + "=" + victim));
      assertThat(JsonPath.<Integer>read(body, "$.totalElements")).as(name).isZero();
    }
  }

  @Test
  void pagesCoverEveryNotificationOnceEvenWhenTimesAreEqual() throws Exception {
    UUID mine = UUID.randomUUID();
    List<String> saved = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      saved.add(save(mine, "same time", START).toString());
    }

    List<String> seen = new ArrayList<>();
    for (int page = 0; page < 3; page++) {
      String body = body(inbox(TestTokens.customer(mine), "?size=2&page=" + page));
      seen.addAll(JsonPath.<List<String>>read(body, "$.content[*].id"));
      assertThat(JsonPath.<Integer>read(body, "$.totalPages")).isEqualTo(3);
    }

    saved.sort(Comparator.reverseOrder());
    assertThat(seen).containsExactlyElementsOf(saved);
  }

  @Test
  void aCustomerWithNothingYetGetsAnEmptyPage() throws Exception {
    String body = body(inbox(TestTokens.customer(UUID.randomUUID()), ""));

    assertThat(JsonPath.<List<Object>>read(body, "$.content")).isEmpty();
    assertThat(JsonPath.<Integer>read(body, "$.size")).isEqualTo(20);
  }

  @Test
  void invalidPagesAreRefused() throws Exception {
    String token = TestTokens.customer(UUID.randomUUID());

    for (String query : List.of("?page=-1", "?size=0", "?size=101", "?page=x")) {
      assertFails(inbox(token, query), 400, "VALIDATION_FAILED");
    }
  }

  @Test
  void staffAndServicesHaveNoInbox() throws Exception {
    UUID id = UUID.randomUUID();
    for (String token :
        List.of(
            TestTokens.adjuster(id, UUID.randomUUID()),
            TestTokens.insurerAdmin(id, UUID.randomUUID()),
            TestTokens.platformAdmin(id),
            TestTokens.service("claim-service"))) {
      assertFails(inbox(token, ""), 403, "FORBIDDEN");
    }
  }

  @Test
  void aMissingOrForgedTokenIsUnauthenticated() throws Exception {
    assertFails(mockMvc.perform(get(INBOX)).andReturn(), 401, "UNAUTHENTICATED");
    String token = TestTokens.customer(UUID.randomUUID());
    String otherPayload = TestTokens.customer(UUID.randomUUID()).split("\\.")[1];
    String[] parts = token.split("\\.");
    assertFails(inbox(parts[0] + "." + otherPayload + "." + parts[2], ""), 401, "UNAUTHENTICATED");
  }

  private UUID save(UUID recipient, String subject, Instant sentAt) {
    return notifications
        .save(
            NotificationLog.of(
                UUID.randomUUID(), "PremiumPaid", recipient, subject, "Text.", sentAt))
        .getId();
  }

  private MvcResult inbox(String token, String query) throws Exception {
    return mockMvc
        .perform(get(INBOX + query).header("Authorization", "Bearer " + token))
        .andReturn();
  }

  private static String body(MvcResult result) throws Exception {
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    return result.getResponse().getContentAsString();
  }

  private static void assertFails(MvcResult result, int status, String code) throws Exception {
    assertThat(result.getResponse().getStatus()).isEqualTo(status);
    assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.code"))
        .isEqualTo(code);
  }
}
