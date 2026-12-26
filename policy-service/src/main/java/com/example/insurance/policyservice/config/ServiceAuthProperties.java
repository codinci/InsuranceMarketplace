package com.example.insurance.policyservice.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How this service gets a SERVICE token from auth-service for internal calls (ADR-014). The secret
 * comes from the environment and is never logged, so {@link #toString()} leaves it out. Callers
 * hold a database transaction open while they wait, so the timeouts are short.
 */
@ConfigurationProperties(prefix = "policy.service-auth")
public record ServiceAuthProperties(
    URI tokenUrl,
    @DefaultValue("policy-service") String serviceName,
    String secret,
    @DefaultValue("PT1S") Duration connectTimeout,
    @DefaultValue("PT2S") Duration readTimeout) {

  @Override
  public String toString() {
    return "ServiceAuthProperties[tokenUrl=" + tokenUrl + ", serviceName=" + serviceName + "]";
  }
}
