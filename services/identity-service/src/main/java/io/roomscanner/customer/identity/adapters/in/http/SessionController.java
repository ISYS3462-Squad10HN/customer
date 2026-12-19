package io.roomscanner.customer.identity.adapters.in.http;

import io.roomscanner.customer.identity.adapters.in.http.RegistrationController.ApiError;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.SignInFailure;
import io.roomscanner.customer.identity.application.SignInPorts.LocalSignIn;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * createLocalSession from the pinned browser contract (#77). The gateway serves it under /api and
 * applies the /auth rate limit (429). Refresh cookies and logout belong to the session story (#19).
 */
@RestController
@RequestMapping("/auth")
@ConditionalOnProperty(name = "roomscanner.identity.sign-in.enabled", havingValue = "true")
public final class SessionController {
  private static final Set<String> FIELDS = Set.of("email", "phone", "password");
  private static final Set<String> PHONE_FIELDS = Set.of("dialCode", "number");
  // Argon2 cost grows with input; no real password is anywhere near this long.
  private static final int PASSWORD_MAX = 1024;
  private static final SecureRandom TRACE_IDS = new SecureRandom();
  private final LocalSignIn signIn;

  public SessionController(LocalSignIn signIn) {
    this.signIn = signIn;
  }

  @PostMapping(path = "/sessions", consumes = "application/json")
  public ResponseEntity<SessionResult> create(@RequestBody JsonNode body) {
    var signedIn = signIn.signIn(request(body));
    var identity = signedIn.identity();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new SessionResult(
                signedIn.accessToken().value(),
                "Bearer",
                signedIn.accessToken().lifetime().toSeconds(),
                new CustomerIdentity(identity.customerId(), identity.role(), identity.email())));
  }

  /** LocalLogin: exactly one of email or phone, plus the password. */
  private static SignInRequest request(JsonNode body) {
    if (!body.isObject()) {
      throw invalid(new FieldIssue("", "Expected a JSON object"));
    }
    List<FieldIssue> issues = new ArrayList<>();
    for (String name : body.propertyNames()) {
      if (!FIELDS.contains(name)) {
        issues.add(new FieldIssue(name, "Unknown field"));
      }
    }
    JsonNode email = body.get("email");
    JsonNode phone = body.get("phone");
    JsonNode password = body.get("password");
    boolean hasEmail = email != null && !email.isNull();
    boolean hasPhone = phone != null && !phone.isNull();
    if (hasEmail == hasPhone) {
      issues.add(new FieldIssue("email", "Enter either an email or a phone number"));
    }
    if (password == null || !password.isTextual() || password.stringValue().isEmpty()) {
      issues.add(new FieldIssue("password", "Required"));
    } else if (password.stringValue().length() > PASSWORD_MAX) {
      issues.add(new FieldIssue("password", "Too long"));
    }
    String emailValue = null;
    String dialCode = null;
    String number = null;
    if (hasEmail && !hasPhone) {
      if (!email.isTextual() || !RegistrationPolicy.isEmail(email.stringValue())) {
        issues.add(new FieldIssue("email", "Enter a valid email"));
      } else {
        emailValue = email.stringValue();
      }
    } else if (hasPhone && !hasEmail) {
      if (phone.isObject()) {
        for (String name : phone.propertyNames()) {
          if (!PHONE_FIELDS.contains(name)) {
            issues.add(new FieldIssue("phone." + name, "Unknown field"));
          }
        }
      }
      JsonNode dial = phone.isObject() ? phone.get("dialCode") : null;
      JsonNode digits = phone.isObject() ? phone.get("number") : null;
      if (dial == null
          || digits == null
          || !dial.isTextual()
          || !digits.isTextual()
          || !RegistrationPolicy.isPhone(dial.stringValue(), digits.stringValue())) {
        issues.add(new FieldIssue("phone", "Enter a dialing code and phone number"));
      } else {
        dialCode = dial.stringValue();
        number = digits.stringValue();
      }
    }
    if (!issues.isEmpty()) {
      throw new RegistrationPolicy.Invalid(issues);
    }
    return emailValue != null
        ? SignInRequest.byEmail(emailValue, password.stringValue())
        : SignInRequest.byPhone(dialCode, number, password.stringValue());
  }

  private static RegistrationPolicy.Invalid invalid(FieldIssue issue) {
    return new RegistrationPolicy.Invalid(List.of(issue));
  }

  @ExceptionHandler(RegistrationPolicy.Invalid.class)
  ResponseEntity<ApiError> invalid(RegistrationPolicy.Invalid ex) {
    return error(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields are invalid", ex.issues(), null);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ApiError> unreadable() {
    return error(
        HttpStatus.BAD_REQUEST,
        "VALIDATION_FAILED",
        "The request body is not valid JSON",
        null,
        null);
  }

  @ExceptionHandler(SignInFailure.class)
  ResponseEntity<ApiError> failure(SignInFailure ex) {
    return switch (ex.kind()) {
      case REJECTED ->
          error(
              HttpStatus.UNAUTHORIZED,
              "UNAUTHENTICATED",
              "Email, phone or password is incorrect",
              null,
              null);
      case NOT_ACTIVATED ->
          error(
              HttpStatus.FORBIDDEN,
              "ACCOUNT_NOT_ACTIVATED",
              "Activate your account from the email first",
              null,
              null);
      case LOCKED ->
          error(
              HttpStatus.LOCKED,
              "ACCOUNT_LOCKED",
              "Too many failed attempts. Try again in 15 minutes or reset your password.",
              null,
              ex.retryAfter().orElse(Duration.ofMinutes(15)));
      case UNAVAILABLE ->
          error(
              HttpStatus.SERVICE_UNAVAILABLE,
              "SERVICE_UNAVAILABLE",
              "Sign-in is temporarily unavailable. Please try again.",
              null,
              null);
    };
  }

  private static ResponseEntity<ApiError> error(
      HttpStatus status,
      String code,
      String message,
      List<FieldIssue> details,
      Duration retryAfter) {
    byte[] trace = new byte[8];
    TRACE_IDS.nextBytes(trace);
    var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    if (retryAfter != null) {
      // Whole seconds, rounded up so a client never retries while still locked.
      long seconds = Math.max(1, (retryAfter.toMillis() + 999) / 1000);
      response.header(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
    }
    return response.body(new ApiError(code, message, HexFormat.of().formatHex(trace), details));
  }

  public record SessionResult(
      String accessToken, String tokenType, long expiresInSeconds, CustomerIdentity customer) {}

  public record CustomerIdentity(UUID customerId, String role, String email) {}
}
