package io.roomscanner.customer.reviews.adapters.in.http;

import io.roomscanner.customer.reviews.application.CustomerReviewService;
import io.roomscanner.customer.reviews.application.ReviewContent;
import io.roomscanner.customer.reviews.application.ReviewEditPatch;
import io.roomscanner.customer.reviews.application.ReviewFailure;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The five pinned private review operations. The gateway vouches for the customer, not the body.
 */
@RestController
@RequestMapping("/reviews")
@ConditionalOnProperty(name = "reviews.private-http.enabled", havingValue = "true")
final class PrivateReviewController {
  static final String CUSTOMER = "X-Customer-Id";
  static final String GATEWAY = "X-Reviews-Gateway";
  static final int MAX_BYTES = 256 * 1024;
  private static final String JSON = "application/json";
  private static final String PATCH = "application/merge-patch+json";
  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build();
  private static final TypeReference<LinkedHashMap<String, Object>> FIELDS =
      new TypeReference<>() {};
  private static final ReviewContent EMPTY_CONTENT =
      new ReviewContent(new ReviewScores(1, null, null, null), List.of(), null);

  private final CustomerReviewService reviews;
  private final byte[] gatewayKey;
  private final OwnedReviewCursor cursors;
  private final boolean wordsOnly;

  PrivateReviewController(
      CustomerReviewService reviews,
      @Value("${reviews.private-http.gateway-secret:}") String gatewaySecret,
      @Value("${reviews.private-http.cursor-key:}") String cursorKey,
      @Value("${reviews.private-http.words-only-enabled:false}") boolean wordsOnly) {
    if (gatewaySecret.isBlank()
        || gatewaySecret.getBytes(StandardCharsets.UTF_8).length < 32
        || gatewaySecret.equals(cursorKey)) {
      throw new IllegalArgumentException(
          "A separate internal Reviews gateway credential is required");
    }
    this.reviews = reviews;
    this.gatewayKey = gatewaySecret.getBytes(StandardCharsets.UTF_8);
    this.cursors = new OwnedReviewCursor(cursorKey);
    this.wordsOnly = wordsOnly;
  }

  @GetMapping
  ResponseEntity<ReviewPage> list(HttpServletRequest request) {
    UUID owner = customer(request);
    final int limit;
    final io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor cursor;
    try {
      String rawLimit = query(request, "limit");
      if (rawLimit != null && !rawLimit.matches("[0-9]{1,2}")) throw invalid();
      limit = rawLimit == null ? 20 : Integer.parseInt(rawLimit);
      if (limit < 1 || limit > 50) throw invalid();
      cursor = cursors.decode(owner, query(request, "cursor"));
    } catch (IllegalArgumentException failure) {
      throw invalid();
    }
    var page = reviews.list(owner, cursor, limit);
    return response(HttpStatus.OK)
        .body(
            new ReviewPage(
                page.items().stream().map(PrivateReviewController::dto).toList(),
                cursors.encode(owner, page.nextCursor())));
  }

  @GetMapping("/{reviewId}")
  ResponseEntity<ReviewView> detail(HttpServletRequest request, @PathVariable String reviewId) {
    UUID owner = customer(request);
    return response(HttpStatus.OK).body(dto(reviews.get(owner, reviewId(reviewId))));
  }

  @PostMapping
  ResponseEntity<ReviewView> create(HttpServletRequest request) {
    UUID owner = customer(request);
    var fields = fields(request, JSON);
    UUID bookingId = uuid(fields.remove("bookingId"));
    if (bookingId == null || !fields.containsKey("overall")) throw invalid();
    final ReviewContent content;
    try {
      checkComment(fields.get("comment"));
      content = ReviewEditPatch.from(fields).apply(EMPTY_CONTENT);
    } catch (ReviewEditPatch.Malformed failure) {
      throw invalid();
    } catch (IllegalArgumentException failure) {
      throw validation();
    }
    try {
      return response(HttpStatus.CREATED).body(dto(reviews.create(owner, bookingId, content)));
    } catch (ReviewFailure failure) {
      // POST has no 404 variant. Never disclose the other customer's order or eligibility date.
      if (failure.kind() == ReviewFailure.Kind.NOT_FOUND) throw ineligible();
      throw failure;
    }
  }

