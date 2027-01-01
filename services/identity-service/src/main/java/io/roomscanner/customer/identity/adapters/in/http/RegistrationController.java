package io.roomscanner.customer.identity.adapters.in.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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

/**
 * registerLocalCustomer and activateCustomer from the pinned browser contract (2.0.0-draft.1), and
 * the proposed resendCustomerActivation (API #32). The gateway serves them under /api; rate
 * limiting (429) is the gateway's job.
 */
@RestController
@RequestMapping("/auth")
@ConditionalOnProperty(name = "roomscanner.identity.registration.enabled", havingValue = "true")
public final class RegistrationController {
  private static final Set<String> REGISTRATION_FIELDS =
      Set.of(
          "email",
          "phone",
          "countryOfResidence",
          "birthday",
          "passportNumber",
          "password",
          "repeatPassword");
  private static final Set<String> PHONE_FIELDS = Set.of("dialCode", "number");
  private static final SecureRandom TRACE_IDS = new SecureRandom();
  private final LocalRegistrationService registration;
  private final SandboxAccount sandbox;

  @Autowired
  public RegistrationController(
      LocalRegistrationService registration,
      @Value("${roomscanner.identity.sandbox-only:false}") boolean sandboxOnly,
      @Value("${roomscanner.identity.sandbox-emails:}") String emails) {
    this.registration = registration;
    this.sandbox = new SandboxAccount(sandboxOnly, emails);
  }

  RegistrationController(LocalRegistrationService registration) {
    this(registration, false, "");
  }

