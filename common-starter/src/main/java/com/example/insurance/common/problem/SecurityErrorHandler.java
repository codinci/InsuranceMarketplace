package com.example.insurance.common.problem;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Security failures raised inside a controller get the same codes as {@link
 * ServletSecurityProblems}. Failures in the filter chain never reach a controller advice; these
 * handlers are for an exception thrown from a service, for example by a future
 * {@code @PreAuthorize}, which would otherwise become a 500.
 *
 * <p>Registered only when Spring Security is on the classpath (see {@code
 * CommonWebAutoConfiguration}), so services without security, such as notification-service, never
 * load this class.
 */
@RestControllerAdvice
// Ahead of the catch-all in CommonErrorHandler, which would otherwise answer these with a 500.
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class SecurityErrorHandler {

  @ExceptionHandler(AccessDeniedException.class)
  ResponseEntity<ProblemDetail> handleDenied(AccessDeniedException ex) {
    return Problems.response(
        HttpStatus.FORBIDDEN,
        ServletSecurityProblems.FORBIDDEN,
        "You do not have permission for this action.",
        null);
  }

  @ExceptionHandler(AuthenticationException.class)
  ResponseEntity<ProblemDetail> handleUnauthenticated(AuthenticationException ex) {
    return Problems.response(
        HttpStatus.UNAUTHORIZED,
        ServletSecurityProblems.UNAUTHENTICATED,
        "Authentication is required.",
        null);
  }
}