  @PatchMapping("/{reviewId}")
  ResponseEntity<ReviewView> edit(HttpServletRequest request, @PathVariable String reviewId) {
    UUID owner = customer(request);
    UUID id = reviewId(reviewId);
    var fields = fields(request, PATCH);
    try {
      checkComment(fields.get("comment"));
      return response(HttpStatus.OK)
          .body(dto(reviews.edit(owner, id, ReviewEditPatch.from(fields))));
    } catch (ReviewEditPatch.Malformed failure) {
      throw invalid();
    } catch (IllegalArgumentException failure) {
      throw validation();
    }
  }

  @DeleteMapping("/{reviewId}")
  ResponseEntity<Void> archive(HttpServletRequest request, @PathVariable String reviewId) {
    UUID owner = customer(request);
    reviews.delete(owner, reviewId(reviewId));
    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
  }

  private void checkComment(Object comment) {
    // Existing longer text remains readable. Only accepting a newly supplied longer comment
    // needs the separate coordinated V3 and reader-compatibility rollout.
    if (!wordsOnly
        && comment instanceof String text
        && text.codePointCount(0, text.length()) > 10_000) {
      throw validation();
    }
  }

  private UUID customer(HttpServletRequest request) {
    String key = single(request, GATEWAY);
    UUID id = uuid(single(request, CUSTOMER));
    if (key == null
        || id == null
        || !MessageDigest.isEqual(gatewayKey, key.getBytes(StandardCharsets.UTF_8))) {
      throw new ReviewFailure(ReviewFailure.Kind.UNAUTHENTICATED);
    }
    String site = request.getHeader("Sec-Fetch-Site");
    if (site != null && !"same-origin".equals(site) && !"none".equals(site)) {
      throw new Refusal(HttpStatus.FORBIDDEN, "FORBIDDEN", "Open RoomScanner directly.");
    }
    return id;
  }

  private static String single(HttpServletRequest request, String name) {
    var all = request.getHeaders(name);
    if (!all.hasMoreElements()) return null;
    String value = all.nextElement();
    return all.hasMoreElements() ? null : value;
  }

  private static String query(HttpServletRequest request, String name) {
    String[] values = request.getParameterValues(name);
    if (values == null) return null;
    if (values.length != 1) throw invalid();
    return values[0];
  }

  private static UUID uuid(Object value) {
    if (!(value instanceof String text) || text.length() != 36) return null;
    try {
      UUID id = UUID.fromString(text);
      return id.toString().equalsIgnoreCase(text) ? id : null;
    } catch (IllegalArgumentException malformed) {
      return null;
    }
  }

  private static UUID reviewId(String value) {
    UUID id = uuid(value);
    if (id == null) throw new ReviewFailure(ReviewFailure.Kind.NOT_FOUND);
    return id;
  }

