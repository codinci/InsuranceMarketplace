package com.example.insurance.notificationservice.config;

import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code notification.email.*} (ADR-033). As for password resets (ADR-030), mail can
 * only go to a sandbox on this machine or on the compose network. A wrong setting stops the service
 * and never reaches a real mailbox.
 *
 * @param delivery whether emails are sent; off unless set
 * @param smtpHost the sandbox's host
 * @param smtpPort the sandbox's SMTP port
 * @param from the sender address
 * @param link the frontend's address; the inbox route is added in the fragment
 * @param maxAge how long after an event an email about it is still worth sending
 */
@ConfigurationProperties(prefix = "notification.email")
public record EmailProperties(
    Delivery delivery, String smtpHost, int smtpPort, String from, URI link, Duration maxAge) {

  /** {@code mailpit} is the compose service name; the others are this machine. */
  private static final Set<String> SANDBOX_HOSTS =
      Set.of("localhost", "127.0.0.1", "::1", "mailpit");

  /** Whether emails are sent, and where. There is deliberately no option for a real provider. */
  public enum Delivery {
    DISABLED,
    SANDBOX
  }

  public EmailProperties {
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
      require(maxAge != null && maxAge.isPositive(), "max-age must be positive");
    }
  }

  public boolean enabled() {
    return delivery == Delivery.SANDBOX;
  }

  private static void require(boolean valid, String rule) {
    if (!valid) {
      throw new IllegalArgumentException("notification.email." + rule);
    }
  }
}
