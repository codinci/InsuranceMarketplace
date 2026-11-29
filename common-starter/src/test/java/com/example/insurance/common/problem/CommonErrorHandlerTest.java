package com.example.insurance.common.problem;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The fallback codes for the framework's own failures (PLAN section 12, M9a). */
class CommonErrorHandlerTest {

  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    mvc =
        MockMvcBuilders.standaloneSetup(new ProbeController())
            .setControllerAdvice(new CommonErrorHandler(), new SecurityErrorHandler())
            .build();
  }

  @Test
  void anUnexpectedErrorIsA500WithACodeAndNoInternalDetail() throws Exception {
    mvc.perform(get("/probe/boom"))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(content().string(not(containsString("secret-internal-detail"))));
  }

  @Test
  void aWrongHttpMethodIsA405() throws Exception {
    mvc.perform(post("/probe/get-only"))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
  }

  @Test
  void malformedJsonIsA400ValidationFailed() throws Exception {
    mvc.perform(post("/probe/json").contentType(MediaType.APPLICATION_JSON).content("{not json"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void aWrongContentTypeIsA415() throws Exception {
    mvc.perform(post("/probe/json").contentType(MediaType.TEXT_PLAIN).content("hello"))
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
  }

  @Test
  void aMissingPartIsA400MissingPart() throws Exception {
    mvc.perform(multipart("/probe/upload"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MISSING_PART"));
  }

  @Test
  void aDeniedActionIsA403WithTheSharedForbiddenCode() throws Exception {
    mvc.perform(get("/probe/denied"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
  }

  @Test
  void anAuthenticationFailureIsA401WithTheSharedUnauthenticatedCode() throws Exception {
    mvc.perform(get("/probe/unauthenticated"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @RestController
  static class ProbeController {

    @GetMapping("/probe/boom")
    void boom() {
      throw new IllegalStateException("secret-internal-detail");
    }

    @GetMapping("/probe/get-only")
    String getOnly() {
      return "ok";
    }

    @PostMapping(value = "/probe/json", consumes = MediaType.APPLICATION_JSON_VALUE)
    String json(@RequestBody Map<String, String> body) {
      return "ok";
    }

    @PostMapping(value = "/probe/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    String upload(@RequestPart("file") MultipartFile file) {
      return "ok";
    }

    @GetMapping("/probe/denied")
    void denied() {
      throw new AccessDeniedException("denied");
    }

    @GetMapping("/probe/unauthenticated")
    void unauthenticated() {
      throw new BadCredentialsException("bad");
    }
  }
}
