package io.roomscanner.customer.reviews.adapters.out.kafka;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Offline wire boundary for the proposed PMS Part 5 requester operations (19 and 20). No listener,
 * producer or HTTP route registers this adapter. Callers must resolve provider scope
 * authoritatively and own a bounded exchange and deadline before dispatching these records.
 */
public final class PmsRatingRequester {
  public static final String SUMMARIES_REQUEST = "pms.rating.partner-summaries.request";
  public static final String SUMMARIES_REPLY = "pms.rating.partner-summaries.response";
  public static final String REVIEWS_REQUEST = "pms.rating.partner-reviews.request";
  public static final String REVIEWS_REPLY = "pms.rating.partner-reviews.response";

  private static final int MAX_REPLY_BYTES = 1_048_576;
  private static final int MAX_REQUEST_BYTES = 64 * 1024;
  // Leave room for the next request envelope, key and IDs after JSON-encoding the opaque token.
  private static final int MAX_ENCODED_CURSOR_BYTES = MAX_REQUEST_BYTES - 1024;
  private static final Duration MAX_SUMMARY_AGE = Duration.ofHours(24);
  private static final Pattern UUID_TEXT =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
  private static final Pattern NON_SPACE = Pattern.compile("\\S+", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Set<String> ENVELOPE =
      Set.of(
          "messageId",
          "correlationId",
          "type",
          "version",
          "source",
          "squadCode",
          "sentAt",
          "status",
          "payload");
  private static final Set<String> ERROR_ENVELOPE =
      Set.of(
          "messageId",
          "correlationId",
          "type",
          "version",
          "source",
          "squadCode",
          "sentAt",
          "status",
          "payload",
          "error");

  private final Squad local;
  private final Clock clock;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build();

  public PmsRatingRequester(Squad local, Clock clock) {
    this.local = Objects.requireNonNull(local);
    this.clock = Objects.requireNonNull(clock);
  }

  boolean owns(String ownerSquad) {
    return local.wire.equals(ownerSquad);
  }

  public enum Squad {
    SQUAD_9("SQUAD-9"),
    SQUAD_10("SQUAD-10");

    private final String wire;

    Squad(String wire) {
      this.wire = wire;
    }

    String wire() {
      return wire;
    }
  }

  public enum Category {
    SERVICE,
    FRIENDLINESS,
    ROOM
  }

  public enum ErrorCode {
    INVALID_REQUEST(false),
    INVALID_CURSOR(false),
    PROVIDER_NOT_FOUND(false),
    RATING_SOURCE_UNAVAILABLE(true),
    RATING_UNAVAILABLE(true);

    private final boolean retryable;

    ErrorCode(boolean retryable) {
      this.retryable = retryable;
    }

    public boolean retryable() {
      return retryable;
    }
  }

  public sealed interface Reply<T> {
    record Success<T>(T value) implements Reply<T> {}

    // Remote human-readable error text must never be exposed or logged.
    record Error<T>(ErrorCode code) implements Reply<T> {}
  }

  public record Source(UUID providerId, Squad squad) {}

  public record Summary(Source source, BigDecimal overallAverage, long reviewCount, Instant asOf) {}

  public record PartnerSummaries(List<Summary> summaries, Set<Source> missingSources) {
    public PartnerSummaries {
      summaries = List.copyOf(summaries);
      missingSources = Set.copyOf(missingSources);
    }
  }

  public record Preset(Category subcategory, String label) {}

  // This is an internal wire projection, not the public browser contract.
  public record Review(
      UUID reviewId,
      int overall,
      Map<Category, Integer> subcategoryScores,
      String comment,
      String reviewerName,
      Instant createdAt,
      Instant updatedAt,
      List<Preset> presetFeedback) {
    public Review {
      subcategoryScores = Map.copyOf(subcategoryScores);
      presetFeedback = List.copyOf(presetFeedback);
    }

    @Override
    public String toString() {
      return "PmsPublicReview[redacted]";
    }
  }

  public record Page(List<Review> items, Continuation next) {
    public Page {
      items = List.copyOf(items);
    }
  }

  /** Server-side only. The opaque source token never appears in diagnostics or browser JSON. */
  public static final class Continuation {
    private final Squad requester;
    private final Source scope;
    private final String token;
    private final Instant lastCreatedAt;
    private final UUID lastReviewId;

    private Continuation(Squad requester, Source scope, String token, Review last) {
      this.requester = requester;
      this.scope = scope;
      this.token = token;
      this.lastCreatedAt = last.createdAt();
      this.lastReviewId = last.reviewId();
    }

    public int retainedBytes() {
      return 2 * token.length() + 128;
    }

    @Override
    public String toString() {
      return "PmsReviewContinuation[redacted]";
    }
  }

  /** Owned provider IDs come from the verified catalogue, not from browser-supplied ownership. */
  public SummaryRequest ownProviderSummaries(List<UUID> providerIds) {
    List<UUID> ordered = List.copyOf(providerIds);
    if (ordered.isEmpty()
        || ordered.size() > 100
        || new HashSet<>(ordered).size() != ordered.size())
      throw new IllegalArgumentException("Expected one to 100 distinct providers");
    return new SummaryRequest(ordered);
  }

  public ReviewRequest partnerReviews(
      UUID providerId, Squad partner, int limit, Continuation next) {
    var scope = new Source(Objects.requireNonNull(providerId), Objects.requireNonNull(partner));
    if (partner == local || limit < 1 || limit > 10)
      throw new IllegalArgumentException("Invalid review source or page size");
    if (next != null && (next.requester != local || !next.scope.equals(scope)))
      throw new IllegalArgumentException("Review cursor has a different scope");
    return new ReviewRequest(scope, limit, next);
  }

  public final class SummaryRequest extends Request<PartnerSummaries> {
    private final List<UUID> ordered;
    private final Set<UUID> providers;

    private SummaryRequest(List<UUID> ordered) {
      super(
          SUMMARIES_REQUEST,
          SUMMARIES_REPLY,
          "PartnerRatingRequest",
          "PartnerRatingSummaries",
          null);
      this.ordered = ordered;
      this.providers = Set.copyOf(ordered);
    }

    @Override
    void payload(tools.jackson.databind.node.ObjectNode payload) {
      var ids = payload.putArray("providerIds");
      ordered.forEach(id -> ids.add(id.toString()));
    }

    @Override
    PartnerSummaries decode(JsonNode payload) {
      fields(payload, Set.of("summaries", "missingSources"));
      var summaries = array(payload, "summaries", ordered.size());
      var missing = array(payload, "missingSources", ordered.size());
      var received = new HashSet<Source>();
      var absent = new HashSet<Source>();
      var present = new ArrayList<Summary>();
      Instant receivedAt = clock.instant();
      for (JsonNode row : summaries) {
        fields(
            row, Set.of("providerId", "partnerSquadCode", "overallAverage", "reviewCount", "asOf"));
        var source = source(row);
        require(received.add(source));
        var countNode = row.path("reviewCount");
        require(countNode.isIntegralNumber() && countNode.canConvertToLong());
        long count = countNode.longValue();
        require(count >= 0);
        var value = row.path("overallAverage");
        BigDecimal average = null;
        if (count == 0) require(value.isNull());
        else {
          require(value.isNumber());
          average = value.decimalValue();
          require(
              average.stripTrailingZeros().scale() <= 1
                  && average.compareTo(BigDecimal.ONE) >= 0
                  && average.compareTo(BigDecimal.valueOf(5)) <= 0);
        }
        Instant asOf = time(row, "asOf");
        require(!asOf.isAfter(receivedAt));
        if (asOf.isBefore(receivedAt.minus(MAX_SUMMARY_AGE))) absent.add(source);
        else present.add(new Summary(source, average, count, asOf));
      }
      for (JsonNode row : missing) {
        fields(row, Set.of("providerId", "partnerSquadCode"));
        var source = source(row);
        require(received.add(source));
        absent.add(source);
      }
      return new PartnerSummaries(present, absent);
    }

    private Source source(JsonNode row) {
      UUID id = uuid(row, "providerId");
      require(providers.contains(id));
      var partner = otherSquad(string(row, "partnerSquadCode"));
      return new Source(id, partner);
    }

    @Override
    void validateError(ErrorCode code, JsonNode error) {
      require(code == ErrorCode.INVALID_REQUEST || code == ErrorCode.RATING_UNAVAILABLE);
    }
  }

  public final class ReviewRequest extends Request<Page> {
    private final Source scope;
    private final int limit;
    private final Continuation next;

    private ReviewRequest(Source scope, int limit, Continuation next) {
      super(
          REVIEWS_REQUEST,
          REVIEWS_REPLY,
          "PartnerReviewsRequest",
          "PublicReviewPage",
          scope.providerId());
      this.scope = scope;
      this.limit = limit;
      this.next = next;
    }

    @Override
    void payload(tools.jackson.databind.node.ObjectNode payload) {
      payload.put("providerId", scope.providerId().toString());
      payload.put("partnerSquadCode", scope.squad().wire);
      payload.put("limit", limit);
      if (next != null) payload.put("cursor", next.token);
    }

    @Override
    Page decode(JsonNode payload) {
      fields(payload, Set.of("items", "nextCursor"));
      var rows = array(payload, "items", limit);
      var values = new ArrayList<Review>();
      var ids = new HashSet<UUID>();
      Review previous = null;
      for (JsonNode row : rows) {
        var value = review(row);
        require(ids.add(value.reviewId()));
        if (previous != null) require(precedes(previous.createdAt(), previous.reviewId(), value));
        else if (next != null) require(precedes(next.lastCreatedAt, next.lastReviewId, value));
        values.add(value);
        previous = value;
      }
      String token = nullableString(payload, "nextCursor");
      if (token != null) {
        require(
            previous != null
                && !token.isBlank()
                && json.writeValueAsBytes(token).length <= MAX_ENCODED_CURSOR_BYTES
                && (next == null || !next.token.equals(token)));
      }
      return new Page(
          values, token == null ? null : new Continuation(local, scope, token, previous));
    }

    @Override
    void validateError(ErrorCode code, JsonNode error) {
      if (code == ErrorCode.RATING_SOURCE_UNAVAILABLE) {
        require(scope.squad().wire.equals(string(error.path("details"), "partnerSquadCode")));
      }
    }
  }

  /** An original request owns its correlation ID for all resends, but each send has a new ID. */
  public abstract sealed class Request<T> permits SummaryRequest, ReviewRequest {
    private final String requestTopic;
    private final String replyTopic;
    private final String requestType;
    private final String replyType;
    private final String correlation = UUID.randomUUID().toString();
    private final String key;

    private Request(
        String requestTopic,
        String replyTopic,
        String requestType,
        String replyType,
        UUID provider) {
      this.requestTopic = requestTopic;
      this.replyTopic = replyTopic;
      this.requestType = requestType;
      this.replyType = replyType;
      this.key = provider == null ? correlation : provider.toString();
    }

    public String replyTopic() {
      return replyTopic;
    }

    public ProducerRecord<String, byte[]> send(int attempt) {
      if (attempt < 1 || attempt > 4) throw new IllegalArgumentException("Invalid attempt");
      var body =
          json.createObjectNode()
              .put("messageId", UUID.randomUUID().toString())
              .put("correlationId", correlation)
              .put("type", requestType)
              .put("version", 1)
              .put("source", "CP")
              .put("squadCode", local.wire)
              .put("replyTo", replyTopic)
              .put("attempt", attempt)
              .put("sentAt", clock.instant().toString());
      payload(body.putObject("payload"));
      var bytes = json.writeValueAsBytes(body);
      if (bytes.length > MAX_REQUEST_BYTES) throw new IllegalArgumentException("Oversized request");
      return new ProducerRecord<>(requestTopic, key, bytes);
    }

    /**
     * Accept only a valid reply routed to this original request. The owner of the exchange must
     * reject late replies and accept at most one terminal response within its bounded wait.
     */
    public Optional<Reply<T>> accept(ConsumerRecord<String, byte[]> record) {
      if (record == null
          || !replyTopic.equals(record.topic())
          || !key.equals(record.key())
          || record.value() == null
          || record.value().length > MAX_REPLY_BYTES) return Optional.empty();
      try {
        var text =
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(record.value()));
        var node = json.readTree(text.toString());
        require(
            correlation.equals(string(node, "correlationId"))
                && replyType.equals(string(node, "type"))
                && "PMS".equals(string(node, "source"))
                && local.wire.equals(string(node, "squadCode"))
                && node.path("version").isIntegralNumber()
                && node.path("version").canConvertToInt()
                && node.path("version").intValue() == 1);
        uuid(node, "messageId");
        time(node, "sentAt");
        return switch (string(node, "status")) {
          case "OK" -> {
            fields(node, ENVELOPE);
            yield Optional.of(new Reply.Success<>(decode(node.path("payload"))));
          }
          case "ERROR" -> {
            fields(node, ERROR_ENVELOPE);
            require(node.path("payload").isNull());
            var error = node.path("error");
            var code = ErrorCode.valueOf(string(error, "code"));
            string(error, "message");
            require(
                error.path("retryable").isBoolean()
                    && error.path("retryable").booleanValue() == code.retryable());
            validateError(code, error);
            yield Optional.of(new Reply.Error<>(code));
          }
          default -> Optional.empty();
        };
      } catch (Exception malformed) {
        // Do not reflect or log untrusted reply bodies, cursor tokens or exception messages.
        return Optional.empty();
      }
    }

    abstract void payload(tools.jackson.databind.node.ObjectNode payload);

    abstract T decode(JsonNode payload);

    abstract void validateError(ErrorCode code, JsonNode error);
  }

