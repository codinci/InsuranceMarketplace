package com.example.insurance.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Browser sessions (ADR-032): the refresh token lives in a cookie that scripts cannot read. */
@SpringBootTest
@AutoConfigureMockMvc
class BrowserSessionIT extends AbstractAuthIT {

  private static final String SESSION = "/api/v1/auth/session";
  private static final String REFRESH = SESSION + "/refresh";
  private static final String COOKIE = "refresh_session";
  private static final String MARKER = "X-Session-Request";

  @Autowired private JdbcTemplate jdbc;

  @Test
  void theRefreshTokenIsOnlyInAProtectedCookie() throws Exception {
    MvcResult started = start(newCustomer("cookie"), PASSWORD, null);

    assertThat(status(started)).isEqualTo(200);
    Map<String, Object> body = JsonPath.read(started.getResponse().getContentAsString(), "$");
    assertThat(body).containsOnlyKeys("accessToken", "tokenType", "expiresIn");
    assertThat(started.getResponse().getHeader("Cache-Control")).contains("no-store");
    // No Max-Age or Expires: the cookie goes when the browser closes. No Domain: this host only.
    assertThat(started.getResponse().getHeaders("Set-Cookie"))
        .singleElement()
        .asString()
        .matches(
            "refresh_session=[\\w-]{43}; Path=/api/v1/auth/session; Secure; HttpOnly; "
                + "SameSite=Strict");
  }

  @Test
  void aReloadGetsANewAccessTokenForTheSameUserAndANewCookie() throws Exception {
    String email = newCustomer("reload");
    String first = cookieOf(start(email, PASSWORD, null));

    MvcResult refreshed = refresh(first);

    assertThat(status(refreshed)).isEqualTo(200);
    assertThat(cookieOf(refreshed)).isNotBlank().isNotEqualTo(first);
    MvcResult me =
        mockMvc
            .perform(
                get("/api/v1/auth/me")
                    .header("Authorization", "Bearer " + accessTokenOf(refreshed)))
            .andReturn();
    assertThat(JsonPath.<String>read(me.getResponse().getContentAsString(), "$.email"))
        .isEqualTo(email);
  }

  @Test
  void aLostAnswerCanBeRetriedAndItsReplacementStopsWorking() throws Exception {
    String first = cookieOf(start(newCustomer("lost"), PASSWORD, null));
    String lost = cookieOf(refresh(first));

    MvcResult retried = refresh(first);

    assertThat(status(retried)).isEqualTo(200);
    String kept = cookieOf(retried);
    assertThat(status(refresh(kept))).isEqualTo(200);
    // Whoever holds the lost one is not the browser that retried, so the whole login ends.
    assertEnded(refresh(lost), "REFRESH_TOKEN_REUSED");
  }

  @Test
  void anOldCookieEndsTheSessionOnceItsReplacementWasUsed() throws Exception {
    String first = cookieOf(start(newCustomer("copied"), PASSWORD, null));
    String second = cookieOf(refresh(first));
    String third = cookieOf(refresh(second));

    assertEnded(refresh(first), "REFRESH_TOKEN_REUSED");
    assertEnded(refresh(third), "REFRESH_TOKEN_REUSED");
  }

  @Test
  void anOldCookieEndsTheSessionAfterTheRetryWindow() throws Exception {
    String email = newCustomer("window");
    String first = cookieOf(start(email, PASSWORD, null));
    String second = cookieOf(refresh(first));
    jdbc.update(
        "UPDATE refresh_tokens SET revoked_at = revoked_at - INTERVAL '31 seconds' "
            + "WHERE revoked_at IS NOT NULL AND user_id = (SELECT id FROM users WHERE email = ?)",
        email);

    assertEnded(refresh(first), "REFRESH_TOKEN_REUSED");
    assertEnded(refresh(second), "REFRESH_TOKEN_REUSED");
  }

  @Test
  void anExpiredCookieIsRefusedAndRemoved() throws Exception {
    String email = newCustomer("expired");
    String cookie = cookieOf(start(email, PASSWORD, null));
    jdbc.update(
        "UPDATE refresh_tokens SET expires_at = created_at - INTERVAL '1 second' "
            + "WHERE user_id = (SELECT id FROM users WHERE email = ?)",
        email);

    assertEnded(refresh(cookie), "INVALID_REFRESH_TOKEN");
  }

