package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
@Profile("commerce-demo")
class CommerceErrors {
  @ExceptionHandler(CommerceError.class)
  ResponseEntity<?> respond(CommerceError error) {
    return ResponseEntity.status(error.status())
        .body(
            Map.of(
                "code", error.code(), "message", error.getMessage(), "traceId", UUID.randomUUID()));
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    tools.jackson.core.JacksonException.class,
    ServletRequestBindingException.class,
    MethodArgumentTypeMismatchException.class,
    IllegalArgumentException.class
  })
  ResponseEntity<?> invalid() {
    return respond(new CommerceError(400, "VALIDATION_FAILED", "Check the supplied fields."));
  }

  @ExceptionHandler(DataAccessException.class)
  ResponseEntity<?> unavailable() {
    return respond(
        new CommerceError(
            503, "SERVICE_UNAVAILABLE", "Check the current order before trying again."));
  }
}
