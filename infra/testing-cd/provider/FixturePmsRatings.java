package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import tools.jackson.databind.JsonNode;

/** Testing-only PMS requester leg from the proposed Part 5 contract. */
final class FixturePmsRatings implements FixtureResponder {
  private static final String SUMMARIES = "pms.rating.partner-summaries.request";
  private static final String REVIEWS = "pms.rating.partner-reviews.request";
  private static final String SOURCE = "SQUAD-9";
  private final Clock clock;
  private final Instant calculatedAt;
  private final Set<String> sharedPmsProviders;
  private final String unavailableProvider;

  FixturePmsRatings() {
    this(Clock.systemUTC());
  }

  FixturePmsRatings(Clock clock) {
    this.clock = clock;
    calculatedAt = clock.instant();
    sharedPmsProviders =
        FixturePmsHotel.ALL.stream()
            .filter(hotel -> !hotel.name().equals(FixturePmsHotel.WITHDRAWN))
            .map(FixturePmsHotel::id)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    unavailableProvider =
        FixturePmsHotel.ALL.stream()
            .filter(hotel -> hotel.name().equals(FixturePmsHotel.OFFLINE))
            .findFirst()
            .orElseThrow()
            .id();
  }

  @Override
  public String[] requestTopics() {
    return new String[] {SUMMARIES, REVIEWS};
  }

  @Override
  public List<Duration> sendAfter(ConsumerRecord<String, byte[]> request) {
    return List.of(Duration.ZERO);
  }

