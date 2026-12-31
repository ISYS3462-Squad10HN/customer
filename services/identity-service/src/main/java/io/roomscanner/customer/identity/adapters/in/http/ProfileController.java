package io.roomscanner.customer.identity.adapters.in.http;

import com.fasterxml.jackson.annotation.JsonCreator;
import io.roomscanner.customer.identity.adapters.in.http.RegistrationController.ApiError;
import io.roomscanner.customer.identity.application.AvatarPorts;
import io.roomscanner.customer.identity.application.AvatarPorts.Avatars;
import io.roomscanner.customer.identity.application.AvatarRefused;
import io.roomscanner.customer.identity.application.ProfileFailure;
import io.roomscanner.customer.identity.application.ProfilePorts.Profile;
import io.roomscanner.customer.identity.application.ProfilePorts.Profiles;
import io.roomscanner.customer.identity.application.SessionFailure;
import io.roomscanner.customer.identity.application.SessionPorts.CustomerAuthenticator;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * getMyProfile and updateMyProfile from the pinned browser contract (#102). The gateway serves them
 * under /api. The membership is not part of the answer: Commerce owns it, and the portal reads it
 * from getMyMembership. README.md, "Profile", lists what must be ready before this is turned on.
 */
@RestController
@RequestMapping("/customers/me")
@ConditionalOnProperty(name = "roomscanner.identity.profile.enabled", havingValue = "true")
public final class ProfileController {
  private static final Logger LOG = Logger.getLogger(ProfileController.class.getName());

  private final CustomerAuthenticator sessions;
  private final Profiles profiles;
  private final Avatars avatars;

  public ProfileController(CustomerAuthenticator sessions, Profiles profiles, Avatars avatars) {
    this.sessions = sessions;
    this.profiles = profiles;
    this.avatars = avatars;
  }

  @GetMapping
  public ResponseEntity<ProfileResult> read(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
    return result(profiles.read(customer(authorization)));
  }

  @PatchMapping(consumes = "application/merge-patch+json")
  public ResponseEntity<ProfileResult> edit(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestBody ProfilePatch patch) {
    UUID customerId = customer(authorization);
    return result(profiles.edit(customerId, edit(patch.fields())));
  }

  /** The file's own bytes say what it is, so the content type is not trusted or required. */
  @PutMapping("/avatar")
  public ResponseEntity<AvatarResult> upload(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      HttpServletRequest request)
      throws IOException {
    // Nothing of the upload is read before the session is known.
    var saved = avatars.save(customer(authorization), request.getInputStream());
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new AvatarResult(
                saved.url(), AvatarPorts.SIZE, AvatarPorts.SIZE, "image/webp", saved.bytes()));
  }

  private UUID customer(String authorization) {
    return sessions.authenticate(SessionController.bearerToken(authorization));
  }

  private ResponseEntity<ProfileResult> result(Profile profile) {
    var details = profile.details();
    var phone = details.phone();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new ProfileResult(
                profile.customerId(),
                profile.email(),
                new PhoneResult(phone.dialCode(), phone.number()),
                details.countryOfResidence(),
                details.birthday().toString(),
                details.passportNumber(),
                profile.authMethod(),
                avatars.link(profile.customerId()).orElse(null)));
  }

  /**
   * Reads a merge patch strictly. A field that is left out stays as it is. Only the passport number
   * can be cleared with null; for any other field null is an invalid value.
   */
  private static Edit edit(JsonNode body) {
    if (!body.isObject()) {
      throw invalid(new FieldIssue("", "Expected a JSON object"));
    }
    if (body.isEmpty()) {
      throw invalid(new FieldIssue("", "Send at least one field to change"));
    }
    List<FieldIssue> issues = new ArrayList<>();
    Phone phone = null;
    String country = null;
    String birthday = null;
    String passport = null;
    for (String name : body.propertyNames()) {
      JsonNode value = body.get(name);
      switch (name) {
        case "phone" -> phone = phone(value, issues);
        case "countryOfResidence" -> country = text(value, name, issues);
        case "birthday" -> birthday = text(value, name, issues);
        case "passportNumber" -> passport = value.isNull() ? null : text(value, name, issues);
        case "email", "password" -> issues.add(new FieldIssue(name, "Cannot be changed here"));
        default -> issues.add(new FieldIssue(name, "Unknown field"));
      }
    }
    if (!issues.isEmpty()) {
      throw new RegistrationPolicy.Invalid(issues);
    }
    return new Edit(phone, country, birthday, body.has("passportNumber"), passport);
  }

  private static Phone phone(JsonNode value, List<FieldIssue> issues) {
    if (!value.isObject()) {
      issues.add(new FieldIssue("phone", "Expected dialCode and number"));
      return null;
    }
    for (String name : value.propertyNames()) {
      if (!name.equals("dialCode") && !name.equals("number")) {
        issues.add(new FieldIssue("phone." + name, "Unknown field"));
      }
    }
    return new Phone(
        text(value.path("dialCode"), "phone.dialCode", issues),
        text(value.path("number"), "phone.number", issues));
  }

  private static String text(JsonNode value, String field, List<FieldIssue> issues) {
    if (value.isTextual()) {
      return value.stringValue();
    }
    issues.add(new FieldIssue(field, "Expected text"));
    return null;
  }

  private static RegistrationPolicy.Invalid invalid(FieldIssue issue) {
    return new RegistrationPolicy.Invalid(List.of(issue));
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

  @ExceptionHandler(SessionFailure.class)
  ResponseEntity<ApiError> session(SessionFailure ex) {
    return switch (ex.kind()) {
      case UNAUTHENTICATED ->
          RegistrationController.error(
              HttpStatus.UNAUTHORIZED,
              "UNAUTHENTICATED",
              "Your session has ended. Please sign in again.",
              null);
      case UNAVAILABLE -> unavailable(ex);
    };
  }

  @ExceptionHandler(ProfileFailure.class)
  ResponseEntity<ApiError> failure(ProfileFailure ex) {
    return switch (ex.kind()) {
      case PHONE_TAKEN ->
          RegistrationController.error(
              HttpStatus.CONFLICT, "PHONE_TAKEN", "This phone number is already registered", null);
      case UNAVAILABLE -> unavailable(ex);
    };
  }

  @ExceptionHandler(AvatarRefused.class)
  ResponseEntity<ApiError> refused(AvatarRefused ex) {
    return switch (ex.kind()) {
      case TOO_LARGE ->
          RegistrationController.error(
              HttpStatus.CONTENT_TOO_LARGE,
              "PAYLOAD_TOO_LARGE",
              "Images must be 5 MB or smaller",
              null);
      case UNREADABLE ->
          RegistrationController.error(
              HttpStatus.BAD_REQUEST,
              "VALIDATION_FAILED",
              "Some fields are invalid",
              List.of(new FieldIssue("avatar", "Choose another JPEG or PNG image")));
    };
  }

  private static ResponseEntity<ApiError> unavailable(RuntimeException ex) {
    ResponseEntity<ApiError> answer =
        RegistrationController.error(
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_UNAVAILABLE",
            "Your profile is temporarily unavailable. Please try again.",
            null);
    // Names the store that did not answer. A database message could contain a phone number, so only
    // the types are logged.
    String causes =
        Stream.iterate((Throwable) ex, Objects::nonNull, Throwable::getCause)
            .map(cause -> cause.getClass().getSimpleName())
            .collect(Collectors.joining(", caused by "));
    LOG.log(
        Level.WARNING,
        "Profile unavailable (trace {0}): {1}",
        new Object[] {answer.getBody().traceId(), causes});
    return answer;
  }

  /**
   * The body as it was sent. At DEBUG and TRACE, Spring logs the argument and the answer of a
   * request with {@code toString}, so none of these records shows its values there.
   */
  public record ProfilePatch(JsonNode fields) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public ProfilePatch {}

    @Override
    public String toString() {
      return "ProfilePatch[hidden]";
    }
  }

  public record PhoneResult(String dialCode, String number) {
    @Override
    public String toString() {
      return "PhoneResult[hidden]";
    }
  }

  public record ProfileResult(
      UUID customerId,
      String email,
      PhoneResult phone,
      String countryOfResidence,
      String birthday,
      String passportNumber,
      String authMethod,
      String avatarUrl) {
    @Override
    public String toString() {
      return "ProfileResult[hidden]";
    }
  }

  public record AvatarResult(
      String avatarUrl, int width, int height, String contentType, int sizeBytes) {
    @Override
    public String toString() {
      return "AvatarResult[hidden]";
    }
  }
}
