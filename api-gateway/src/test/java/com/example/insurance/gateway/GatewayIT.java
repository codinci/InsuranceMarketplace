package com.example.insurance.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import com.example.insurance.gateway.support.TestTokens;
import java.net.URI;
import java.net.URISyntaxException;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * The gateway in the full application context, against stub upstreams and a real Redis (PLAN 17,
 * M2).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GatewayIT extends AbstractGatewayIT {

  private static final String CORRELATION = "X-Correlation-Id";

  @Autowired WebTestClient client;
  @LocalServerPort int port;

  @Test
  void aRouteReachesItsServiceAndKeepsThePath() {
    client
        .get()
        .uri("/api/v1/payments/p-42")
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body ->
            assertThat(body)
                .contains("\"service\":\"payment-service\"")
                .contains("/api/v1/payments/p-42"));
  }

  @Test
  void theAuthorizationHeaderIsForwardedUnchanged() {
    String token = TestTokens.valid();
    client
        .get()
        .uri("/api/v1/payments/forwarded")
        .header("Authorization", bearer(token))
        .exchange()
        .expectStatus()
        .isOk();

    assertThat(PAYMENT.lastHeader("Authorization")).isEqualTo(bearer(token));
  }

  @Test
  void anonymousCatalogueReadWorksWithoutAToken() {
    client.get().uri("/api/v1/insurers").exchange().expectStatus().isOk();
  }

  @Test
  void theListOfAllPlansReachesThePolicyServiceWithoutAToken() {
    client
        .get()
        .uri("/api/v1/plans?page=1&size=100")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body ->
            assertThat(body)
                .contains("\"service\":\"policy-service\"")
                .contains("\"path\":\"/api/v1/plans"));
    client.post().uri("/api/v1/plans").exchange().expectStatus().isUnauthorized();
  }

  @Test
  void aCatalogueWriteStillNeedsAToken() {
    client
        .post()
        .uri("/api/v1/insurers")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectHeader()
        .contentTypeCompatibleWith("application/problem+json")
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("UNAUTHENTICATED");
  }

  @Test
  void aProtectedRouteWithoutATokenIsUnauthenticatedInTheProblemFormat() {
    client
        .get()
        .uri("/api/v1/payments/none")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("UNAUTHENTICATED");
  }

  @Test
  void aMalformedTokenIsRejectedAtTheEdge() {
    client
        .get()
        .uri("/api/v1/payments/x")
        .header("Authorization", bearer("not.a.jwt"))
        .exchange()
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void anExpiredTokenIsRejected() {
    client
        .get()
        .uri("/api/v1/payments/x")
        .header("Authorization", bearer(TestTokens.expired()))
        .exchange()
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void aTokenFromAnotherIssuerIsRejected() {
    client
        .get()
        .uri("/api/v1/payments/x")
        .header("Authorization", bearer(TestTokens.wrongIssuer()))
        .exchange()
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void aTokenWithAWrongSignatureIsRejected() {
    client
        .get()
        .uri("/api/v1/payments/x")
        .header("Authorization", bearer(TestTokens.wrongSignature()))
        .exchange()
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void aBrowserSessionNeedsNoAccessTokenAndItsCookieReachesAuthService() {
    client
        .post()
        .uri("/api/v1/auth/session/refresh")
        .header("X-Session-Request", "1")
        .header("Sec-Fetch-Site", "same-origin")
        .cookie("refresh_session", "opaque")
        .exchange()
        .expectStatus()
        .isOk();

    assertThat(AUTH.lastHeader("Cookie")).isEqualTo("refresh_session=opaque");
    assertThat(AUTH.lastHeader("X-Session-Request")).isEqualTo("1");
    assertThat(AUTH.lastHeader("Sec-Fetch-Site")).isEqualTo("same-origin");
    client.post().uri("/api/v1/auth/session").exchange().expectStatus().isOk();
    client.delete().uri("/api/v1/auth/session").exchange().expectStatus().isOk();
    client.get().uri("/api/v1/auth/session").exchange().expectStatus().isUnauthorized();
  }

  @Test
  void internalPathsAreNotRoutedForAnAnonymousCallerEither() {
    // The gateway has no route for /internal, so the answer is 404 whether or not a token is sent.
    client
        .get()
        .uri("/internal/policies/1")
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
    client.post().uri("/internal/service-token").exchange().expectStatus().isNotFound();
    client.post().uri("/internal/payments").exchange().expectStatus().isNotFound();
  }

  @Test
  void internalPathsAreNotFoundEvenWithAValidToken() {
    client
        .get()
        .uri("/internal/policies/1")
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
  }

  @Test
  void anUnknownPathIsNotFoundInTheProblemFormat() {
    client
        .get()
        .uri("/no/such/path")
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
  }

  @Test
  void aClientCannotSetTheAddressTheServicesSee() {
    client
        .get()
        .uri("/api/v1/payments/spoof")
        .header("Authorization", bearer(TestTokens.valid()))
        .header("X-Forwarded-For", "203.0.113.99")
        .exchange()
        .expectStatus()
        .isOk();

    assertThat(PAYMENT.lastHeader("X-Forwarded-For")).isNotNull().doesNotContain("203.0.113.99");
  }

  @Test
  void aValidCorrelationIdIsEchoedAndForwarded() {
    client
        .get()
        .uri("/api/v1/payments/corr")
        .header("Authorization", bearer(TestTokens.valid()))
        .header(CORRELATION, "corr-m2-1")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(CORRELATION, "corr-m2-1");

    assertThat(PAYMENT.lastHeader(CORRELATION)).isEqualTo("corr-m2-1");
  }

  @Test
  void aCorrelationIdIsGeneratedWhenNoneIsSent() {
    client
        .get()
        .uri("/api/v1/insurers")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .exists(CORRELATION);
  }

  @Test
  void aCorrelationIdThatWouldForgeLogLinesIsReplaced() {
    client
        .get()
        .uri("/api/v1/insurers")
        .header(CORRELATION, "bad value with spaces")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .value(CORRELATION, value -> assertThat(value).isNotEqualTo("bad value with spaces"));
  }

  @Test
  void aServiceThatIsNotBuiltYetAnswers503() {
    client
        .get()
        .uri("/api/v1/claims/c-1")
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectStatus()
        .isEqualTo(503)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("UPSTREAM_UNAVAILABLE");
  }

  @Test
  void theAggregatedSwaggerSpecOfTheAuthServiceIsServed() {
    client
        .get()
        .uri("/v3/api-docs/auth")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body -> assertThat(body).contains("auth-service"));
  }

  @Test
  void theAggregatedSwaggerSpecOfThePolicyServiceIsServed() {
    client
        .get()
        .uri("/v3/api-docs/policy")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body ->
            assertThat(body).contains("policy-service").contains("\"path\":\"/v3/api-docs\""));
  }

  @Test
  void theAggregatedSwaggerSpecOfThePaymentServiceIsServed() {
    client
        .get()
        .uri("/v3/api-docs/payment")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body ->
            assertThat(body).contains("payment-service").contains("\"path\":\"/v3/api-docs\""));
  }

  @Test
  void theInboxIsRoutedToTheNotificationServiceForSignedInCallersOnly() {
    client.get().uri("/api/v1/notifications").exchange().expectStatus().isUnauthorized();
    client
        .get()
        .uri("/api/v1/notifications?page=1")
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body -> assertThat(body).contains("\"service\":\"notification-service\""));
    client
        .get()
        .uri("/v3/api-docs/notification")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body -> assertThat(body).contains("\"path\":\"/v3/api-docs\""));
  }

  @Test
  void passwordResetNeedsNoTokenButOnlyForItsTwoPosts() {
    for (String step : new String[] {"request", "confirm"}) {
      String path = "/api/v1/auth/password-reset/" + step;
      client.post().uri(path).exchange().expectStatus().isOk();
      client.get().uri(path).exchange().expectStatus().isUnauthorized();
    }
  }

  @Test
  void internalPaymentPathsAreNotRouted() {
    client
        .post()
        .uri("/internal/payments")
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectStatus()
        .isNotFound();
  }

  @Test
  void anEncodedInternalPathIsNotRoutedWithOrWithoutAToken() {
    // %69 is "i". InternalPathBlockFilter compares the raw path, so it does not match these forms,
    // and no route matches them. The exact refusal depends on the layer that sees the request
    // first: the request firewall (400 for an encoded slash), the security chain (401 for an
    // anonymous call), or route lookup (404 with a token). The property that matters is that every
    // form is refused with a 4xx, with or without a token, and never reaches an upstream.
    // raw() keeps the escapes as the client sent them.
    for (String path : new String[] {"/%69nternal/policies/1", "/internal%2Fpolicies/1"}) {
      client.get().uri(raw(path)).exchange().expectStatus().is4xxClientError();
      client
          .get()
          .uri(raw(path))
          .header("Authorization", bearer(TestTokens.valid()))
          .exchange()
          .expectStatus()
          .is4xxClientError();
    }
  }

  /** An absolute URI on the test server, so the client sends the escapes exactly as written. */
  private URI raw(String path) {
    return URI.create("http://localhost:" + port + path);
  }

  @Test
  void anEncodedDotSegmentPathIsNeverForwardedToAnInternalPath() throws URISyntaxException {
    // %2e%2e is "..". The path starts under the payment route, so the gateway may forward it. The
    // payment service would resolve the dots and serve /internal/..., which the gateway must not
    // allow. Either the gateway refuses the request, or the upstream receives a path that does not
    // resolve under /internal. If the upstream received nothing, the request was refused.
    PAYMENT.reset();
    client
        .get()
        .uri(raw("/api/v1/payments/%2e%2e/%2e%2e/internal/policies/1"))
        .header("Authorization", bearer(TestTokens.valid()))
        .exchange()
        .expectBody(String.class)
        .returnResult();

    String received = PAYMENT.lastPath();
    if (received != null) {
      String resolved = new URI(null, null, received, null).normalize().getPath();
      assertThat(resolved).doesNotStartWith("/internal");
    }
  }

  @Test
  void corsPreflightIsRefusedWhenNoOriginIsConfigured() {
    client
        .options()
        .uri("/api/v1/insurers")
        .header("Origin", "http://browser.example")
        .header("Access-Control-Request-Method", "GET")
        .exchange()
        .expectStatus()
        .isForbidden();
  }

  @Order(Integer.MAX_VALUE)
  void requestsAreRateLimitedPerClientWithTheProblemFormat() {
    // The burst is 100 (application.properties). Send until this client's bucket is empty.
    for (int attempt = 0; attempt < 300; attempt++) {
      EntityExchangeResult<String> result =
          client.get().uri("/api/v1/insurers").exchange().expectBody(String.class).returnResult();
      if (result.getStatus().value() == 429) {
        assertThat(result.getResponseBody()).contains("\"code\":\"RATE_LIMITED\"");
        assertThat(result.getResponseHeaders().getFirst("X-RateLimit-Remaining")).isNotNull();
        return;
      }
    }
    fail("no request was rate limited within 300 attempts");
  }
}