  private static Map<String, Object> fields(HttpServletRequest request, String type) {
    Enumeration<String> encodings = request.getHeaders(HttpHeaders.CONTENT_ENCODING);
    while (encodings.hasMoreElements()) {
      if (!"identity".equalsIgnoreCase(encodings.nextElement().trim())) {
        throw new Refusal(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "UNSUPPORTED_MEDIA_TYPE",
            "Send the request body without compression.");
      }
    }
    try {
      String supplied = single(request, HttpHeaders.CONTENT_TYPE);
      if (supplied == null) throw invalid();
      var media = MediaType.parseMediaType(supplied);
      if (!type.equals(media.getType() + "/" + media.getSubtype())
          || (media.getCharset() != null && !StandardCharsets.UTF_8.equals(media.getCharset()))) {
        throw invalid();
      }
      if (request.getContentLengthLong() > MAX_BYTES) throw tooLarge();
      byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) throw tooLarge();
      // Strict UTF-8 before parsing, not Jackson's encoding autodetection.
      String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
      var parsed = MAPPER.readValue(text, FIELDS);
      if (parsed == null) throw invalid();
      return parsed;
    } catch (IOException | tools.jackson.core.JacksonException | IllegalArgumentException failure) {
      throw invalid();
    }
  }

  private static ReviewView dto(Review review) {
    Map<String, Integer> scores = new LinkedHashMap<>();
    Map<String, List<String>> feedback = new LinkedHashMap<>();
    for (var category : RatingCategory.values()) {
      String property = category.name().toLowerCase(Locale.ROOT);
      Integer score = review.scores().score(category);
      if (score != null) scores.put(property, score);
      feedback.put(
          property,
          review.feedback().stream()
              .filter(option -> option.category() == category)
              .map(Enum::name)
              .toList());
    }
    return new ReviewView(
        review.reviewId(),
        review.orderId(),
        review.providerId(),
        review.scores().overall(),
        scores,
        feedback,
        review.comment(),
        review.createdAt().toString(),
        review.updatedAt().toString());
  }

  private static ResponseEntity.BodyBuilder response(HttpStatus status) {
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.APPLICATION_JSON);
  }

  @ExceptionHandler(ReviewFailure.class)
  ResponseEntity<ApiError> failure(ReviewFailure failure) {
    Refusal answer =
        switch (failure.kind()) {
          case UNAUTHENTICATED ->
              new Refusal(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in again.");
          case NOT_FOUND -> new Refusal(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found");
          case CONFLICT ->
              new Refusal(
                  HttpStatus.CONFLICT,
                  "REVIEW_ALREADY_EXISTS",
                  "A review already exists for this stay.");
          case UNAVAILABLE ->
              failure.isEligibilityUnavailable()
                  ? new Refusal(
                      HttpStatus.SERVICE_UNAVAILABLE,
                      "REVIEW_ELIGIBILITY_UNAVAILABLE",
                      "Booking eligibility is temporarily unavailable. Your review was not saved.")
                  : new Refusal(
                      HttpStatus.SERVICE_UNAVAILABLE,
                      "SERVICE_UNAVAILABLE",
                      "Reviews are temporarily unavailable. Check My reviews before retrying a write.");
          case INELIGIBLE ->
              failure
                  .eligibleFrom()
                  .map(
                      date ->
                          new Refusal(
                              HttpStatus.UNPROCESSABLE_CONTENT,
                              "REVIEW_NOT_YET_ALLOWED",
                              "You can review from " + date))
                  .orElseGet(PrivateReviewController::ineligible);
        };
    return refusal(answer);
  }

  @ExceptionHandler(Refusal.class)
  ResponseEntity<ApiError> refusal(Refusal failure) {
    var answer = response(failure.status);
    if (failure.status == HttpStatus.UNAUTHORIZED)
      answer.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    return answer.body(
        new ApiError(failure.code, failure.getMessage(), UUID.randomUUID().toString()));
  }

  private static Refusal invalid() {
    return new Refusal(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields are invalid");
  }

  private static Refusal validation() {
    return new Refusal(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "VALIDATION_FAILED",
        "Check review scores, feedback and comment.");
  }

  private static Refusal ineligible() {
    return new Refusal(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "REVIEW_NOT_ALLOWED",
        "This stay is not eligible for a review.");
  }

  private static Refusal tooLarge() {
    return new Refusal(
        HttpStatus.PAYLOAD_TOO_LARGE,
        "PAYLOAD_TOO_LARGE",
        "This review is too large to send. Shorten it and try again.");
  }

  private static final class Refusal extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private Refusal(HttpStatus status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }
  }

  record ReviewView(
      UUID reviewId,
      UUID bookingId,
      String providerId,
      int overall,
      Map<String, Integer> subratings,
      Map<String, List<String>> feedback,
      String comment,
      String createdAt,
      String updatedAt) {}

  record ReviewPage(List<ReviewView> items, String nextCursor) {}

  record ApiError(String code, String message, String traceId) {}
}
