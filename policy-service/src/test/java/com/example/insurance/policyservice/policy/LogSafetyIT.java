package com.example.insurance.policyservice.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.insurance.policyservice.AbstractPolicyIT;
import com.example.insurance.policyservice.support.TestTokens;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;

/**
 * A national ID and a phone number never reach the logs, even while a profile is saved (PLAN
 * section 12, M9a). The test records every log event while the profile is written, then searches
 * the message, the arguments and the structured key-values of each event.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LogSafetyIT extends AbstractPolicyIT {

  private static final String NATIONAL_ID = "A7654321";
  private static final String PHONE = "+254711222333";

  private ListAppender<ILoggingEvent> captured;
  private Logger root;

  @BeforeEach
  void startCapturing() {
    root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    captured = new ListAppender<>();
    captured.start();
    root.addAppender(captured);
  }

  @AfterEach
  void stopCapturing() {
    root.detachAppender(captured);
  }

  @Test
  void savingAProfileWritesNoNationalIdOrPhoneToTheLogs() throws Exception {
    String body =
        "{\"firstName\":\"Amina\",\"lastName\":\"Otieno\",\"dateOfBirth\":\"1990-06-15\","
            + "\"sex\":\"FEMALE\",\"nationalId\":\""
            + NATIONAL_ID
            + "\",\"phone\":\""
            + PHONE
            + "\"}";

    mockMvc
        .perform(
            withToken(put("/api/v1/me/profile"), TestTokens.customer(UUID.randomUUID()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn();

    List<String> logged = loggedText();
    // A profile save writes no log line today, so nothing is asserted about the capture here. The
    // capture itself is proven by auth-service's LogSafetyIT, which logs on every request.
    assertThat(logged).noneMatch(text -> text.contains(NATIONAL_ID));
    assertThat(logged).noneMatch(text -> text.contains(PHONE));
  }

  /** Everything a log line can carry: the message, its arguments and its structured key-values. */
  private List<String> loggedText() {
    return captured.list.stream()
        .map(event -> {
          StringBuilder text = new StringBuilder(event.getFormattedMessage());
          if (event.getArgumentArray() != null) {
            for (Object argument : event.getArgumentArray()) {
              text.append(' ').append(argument);
            }
          }
          if (event.getKeyValuePairs() != null) {
            event.getKeyValuePairs().forEach(pair -> text.append(' ').append(pair.value));
          }
          return text.toString();
        })
        .toList();
  }
}
