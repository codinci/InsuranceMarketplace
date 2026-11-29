package com.example.insurance.paymentservice.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Every error code this service can return is listed in {@code docs/error-codes.md}, so clients and
 * reviewers find the same meanings in one place (PLAN section 14, M9a).
 */
class ErrorCodesDocumentedTest {

  private static final Path ERROR_CODES = Path.of("../docs/error-codes.md");

  @Test
  void everyErrorCodeOfThisServiceIsDocumented() throws IOException {
    String doc = Files.readString(ERROR_CODES);

    for (ErrorCode code : ErrorCode.values()) {
      assertThat(doc).as("docs/error-codes.md is missing %s", code).contains("`" + code + "`");
    }
  }
}
