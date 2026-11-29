package com.example.insurance.auth.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class ApiExceptionHandlerTest {

  private final ApiExceptionHandler handler = new ApiExceptionHandler();

  @Test
  void aDataIntegrityRaceIsAConflictWithTheGenericCode() {
    ResponseEntity<ProblemDetail> response =
        handler.handleConflict(new DataIntegrityViolationException("unique key"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getBody().getProperties()).containsEntry("code", "CONFLICT");
  }

  @Test
  void anOptimisticLockFailureIsAConflictWithTheGenericCode() {
    ResponseEntity<ProblemDetail> response =
        handler.handleConflict(new ObjectOptimisticLockingFailureException("User", "1"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getBody().getProperties()).containsEntry("code", "CONFLICT");
  }
}
