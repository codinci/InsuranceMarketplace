package com.example.insurance.auth.config;

import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code auth.password-reset.*} (ADR-030). Mail can only go to a sandbox on this
 * machine or on the compose network, so a wrong setting stops the service and never reaches a real
 * mailbox.
 */
@ConfigurationProperties(prefix = "auth.password-reset")
public record PasswordResetProperties(
    Delivery delivery,
    String smtpHost,
    int smtpPort,
    String from,
    URI link,
    Duration tokenTtl,
    Duration rateWindow,
    int requestsPerIp,
    int requestsPerEmail,
    int confirmationsPerIp) {

  /** {@code mailpit} is the compose service name; the others are this machine. */
  private static final Set<String> SANDBOX_HOSTS =
      Set.of("localhost", "127.0.0.1", "::1", "mailpit");

  private static final Duration MAX_TOKEN_TTL = Duration.ofHours(1);

  /** Whether links are sent, and where. There is deliberately no option for a real provider. */
  public enum Delivery {
    DISABLED,
    SANDBOX
  }

  public PasswordResetProperties {
    delivery = delivery == null ? Delivery.DISABLED : delivery;
    if (delivery == Delivery.SANDBOX) {
      require(
          smtpHost != null && SANDBOX_HOSTS.contains(smtpHost),
          "smtp-host must be a local mail sandbox: localhost or the compose service mailpit");
      require(
          link != null
              && link.getHost() != null
              && ("http".equals(link.getScheme()) || "https".equals(link.getScheme()))
              && link.getRawQuery() == null
              && link.getRawFragment() == null,
          "link must be the http or https address of the frontend, without a query or fragment");
      require(
          tokenTtl != null
              && tokenTtl.compareTo(Duration.ofMinutes(1)) >= 0
              && tokenTtl.compareTo(MAX_TOKEN_TTL) <= 0,
          "token-ttl must be between one minute and one hour");
    }
  }

  public boolean enabled() {
    return delivery == Delivery.SANDBOX;
  }

  private static void require(boolean valid, String rule) {
    if (!valid) {
      throw new IllegalArgumentException("auth.password-reset." + rule);
    }
  }
}