  private static Review review(JsonNode row) {
    fields(
        row,
        Set.of(
            "reviewId",
            "overall",
            "subcategoryScores",
            "comment",
            "reviewerName",
            "createdAt",
            "updatedAt",
            "presetFeedback"));
    var id = uuid(row, "reviewId");
    var comment = nullableString(row, "comment");
    if (comment != null) require(NON_SPACE.matcher(comment).results().limit(1001).count() <= 1000);
    var reviewer = string(row, "reviewerName");
    require(!reviewer.isBlank());
    var createdAt = time(row, "createdAt");
    var updatedAt = time(row, "updatedAt");
    require(!updatedAt.isBefore(createdAt));
    var scores = new EnumMap<Category, Integer>(Category.class);
    var categories = row.path("subcategoryScores");
    if (!categories.isNull()) {
      require(categories.isObject() && !categories.isEmpty());
      for (String field : categories.propertyNames()) {
        scores.put(Category.valueOf(field), score(categories.path(field)));
      }
    }
    var presets = new ArrayList<Preset>();
    var occurrences = new EnumMap<Category, Integer>(Category.class);
    for (JsonNode preset : array(row, "presetFeedback", 6)) {
      fields(preset, Set.of("subcategory", "label"));
      var category = Category.valueOf(string(preset, "subcategory"));
      var label = string(preset, "label");
      require(!label.isBlank() && label.codePointCount(0, label.length()) <= 120);
      require(occurrences.merge(category, 1, Integer::sum) <= 2);
      presets.add(new Preset(category, label));
    }
    return new Review(
        id, score(row.path("overall")), scores, comment, reviewer, createdAt, updatedAt, presets);
  }

