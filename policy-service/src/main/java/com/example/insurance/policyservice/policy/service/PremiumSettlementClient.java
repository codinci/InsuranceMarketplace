package com.example.insurance.policyservice.policy.service;

import com.example.insurance.policyservice.config.PaymentClientProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * The reconciliation job's calls to payment-service (ADR-027). Separate from {@link PaymentClient}
 * so that a failing job never opens the circuit breaker purchases depend on. There is no retry
 * here: the next run is the retry, and every call is safe to repeat.
 */
@Component
public class PremiumSettlementClient {

  private final RestClient payments;
  private final ServiceTokens tokens;

  public PremiumSettlementClient(PaymentClientProperties properties, ServiceTokens tokens) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(properties.connectTimeout());
    factory.setReadTimeout(properties.readTimeout());
    this.payments =
        RestClient.builder()
            .baseUrl(properties.baseUrl().toString())
            .requestFactory(factory)
            .build();
    this.tokens = tokens;
  }

  /** The next premiums payment-service has no answer for, by id, after {@code after} (or null). */
  public List<UnsettledPremium> unsettled(UUID after, int limit) {
    UnsettledPremium[] page =
        forgettingARejectedToken(() ->
            payments
                .get()
                .uri(uri -> {
                  uri.path("/internal/payments/premiums/unsettled").queryParam("limit", limit);
                  if (after != null) {
                    uri.queryParam("after", after);
                  }
                  return uri.build();
                })
                .header("Authorization", "Bearer " + tokens.token())
                .retrieve()
                .body(UnsettledPremium[].class));
    return page == null ? List.of() : List.of(page);
  }

  /** Tells payment-service to keep the premium, or to expire or refund it. */
  public void answer(UnsettledPremium premium, boolean covered) {
    forgettingARejectedToken(() ->
        payments
            .put()
            .uri("/internal/payments/premiums/{id}/settlement", premium.paymentId())
            .header("Authorization", "Bearer " + tokens.token())
            .contentType(MediaType.APPLICATION_JSON)
            .body(new Settlement(premium.policyId(), covered ? "COVERED" : "NOT_COVERED"))
            .retrieve()
            .toBodilessEntity());
  }

  private <T> T forgettingARejectedToken(Supplier<T> call) {
    try {
      return call.get();
    } catch (HttpClientErrorException.Unauthorized e) {
      tokens.forget();
      throw e;
    }
  }

  /** The request body of {@code PUT /internal/payments/premiums/{id}/settlement}. */
  record Settlement(UUID policyId, String outcome) {}

  /** One premium as payment-service lists it. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record UnsettledPremium(UUID paymentId, UUID policyId, String status, Instant createdAt) {

    public boolean paid() {
      return "SUCCEEDED".equals(status);
    }
  }
}
