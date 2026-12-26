package com.example.insurance.policyservice.config;

import com.example.insurance.policyservice.policy.service.PaymentClient;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Retry and circuit breaker for the claim-service call (ADR-028), separate from payment-service's
 * so that one outage does not block the other. {@code defaultCandidate = false} keeps these beans
 * out of injection by type alone; they are asked for by name.
 */
@Configuration
@EnableConfigurationProperties(ClaimClientProperties.class)
public class ClaimClientConfig {

  public static final String BREAKER = "claimCircuitBreaker";
  public static final String RETRY = "claimRetry";

  private static final String NAME = "claim-service";

  @Bean(name = BREAKER, defaultCandidate = false)
  public CircuitBreaker claimCircuitBreaker() {
    return CircuitBreaker.of(
        NAME,
        CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .minimumNumberOfCalls(5)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .recordException(PaymentClient::isTransient)
            .build());
  }

  @Bean(name = RETRY, defaultCandidate = false)
  public Retry claimRetry(ClaimClientProperties properties) {
    return Retry.of(
        NAME,
        RetryConfig.custom()
            .maxAttempts(properties.maxAttempts())
            .waitDuration(properties.retryWait())
            .retryOnException(PaymentClient::isTransient)
            .ignoreExceptions(CallNotPermittedException.class)
            .build());
  }
}