  @Test
  void aMissingOrUnknownCookieIsRefused() throws Exception {
    MvcResult missing = perform(post(REFRESH), null);

    assertThat(status(missing)).isEqualTo(401);
    assertThat(codeOf(missing)).isEqualTo("INVALID_REFRESH_TOKEN");
    assertEnded(refresh("not-a-token"), "INVALID_REFRESH_TOKEN");
  }

  @Test
  void logoutRevokesTheLoginAndRemovesTheCookie() throws Exception {
    String first = cookieOf(start(newCustomer("logout"), PASSWORD, null));
    String second = cookieOf(refresh(first));

    MvcResult ended = perform(delete(SESSION), second);

    assertThat(status(ended)).isEqualTo(204);
    assertCookieRemoved(ended);
    // Neither the current cookie nor the one inside its retry window brings the login back.
    assertEnded(refresh(second), "REFRESH_TOKEN_REUSED");
    assertEnded(refresh(first), "REFRESH_TOKEN_REUSED");
    assertThat(status(perform(delete(SESSION), null))).isEqualTo(204);
    assertThat(status(perform(delete(SESSION), second))).isEqualTo(204);
  }

  @Test
  void anotherLoginInTheSameBrowserEndsTheEarlierOne() throws Exception {
    String before = cookieOf(start(newCustomer("before"), PASSWORD, null));

    MvcResult after = start(newCustomer("after"), PASSWORD, before);

    assertThat(status(after)).isEqualTo(200);
    assertEnded(refresh(before), "REFRESH_TOKEN_REUSED");
    assertThat(status(refresh(cookieOf(after)))).isEqualTo(200);
  }

  @Test
  void aFailedLoginSetsNoCookieAndLeavesTheCurrentSessionAlone() throws Exception {
    String email = newCustomer("typo");
    String current = cookieOf(start(email, PASSWORD, null));

    MvcResult failed = start(email, "a-wrong-long-password", current);

    assertThat(status(failed)).isEqualTo(401);
    assertThat(codeOf(failed)).isEqualTo("INVALID_CREDENTIALS");
    assertThat(failed.getResponse().getHeaders("Set-Cookie")).isEmpty();
    assertThat(status(refresh(current))).isEqualTo(200);
  }

  @Test
  void aPasswordChangeEndsTheSession() throws Exception {
    String email = newCustomer("changed");
    String cookie = cookieOf(start(email, PASSWORD, null));
    // What a password reset does to the account (ADR-030).
    jdbc.update("UPDATE users SET password_version = password_version + 1 WHERE email = ?", email);

    assertEnded(refresh(cookie), "INVALID_REFRESH_TOKEN");
  }

  @Test
  void aRequestThatAnotherSiteCouldSendIsRefusedAndChangesNothing() throws Exception {
    String email = newCustomer("csrf");
    String cookie = cookieOf(start(email, PASSWORD, null));
    String login = json("email", email, "password", PASSWORD);

    for (MockHttpServletRequestBuilder forged :
        List.of(
            post(SESSION).contentType(MediaType.APPLICATION_JSON).content(login),
            post(REFRESH),
            delete(SESSION))) {
      assertRefused(mockMvc.perform(forged.cookie(new Cookie(COOKIE, cookie))).andReturn());
    }
    for (String site : List.of("cross-site", "same-site", "none")) {
      assertRefused(perform(post(REFRESH).header("Sec-Fetch-Site", site), cookie));
      assertRefused(perform(delete(SESSION).header("Sec-Fetch-Site", site), cookie));
    }

    MvcResult own = perform(post(REFRESH).header("Sec-Fetch-Site", "same-origin"), cookie);
    assertThat(status(own)).isEqualTo(200);
  }

  @Test
  void theCookieOpensNothingButTheSessionEndpoints() throws Exception {
    String cookie = cookieOf(start(newCustomer("scope"), PASSWORD, null));

    assertThat(status(perform(get("/api/v1/auth/me"), cookie))).isEqualTo(401);
  }

