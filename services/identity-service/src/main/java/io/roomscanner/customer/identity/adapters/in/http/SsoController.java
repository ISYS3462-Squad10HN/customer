package io.roomscanner.customer.identity.adapters.in.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.roomscanner.customer.identity.adapters.in.http.RegistrationController.ApiError;
import io.roomscanner.customer.identity.adapters.in.http.SessionController.CustomerIdentity;
import io.roomscanner.customer.identity.adapters.in.http.SessionController.SessionResult;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.application.SsoFailure;
import io.roomscanner.customer.identity.application.SsoPorts.SsoFlow;
import io.roomscanner.customer.identity.application.SsoService.Authenticated;
import io.roomscanner.customer.identity.application.SsoService.Registration;
import io.roomscanner.customer.identity.application.SsoService.RegistrationRequired;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * startSsoAuthorization, completeSsoAuthorization and completeSsoRegistration (#20). The provider
 * returns the browser to the web app's callback page, which calls the callback operation with the
 * same code and state. The gateway publishes these paths under /api.
 */
@RestController
@RequestMapping("/auth/sso")
@ConditionalOnProperty(name = "roomscanner.identity.sso.enabled", havingValue = "true")
public final class SsoController {
  static final String STATE_COOKIE = "rs_sso";
  // The path the browser sees, so the cookie goes only to these operations.
  private static final String STATE_COOKIE_PATH = "/api/auth/sso";
  private static final Duration STATE_LIFETIME = Duration.ofMinutes(10);
  private static final Set<String> FIELDS =
      Set.of("registrationToken", "phone", "countryOfResidence", "birthday", "passportNumber");
  private static final Set<String> PHONE_FIELDS = Set.of("dialCode", "number");
  // Names no method, because the account may have no password.
  private static final String EMAIL_TAKEN =
      "This email already has an account. Sign in using your existing method.";
  private static final SecureRandom TRACE_IDS = new SecureRandom();
  private final SsoFlow sso;

  public SsoController(SsoFlow sso) {
    this.sso = sso;
  }

  @GetMapping("/{provider}/authorization")
  public ResponseEntity<Void> start(
      @PathVariable String provider, @RequestParam(required = false) String returnTo) {
    var started = sso.start(provider, returnTo);
    return ResponseEntity.status(HttpStatus.FOUND)
        .cacheControl(CacheControl.noStore())
        .location(started.location())
        .header(HttpHeaders.SET_COOKIE, stateCookie(started.stateCookie(), STATE_LIFETIME))
        .build();
  }

  /**
   * Every answer clears the state cookie, and the service accepts each state once. A request that a
   * browser marks as cross-site is refused before the code is redeemed.
   */
  @GetMapping("/{provider}/callback")
  public ResponseEntity<SsoResult> complete(
      @PathVariable String provider,
      @RequestParam String code,
      @RequestParam String state,
      @CookieValue(name = STATE_COOKIE, required = false) String stateCookie,
      @RequestHeader(name = "Sec-Fetch-Site", required = false) String fetchSite) {
    if (fetchSite != null && !fetchSite.equals("same-origin")) {
      throw new SsoFailure(SsoFailure.Kind.INVALID_STATE);
    }
    var completion = sso.complete(provider, code, state, stateCookie);
    var response =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, stateCookie("", Duration.ZERO));
    return switch (completion) {
      case Authenticated authenticated -> {
        SignedIn session = authenticated.session();
        yield response
            .header(
                HttpHeaders.SET_COOKIE,
                SessionController.refreshCookie(
                    session.refreshToken().value(), session.refreshToken().lifetime()))
            .body(SsoResult.authenticated(session));
      }
      case RegistrationRequired required ->
          response.body(
              new SsoResult(
                  "REGISTRATION_REQUIRED",
                  required.missingFields(),
                  required.registrationToken(),
                  null,
                  null,
                  null,
                  null));
    };
  }

  @PostMapping(path = "/registrations", consumes = "application/json")
  public ResponseEntity<SessionResult> register(@RequestBody JsonNode body) {
    SignedIn session = sso.register(registration(body));
    var identity = session.identity();
    return ResponseEntity.status(HttpStatus.CREATED)
        .cacheControl(CacheControl.noStore())
        .header(
            HttpHeaders.SET_COOKIE,
            SessionController.refreshCookie(
                session.refreshToken().value(), session.refreshToken().lifetime()))
        .body(
            new SessionResult(
                session.accessToken().value(),
                "Bearer",
                session.accessToken().lifetime().toSeconds(),
                new CustomerIdentity(identity.customerId(), identity.role(), identity.email())));
  }

  /** SsoRegistration: additionalProperties is false, so an unknown field is a field error. */
  private static Registration registration(JsonNode body) {
    if (!body.isObject()) {
      throw new RegistrationPolicy.Invalid(List.of(new FieldIssue("", "Expected a JSON object")));
    }
    List<FieldIssue> issues = new ArrayList<>();
    for (String name : body.propertyNames()) {
      if (!FIELDS.contains(name)) {
        issues.add(new FieldIssue(name, "Unknown field"));
      }
    }
    String dialCode = null;
    String number = null;
    JsonNode phone = body.get("phone");
    if (phone != null && phone.isObject()) {
      for (String name : phone.propertyNames()) {
        if (!PHONE_FIELDS.contains(name)) {
          issues.add(new FieldIssue("phone." + name, "Unknown field"));
        }
      }
      dialCode = text(phone, "dialCode", "phone.dialCode", issues);
      number = text(phone, "number", "phone.number", issues);
    } else if (phone != null && !phone.isNull()) {
      issues.add(new FieldIssue("phone", "Expected dialCode and number"));
    }
    var registration =
        new Registration(
            text(body, "registrationToken", "registrationToken", issues),
            dialCode,
            number,
            text(body, "countryOfResidence", "countryOfResidence", issues),
            text(body, "birthday", "birthday", issues),
            text(body, "passportNumber", "passportNumber", issues));
    if (!issues.isEmpty()) {
      throw new RegistrationPolicy.Invalid(issues);
    }
    return registration;
  }

  private static String text(JsonNode object, String key, String field, List<FieldIssue> issues) {
    JsonNode value = object.get(key);
    if (value == null || value.isNull()) {
      return null;
    }
    if (!value.isTextual()) {
      issues.add(new FieldIssue(field, "Expected text"));
      return null;
    }
    return value.stringValue();
  }

  private static String stateCookie(String value, Duration lifetime) {
    // Lax, not Strict: the browser returns from the provider by a cross-site navigation, and the
    // callback page then calls this API from the same origin.
    return ResponseCookie.from(STATE_COOKIE, value)
        .secure(true)
        .httpOnly(true)
        .sameSite("Lax")
        .path(STATE_COOKIE_PATH)
        .maxAge(lifetime)
        .build()
        .toString();
  }

  @ExceptionHandler(SsoFailure.class)
  ResponseEntity<ApiError> failure(SsoFailure ex) {
    var response =
        switch (ex.kind()) {
          case UNSUPPORTED_PROVIDER ->
              error(
                  HttpStatus.BAD_REQUEST,
                  "VALIDATION_FAILED",
                  "Some fields are invalid",
                  List.of(new FieldIssue("provider", "This sign-in provider is not supported")));
          case UNSAFE_RETURN ->
              error(
                  HttpStatus.BAD_REQUEST,
                  "VALIDATION_FAILED",
                  "Some fields are invalid",
                  List.of(new FieldIssue("returnTo", "Use a path in this site")));
          case INVALID_STATE ->
              error(
                  HttpStatus.BAD_REQUEST,
                  "VALIDATION_FAILED",
                  "This sign-in attempt has expired. Please start again.",
                  List.of(
                      new FieldIssue("state", "Expired, already used or from another browser")));
          case INVALID_REGISTRATION ->
              error(
                  HttpStatus.BAD_REQUEST,
                  "VALIDATION_FAILED",
                  "This sign-up has expired. Please start again.",
                  List.of(new FieldIssue("registrationToken", "Expired or already used")));
          case DENIED ->
              error(
                  HttpStatus.UNAUTHORIZED,
                  "UNAUTHENTICATED",
                  "We could not verify your account with the provider.",
                  null);
          case EMAIL_TAKEN -> error(HttpStatus.CONFLICT, "EMAIL_TAKEN", EMAIL_TAKEN, null);
          case ALREADY_REGISTERED ->
              error(
                  HttpStatus.CONFLICT,
                  "ACCOUNT_EXISTS",
                  "This account is already registered. Please sign in.",
                  null);
          case UNAVAILABLE ->
              error(
                  HttpStatus.SERVICE_UNAVAILABLE,
                  "SERVICE_UNAVAILABLE",
                  "Sign-in with this provider is temporarily unavailable. Please try again.",
                  null);
        };
    return endingAttempt(response);
  }

  /** Any failure ends the attempt, so the browser drops its state. */
  private static ResponseEntity<ApiError> endingAttempt(ResponseEntity<ApiError> response) {
    return ResponseEntity.status(response.getStatusCode())
        .cacheControl(CacheControl.noStore())
        .header(HttpHeaders.SET_COOKIE, stateCookie("", Duration.ZERO))
        .body(response.getBody());
  }

  /** Only the callback has required parameters. */
  @ExceptionHandler(MissingServletRequestParameterException.class)
  ResponseEntity<ApiError> missingParameter() {
    return endingAttempt(unreadable());
  }

  @ExceptionHandler(RegistrationFailure.class)
  ResponseEntity<ApiError> failure(RegistrationFailure ex) {
    return switch (ex.kind()) {
      case EMAIL_TAKEN -> error(HttpStatus.CONFLICT, "EMAIL_TAKEN", EMAIL_TAKEN, null);
      case PHONE_TAKEN ->
          error(
              HttpStatus.CONFLICT, "PHONE_TAKEN", "This phone number is already registered", null);
      default ->
          error(
              HttpStatus.SERVICE_UNAVAILABLE,
              "SERVICE_UNAVAILABLE",
              "Registration is temporarily unavailable. Please try again.",
              null);
    };
  }

  @ExceptionHandler(RegistrationPolicy.Invalid.class)
  ResponseEntity<ApiError> invalid(RegistrationPolicy.Invalid ex) {
    return error(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields are invalid", ex.issues());
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ApiError> unreadable() {
    return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request is incomplete", null);
  }

  private static ResponseEntity<ApiError> error(
      HttpStatus status, String code, String message, List<FieldIssue> details) {
    byte[] trace = new byte[8];
    TRACE_IDS.nextBytes(trace);
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .body(new ApiError(code, message, HexFormat.of().formatHex(trace), details));
  }

  /** SsoResult: only the fields of its status are present. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record SsoResult(
      String status,
      List<String> missingFields,
      String registrationToken,
      String accessToken,
      String tokenType,
      Long expiresInSeconds,
      CustomerIdentity customer) {
    static SsoResult authenticated(SignedIn session) {
      var identity = session.identity();
      return new SsoResult(
          "AUTHENTICATED",
          null,
          null,
          session.accessToken().value(),
          "Bearer",
          session.accessToken().lifetime().toSeconds(),
          new CustomerIdentity(identity.customerId(), identity.role(), identity.email()));
    }
  }
}
