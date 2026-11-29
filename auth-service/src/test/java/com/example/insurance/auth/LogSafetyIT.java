package com.example.insurance.auth;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

/**
 * Logs never carry a password, an email or a request body (CLAUDE.md, PLAN section 12, M9a). The
 * test records every log event while the register and login flows run, then searches the message,
 * the arguments and the structured key-values of each event.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LogSafetyIT extends AbstractAuthIT {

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
  void registerAndLoginWriteNoPasswordOrEmailToTheLogs() throws Exception {
    // A marker this test writes itself: proves the capture sees events, whatever the app logs.
    LoggerFactory.getLogger(LogSafetyIT.class).info("capture-check-marker");
    String email = uniqueEmail("log.safety");
    String password = "pw-" + UUID.randomUUID() + "-secret";

    postJson(
        "/api/v1/auth/register",
        json("email", email, "password", password, "firstName", "Amina", "lastName", "Otieno"),
        null);
    login(email, password);
    login(email, "wrong-" + password);

    List<String> logged = loggedText();
    assertThat(logged).anyMatch(text -> text.contains("capture-check-marker"));
    assertThat(logged).noneMatch(text -> text.contains(password));
    assertThat(logged).noneMatch(text -> text.contains(email));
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
