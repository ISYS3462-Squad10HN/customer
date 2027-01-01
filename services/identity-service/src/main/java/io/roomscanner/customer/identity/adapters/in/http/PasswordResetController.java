package io.roomscanner.customer.identity.adapters.in.http;

import io.roomscanner.customer.identity.adapters.in.http.RegistrationController.ApiError;
import io.roomscanner.customer.identity.adapters.in.http.RegistrationController.MessageResult;
import io.roomscanner.customer.identity.application.PasswordResetPorts.ConfirmFailure;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordReset;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** requestPasswordReset and confirmPasswordReset (#19, api-contract #42). */
@RestController
@RequestMapping("/auth/password-resets")
@ConditionalOnProperty(name = "roomscanner.identity.sign-in.enabled", havingValue = "true")
public final class PasswordResetController {
  private final PasswordReset resets;
  private final SandboxAccount sandbox;

  @Autowired
  public PasswordResetController(
      PasswordReset resets,
      @Value("${roomscanner.identity.sandbox-only:false}") boolean sandboxOnly,
      @Value("${roomscanner.identity.sandbox-emails:}") String emails) {
    this.resets = resets;
    this.sandbox = new SandboxAccount(sandboxOnly, emails);
  }

  PasswordResetController(PasswordReset resets) {
    this(resets, false, "");
  }

  /** The answer is the same whether or not the email has an account. */
  @PostMapping(consumes = "application/json")
  public ResponseEntity<MessageResult> request(@RequestBody JsonNode body) {
    requireOnly(body, Set.of("email"));
    String email = text(body, "email");
    if (sandbox.allowsPasswordReset()) resets.request(email);
    return ResponseEntity.accepted()
        .body(new MessageResult("ACCEPTED", "If the account exists, an email is on its way"));
  }

  @PostMapping(path = "/confirm", consumes = "application/json")
  public MessageResult confirm(@RequestBody JsonNode body) {
    requireOnly(body, Set.of("token", "password", "repeatPassword"));
    resets.confirm(text(body, "token"), text(body, "password"), text(body, "repeatPassword"));
    return new MessageResult("PASSWORD_CHANGED", "You can log in with the new password");
  }

  private static void requireOnly(JsonNode body, Set<String> fields) {
    if (!body.isObject()) {
      throw new RegistrationPolicy.Invalid(List.of(new FieldIssue("", "Expected a JSON object")));
    }
    for (String name : body.propertyNames()) {
      if (!fields.contains(name)) {
        throw new RegistrationPolicy.Invalid(List.of(new FieldIssue(name, "Unknown field")));
      }
    }
  }

  /** A missing or non-text value is null, which the service reports as an invalid field. */
  private static String text(JsonNode body, String field) {
    JsonNode value = body.get(field);
    return value != null && value.isTextual() ? value.stringValue() : null;
  }

  @ExceptionHandler(RegistrationPolicy.Invalid.class)
  ResponseEntity<ApiError> invalid(RegistrationPolicy.Invalid ex) {
    return RegistrationController.error(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields are invalid", ex.issues());
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ApiError> unreadable() {
    return RegistrationController.error(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request body is not valid JSON", null);
  }

  /** Only PASSWORD_NOT_CHANGED promises that the link still works. */
  @ExceptionHandler(ConfirmFailure.class)
  ResponseEntity<ApiError> notConfirmed(ConfirmFailure ex) {
    return ex.unchanged()
        ? RegistrationController.error(
            HttpStatus.SERVICE_UNAVAILABLE,
            "PASSWORD_NOT_CHANGED",
            "Your password was not changed. Please try again with the same link.",
            null)
        : RegistrationController.error(
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_UNAVAILABLE",
            "We could not confirm whether your password changed. Try the new password first.",
            null);
  }

  @ExceptionHandler(RegistrationFailure.class)
  ResponseEntity<ApiError> failure(RegistrationFailure ex) {
    return ex.kind() == Kind.TOKEN_GONE
        ? RegistrationController.error(
            HttpStatus.GONE, "TOKEN_EXPIRED", "This link has expired or was already used", null)
        : RegistrationController.error(
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_UNAVAILABLE",
            "Password reset is temporarily unavailable. Please try again.",
            null);
  }
}