  @Test
  void twoRefreshesAtOnceLeaveExactlyOneWorkingToken() throws Exception {
    String email = newCustomer("parallel");
    String cookie = cookieOf(start(email, PASSWORD, null));
    Callable<MvcResult> reload = () -> refresh(cookie);

    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      for (Future<MvcResult> answer : pool.invokeAll(List.of(reload, reload))) {
        assertThat(status(answer.get())).isEqualTo(200);
      }
    }

    assertThat(workingTokens(email)).isEqualTo(1);
  }

  @Test
  void aLogoutDuringARefreshLeavesNoWorkingToken() throws Exception {
    String email = newCustomer("leaving");
    String cookie = cookieOf(start(email, PASSWORD, null));

    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      for (Future<MvcResult> answer :
          pool.invokeAll(
              List.<Callable<MvcResult>>of(
                  () -> refresh(cookie), () -> perform(delete(SESSION), cookie)))) {
        answer.get();
      }
    }

    assertThat(workingTokens(email)).isZero();
  }

  @Test
  void apiClientsKeepTheJsonEndpointsAndTheirStrictReuseRule() throws Exception {
    MvcResult loggedIn = registeredCustomerLogin(uniqueEmail("api"));
    assertThat(loggedIn.getResponse().getHeaders("Set-Cookie")).isEmpty();
    String body = json("refreshToken", refreshTokenOf(loggedIn));

    MvcResult rotated = postJson("/api/v1/auth/refresh", body, null);
    MvcResult reused = postJson("/api/v1/auth/refresh", body, null);

    assertThat(status(rotated)).isEqualTo(200);
    assertThat(refreshTokenOf(rotated)).isNotBlank();
    assertThat(rotated.getResponse().getHeaders("Set-Cookie")).isEmpty();
    // No retry window here, even right after the rotation.
    assertThat(status(reused)).isEqualTo(401);
    assertThat(codeOf(reused)).isEqualTo("REFRESH_TOKEN_REUSED");
  }

  private String newCustomer(String prefix) throws Exception {
    String email = uniqueEmail("session." + prefix);
    postJson(
        "/api/v1/auth/register",
        json("email", email, "password", PASSWORD, "firstName", "Amina", "lastName", "Otieno"),
        null);
    return email;
  }

  private MvcResult start(String email, String password, String cookie) throws Exception {
    return perform(
        post(SESSION)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("email", email, "password", password)),
        cookie);
  }

  private MvcResult refresh(String cookie) throws Exception {
    return perform(post(REFRESH), cookie);
  }

  private MvcResult perform(MockHttpServletRequestBuilder request, String cookie) throws Exception {
    if (cookie != null) {
      request.cookie(new Cookie(COOKIE, cookie));
    }
    return mockMvc.perform(request.header(MARKER, "1")).andReturn();
  }

  private Integer workingTokens(String email) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM refresh_tokens WHERE revoked_at IS NULL "
            + "AND user_id = (SELECT id FROM users WHERE email = ?)",
        Integer.class,
        email);
  }

  private static int status(MvcResult result) {
    return result.getResponse().getStatus();
  }

  private static String cookieOf(MvcResult result) {
    Cookie cookie = result.getResponse().getCookie(COOKIE);
    assertThat(cookie).isNotNull();
    return Objects.requireNonNull(cookie).getValue();
  }

  private static String codeOf(MvcResult result) throws Exception {
    return JsonPath.read(result.getResponse().getContentAsString(), "$.code");
  }

  private static void assertEnded(MvcResult result, String code) throws Exception {
    assertThat(status(result)).isEqualTo(401);
    assertThat(codeOf(result)).isEqualTo(code);
    assertCookieRemoved(result);
  }

  private static void assertCookieRemoved(MvcResult result) {
    Cookie removed = result.getResponse().getCookie(COOKIE);
    assertThat(removed.getValue()).isEmpty();
    assertThat(removed.getMaxAge()).isZero();
    assertThat(removed.getPath()).isEqualTo(SESSION);
  }

  private static void assertRefused(MvcResult result) throws Exception {
    assertThat(status(result)).isEqualTo(403);
    assertThat(codeOf(result)).isEqualTo("CSRF_REJECTED");
    assertThat(result.getResponse().getHeaders("Set-Cookie")).isEmpty();
  }
}