  private static boolean precedes(Instant createdAt, UUID id, Review next) {
    int byTime = createdAt.compareTo(next.createdAt());
    return byTime > 0 || (byTime == 0 && id.toString().compareTo(next.reviewId().toString()) > 0);
  }

  private Squad otherSquad(String wire) {
    for (var squad : Squad.values()) {
      if (squad != local && squad.wire.equals(wire)) return squad;
    }
    throw new IllegalArgumentException("Unexpected rating source");
  }

  private static int score(JsonNode node) {
    require(node.isIntegralNumber() && node.canConvertToInt());
    int value = node.intValue();
    require(value >= 1 && value <= 5);
    return value;
  }

  private static Instant time(JsonNode node, String field) {
    var value = OffsetDateTime.parse(string(node, field));
    require(ZoneOffset.UTC.equals(value.getOffset()));
    return value.toInstant();
  }

  private static UUID uuid(JsonNode node, String field) {
    var text = string(node, field);
    require(UUID_TEXT.matcher(text).matches());
    return UUID.fromString(text);
  }

  private static void fields(JsonNode object, Set<String> allowed) {
    require(object != null && object.isObject() && allowed.containsAll(object.propertyNames()));
  }

  private static String string(JsonNode object, String field) {
    var value = object.path(field);
    require(value.isString());
    return value.stringValue();
  }

  private static String nullableString(JsonNode object, String field) {
    return object.path(field).isNull() ? null : string(object, field);
  }

  private static JsonNode array(JsonNode object, String field, int max) {
    var value = object.path(field);
    require(value.isArray() && value.size() <= max);
    return value;
  }

  private static void require(boolean satisfied) {
    if (!satisfied) throw new IllegalArgumentException("Invalid PMS rating reply");
  }
}
