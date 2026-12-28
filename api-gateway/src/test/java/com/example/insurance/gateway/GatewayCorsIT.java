package com.example.insurance.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * CORS with one configured origin (PLAN section 12 and 17, M9a): the frontend's origin is allowed
 * and any other is refused. The default, with no origin, is covered by {@link GatewayIT}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "gateway.cors.allowed-origins=http://app.example")
@AutoConfigureWebTestClient
class GatewayCorsIT extends AbstractGatewayIT {

  @Autowired WebTestClient client;

  @Test
  void aConfiguredOriginGetsAPreflightAnswerThatNamesIt() {
    client
        .options()
        .uri("/api/v1/insurers")
        .header("Origin", "http://app.example")
        .header("Access-Control-Request-Method", "GET")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Access-Control-Allow-Origin", "http://app.example");
  }

  /** Another origin must never reach the endpoints that read the refresh cookie (ADR-032). */
  @Test
  void aConfiguredOriginStillCannotUseABrowserSession() {
    client
        .options()
        .uri("/api/v1/auth/session/refresh")
        .header("Origin", "http://app.example")
        .header("Access-Control-Request-Method", "POST")
        .header("Access-Control-Request-Headers", "X-Session-Request")
        .exchange()
        .expectStatus()
        .isForbidden();
  }

  @Test
  void anUnlistedOriginIsStillRefused() {
    client
        .options()
        .uri("/api/v1/insurers")
        .header("Origin", "http://other.example")
        .header("Access-Control-Request-Method", "GET")
        .exchange()
        .expectStatus()
        .isForbidden();
  }
}
