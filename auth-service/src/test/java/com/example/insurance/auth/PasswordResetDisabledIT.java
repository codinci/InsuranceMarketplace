package com.example.insurance.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** The default settings: the feature is off and says so, the same way for every email. */
@SpringBootTest
@AutoConfigureMockMvc
class PasswordResetDisabledIT extends AbstractAuthIT {

  @Test
  void bothEndpointsSayTheFeatureIsUnavailable() throws Exception {
    String known = uniqueEmail("off");
    registeredCustomerLogin(known);
    String request = "/api/v1/auth/password-reset/request";

    for (MvcResult result :
        List.of(
            postJson(request, json("email", known), null),
            postJson(request, json("email", uniqueEmail("nobody")), null),
            postJson(
                "/api/v1/auth/password-reset/confirm",
                json("token", "A".repeat(43), "newPassword", PASSWORD),
                null))) {
      assertThat(result.getResponse().getStatus()).isEqualTo(503);
      assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.code"))
          .isEqualTo("PASSWORD_RESET_UNAVAILABLE");
    }
  }
}