  @PostMapping(path = "/registrations", consumes = "application/json")
  public ResponseEntity<RegistrationResult> register(@RequestBody JsonNode body) {
    var form = form(body);
    if (!sandbox.allows(form.email())) {
      throw new RegistrationPolicy.Invalid(
          List.of(new FieldIssue("email", "Registration is unavailable.")));
    }
    var registered = registration.register(form);
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            new RegistrationResult(
                registered.customerId(), "PENDING_ACTIVATION", registered.activationEmailSent()));
  }

  @PostMapping(path = "/activations", consumes = "application/json")
  public MessageResult activate(@RequestBody JsonNode body) {
    JsonNode token = body.isObject() ? body.get("token") : null;
    if (token == null || !token.isTextual()) {
      throw new RegistrationPolicy.Invalid(List.of(new FieldIssue("token", "Required")));
    }
    registration.activate(token.stringValue());
    return new MessageResult("ACTIVATED", "Account activated");
  }

  /** The answer is the same whether or not the email has a pending account. */
  @PostMapping(path = "/activations/resend", consumes = "application/json")
  public ResponseEntity<MessageResult> resend(@RequestBody JsonNode body) {
    if (!body.isObject()) {
      throw new RegistrationPolicy.Invalid(List.of(new FieldIssue("", "Expected a JSON object")));
    }
    for (String name : body.propertyNames()) {
      if (!name.equals("email")) {
        throw new RegistrationPolicy.Invalid(List.of(new FieldIssue(name, "Unknown field")));
      }
    }
    JsonNode email = body.get("email");
    String address = email != null && email.isTextual() ? email.stringValue() : null;
    if (sandbox.allows(address)) {
      registration.resendActivation(address);
    }
    return ResponseEntity.accepted()
        .body(
            new MessageResult(
                "ACCEPTED", "If the account needs activation, we will send an email."));
  }

  /**
   * Reads the body strictly: unknown properties and wrong JSON types are field errors, reported
   * together with the policy's own errors so the customer sees every problem at once.
   */
  private static RegistrationForm form(JsonNode body) {
    if (!body.isObject()) {
      throw new RegistrationPolicy.Invalid(List.of(new FieldIssue("", "Expected a JSON object")));
    }
    Map<String, FieldIssue> issues = new LinkedHashMap<>();
    for (String name : body.propertyNames()) {
      if (!REGISTRATION_FIELDS.contains(name)) {
        issues.putIfAbsent(name, new FieldIssue(name, "Unknown field"));
      }
    }
    String dialCode = null;
    String number = null;
    JsonNode phone = body.get("phone");
    if (phone != null && phone.isObject()) {
      for (String name : phone.propertyNames()) {
        if (!PHONE_FIELDS.contains(name)) {
          issues.putIfAbsent("phone." + name, new FieldIssue("phone." + name, "Unknown field"));
        }
      }
      dialCode = text(phone, "dialCode", "phone.dialCode", issues);
      number = text(phone, "number", "phone.number", issues);
    } else if (phone != null) {
      issues.put("phone", new FieldIssue("phone", "Expected dialCode and number"));
    }
    var form =
        new RegistrationForm(
            text(body, "email", "email", issues),
            dialCode,
            number,
            text(body, "countryOfResidence", "countryOfResidence", issues),
            text(body, "birthday", "birthday", issues),
            nullableText(body, "passportNumber", issues),
            text(body, "password", "password", issues),
            text(body, "repeatPassword", "repeatPassword", issues));
    if (issues.isEmpty()) {
      return form;
    }
    // Add the policy's errors for the fields that were readable.
    try {
      RegistrationPolicy.check(form, LocalDate.MAX);
    } catch (RegistrationPolicy.Invalid invalid) {
      for (FieldIssue issue : invalid.issues()) {
        issues.putIfAbsent(issue.field(), issue);
      }
    }
    throw new RegistrationPolicy.Invalid(new ArrayList<>(issues.values()));
  }

  private static String text(
      JsonNode object, String key, String field, Map<String, FieldIssue> issues) {
    JsonNode value = object.get(key);
    if (value == null || value.isNull()) {
      return null;
    }
    if (!value.isTextual()) {
      issues.put(field, new FieldIssue(field, "Expected text"));
      return null;
    }
    return value.stringValue();
  }

  private static String nullableText(JsonNode object, String key, Map<String, FieldIssue> issues) {
    return text(object, key, key, issues);
  }

  @ExceptionHandler(RegistrationPolicy.Invalid.class)
  ResponseEntity<ApiError> invalid(RegistrationPolicy.Invalid ex) {
    return error(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields are invalid", ex.issues());
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ApiError> unreadable() {
    return error(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request body is not valid JSON", null);
  }

  @ExceptionHandler(RegistrationFailure.class)
  ResponseEntity<ApiError> failure(RegistrationFailure ex) {
    return switch (ex.kind()) {
      case EMAIL_TAKEN ->
          error(HttpStatus.CONFLICT, "EMAIL_TAKEN", "This email is already registered", null);
      case PHONE_TAKEN ->
          error(
              HttpStatus.CONFLICT, "PHONE_TAKEN", "This phone number is already registered", null);
      case MALFORMED_TOKEN ->
          error(
              HttpStatus.BAD_REQUEST,
              "VALIDATION_FAILED",
              "Some fields are invalid",
              List.of(new FieldIssue("token", "This activation link is not valid")));
      case TOKEN_GONE ->
          error(
              HttpStatus.GONE, "TOKEN_EXPIRED", "This link has expired or was already used", null);
      case UNAVAILABLE ->
          error(
              HttpStatus.SERVICE_UNAVAILABLE,
              "SERVICE_UNAVAILABLE",
              "Registration is temporarily unavailable. Please try again.",
              null);
    };
  }

  static ResponseEntity<ApiError> error(
      HttpStatus status, String code, String message, List<FieldIssue> details) {
    byte[] trace = new byte[8];
    TRACE_IDS.nextBytes(trace);
    return ResponseEntity.status(status)
        .body(new ApiError(code, message, HexFormat.of().formatHex(trace), details));
  }

  public record RegistrationResult(UUID customerId, String status, boolean activationEmailSent) {}

  public record MessageResult(String status, String message) {}

  // The contract makes details optional: omit it rather than sending null.
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record ApiError(String code, String message, String traceId, List<FieldIssue> details) {}
}
