package com.example.insurance.common.problem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The fallback for every servlet service (M9a). Each service's own {@code ApiExceptionHandler} runs
 * first, because it is ordered {@code HIGHEST_PRECEDENCE}. This advice then gives the framework's
 * own failures a stable {@code code} instead of Spring's default body without one.
 *
 * <p>Security failures get the same codes as {@link ServletSecurityProblems}. They do not reach
 * here today, but a future {@code @PreAuthorize} would otherwise become a 500.
 *
 * <p>Registered as a bean by {@code CommonWebAutoConfiguration}. Services do not scan this package.
 * Unexpected exceptions are logged with their stack trace. Service code must not put PII or request
 * content in exception messages, because those messages reach the log.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class CommonErrorHandler {

  public static final String INTERNAL_ERROR = "INTERNAL_ERROR";
  public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
  public static final String NOT_FOUND = "NOT_FOUND";
  public static final String METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED";
  public static final String NOT_ACCEPTABLE = "NOT_ACCEPTABLE";
  public static final String UNSUPPORTED_MEDIA_TYPE = "UNSUPPORTED_MEDIA_TYPE";
  public static final String MISSING_PART = "MISSING_PART";

  private static final Logger LOG = LoggerFactory.getLogger(CommonErrorHandler.class);

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
    LOG.error("Unhandled error", ex);
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR,
        INTERNAL_ERROR,
        "Something went wrong. Quote the correlation id if you report it.");
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  ResponseEntity<ProblemDetail> handleMethod(HttpRequestMethodNotSupportedException ex) {
    return problem(
        HttpStatus.METHOD_NOT_ALLOWED,
        METHOD_NOT_ALLOWED,
        "This method is not allowed for this resource.");
  }

  @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
  ResponseEntity<ProblemDetail> handleAccept(HttpMediaTypeNotAcceptableException ex) {
    return problem(
        HttpStatus.NOT_ACCEPTABLE,
        NOT_ACCEPTABLE,
        "The response type requested is not available. Ask for application/json.");
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<ProblemDetail> handleContentType(HttpMediaTypeNotSupportedException ex) {
    return problem(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        UNSUPPORTED_MEDIA_TYPE,
        "The request content type is not supported.");
  }

  @ExceptionHandler(MissingServletRequestPartException.class)
  ResponseEntity<ProblemDetail> handleMissingPart(MissingServletRequestPartException ex) {
    return problem(
        HttpStatus.BAD_REQUEST, MISSING_PART, "A required part of the request is missing.");
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MethodArgumentTypeMismatchException.class,
    MissingServletRequestParameterException.class,
    HandlerMethodValidationException.class
  })
  ResponseEntity<ProblemDetail> handleBadRequest(Exception ex) {
    return problem(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, "The request is not valid.");
  }

  @ExceptionHandler(NoResourceFoundException.class)
  ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException ex) {
    return problem(HttpStatus.NOT_FOUND, NOT_FOUND, "No such resource.");
  }

  private static ResponseEntity<ProblemDetail> problem(
      HttpStatus status, String code, String detail) {
    return Problems.response(status, code, detail, null);
  }
}
