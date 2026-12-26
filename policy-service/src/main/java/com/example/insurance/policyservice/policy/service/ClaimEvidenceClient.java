package com.example.insurance.policyservice.policy.service;

import com.example.insurance.policyservice.config.ClaimClientConfig;
import com.example.insurance.policyservice.config.ClaimClientProperties;
import com.example.insurance.policyservice.exception.ApiException;
import com.example.insurance.policyservice.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Asks claim-service how many claims a policy has had (ADR-028), with a SERVICE token (ADR-014).
 * claim-service owns that fact; the local counter only follows it. Anything but a clear answer is a
 * 503, so an outage can never look like "no claims".
 */
@Component
public class ClaimEvidenceClient {

  private static final Logger LOG = LoggerFactory.getLogger(ClaimEvidenceClient.class);

  private final RestClient claims;
  private final ServiceTokens tokens;
  private final CircuitBreaker breaker;
  private final Retry retry;

  public ClaimEvidenceClient(
      ClaimClientProperties properties,
      ServiceTokens tokens,
      @Qualifier(ClaimClientConfig.BREAKER) CircuitBreaker breaker,
      @Qualifier(ClaimClientConfig.RETRY) Retry retry) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(properties.connectTimeout());
    factory.setReadTimeout(properties.readTimeout());
    this.claims =
        RestClient.builder()
            .baseUrl(properties.baseUrl().toString())
            .requestFactory(factory)
            .build();
    this.tokens = tokens;
    this.breaker = breaker;
    this.retry = retry;
  }

  /** Claims submitted against the policy, as claim-service has them now. */
  public long submittedClaims(UUID policyId) {
    Supplier<Long> call =
        Retry.decorateSupplier(
            retry, CircuitBreaker.decorateSupplier(breaker, () -> send(policyId)));
    try {
      return call.get();
    } catch (CallNotPermittedException | RestClientException | IllegalStateException e) {
      LOG.warn("claim-service call failed for policy {}: {}", policyId, e.toString());
      throw new ApiException(
          ErrorCode.CLAIMS_UNAVAILABLE,
          "The policy's claims cannot be checked right now, so nothing was cancelled. Try again"
              + " shortly.");
    }
  }

  private long send(UUID policyId) {
    try {
      Evidence evidence =
          claims
              .get()
              .uri("/internal/policies/{policyId}/claim-evidence", policyId)
              .header("Authorization", "Bearer " + tokens.token())
              .retrieve()
              .body(Evidence.class);
      if (evidence == null
          || !policyId.equals(evidence.policyId())
          || !isCount(evidence.submittedClaims())) {
        throw new IllegalStateException("claim-service returned no usable claim count");
      }
      return evidence.submittedClaims().longValue();
    } catch (HttpClientErrorException.Unauthorized e) {
      tokens.forget();
      throw e;
    }
  }

  /** A whole number, zero or more. */
  private static boolean isCount(JsonNode count) {
    return count != null
        && count.isIntegralNumber()
        && count.canConvertToLong()
        && count.longValue() >= 0;
  }

  /**
   * claim-service's answer. The count stays raw JSON because binding it to a number would turn 0.5
   * or an empty text into zero, which reads as "no claims".
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Evidence(UUID policyId, JsonNode submittedClaims) {}
}
