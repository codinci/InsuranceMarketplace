package com.example.insurance.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Every failure the framework raises before or around a controller gets a stable {@code code}, not
 * Spring's default body (PLAN section 14, M9a).
 */
@SpringBootTest
@AutoConfigureMockMvc
class ErrorContractIT extends AbstractAuthIT {

  @Test
  void malformedJsonIsA400WithAStableCode() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{not json"))
            .andReturn();

    assertThat(result.getResponse().getStatus()).isEqualTo(400);
    assertThat(codeOf(result)).isEqualTo("VALIDATION_FAILED");
  }

  // Without a token the security chain answers 401 before routing, so these two use a valid token.
  @Test
  void aWrongHttpMethodIsA405WithAStableCode() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                get("/api/v1/auth/register")
                    .header("Authorization", "Bearer " + platformAdminToken()))
            .andReturn();

    assertThat(result.getResponse().getStatus()).isEqualTo(405);
    assertThat(codeOf(result)).isEqualTo("METHOD_NOT_ALLOWED");
  }

  @Test
  void anUnknownPathIsA404WithAStableCode() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                get("/api/v1/auth/no-such-thing")
                    .header("Authorization", "Bearer " + platformAdminToken()))
            .andReturn();

    assertThat(result.getResponse().getStatus()).isEqualTo(404);
    assertThat(codeOf(result)).isEqualTo("NOT_FOUND");
  }

  @Test
  void aWrongContentTypeIsA415WithAStableCode() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/v1/auth/register").contentType(MediaType.TEXT_PLAIN).content("hello"))
            .andReturn();

    assertThat(result.getResponse().getStatus()).isEqualTo(415);
    assertThat(codeOf(result)).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
  }

  @Test
  void aDuplicateEmailIsA409WithTheSpecificCode() throws Exception {
    String email = uniqueEmail("duplicate");
    String body =
        json("email", email, "password", PASSWORD, "firstName", "Amina", "lastName", "Otieno");
    postJson("/api/v1/auth/register", body, null);

    MvcResult second = postJson("/api/v1/auth/register", body, null);

    assertThat(second.getResponse().getStatus()).isEqualTo(409);
    assertThat(codeOf(second)).isEqualTo("EMAIL_TAKEN");
  }

  private static String codeOf(MvcResult result) throws Exception {
    return JsonPath.read(result.getResponse().getContentAsString(), "$.code");
  }
}
