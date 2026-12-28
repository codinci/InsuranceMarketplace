package com.example.insurance.notificationservice.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.insurance.events.EventTypes;
import java.lang.reflect.Field;
import java.net.URI;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class EmailMessagesTest {

  private static final URI LINK = URI.create("http://localhost:5173/");

  static Stream<String> everyType() {
    return Arrays.stream(EventTypes.class.getFields()).map(EmailMessagesTest::value);
  }

  @ParameterizedTest
  @MethodSource("everyType")
  void namesNoOutcomeAndLinksToTheInbox(String type) {
    assertThat(EmailMessages.subject(type)).isNotEqualTo("You have a new message");
    assertThat(EmailMessages.text(type, LINK))
        .contains("http://localhost:5173/#/inbox\n")
        .doesNotContainIgnoringCase("approved")
        .doesNotContainIgnoringCase("reject")
        .doesNotContainIgnoringCase("fail")
        .doesNotContainIgnoringCase("cancel")
        .doesNotContain("KES");
  }

  @ParameterizedTest
  @CsvSource({
    "UserRegistered, Your account is ready",
    "PolicyCancelled, An update about your policy",
    "RefundFailed, An update about your payment",
    "PayoutSucceeded, An update about your claim"
  })
  void saysWhichPartOfTheAccountHasNews(String type, String subject) {
    assertThat(EmailMessages.subject(type)).isEqualTo(subject);
  }

  @Test
  void aTypeAddedLaterStillGetsASafeSubject() {
    assertThat(EmailMessages.subject("SomethingNew")).isEqualTo("You have a new message");
  }

  private static String value(Field constant) {
    try {
      return (String) constant.get(null);
    } catch (IllegalAccessException ex) {
      throw new AssertionError(ex);
    }
  }
}
