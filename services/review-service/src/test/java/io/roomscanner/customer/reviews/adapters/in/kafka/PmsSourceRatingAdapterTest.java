package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.RatingInput;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PmsSourceRatingAdapterTest {
  private static final String A = "0e8c4a62-7b1d-4f93-a5c6-3d2e9b8f1a47";
  private static final String B = "9a3f6d18-c4e2-4b70-8d15-6f1b7e0c3a92";
  private static final String CORRELATION = "3f9a6e12-5c8d-4b70-a1e4-7d0b2f8c9a36";
  private static final String AS_OF = "2026-12-28T09:24:01Z";
  private static final Clock CLOCK = Clock.fixed(Instant.parse(AS_OF), ZoneOffset.UTC);
  private static final JsonMapper JSON = new JsonMapper();

  @Test
  void proposesExactAggregateEnvelopeAndVerifiedZeroInRequestedOrder() {
    var first = new LocalShard();
    var second = new LocalShard();
    var firstRows = new ArrayList<RatingInput.Row>();
    for (int i = 0; i < 19; i++) firstRows.add(row(A, i < 10 ? 4 : 5));
    when(first.session.ratingRows(A)).thenReturn(firstRows);
    when(second.session.ratingRows(A)).thenReturn(List.of(row(A, 5)));
    when(first.session.ratingRows(B)).thenReturn(List.of());
    var adapter = adapter(Map.of(A, List.of(first.store, second.store), B, List.of(first.store)));

    var result = adapter.reply(request(List.of(B, A), 1)).orElseThrow();
    var response = JSON.readTree(result.value());
    assertEquals(PmsSourceRatingAdapter.REPLY_TOPIC, result.topic());
    assertEquals(CORRELATION, result.key());
    assertFalse(result.headers().iterator().hasNext());
    assertDoesNotThrow(() -> UUID.fromString(response.path("messageId").asString()));
    assertEquals(CORRELATION, response.path("correlationId").asString());
    assertEquals("RatingSummaries", response.path("type").asString());
    assertEquals("CP", response.path("source").asString());
    assertEquals("SQUAD-10", response.path("squadCode").asString());
    assertEquals("OK", response.path("status").asString());
    assertEquals(AS_OF, response.path("sentAt").asString());
    assertEquals(1, response.path("version").asInt());
    assertEquals(9, response.size());
    assertFalse(response.has("error"));
    var rows = response.path("payload").path("items");
    assertEquals(2, rows.size());
    assertEquals(B, rows.get(0).path("providerId").asString());
    assertTrue(rows.get(0).path("overallAverage").isNull());
    assertEquals(0, rows.get(0).path("reviewCount").asLong());
    assertEquals(A, rows.get(1).path("providerId").asString());
    assertEquals(20, rows.get(1).path("reviewCount").asLong());
    assertEquals(
        0, rows.get(1).path("overallAverage").decimalValue().compareTo(new BigDecimal("4.5")));
    for (var item : rows) {
      assertEquals(4, item.size());
      assertEquals(AS_OF, item.path("asOf").asString());
    }
  }

  @Test
  void preservesAcceptedWireIdsAndUsesExactTrustedProviderKey() {
    var shard = new LocalShard();
    String provider = A.toUpperCase(java.util.Locale.ROOT);
    String correlation = CORRELATION.toUpperCase(java.util.Locale.ROOT);
    when(shard.session.ratingRows(provider)).thenReturn(List.of(row(provider, 4)));
    var original = request(List.of(provider), 1);
    var envelope = JSON.readTree(original.value()).asObject().put("correlationId", correlation);
    var response =
        adapter(Map.of(provider, List.of(shard.store)))
            .reply(record(original.topic(), correlation, JSON.writeValueAsBytes(envelope)))
            .orElseThrow();
    assertEquals(correlation, response.key());
    var body = JSON.readTree(response.value());
    assertEquals(correlation, body.path("correlationId").asString());
    assertEquals(provider, body.path("payload").path("items").get(0).path("providerId").asString());
    verify(shard.session).ratingRows(provider);
  }

  @Test
  void retryReadsAgainWithOriginalCorrelationAndNewMessageId() {
    var shard = new LocalShard();
    when(shard.session.ratingRows(A)).thenReturn(List.of(row(A, 2)), List.of(row(A, 5)));
    var adapter = adapter(Map.of(A, List.of(shard.store)));
    var first = body(adapter, request(List.of(A), 1));
    var second = body(adapter, request(List.of(A), 2));
    assertEquals(CORRELATION, second.path("correlationId").asString());
    assertNotEquals(first.path("messageId").asString(), second.path("messageId").asString());
    assertEquals(2, first.path("payload").path("items").get(0).path("overallAverage").asInt());
    assertEquals(5, second.path("payload").path("items").get(0).path("overallAverage").asInt());
    verify(shard.session, times(2)).ratingRows(A);
  }

  @Test
  void unknownProviderRouteAndShardFailureNeverReturnAnEmptySuccess() {
    var shard = new LocalShard();
    var adapter = adapter(Map.of(A, List.of(shard.store)));
    unavailable(body(adapter, request(List.of(A, B), 1)));
    verifyNoInteractions(shard.store);
    when(shard.session.ratingRows(A)).thenThrow(new IllegalStateException("private shard failure"));
    var failure = body(adapter, request(List.of(A), 1));
    unavailable(failure);
    assertFalse(failure.toString().contains("private shard failure"));
  }

  @Test
  void ignoresUnroutableMalformedAndWrongTopicRecordsBeforeReading() {
    var ratings = mock(ProviderRatingService.class);
    var adapter = new PmsSourceRatingAdapter(ratings, CLOCK);
    var valid = request(List.of(A), 1);
    String json = new String(valid.value(), StandardCharsets.UTF_8);
    var cases =
        List.of(
            record(RatingKafkaAdapter.REQUEST_TOPIC, CORRELATION, valid.value()),
            record(valid.topic(), A, valid.value()),
            record(valid.topic(), CORRELATION, null),
            record(valid.topic(), CORRELATION, new byte[] {(byte) 0xff}),
            record(valid.topic(), CORRELATION, new byte[65537]),
            request(List.of(A), 3),
            record(valid.topic(), CORRELATION, bytes(json + " {}")),
            record(valid.topic(), CORRELATION, bytes(json.replace("SQUAD-10", "SQUAD-9"))),
            record(valid.topic(), CORRELATION, bytes(json.replace("\"PMS\"", "\"CP\""))),
            record(valid.topic(), CORRELATION, bytes(json.replace(".response", ".request"))),
            record(
                valid.topic(), CORRELATION, bytes(json.replace("\"version\":1", "\"version\":2"))),
            record(
                valid.topic(),
                CORRELATION,
                bytes(json.replace("\"version\":1", "\"version\":1,\"version\":1"))));
    for (var input : cases) assertTrue(adapter.reply(input).isEmpty());
    assertTrue(adapter.reply(null).isEmpty());
    verifyNoInteractions(ratings);
  }

  @Test
  void refusesBadProviderListsWithoutReadingAnyShard() {
    var ratings = mock(ProviderRatingService.class);
    var adapter = new PmsSourceRatingAdapter(ratings, CLOCK);
    var tooMany = new ArrayList<String>();
    for (int i = 0; i < 101; i++) tooMany.add(UUID.randomUUID().toString());
    for (var ids :
        List.of(
            List.<String>of(),
            List.of("not-a-uuid"),
            List.of(A, A.toUpperCase(java.util.Locale.ROOT)),
            tooMany)) {
      var refusal = body(adapter, request(ids, 1));
      assertEquals("ERROR", refusal.path("status").asString());
      assertEquals("INVALID_REQUEST", refusal.path("error").path("code").asString());
      assertFalse(refusal.path("error").path("retryable").asBoolean());
      assertTrue(refusal.path("payload").isNull());
    }
    verifyNoInteractions(ratings);
  }

  private static PmsSourceRatingAdapter adapter(
      Map<String, List<ReviewShardRepository>> authoritativeRoutes) {
    return new PmsSourceRatingAdapter(new ProviderRatingService(authoritativeRoutes), CLOCK);
  }

  private static void unavailable(JsonNode reply) {
    assertEquals("ERROR", reply.path("status").asString());
    assertEquals("RATING_SOURCE_UNAVAILABLE", reply.path("error").path("code").asString());
    assertTrue(reply.path("error").path("retryable").asBoolean());
    assertTrue(reply.path("payload").isNull());
  }

  private static JsonNode body(
      PmsSourceRatingAdapter adapter, ConsumerRecord<String, byte[]> input) {
    return JSON.readTree(adapter.reply(input).orElseThrow().value());
  }

  private static RatingInput.Row row(String provider, int score) {
    return new RatingInput.Row(
        UUID.randomUUID(), provider, new ReviewScores(score, null, null, null), List.of());
  }

  private static ConsumerRecord<String, byte[]> request(List<String> ids, int attempt) {
    var envelope =
        JSON.createObjectNode()
            .put("messageId", UUID.randomUUID().toString())
            .put("correlationId", CORRELATION)
            .put("type", "RatingSummariesRequest")
            .put("version", 1)
            .put("source", "PMS")
            .put("squadCode", "SQUAD-10")
            .put("replyTo", PmsSourceRatingAdapter.REPLY_TOPIC)
            .put("attempt", attempt)
            .put("sentAt", "2026-12-28T09:24:00Z");
    var providers = envelope.putObject("payload").putArray("providerIds");
    ids.forEach(providers::add);
    return record(
        PmsSourceRatingAdapter.REQUEST_TOPIC, CORRELATION, JSON.writeValueAsBytes(envelope));
  }

  private static ConsumerRecord<String, byte[]> record(String topic, String key, byte[] data) {
    return new ConsumerRecord<>(topic, 0, 0, key, data);
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private static final class LocalShard {
    private final ReviewShardRepository.Session session = mock(ReviewShardRepository.Session.class);
    private final ReviewShardRepository store = mock(ReviewShardRepository.class);

    private LocalShard() {
      when(store.transaction(any()))
          .thenAnswer(
              call -> {
                Function<ReviewShardRepository.Session, Object> operation = call.getArgument(0);
                return operation.apply(session);
              });
    }
  }
}
