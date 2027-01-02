package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.PmsSourceReviewFeed;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PmsSourceReviewAdapterTest {
  private static final UUID PROVIDER = UUID.fromString("abcdefab-1111-4111-8111-111111111111");
  private static final UUID OTHER = UUID.fromString("abcdefab-1111-4111-8111-222222222222");
  private static final String CORRELATION = "ABCDEFAB-2222-4222-8222-222222222222";
  private static final Instant CREATED = Instant.parse("2026-12-25T10:12:00Z");
  private static final Instant UPDATED = CREATED.plusSeconds(60);
  private static final Clock CLOCK = Clock.fixed(UPDATED, ZoneOffset.UTC);
  private static final JsonMapper JSON = new JsonMapper();

  @Test
  void projectsOnlyProposedPublicFieldsAndPreservesOriginalKafkaAddress() {
    var item = row(PROVIDER, UUID.randomUUID(), CREATED, null);
    var shard = shard(new ArrayList<>(List.of(item)));
    var adapter = adapter(Map.of(PROVIDER, List.of(shard)), new Cursors());
    String wire = PROVIDER.toString().toUpperCase(java.util.Locale.ROOT);
    var reply = adapter.reply(record(wire, request(wire))).orElseThrow();
    assertEquals(PmsSourceReviewAdapter.REPLY_TOPIC, reply.topic());
    assertEquals(wire, reply.key());
    JsonNode envelope = JSON.readTree(reply.value());
    assertEquals(CORRELATION, envelope.path("correlationId").asString());
    assertEquals("PublicReviewPage", envelope.path("type").asString());
    assertEquals("CP", envelope.path("source").asString());
    assertEquals("SQUAD-10", envelope.path("squadCode").asString());
    assertEquals("OK", envelope.path("status").asString());
    assertFalse(envelope.has("error"));
    var value = envelope.path("payload").path("items").get(0);
    assertEquals(8, value.size());
    assertFalse(value.has("customerId"));
    assertFalse(value.has("orderId"));
    assertFalse(value.has("providerId"));
    assertEquals(item.position().reviewId().toString(), value.path("reviewId").asString());
    assertEquals("Anonymous", value.path("reviewerName").asString());
    assertEquals(CREATED.toString(), value.path("createdAt").asString());
    assertEquals(UPDATED.toString(), value.path("updatedAt").asString());
    assertTrue(value.path("comment").isNull());
    assertEquals(
        JSON.readTree(
            """
        {"SERVICE":5}
        """),
        value.path("subcategoryScores"));
    var preset = value.path("presetFeedback").get(0);
    assertEquals("SERVICE", preset.path("subcategory").asString());
    assertEquals("The food is delicious", preset.path("label").asString());
  }

  @Test
  void pageContinuationSurvivesNewEditAndArchiveWithoutCrossingProviderScope() {
    var rows = new ArrayList<PublicReviewRow>();
    rows.add(row(PROVIDER, UUID.randomUUID(), CREATED, "archived after first page"));
    rows.add(row(PROVIDER, UUID.randomUUID(), CREATED.minusSeconds(30), "before edit"));
    var adapter =
        adapter(
            Map.of(PROVIDER, List.of(shard(rows)), OTHER, List.of(shard(List.of()))),
            new Cursors());
    String key = PROVIDER.toString();
    var first = request(key);
    first.withObject("/payload").put("limit", 1);
    var firstPage = value(adapter, key, first).path("payload");
    String cursor = firstPage.path("nextCursor").asString();
    assertFalse(cursor.isBlank());
    rows.removeFirst(); // same behavior as the active source query after archive
    var old = rows.removeFirst();
    rows.add(row(PROVIDER, UUID.randomUUID(), CREATED.plusSeconds(15), "newer"));
    rows.add(row(PROVIDER, old.position().reviewId(), old.position().createdAt(), "<b>edited</b>"));
    var next = request(key);
    next.withObject("/payload").put("cursor", cursor);
    var nextPage = value(adapter, key, next).path("payload");
    assertEquals(1, nextPage.path("items").size());
    assertEquals("<b>edited</b>", nextPage.path("items").get(0).path("comment").asString());
    assertEquals(
        old.position().createdAt().toString(),
        nextPage.path("items").get(0).path("createdAt").asString());
    assertTrue(nextPage.path("nextCursor").isNull());

    var other = request(OTHER.toString());
    other.withObject("/payload").put("cursor", cursor);
    assertEquals(
        "INVALID_CURSOR",
        value(adapter, OTHER.toString(), other).path("error").path("code").asString());
  }

  @Test
  void failsClosedForUnknownApprovalIncompleteRouteAndUnusableShard() {
    var feed = mock(ReviewShardRepository.class);
    when(feed.transaction(any())).thenThrow(new IllegalStateException("must never leave source"));
    var adapters =
        List.of(
            adapter(Map.of(), new Cursors()),
            adapter(Map.of(PROVIDER, List.of(feed)), new Cursors()),
            new PmsSourceReviewAdapter(
                new PmsSourceReviewFeed(
                    Map.of(PROVIDER, List.of(feed)), new Cursors(), id -> false),
                CLOCK));
    String key = PROVIDER.toString();
    for (var adapter : adapters) {
      var reply = value(adapter, key, request(key));
      assertEquals("RATING_SOURCE_UNAVAILABLE", reply.path("error").path("code").asString());
      assertTrue(reply.path("error").path("retryable").asBoolean());
      assertTrue(reply.path("payload").isNull());
      assertFalse(reply.toString().contains("must never leave source"));
    }
    verify(feed, times(1)).transaction(any());
    assertTrue(
        value(
                adapter(Map.of(PROVIDER, List.of(shard(List.of()))), new Cursors()),
                key,
                request(key))
            .path("payload")
            .path("items")
            .isEmpty());
  }

  @Test
  void validatesRoutingAndMalformedPayloadBeforeReadingAnyShard() {
    var shard = mock(ReviewShardRepository.class);
    var adapter = adapter(Map.of(PROVIDER, List.of(shard)), new Cursors());
    String key = PROVIDER.toString();
    assertTrue(adapter.reply(record(OTHER.toString(), request(key))).isEmpty());
    assertTrue(adapter.reply(record(key, request(key).put("source", "CP"))).isEmpty());
    assertTrue(adapter.reply(record(key, request(key).put("attempt", 3))).isEmpty());
    assertTrue(adapter.reply(record(key, request(key).put("squadCode", "SQUAD-9"))).isEmpty());
    var badLimit = request(key);
    badLimit.withObject("/payload").put("limit", 11);
    var reply = value(adapter, key, badLimit);
    assertEquals("INVALID_REQUEST", reply.path("error").path("code").asString());
    assertFalse(reply.path("error").path("retryable").asBoolean());
    assertTrue(reply.path("payload").isNull());
    var malformed =
        new ConsumerRecord<String, byte[]>(
            PmsSourceReviewAdapter.REQUEST_TOPIC, 0, 0, key, new byte[] {(byte) 0xc0, (byte) 0x80});
    assertTrue(adapter.reply(malformed).isEmpty());
    var duplicate = request(key).toString().replaceFirst("^\\{", "{\"type\":\"ReviewsRequest\",");
    assertTrue(
        adapter
            .reply(
                new ConsumerRecord<>(
                    PmsSourceReviewAdapter.REQUEST_TOPIC,
                    0,
                    0,
                    key,
                    duplicate.getBytes(StandardCharsets.UTF_8)))
            .isEmpty());
    verifyNoInteractions(shard);
  }

  @Test
  void longCommentsProduceShortPageWithCursorWithoutLosingReviews() {
    String comment = "x".repeat(256 * 1024);
    var rows = new ArrayList<PublicReviewRow>();
    for (int i = 0; i < 5; i++) {
      rows.add(row(PROVIDER, UUID.randomUUID(), CREATED.minusSeconds(i), comment));
    }
    String key = PROVIDER.toString();
    var adapter = adapter(Map.of(PROVIDER, List.of(shard(rows))), new Cursors());
    var wire = adapter.reply(record(key, request(key))).orElseThrow().value();
    assertTrue(wire.length < PmsSourceReviewAdapter.MAX_REPLY_BYTES);
    var page = JSON.readTree(wire).path("payload");
    assertEquals(3, page.path("items").size());
    assertTrue(page.path("nextCursor").isString());
    var next = request(key);
    next.withObject("/payload").put("cursor", page.path("nextCursor").asString());
    var continuation = value(adapter, key, next).path("payload");
    assertEquals(2, continuation.path("items").size());
    assertEquals(
        rows.get(3).position().reviewId().toString(),
        continuation.path("items").get(0).path("reviewId").asString());
    assertTrue(continuation.path("nextCursor").isNull());
  }

  private static PmsSourceReviewAdapter adapter(
      Map<UUID, List<ReviewShardRepository>> routes, Cursors cursors) {
    return new PmsSourceReviewAdapter(new PmsSourceReviewFeed(routes, cursors, id -> true), CLOCK);
  }

  private static PublicReviewRow row(UUID provider, UUID id, Instant created, String comment) {
    return new PublicReviewRow(
        provider.toString(),
        new Cursor(created, id),
        new ReviewScores(4, 5, null, null),
        List.of(FeedbackOption.SERVICE_FOOD_DELICIOUS),
        comment,
        UPDATED);
  }

  private static ReviewShardRepository shard(List<PublicReviewRow> rows) {
    var session = mock(ReviewShardRepository.Session.class);
    when(session.publicReviewRows(anyString(), nullable(Cursor.class), anyInt()))
        .thenAnswer(
            call -> {
              String provider = call.getArgument(0);
              Cursor after = call.getArgument(1);
              int size = call.getArgument(2);
              return rows.stream()
                  .filter(
                      row ->
                          row.providerId().equals(provider)
                              && (after == null
                                  || row.position().createdAt().isBefore(after.createdAt())))
                  .limit(size)
                  .toList();
            });
    var shard = mock(ReviewShardRepository.class);
    when(shard.transaction(any()))
        .thenAnswer(
            call ->
                call.<Function<ReviewShardRepository.Session, Object>>getArgument(0)
                    .apply(session));
    return shard;
  }

  private static ObjectNode request(String provider) {
    var request =
        JSON.createObjectNode()
            .put("messageId", UUID.randomUUID().toString())
            .put("correlationId", CORRELATION)
            .put("type", "ReviewsRequest")
            .put("version", 1)
            .put("source", "PMS")
            .put("squadCode", "SQUAD-10")
            .put("sentAt", CREATED.toString())
            .put("replyTo", PmsSourceReviewAdapter.REPLY_TOPIC)
            .put("attempt", 1);
    request.putObject("payload").put("providerId", provider);
    return request;
  }

  private static ConsumerRecord<String, byte[]> record(String key, ObjectNode request) {
    return new ConsumerRecord<>(
        PmsSourceReviewAdapter.REQUEST_TOPIC, 0, 0, key, JSON.writeValueAsBytes(request));
  }

  private static JsonNode value(PmsSourceReviewAdapter adapter, String key, ObjectNode request) {
    return JSON.readTree(adapter.reply(record(key, request)).orElseThrow().value());
  }

  private static final class Cursors implements PmsSourceReviewFeed.Cursors {
    private final Map<String, Cursor> positions = new HashMap<>();

    @Override
    public Optional<Cursor> resolve(UUID provider, String token) {
      return Optional.ofNullable(positions.get(provider + "/" + token));
    }

    @Override
    public UUID issue(UUID provider, Cursor position) {
      UUID token = UUID.randomUUID();
      positions.put(provider + "/" + token, position);
      return token;
    }
  }
}
