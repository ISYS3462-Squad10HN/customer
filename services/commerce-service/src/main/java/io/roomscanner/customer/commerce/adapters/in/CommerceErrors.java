package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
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
  private final boolean includePaymentDeclineReason;

  CommerceErrors(
      @Value("${roomscanner.commerce.payment-decline-reason.enabled:false}")
          boolean includePaymentDeclineReason) {
    this.includePaymentDeclineReason = includePaymentDeclineReason;
  }

  @ExceptionHandler(CommerceError.class)
  ResponseEntity<?> respond(CommerceError error) {
    var body = new LinkedHashMap<String, Object>();
    body.put("code", error.code());
    if (includePaymentDeclineReason && error.reason() != null) body.put("reason", error.reason());
    body.put("message", error.getMessage());
    body.put("traceId", UUID.randomUUID());
    return ResponseEntity.status(error.status()).body(body);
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
