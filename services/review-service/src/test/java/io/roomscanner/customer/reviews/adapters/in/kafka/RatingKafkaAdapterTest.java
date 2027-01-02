package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import io.roomscanner.customer.reviews.application.RatingCalculator;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RatingKafkaAdapterTest {
  @Test
  void internalFailuresRemainRetryableAndDoNotBlameTheCaller() {
    var service = mock(ProviderRatingService.class);
    when(service.statistics(any()))
        .thenThrow(new IllegalStateException("PRIVATE store failure"))
        .thenReturn(
            List.of(
                new io.roomscanner.customer.reviews.application.RatingCalculator()
                    .calculate("prv-A", List.of())));
    var adapter = new RatingKafkaAdapter(service);
    var request = request("{\"providerIds\":[\"prv-A\"]}");
    var failure = json.readTree(adapter.reply(request).orElseThrow().value());
    assertEquals(
        "ERR_RATING_SHARD_UNAVAILABLE", failure.path("error").path("errorCode").asString());
    assertEquals(0, failure.path("providers").size());
    assertFalse(failure.toString().contains("PRIVATE"));
    assertEquals(
        "SUCCESS",
        json.readTree(adapter.reply(request).orElseThrow().value()).path("status").asString());
  }

  @Test
  void rejectsTrailingContentMalformedUtf8AndTombstonesWithoutReading() {
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    for (byte[] bytes :
        new byte[][] {
          "{\"providerIds\":[\"prv-A\"]} {}".getBytes(StandardCharsets.UTF_8),
          "{\"providerIds\":[\"prv-A\"]} junk".getBytes(StandardCharsets.UTF_8),
          new byte[] {(byte) 0xff},
          null
        }) {
      var original = request("{}");
      var record =
          new ConsumerRecord<String, byte[]>(original.topic(), 0, 0, original.key(), bytes);
      for (var header : original.headers()) record.headers().add(header);
      assertEquals(
          "ERR_INVALID_REQUEST",
          json.readTree(adapter.reply(record).orElseThrow().value())
              .path("error")
              .path("errorCode")
              .asString());
    }
    assertTrue(adapter.reply(null).isEmpty());
    verifyNoInteractions(service);
  }

  static final String CORRELATION = "0194e08c-8a21-7bd0-8c15-1e33cb4d0007";
  final JsonMapper json = new JsonMapper();

  static ConsumerRecord<String, byte[]> request(String body) {
    var record =
        new ConsumerRecord<String, byte[]>(
            RatingKafkaAdapter.REQUEST_TOPIC, 0, 0, "prv-A", body.getBytes(StandardCharsets.UTF_8));
    record.headers().add("correlationId", CORRELATION.getBytes(StandardCharsets.UTF_8));
    record
        .headers()
        .add("idempotencyKey", "rating-0194e08c-8a21-7bd0".getBytes(StandardCharsets.UTF_8));
    record
        .headers()
        .add("replyTo", RatingKafkaAdapter.REPLY_TOPIC.getBytes(StandardCharsets.UTF_8));
    record.headers().add("sentAt", "2026-12-01T09:00:00Z".getBytes(StandardCharsets.UTF_8));
    return record;
  }

  @Test
  void validatesOpaqueProviderIdLengthInUnicodeCodePoints() {
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    var id = "𠀀".repeat(64);
    var acceptedIds = List.of("prv-A", id);
    var calculator = new RatingCalculator();
    when(service.statistics(acceptedIds))
        .thenReturn(
            List.of(calculator.calculate("prv-A", List.of()), calculator.calculate(id, List.of())));
    var overlong =
        request(json.writeValueAsString(Map.of("providerIds", List.of("prv-A", id + "A"))));
    var reply = adapter.reply(overlong).orElseThrow();
    var failure = json.readTree(reply.value());
    assertEquals("ERR_INVALID_REQUEST", failure.path("error").path("errorCode").asString());
    assertEquals(0, failure.path("providers").size());
    assertEquals(overlong.key(), reply.key());
    assertEquals(
        CORRELATION,
        new String(reply.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
    verifyNoInteractions(service);

    var valid = request(json.writeValueAsString(Map.of("providerIds", acceptedIds)));
    var success = json.readTree(adapter.reply(valid).orElseThrow().value());
    assertEquals("SUCCESS", success.path("status").asString());
    assertEquals(id, success.path("providers").get(1).path("providerId").asString());
    verify(service).statistics(acceptedIds);
  }

  @Test
  void validatesIdempotencyKeyLengthInUnicodeCodePoints() {
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    var request = request("{\"providerIds\":[\"prv-A\"]}");
    request.headers().remove("idempotencyKey");
    request.headers().add("idempotencyKey", "𠀀".repeat(15).getBytes(StandardCharsets.UTF_8));
    assertTrue(adapter.reply(request).isEmpty());
    verifyNoInteractions(service);

    request.headers().remove("idempotencyKey");
    request.headers().add("idempotencyKey", "𠀀".repeat(128).getBytes(StandardCharsets.UTF_8));
    assertTrue(adapter.reply(request).isPresent());
    verify(service).statistics(List.of("prv-A"));
  }

  @Test
  void serializesFull105ReviewStatisticsWithOnlyPinnedFields() {
    var rows = new ArrayList<RatingInput.Row>();
    for (int i = 0; i < 105; i++) {
      rows.add(
          new RatingInput.Row(
              UUID.randomUUID(),
              "prv-A",
              i < 5 ? new ReviewScores(1, 1, 1, 1) : new ReviewScores(5, 4, null, 3),
              i < 5
                  ? List.of(FeedbackOption.SERVICE_SLOW)
                  : i < 55 ? List.of(FeedbackOption.SERVICE_CONVENIENT) : List.of()));
    }
    var shard = mock(ReviewShardRepository.class);
    var session = mock(ReviewShardRepository.Session.class);
    when(session.ratingRows("prv-A")).thenReturn(rows);
    when(shard.transaction(any()))
        .thenAnswer(
            call -> {
              Function<ReviewShardRepository.Session, Object> read = call.getArgument(0);
              return read.apply(session);
            });
    var service = new ProviderRatingService(Map.of("prv-A", List.of(shard)));
    var adapter = new RatingKafkaAdapter(service);
    var request = request("{\"providerIds\":[\"prv-A\"]}");
    var response = adapter.reply(request).orElseThrow();
    assertEquals(RatingKafkaAdapter.REPLY_TOPIC, response.topic());
    assertEquals(request.key(), response.key());
    assertEquals(
        CORRELATION,
        new String(response.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
    assertEquals(1, response.headers().toArray().length);
    var body = json.readTree(response.value());
    assertEquals("SUCCESS", body.path("status").asString());
    var provider = body.path("providers").get(0);
    assertEquals(105, provider.path("overallRatingCount").asInt());
    assertEquals(4.8, provider.path("overallRating").asDouble());
    var categories = provider.path("subcategories");
    assertEquals(3, categories.size());
    assertEquals(3.9, categories.get(0).path("averageScore").asDouble());
    assertEquals(5, categories.get(1).path("ratingCount").asInt());
    assertEquals(1.0, categories.get(1).path("averageScore").asDouble());
    assertEquals(2.9, categories.get(2).path("averageScore").asDouble());
    var options = categories.get(0).path("presetOptions");
    assertEquals("1_2_STARS", options.get(0).path("starGroup").asString());
    assertEquals(5, options.get(0).path("selectionCount").asInt());
    assertEquals(100.0, options.get(0).path("percentage").asDouble());
    assertEquals(50, options.get(5).path("selectionCount").asInt());
    assertEquals(50.0, options.get(5).path("percentage").asDouble());
    var serialized = new String(response.value(), StandardCharsets.UTF_8);
    for (String forbidden :
        List.of("PRIVATE", "customerId", "comment", "orderId", "reviewId", "denominator", "shard"))
      assertFalse(serialized.contains(forbidden));
    // A duplicate/old request is an on-demand read, not a cached display average or second write.
    rows.clear();
    var replay =
        json.readTree(adapter.reply(request).orElseThrow().value()).path("providers").get(0);
    assertTrue(replay.path("overallRating").isNull());
    assertEquals(0, replay.path("overallRatingCount").asInt());
    assertEquals(0, replay.path("subcategories").size());
    verify(session, times(2)).ratingRows("prv-A");
  }

  @Test
  void shardFailureHasNoPartialProvidersAndDoesNotExposeDiagnostics() {
    var service = mock(ProviderRatingService.class);
    when(service.statistics(any()))
        .thenThrow(
            new io.roomscanner.customer.reviews.application.ReviewFailure(
                io.roomscanner.customer.reviews.application.ReviewFailure.Kind.UNAVAILABLE));
    var response =
        json.readTree(
            new RatingKafkaAdapter(service)
                .reply(request("{\"providerIds\":[\"prv-A\",\"B\"]}"))
                .orElseThrow()
                .value());
    assertEquals("FAILURE", response.path("status").asString());
    assertEquals(0, response.path("providers").size());
    assertEquals(
        "ERR_RATING_SHARD_UNAVAILABLE", response.path("error").path("errorCode").asString());
  }

  @Test
  void rejectsUnusableRecordKeysWithoutPublishingOrReadingAnyStore() {
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    for (String key : new String[] {null, "", " ", "𠀀".repeat(65)}) {
      var original = request("{\"providerIds\":[\"prv-A\"]}");
      var record =
          new ConsumerRecord<String, byte[]>(original.topic(), 0, 0, key, original.value());
      original.headers().forEach(record.headers()::add);
      assertTrue(adapter.reply(record).isEmpty());
    }
    verifyNoInteractions(service);
    var original = request("{\"providerIds\":[\"prv-A\"]}");
    var mismatch =
        new ConsumerRecord<String, byte[]>(original.topic(), 0, 0, "other", original.value());
    original.headers().forEach(mismatch.headers()::add);
    var failure = adapter.reply(mismatch).orElseThrow();
    assertEquals("other", failure.key());
    assertEquals(
        "ERR_INVALID_REQUEST",
        json.readTree(failure.value()).path("error").path("errorCode").asString());
    verifyNoInteractions(service);
  }

  @Test
  void rejectsMalformedRequestsWithoutReadingAnyStore() {
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    for (String body :
        List.of(
            "null",
            "[]",
            "{}",
            "{",
            "{\"providerIds\":[1]}",
            "{\"providerIds\":[]}",
            "{\"providerIds\":[\"B\"]}",
            "{\"providerIds\":[\"prv-A\",\"prv-A\"]}",
            "{\"providerIds\":[\"prv-A\"],\"providerIds\":[\"B\"]}")) {
      assertEquals(
          "ERR_INVALID_REQUEST",
          json.readTree(adapter.reply(request(body)).orElseThrow().value())
              .path("error")
              .path("errorCode")
              .asString());
    }
    var large = request("x".repeat(65537));
    assertEquals(
        "FAILURE",
        json.readTree(adapter.reply(large).orElseThrow().value()).path("status").asString());
    verifyNoInteractions(service);
  }

  @Test
  void refusesForeignTopicsRedirectsDuplicateHeadersAndUncorrelatableMessages() {
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    assertTrue(
        adapter
            .reply(new ConsumerRecord<>("pms.ratings.request", 0, 0, "prv-A", new byte[0]))
            .isEmpty());
    for (String header : List.of("correlationId", "idempotencyKey", "replyTo", "sentAt")) {
      var missing = request("{}");
      missing.headers().remove(header);
      assertTrue(adapter.reply(missing).isEmpty());
      var duplicate = request("{}");
      duplicate.headers().add(header, new byte[0]);
      assertTrue(adapter.reply(duplicate).isEmpty());
      var invalid = request("{}");
      invalid.headers().remove(header);
      invalid.headers().add(header, "invalid".getBytes(StandardCharsets.UTF_8));
      assertTrue(adapter.reply(invalid).isEmpty());
    }
    var utf8 = request("{}");
    utf8.headers().remove("correlationId");
    utf8.headers().add("correlationId", new byte[] {(byte) 0xff});
    assertTrue(adapter.reply(utf8).isEmpty());
    verifyNoInteractions(service);
  }
}