  private static boolean uuid(String value) {
    try {
      return UUID.fromString(value).toString().equalsIgnoreCase(value);
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private boolean shared(String id) {
    id = id.toLowerCase(Locale.ROOT);
    return sharedPmsProviders.contains(id) || !TestingCatalogue.marketsForProvider(id).isEmpty();
  }

  private static int scenario(String id) {
    // Stable examples for missing, zero and populated source summaries.
    return Math.floorMod(id.toLowerCase(Locale.ROOT).hashCode(), 4);
  }

  @Override
  public ProducerRecord<String, byte[]> answer(ConsumerRecord<String, byte[]> request) {
    boolean summaries = SUMMARIES.equals(request.topic());
    if (!summaries && !REVIEWS.equals(request.topic())) return null;
    var message = FixturePmsMessages.read(request);
    String type = summaries ? "PartnerRatingRequest" : "PartnerReviewsRequest";
    String topic = FixturePmsMessages.responseTopic(request.topic());
    if (!FixturePmsMessages.isRequest(message, type, topic)) return null;
    var payload = message.path("payload");
    String correlation = message.path("correlationId").asString("");
    String provider = payload.path("providerId").asString("");
    if (summaries && !correlation.equals(request.key())) return null;
    // An invalid identifier still receives INVALID_REQUEST on the correlated request's key.
    if (!summaries && uuid(provider) && !provider.equalsIgnoreCase(request.key())) return null;
    var reply =
        FixturePmsMessages.envelope(
            summaries ? "PartnerRatingSummaries" : "PublicReviewPage", correlation);
    try {
      var result = summaries ? summaries(payload) : reviews(payload);
      reply.put("status", "OK");
      reply.put("payload", result);
    } catch (Refusal refusal) {
      var error = FixturePmsMessages.error(refusal.code, refusal.retryable);
      if (refusal.code.equals("RATING_SOURCE_UNAVAILABLE"))
        error.put("details", Map.of("partnerSquadCode", SOURCE));
      reply.put("status", "ERROR");
      reply.put("error", error);
      reply.put("payload", null);
    }
    return new ProducerRecord<>(
        topic, request.key(), FixturePmsMessages.JSON.writeValueAsBytes(reply));
  }

  private static final class Refusal extends RuntimeException {
    final String code;
    final boolean retryable;

    Refusal(String code, boolean retryable) {
      super(code, null, false, false);
      this.code = code;
      this.retryable = retryable;
    }
  }

  private static Refusal invalid() {
    return new Refusal("INVALID_REQUEST", false);
  }

  private Map<String, Object> summaries(JsonNode payload) {
    var ids = payload.path("providerIds");
    if (!ids.isArray() || ids.size() < 1 || ids.size() > 100) throw invalid();
    var seen = new HashSet<String>();
    var requested = new ArrayList<String>();
    for (var value : ids) {
      String id = value.asString("");
      if (!value.isString() || !uuid(id) || !seen.add(id.toLowerCase(Locale.ROOT))) throw invalid();
      requested.add(id);
    }
    if (requested.stream().anyMatch(unavailableProvider::equalsIgnoreCase))
      throw new Refusal("RATING_UNAVAILABLE", true);
    var summaries = new ArrayList<Map<String, Object>>();
    var missing = new ArrayList<Map<String, Object>>();
    for (String id : requested) {
      if (!shared(id)) continue;
      if (scenario(id) == 0) {
        missing.add(Map.of("providerId", id, "partnerSquadCode", SOURCE));
        continue;
      }
      var row = new LinkedHashMap<String, Object>();
      row.put("providerId", id);
      row.put("partnerSquadCode", SOURCE);
      row.put("overallAverage", scenario(id) == 1 ? null : 4.5);
      row.put("reviewCount", scenario(id) == 1 ? 0 : 4);
      row.put("asOf", clock.instant().toString());
      summaries.add(row);
    }
    return Map.of("summaries", summaries, "missingSources", missing);
  }

  private Map<String, Object> reviews(JsonNode payload) {
    String id = payload.path("providerId").asString("");
    String partner = payload.path("partnerSquadCode").asString("");
    var limit = payload.path("limit");
    int size = limit.isMissingNode() || limit.isNull() ? 10 : limit.asInt(-1);
    if (!uuid(id)
        || !SOURCE.equals(partner)
        || (!limit.isMissingNode() && !limit.isNull() && !limit.isInt())
        || size < 1
        || size > 10) throw invalid();
    if (!shared(id)) throw new Refusal("PROVIDER_NOT_FOUND", false);
    if (unavailableProvider.equalsIgnoreCase(id)) throw new Refusal("RATING_UNAVAILABLE", true);
    if (scenario(id) == 0) throw new Refusal("RATING_SOURCE_UNAVAILABLE", true);
    int total = scenario(id) == 1 ? 0 : 4;
    int start = 0;
    if (payload.hasNonNull("cursor")) {
      String cursor = payload.path("cursor").asString("");
      start =
          java.util.stream.IntStream.range(1, total)
              .filter(offset -> cursor.equals(cursor(id, partner, offset)))
              .findFirst()
              .orElseThrow(() -> new Refusal("INVALID_CURSOR", false));
    }
    int end = Math.min(start + size, total);
    var items = new ArrayList<Map<String, Object>>();
    for (int index = start; index < end; index++) items.add(review(id, index));
    var page = new LinkedHashMap<String, Object>();
    page.put("items", items);
    page.put("nextCursor", end < total ? cursor(id, partner, end) : null);
    return page;
  }

  private static String cursor(String id, String partner, int offset) {
    return UUID.nameUUIDFromBytes(
            ("ratings/" + id.toLowerCase(Locale.ROOT) + "/" + partner + "/" + offset)
                .getBytes(UTF_8))
        .toString();
  }

  private Map<String, Object> review(String id, int index) {
    String reviewId =
        UUID.nameUUIDFromBytes(
                ("review/" + id.toLowerCase(Locale.ROOT) + "/" + index).getBytes(UTF_8))
            .toString();
    String date = calculatedAt.minus(Duration.ofDays(index + 1L)).toString();
    return Map.of(
        "reviewId",
        reviewId,
        "overall",
        index >= 2 ? 4 : 5,
        "subcategoryScores",
        Map.of("SERVICE", 5, "ROOM", 4),
        "comment",
        index == 1 ? "Quiet room and easy check-in." : "Synthetic stay review.",
        "reviewerName",
        "Guest " + (index + 1),
        "createdAt",
        date,
        "updatedAt",
        date,
        "presetFeedback",
        List.of(Map.of("subcategory", "SERVICE", "label", "Quick check-in")));
  }
}
