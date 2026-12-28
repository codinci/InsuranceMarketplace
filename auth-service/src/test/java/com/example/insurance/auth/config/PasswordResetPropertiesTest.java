package com.example.insurance.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.insurance.auth.config.PasswordResetProperties.Delivery;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordResetPropertiesTest {

  private static final Duration TTL = Duration.ofMinutes(30);

  private static PasswordResetProperties with(
      Delivery delivery, String host, String link, Duration ttl) {
    return new PasswordResetProperties(
        delivery,
        host,
        1025,
        "no-reply@example.com",
        URI.create(link),
        ttl,
        Duration.ofMinutes(15),
        10,
        3,
        20);
  }

  @Test
  void isOffWhenDeliveryIsNotSet() {
    assertThat(with(null, null, "", null).enabled()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "127.0.0.1", "::1", "mailpit"})
  void acceptsALocalSandbox(String host) {
    assertThat(with(Delivery.SANDBOX, host, "http://localhost:5173/", TTL).enabled()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"smtp.example.com", "", "10.0.0.5", "localhost.example.com"})
  void refusesToStartWithAnyOtherMailHost(String host) {
    assertThatThrownBy(() -> with(Delivery.SANDBOX, host, "http://localhost:5173/", TTL))
        .hasMessageContaining("smtp-host");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "/reset",
        "javascript:alert(1)",
        "http://localhost/?a=b",
        "http://localhost/#x"
      })
  void refusesALinkThatIsNotAPlainWebAddress(String link) {
    assertThatThrownBy(() -> with(Delivery.SANDBOX, "localhost", link, TTL))
        .hasMessageContaining("link");
  }

  @ParameterizedTest
  @ValueSource(strings = {"PT0S", "PT61M", "-PT5M"})
  void refusesATokenLifetimeThatIsNotShort(String ttl) {
    assertThatThrownBy(() ->
            with(Delivery.SANDBOX, "localhost", "http://localhost:5173/", Duration.parse(ttl)))
        .hasMessageContaining("token-ttl");
  }
}
