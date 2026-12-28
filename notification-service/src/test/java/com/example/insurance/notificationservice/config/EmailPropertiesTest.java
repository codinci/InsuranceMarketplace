package com.example.insurance.notificationservice.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.insurance.notificationservice.config.EmailProperties.Delivery;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EmailPropertiesTest {

  private static final Duration DAY = Duration.ofHours(24);
  private static final String LINK = "http://localhost:5173/";

  private static EmailProperties with(Delivery delivery, String host, String link, Duration age) {
    return new EmailProperties(delivery, host, 1025, "no-reply@example.com", URI.create(link), age);
  }

  @Test
  void isOffWhenDeliveryIsNotSet() {
    assertThat(with(null, null, "", null).enabled()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "127.0.0.1", "::1", "mailpit"})
  void acceptsALocalSandbox(String host) {
    assertThat(with(Delivery.SANDBOX, host, LINK, DAY).enabled()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"smtp.example.com", "", "10.0.0.5", "localhost.example.com"})
  void refusesToStartWithAnyOtherMailHost(String host) {
    assertThatThrownBy(() -> with(Delivery.SANDBOX, host, LINK, DAY))
        .hasMessageContaining("smtp-host");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "/inbox", "javascript:alert(1)", "http://localhost/?a=b", LINK + "#x"})
  void refusesALinkThatIsNotAPlainWebAddress(String link) {
    assertThatThrownBy(() -> with(Delivery.SANDBOX, "localhost", link, DAY))
        .hasMessageContaining("link");
  }

  @ParameterizedTest
  @ValueSource(strings = {"PT0S", "-PT5M"})
  void refusesAnAgeThatIsNotPositive(String age) {
    assertThatThrownBy(() -> with(Delivery.SANDBOX, "localhost", LINK, Duration.parse(age)))
        .hasMessageContaining("max-age");
  }
}
