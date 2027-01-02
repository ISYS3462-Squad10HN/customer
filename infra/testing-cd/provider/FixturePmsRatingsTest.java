package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class FixturePmsRatingsTest {
  private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
  private final FixturePmsRatings ratings = new FixturePmsRatings(Clock.fixed(NOW, ZoneOffset.UTC));

  private String provider(int scenario) {
    return FixturePmsHotel.ALL.stream()
        .filter(h -> !h.name().equals(FixturePmsHotel.WITHDRAWN))
        .map(FixturePmsHotel::id)
        .filter(id -> Math.floorMod(id.hashCode(), 4) == scenario)
        .findFirst()
        .orElseThrow();
  }

  private JsonNode ask(String operation, String type, String key, Map<String, Object> payload) {
    String topic = "pms.rating." + operation + ".request";
    String response = "pms.rating." + operation + ".response";
    String correlation = UUID.randomUUID().toString();
    var envelope =
        Map.of(
            "messageId",
            UUID.randomUUID().toString(),
            "correlationId",
            correlation,
            "type",
            type,
            "version",
            1,
            "source",
            "CP",
            "squadCode",
            "SQUAD-10",
            "replyTo",
            response,
            "attempt",
            1,
            "sentAt",
            NOW.toString(),
            "payload",
            payload);
    var request =
        new ConsumerRecord<String, byte[]>(
            topic,
            0,
            0,
            key == null ? correlation : key,
            FixturePmsMessages.JSON.writeValueAsBytes(envelope));
    var reply = ratings.answer(request);
    assertThat(reply.topic()).isEqualTo(response);
    assertThat(reply.key()).isEqualTo(request.key());
    var body = FixturePmsMessages.JSON.readTree(reply.value());
    assertThat(body.path("source").asString()).isEqualTo("PMS");
    assertThat(body.path("squadCode").asString()).isEqualTo("SQUAD-10");
    assertThat(body.path("correlationId").asString()).isEqualTo(correlation);
    assertThat(body.path("messageId").asString()).isNotEqualTo(envelope.get("messageId"));
    return body;
  }

  private void error(JsonNode reply, String code, boolean retryable) {
    assertThat(reply.path("status").asString()).isEqualTo("ERROR");
    assertThat(reply.at("/error/code").asString()).isEqualTo(code);
    assertThat(reply.at("/error/retryable").asBoolean()).isEqualTo(retryable);
    assertThat(reply.path("payload").isNull()).isTrue();
  }

  @Test
  void summariesDistinguishMissingZeroAndUnsharedProviders() {
    var known = provider(2);
    var zero = provider(1);
    var missing = provider(0);
    var unknown = UUID.randomUUID().toString();
    var reply =
        ask(
            "partner-summaries",
            "PartnerRatingRequest",
            null,
            Map.of(
                "providerIds",
                List.of(
                    known,
                    zero,
                    missing,
                    unknown,
                    FixturePmsHotel.ALL.stream()
                        .filter(hotel -> hotel.name().equals(FixturePmsHotel.WITHDRAWN))
                        .findFirst()
                        .orElseThrow()
                        .id())));
    assertThat(reply.path("type").asString()).isEqualTo("PartnerRatingSummaries");
    assertThat(reply.path("status").asString()).isEqualTo("OK");
    assertThat(reply.at("/payload/summaries").size()).isEqualTo(2);
    assertThat(reply.at("/payload/summaries/0/providerId").asString()).isEqualTo(known);
    assertThat(reply.at("/payload/summaries/0/partnerSquadCode").asString()).isEqualTo("SQUAD-9");
    assertThat(reply.at("/payload/summaries/0/overallAverage").asDouble()).isEqualTo(4.5);
    assertThat(reply.at("/payload/summaries/0/reviewCount").asInt()).isEqualTo(4);
    assertThat(reply.at("/payload/summaries/1/overallAverage").isNull()).isTrue();
    assertThat(reply.at("/payload/summaries/1/reviewCount").asInt()).isZero();
    assertThat(reply.at("/payload/missingSources").size()).isEqualTo(1);
    assertThat(reply.at("/payload/missingSources/0/providerId").asString()).isEqualTo(missing);
  }

  @Test
  void summariesRejectInvalidAndDuplicateIds() {
    error(
        ask("partner-summaries", "PartnerRatingRequest", null, Map.of("providerIds", List.of())),
        "INVALID_REQUEST",
        false);
    error(
        ask(
            "partner-summaries",
            "PartnerRatingRequest",
            null,
            Map.of(
                "providerIds",
                List.of(provider(2), provider(2).toUpperCase(java.util.Locale.ROOT)))),
        "INVALID_REQUEST",
        false);
    error(
        ask(
            "partner-summaries",
            "PartnerRatingRequest",
            null,
            Map.of("providerIds", List.of("not-a-uuid"))),
        "INVALID_REQUEST",
        false);
  }

  @Test
  void partnerSummariesRecognizeThePpCatalogueToo() {
    String id =
        FixtureDiscoveryApplication.providers(
                TestingCatalogue.market(FixtureMarkets.all().iterator().next()), null, null)
            .getFirst()
            .id();
    var reply =
        ask("partner-summaries", "PartnerRatingRequest", null, Map.of("providerIds", List.of(id)));
    assertThat(reply.path("status").asString()).isEqualTo("OK");
    assertThat(reply.at("/payload/summaries").size() + reply.at("/payload/missingSources").size())
        .isEqualTo(1);
  }

  @Test
  void reviewsPageByProviderAndSourceWithoutPrivateFields() {
    String id = provider(2);
    var first =
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            id,
            Map.of("providerId", id, "partnerSquadCode", "SQUAD-9", "limit", 1));
    assertThat(first.path("type").asString()).isEqualTo("PublicReviewPage");
    assertThat(first.at("/payload/items").size()).isEqualTo(1);
    var item = first.at("/payload/items/0");
    assertThat(item.has("reviewerName")).isTrue();
    assertThat(item.has("customerId")).isFalse();
    assertThat(item.has("email")).isFalse();
    assertThat(item.has("bookingId")).isFalse();
    var cursor = first.at("/payload/nextCursor").asString();
    assertThat(cursor).isNotBlank();
    var second =
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            id,
            Map.of("providerId", id, "partnerSquadCode", "SQUAD-9", "limit", 1, "cursor", cursor));
    assertThat(second.at("/payload/items/0/reviewId").asString())
        .isNotEqualTo(item.path("reviewId").asString());
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            provider(3),
            Map.of("providerId", provider(3), "partnerSquadCode", "SQUAD-9", "cursor", cursor)),
        "INVALID_CURSOR",
        false);
  }

  @Test
  void reviewsDistinguishUnavailableUnknownAndInvalidRequests() {
    String missing = provider(0);
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            missing,
            Map.of("providerId", missing, "partnerSquadCode", "SQUAD-9")),
        "RATING_SOURCE_UNAVAILABLE",
        true);
    String unknown = UUID.randomUUID().toString();
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            unknown,
            Map.of("providerId", unknown, "partnerSquadCode", "SQUAD-9")),
        "PROVIDER_NOT_FOUND",
        false);
    String id = provider(2);
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            id,
            Map.of("providerId", id, "partnerSquadCode", "SQUAD-10")),
        "INVALID_REQUEST",
        false);
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            id,
            Map.of("providerId", id, "partnerSquadCode", "SQUAD-9", "limit", 11)),
        "INVALID_REQUEST",
        false);
    var zero =
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            provider(1),
            Map.of("providerId", provider(1), "partnerSquadCode", "SQUAD-9"));
    assertThat(zero.at("/payload/items").size()).isZero();
    assertThat(zero.at("/payload/nextCursor").isNull()).isTrue();
  }

  @Test
  void invalidOrMissingReviewProviderReturnsAContractError() {
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            "invalid-provider",
            Map.of("providerId", "invalid-provider", "partnerSquadCode", "SQUAD-9")),
        "INVALID_REQUEST",
        false);
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            UUID.randomUUID().toString(),
            Map.of("partnerSquadCode", "SQUAD-9")),
        "INVALID_REQUEST",
        false);
  }

  @Test
  void databaseFailureIsRetryableForBothOperations() {
    String offline =
        FixturePmsHotel.ALL.stream()
            .filter(hotel -> hotel.name().equals(FixturePmsHotel.OFFLINE))
            .findFirst()
            .orElseThrow()
            .id();
    error(
        ask(
            "partner-summaries",
            "PartnerRatingRequest",
            null,
            Map.of("providerIds", List.of(offline))),
        "RATING_UNAVAILABLE",
        true);
    error(
        ask(
            "partner-reviews",
            "PartnerReviewsRequest",
            offline,
            Map.of("providerId", offline, "partnerSquadCode", "SQUAD-9")),
        "RATING_UNAVAILABLE",
        true);
  }

  @Test
  void validProviderWithTheWrongRoutingKeyIsIgnored() {
    String id = provider(2);
    var body =
        Map.of(
            "messageId",
            UUID.randomUUID().toString(),
            "correlationId",
            UUID.randomUUID().toString(),
            "type",
            "PartnerReviewsRequest",
            "version",
            1,
            "source",
            "CP",
            "squadCode",
            "SQUAD-10",
            "replyTo",
            "pms.rating.partner-reviews.response",
            "attempt",
            1,
            "sentAt",
            NOW.toString(),
            "payload",
            Map.of("providerId", id, "partnerSquadCode", "SQUAD-9"));
    var request =
        new ConsumerRecord<String, byte[]>(
            "pms.rating.partner-reviews.request",
            0,
            0,
            UUID.randomUUID().toString(),
            FixturePmsMessages.JSON.writeValueAsBytes(body));
    assertThat(ratings.answer(request)).isNull();
  }
}
