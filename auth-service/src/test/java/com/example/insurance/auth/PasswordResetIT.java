package com.example.insurance.auth;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.insurance.auth.service.RefreshTokenService;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** Password recovery through a real mail sandbox: the token is read from the delivered message. */
@SpringBootTest(
    properties = {
      "auth.password-reset.delivery=sandbox",
      "auth.password-reset.requests-per-ip=1000",
      "auth.password-reset.confirmations-per-ip=1000"
    })
@AutoConfigureMockMvc
class PasswordResetIT extends AbstractAuthIT {

  private static final String NEW_PASSWORD = "a-brand-new-password";
  private static final Pattern LINK =
      Pattern.compile("http://localhost:5173/#/reset-password\\?token=([\\w-]{43})");

  // The same image as compose. It keeps mail in memory and relays nothing.
  private static final GenericContainer<?> MAILPIT =
      new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.27.4"))
          .withExposedPorts(1025, 8025);

  static {
    MAILPIT.start();
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private RefreshTokenService refreshTokens;

  private final HttpClient http = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void sandbox(DynamicPropertyRegistry registry) {
    registry.add("auth.password-reset.smtp-host", MAILPIT::getHost);
    registry.add("auth.password-reset.smtp-port", () -> MAILPIT.getMappedPort(1025));
  }

  @Test
  void aCustomerSetsANewPasswordAndEveryEarlierLoginEnds() throws Exception {
    String email = uniqueEmail("reset");
    String firstLogin = refreshTokenOf(registeredCustomerLogin(email));
    String secondLogin = refreshTokenOf(login(email, PASSWORD));
    String token = requestToken(email);

    MvcResult confirmed = confirm(token, NEW_PASSWORD);

    assertThat(confirmed.getResponse().getStatus()).isEqualTo(204);
    assertThat(confirmed.getResponse().getContentAsString()).isEmpty();
    assertThat(login(email, PASSWORD).getResponse().getStatus()).isEqualTo(401);
    assertFails(refresh(firstLogin), 401, "INVALID_REFRESH_TOKEN");
    assertFails(refresh(secondLogin), 401, "INVALID_REFRESH_TOKEN");
    MvcResult fresh = login(email, NEW_PASSWORD);
    assertThat(fresh.getResponse().getStatus()).isEqualTo(200);
    assertThat(refresh(refreshTokenOf(fresh)).getResponse().getStatus()).isEqualTo(200);
  }

  @Test
  void aLoginCheckedAgainstTheOldPasswordCannotOutliveTheReset() throws Exception {
    // The race: a login reads the old password, the reset commits, then the login gets its token.
    String email = uniqueEmail("race");
    registeredCustomerLogin(email);
    assertThat(confirm(requestToken(email), NEW_PASSWORD).getResponse().getStatus()).isEqualTo(204);

    String late = refreshTokens.issueFirst(userId(email), 0);

    assertFails(refresh(late), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void knownUnknownAndStaffEmailsGetTheSameAnswerAndOnlyTheCustomerGetsMail() throws Exception {
    String known = uniqueEmail("known");
    String unknown = uniqueEmail("unknown");
    registeredCustomerLogin(known);

    MvcResult forUnknown = request(unknown);
    MvcResult forStaff = request(PLATFORM_ADMIN_EMAIL);
    // Requests are handled in order, so once this one has mail the other two are finished.
    MvcResult forKnown = request(known);
    awaitToken(known, 1);

    for (MvcResult result : List.of(forUnknown, forStaff, forKnown)) {
      assertThat(result.getResponse().getStatus()).isEqualTo(202);
      assertThat(result.getResponse().getContentAsString()).isEmpty();
      assertThat(result.getResponse().getHeaderNames())
          .containsExactlyInAnyOrderElementsOf(forKnown.getResponse().getHeaderNames());
    }
    assertThat(messageIds(unknown)).isEmpty();
    assertThat(messageIds(PLATFORM_ADMIN_EMAIL)).isEmpty();
  }

  @Test
  void theFourthRequestForAnEmailIsLimitedWhetherOrNotItHasAnAccount() throws Exception {
    String known = uniqueEmail("limit");
    registeredCustomerLogin(known);

    for (String email : List.of(known, uniqueEmail("limit.unknown"))) {
      for (int attempt = 1; attempt <= 3; attempt++) {
        assertThat(request(email).getResponse().getStatus()).isEqualTo(202);
      }
      assertFails(request(email.toUpperCase(java.util.Locale.ROOT)), 429, "RATE_LIMITED");
    }
  }

  @Test
  void aUsedTokenIsRefused() throws Exception {
    String email = uniqueEmail("reused");
    registeredCustomerLogin(email);
    String token = requestToken(email);
    assertThat(confirm(token, NEW_PASSWORD).getResponse().getStatus()).isEqualTo(204);

    assertFails(confirm(token, "yet-another-password"), 400, "INVALID_RESET_TOKEN");

    assertThat(login(email, NEW_PASSWORD).getResponse().getStatus()).isEqualTo(200);
  }

  @Test
  void oneTokenPresentedByManyRequestsAtOnceWorksOnce() throws Exception {
    String email = uniqueEmail("parallel");
    registeredCustomerLogin(email);
    String token = requestToken(email);
    Callable<Integer> attempt = () -> confirm(token, NEW_PASSWORD).getResponse().getStatus();

    try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
      List<Integer> answers =
          pool.invokeAll(List.of(attempt, attempt, attempt, attempt)).stream()
              .map(future -> {
                try {
                  return future.get();
                } catch (Exception ex) {
                  throw new IllegalStateException(ex);
                }
              })
              .sorted()
              .toList();
      assertThat(answers).containsExactly(204, 400, 400, 400);
    }
  }

  @Test
  void anExpiredTokenIsRefusedLikeAnUnknownOne() throws Exception {
    String email = uniqueEmail("expired");
    registeredCustomerLogin(email);
    String token = requestToken(email);
    jdbc.update(
        "UPDATE password_reset_tokens SET expires_at = now() - interval '1 second' WHERE user_id = ?",
        userId(email));

    MvcResult expired = confirm(token, NEW_PASSWORD);
    MvcResult unknown = confirm("A".repeat(43), NEW_PASSWORD);

    assertFails(expired, 400, "INVALID_RESET_TOKEN");
    assertThat(expired.getResponse().getContentAsString())
        .isEqualTo(unknown.getResponse().getContentAsString());
    assertThat(login(email, PASSWORD).getResponse().getStatus()).isEqualTo(200);
  }

  @Test
  void aNewLinkReplacesThePreviousOne() throws Exception {
    String email = uniqueEmail("replaced");
    registeredCustomerLogin(email);
    String first = requestToken(email);
    request(email);
    String second = awaitToken(email, 2);

    assertThat(second).isNotEqualTo(first);
    assertFails(confirm(first, NEW_PASSWORD), 400, "INVALID_RESET_TOKEN");
    assertThat(confirm(second, NEW_PASSWORD).getResponse().getStatus()).isEqualTo(204);
  }

  @Test
  void aRefusedPasswordDoesNotUseUpTheToken() throws Exception {
    String email = uniqueEmail("weak");
    registeredCustomerLogin(email);
    String token = requestToken(email);

    assertFails(confirm(token, "tooshort"), 400, "VALIDATION_FAILED");
    // 40 characters but 80 bytes, which is more than bcrypt reads.
    assertFails(confirm(token, "é".repeat(40)), 400, "VALIDATION_FAILED");

    assertThat(confirm(token, NEW_PASSWORD).getResponse().getStatus()).isEqualTo(204);
  }

  @Test
  void aResetClearsALockout() throws Exception {
    String email = uniqueEmail("locked");
    registeredCustomerLogin(email);
    for (int attempt = 1; attempt <= 5; attempt++) {
      login(email, "wrong-password-value");
    }
    assertFails(login(email, PASSWORD), 423, "ACCOUNT_LOCKED");

    confirm(requestToken(email), NEW_PASSWORD);

    assertThat(login(email, NEW_PASSWORD).getResponse().getStatus()).isEqualTo(200);
  }

  @Test
  void theTokenIsStoredOnlyAsAHashAndNothingSecretIsLogged() throws Exception {
    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> captured = new ListAppender<>();
    captured.start();
    root.addAppender(captured);
    try {
      LoggerFactory.getLogger(PasswordResetIT.class).info("capture-check-marker");
      String email = uniqueEmail("log");
      registeredCustomerLogin(email);
      String token = requestToken(email);
      String stored =
          jdbc.queryForObject(
              "SELECT token_hash FROM password_reset_tokens WHERE user_id = ?",
              String.class,
              userId(email));
      confirm(token, NEW_PASSWORD);
      confirm(token, NEW_PASSWORD);

      assertThat(stored).hasSize(64).doesNotContain(token);
      List<String> logged =
          List.copyOf(captured.list).stream()
              .map(event ->
                  event.getFormattedMessage()
                      + event.getKeyValuePairs()
                      + (event.getThrowableProxy() == null
                          ? ""
                          : event.getThrowableProxy().getMessage()))
              .toList();
      assertThat(logged).anyMatch(text -> text.contains("capture-check-marker"));
      assertThat(logged)
          .noneMatch(text ->
              text.contains(token)
                  || text.contains(stored)
                  || text.contains(NEW_PASSWORD)
                  || text.contains(email));
    } finally {
      root.detachAppender(captured);
    }
  }

  @Test
  void aMalformedEmailIsRejected() throws Exception {
    assertFails(request("not-an-email"), 400, "VALIDATION_FAILED");
  }

  private MvcResult request(String email) throws Exception {
    return postJson("/api/v1/auth/password-reset/request", json("email", email), null);
  }

  private MvcResult confirm(String token, String password) throws Exception {
    return postJson(
        "/api/v1/auth/password-reset/confirm", json("token", token, "newPassword", password), null);
  }

  private MvcResult refresh(String refreshToken) throws Exception {
    return postJson("/api/v1/auth/refresh", json("refreshToken", refreshToken), null);
  }

  private String requestToken(String email) throws Exception {
    assertThat(request(email).getResponse().getStatus()).isEqualTo(202);
    return awaitToken(email, 1);
  }

  /** Waits until the mailbox holds this many messages and returns the newest one's token. */
  private String awaitToken(String email, int messages) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (System.nanoTime() < deadline) {
      List<String> ids = messageIds(email);
      if (ids.size() >= messages) {
        String text = JsonPath.read(mailbox("/api/v1/message/" + ids.get(0)), "$.Text");
        Matcher link = LINK.matcher(text);
        assertThat(link.find()).as("the message holds a reset link").isTrue();
        return link.group(1);
      }
      Thread.sleep(100);
    }
    throw new AssertionError("Gave up waiting for the reset message");
  }

  /** Newest first. */
  private List<String> messageIds(String email) throws Exception {
    String query = URLEncoder.encode("to:\"" + email + "\"", StandardCharsets.UTF_8);
    return JsonPath.read(mailbox("/api/v1/search?query=" + query), "$.messages[*].ID");
  }

  private String mailbox(String path) throws Exception {
    URI uri = URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path);
    return http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString())
        .body();
  }

  private UUID userId(String email) {
    return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
  }

  private static void assertFails(MvcResult result, int status, String code) throws Exception {
    assertThat(result.getResponse().getStatus()).isEqualTo(status);
    assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.code"))
        .isEqualTo(code);
  }
}
