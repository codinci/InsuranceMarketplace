package com.example.insurance.policyservice.policy.service;

import com.example.insurance.policyservice.config.ServiceAuthProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * A SERVICE token from auth-service, kept until shortly before it expires (ADR-014). Fetching one
 * per call would double the internal traffic of every purchase. One caller fetches while the others
 * wait, and both the fetch and the wait are bounded: callers hold a transaction open, so a stalled
 * auth-service must fail them, not hang them (ADR-028).
 */
@Component
public class ServiceTokens {

  /** Renew this long before expiry, so a token never expires on its way to the other service. */
  static final Duration RENEW_BEFORE = Duration.ofSeconds(30);

  private final RestClient auth;
  private final ServiceAuthProperties properties;
  private final Clock clock;
  private final Duration maxWait;
  private final ReentrantLock fetching = new ReentrantLock();

  private volatile CachedToken cached;

  public ServiceTokens(ServiceAuthProperties properties, Clock clock) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(properties.connectTimeout());
    factory.setReadTimeout(properties.readTimeout());
    this.properties = properties;
    this.auth = RestClient.builder().requestFactory(factory).build();
    this.clock = clock;
    this.maxWait = properties.connectTimeout().plus(properties.readTimeout());
  }

  /**
   * A valid token, fetched only when the cached one is missing or close to expiry. When none can be
   * had in time it throws a failure that {@link PaymentClient#isTransient} accepts.
   */
  public String token() {
    CachedToken current = cached;
    if (isFresh(current)) {
      return current.value();
    }
    waitForTurn();
    try {
      current = cached;
      if (!isFresh(current)) {
        current = fetch();
        cached = current;
      }
      return current.value();
    } finally {
      fetching.unlock();
    }
  }

  /** Drops the cached token, for example after payment-service rejected it. */
  public void forget() {
    cached = null;
  }

  private boolean isFresh(CachedToken token) {
    return token != null && clock.instant().isBefore(token.renewAt());
  }

  private void waitForTurn() {
    boolean acquired;
    try {
      acquired = fetching.tryLock(maxWait.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for a service token", e);
    }
    if (!acquired) {
      throw new ResourceAccessException(
          "No service token in time",
          new SocketTimeoutException("another caller is still waiting for auth-service"));
    }
  }

  private CachedToken fetch() {
    Instant now = clock.instant();
    TokenResponse response =
        auth.post()
            .uri(properties.tokenUrl())
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("service", properties.serviceName(), "secret", secretOrEmpty()))
            .retrieve()
            .body(TokenResponse.class);
    if (response == null || response.accessToken() == null) {
      throw new IllegalStateException("auth-service returned no service token");
    }
    return new CachedToken(
        response.accessToken(), now.plusSeconds(response.expiresIn()).minus(RENEW_BEFORE));
  }

  private String secretOrEmpty() {
    return properties.secret() == null ? "" : properties.secret();
  }

  private record CachedToken(String value, Instant renewAt) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record TokenResponse(String accessToken, String tokenType, long expiresIn) {}
}
