package io.roomscanner.customer.reviews.adapters.in.kafka;

import static io.roomscanner.customer.reviews.adapters.in.kafka.PublicReviewFeedKafkaAdapter.*;
import static io.roomscanner.customer.reviews.domain.FeedbackOption.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.PublicReviewFeed;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PublicReviewFeedKafkaAdapterTest {
  private static final UUID PROVIDER = UUID.fromString("ed775348-b577-470b-b13d-5f0491fedcd0");
  private static final String CORRELATION = "f1c58446-983f-4cb1-84b5-7d18b3817611";
  private static final String BODY = "{\"providerId\":\"" + PROVIDER + "\"";
  private static final int WRITE_LIMIT = 256 * 1024;
  private static final int BROKER_BUDGET = 1024 * 1024 - 1024;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void usesTheAgreedPublicFieldsAndCorrelatesTheReply() {
    var feed = mock(PublicReviewFeed.class);
    var item =
        new PublicReviewFeed.Item(
            "Anonymous",
            4,
            "2027-01-01T09:00:00Z",
            "서울",
            Map.of("room", 5),
            List.of(new PublicReviewFeed.Preset("room", "The room was spotless")));
    when(feed.read(eq(PROVIDER), isNull(), eq(1), any(PublicReviewFeed.PageBudget.class)))
        .thenReturn(new PublicReviewFeed.Result(PublicReviewFeed.Status.OK, List.of(item), null));
    var reply =
        new PublicReviewFeedKafkaAdapter(feed, MIN_REPLY_BYTES)
            .reply(request(BODY + ",\"limit\":1}"))
            .orElseThrow();
    assertEquals(REPLY_TOPIC, reply.topic());
    assertEquals(PROVIDER.toString(), reply.key());
    assertEquals(
        CORRELATION,
        new String(reply.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
    var body = JsonMapper.builder().build().readTree(reply.value());
    assertTrue(body.path("nextCursor").isNull());
    assertEquals(3, body.size());
    var review = body.path("items").get(0);
    assertEquals(6, review.size());
    assertEquals("서울", review.path("comment").asString());
    assertEquals("Anonymous", review.path("alias").asString());
    assertEquals(5, review.path("subratings").path("room").asInt());
    assertEquals("room", review.path("presetFeedback").get(0).path("subcategory").asString());
  }

  @Test
  void refusesUntrustedEnvelopeAndMalformedPayloadBeforeAnyRead() {
    var feed = mock(PublicReviewFeed.class);
    var adapter = new PublicReviewFeedKafkaAdapter(feed, MIN_REPLY_BYTES);
    var duplicateHeader = request(BODY + "}");
    header(duplicateHeader, "replyTo", "other-topic");
    assertTrue(adapter.reply(duplicateHeader).isEmpty());
    for (String bad :
        List.of(
            ",\"limit\":11}",
            ",\"limit\":1.5}",
            ",\"limit\":2147483648}",
            ",\"limit\":1,\"limit\":2}",
            ",\"cursor\":\"\"}",
            ",\"cursor\":null}",
            ",\"customerId\":\"private\"}",
            "}{}")) {
      assertTrue(adapter.reply(request(BODY + bad)).isEmpty());
    }
    verifyNoInteractions(feed);
  }

  @Test
  void repliesToUnknownCursorsThroughTheInclusiveRequestBudgetAndChecksTheGrantFirst() {
    String token = "界".repeat(5000);
    String payload = BODY + ",\"limit\":1,\"cursor\":\"" + token + "\"}";
    int budget = payload.getBytes(StandardCharsets.UTF_8).length;
    var cursors = mock(PublicReviewFeed.Cursors.class);
    var shard = mock(ReviewShardRepository.class);
    var granted = new PublicReviewFeed(Map.of(PROVIDER, List.of(shard)), cursors);
    var denied = new PublicReviewFeed(Map.of(), cursors);
    var request = request(payload);

    var forbidden =
        new PublicReviewFeedKafkaAdapter(denied, budget, MIN_REPLY_BYTES)
            .reply(request)
            .orElseThrow();
    assertEquals(
        "{\"status\":\"FORBIDDEN\"}", new String(forbidden.value(), StandardCharsets.UTF_8));
    verifyNoInteractions(cursors, shard);

    var adapter = new PublicReviewFeedKafkaAdapter(granted, budget, MIN_REPLY_BYTES);
    assertTrue(adapter.reply(request(payload + " ")).isEmpty());
    verifyNoInteractions(cursors, shard);
    when(cursors.resolve(PROVIDER, token)).thenReturn(Optional.empty());
    var reply = adapter.reply(request).orElseThrow();
    assertEquals(
        "{\"status\":\"INVALID_CURSOR\"}", new String(reply.value(), StandardCharsets.UTF_8));
    assertEquals(
        CORRELATION,
        new String(reply.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
    verify(cursors).resolve(PROVIDER, token);
    verifyNoInteractions(shard);
  }

  @Test
  void refusesRequestLimitsOutsideTheSupportedParserRange() {
    var feed = mock(PublicReviewFeed.class);
    assertThrows(
        IllegalArgumentException.class,
        () -> new PublicReviewFeedKafkaAdapter(feed, 0, MIN_REPLY_BYTES));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PublicReviewFeedKafkaAdapter(feed, Integer.MAX_VALUE, MIN_REPLY_BYTES));
  }

  @Test
  void followsByteLimitedDefaultPagesWithoutSkippingDuplicatingOrTruncatingLegalReviews() {
    var reserved = "/" + (char) 34 + (char) 92 + (char) 1;
    var comments =
        IntStream.range(0, 10)
            .mapToObj(index -> index + "界".repeat(40_000) + "😀" + reserved)
            .toList();
    comments.forEach(comment -> assertTrue(writePayloadBytes(comment) <= WRITE_LIMIT));
    var cursors = new MemoryCursors();
    var adapter = new PublicReviewFeedKafkaAdapter(feed(comments, cursors), BROKER_BUDGET);
    var received = new ArrayList<String>();
    String cursor = null;
    for (int pageNumber = 0; pageNumber < comments.size(); pageNumber++) {
      byte[] bytes = readPage(adapter, cursor);
      assertTrue(bytes.length <= BROKER_BUDGET);
      var page = JSON.readTree(bytes);
      assertEquals("OK", page.path("status").asString());
      var items = page.get("items");
      assertFalse(items.isEmpty());
      if (pageNumber == 0) assertEquals(8, items.size());
      items.forEach(item -> received.add(item.path("comment").asString()));
      if (page.get("nextCursor").isNull()) {
        assertEquals(comments, received);
        assertEquals(1, cursors.positions.size());
        return;
      }
      cursor = page.get("nextCursor").asString();
    }
    fail("Expected byte-limited paging to finish");
  }

  @Test
  void acceptsAnExactBatchBudgetAndMovesItsLastItemToTheNextPageOneByteBelowIt() {
    var comments = List.of("界".repeat(50_000), "水".repeat(50_000));
    var cursors = new MemoryCursors();
    var feed = feed(comments, cursors);
    int fullBytes = readPage(new PublicReviewFeedKafkaAdapter(feed, BROKER_BUDGET), null).length;
    byte[] exact = readPage(new PublicReviewFeedKafkaAdapter(feed, fullBytes), null);
    assertEquals(fullBytes, exact.length);
    assertEquals(2, JSON.readTree(exact).get("items").size());
    assertTrue(JSON.readTree(exact).get("nextCursor").isNull());

    var oneByteShort = new PublicReviewFeedKafkaAdapter(feed, fullBytes - 1);
    var first = JSON.readTree(readPage(oneByteShort, null));
    assertEquals(1, first.get("items").size());
    assertEquals(comments.getFirst(), first.get("items").get(0).get("comment").asString());
    var next = JSON.readTree(readPage(oneByteShort, first.get("nextCursor").asString()));
    assertEquals(comments.getLast(), next.get("items").get(0).get("comment").asString());
    assertTrue(next.get("nextCursor").isNull());
  }

  @Test
  void minimumBudgetCarriesAFullSizeWriteWithSupplementaryTextEscapesPresetsAndCursor() {
    String seed = "😀".repeat(65_000) + "/" + (char) 34 + (char) 92 + (char) 1;
    String comment = seed + "z".repeat(WRITE_LIMIT - writePayloadBytes(seed));
    assertEquals(WRITE_LIMIT, writePayloadBytes(comment));
    var feed = feed(List.of(comment, comment), new MemoryCursors());
    assertThrows(
        IllegalArgumentException.class,
        () -> new PublicReviewFeedKafkaAdapter(feed, MIN_REPLY_BYTES - 1));
    var page =
        JSON.readTree(readPage(new PublicReviewFeedKafkaAdapter(feed, MIN_REPLY_BYTES), null));
    assertEquals("OK", page.path("status").asString());
    assertEquals(1, page.get("items").size());
    assertEquals(comment, page.get("items").get(0).get("comment").asString());
    assertEquals(6, page.get("items").get(0).get("presetFeedback").size());
    assertEquals(36, page.get("nextCursor").asString().length());
  }

  @Test
  void singleStoredReviewAtTheWireLimitFitsAndOneByteBelowReturnsUnavailableWithoutACursor() {
    String comment = "a".repeat(MIN_REPLY_BYTES);
    var cursors = new MemoryCursors();
    var feed = feed(List.of(comment, "Older review"), cursors);
    int budgetForOne =
        readPage(
                    new PublicReviewFeedKafkaAdapter(
                        feed(List.of(comment), new MemoryCursors()), BROKER_BUDGET),
                    null)
                .length
            + 34; // A JSON string with a UUID uses 34 bytes more than null.
    var unavailable = readPage(new PublicReviewFeedKafkaAdapter(feed, budgetForOne - 1), null);
    assertEquals("{\"status\":\"UNAVAILABLE\"}", new String(unavailable, StandardCharsets.UTF_8));
    assertTrue(cursors.positions.isEmpty());
    byte[] exact = readPage(new PublicReviewFeedKafkaAdapter(feed, budgetForOne), null);
    assertEquals(budgetForOne, exact.length);
    var page = JSON.readTree(exact);
    assertEquals(comment, page.get("items").get(0).get("comment").asString());
    assertFalse(page.get("nextCursor").isNull());
  }

  private static int writePayloadBytes(String comment) {
    return JSON.writeValueAsString(
            JSON.createObjectNode().put("overall", 4).put("comment", comment))
        .getBytes(StandardCharsets.UTF_8)
        .length;
  }

  private static byte[] readPage(PublicReviewFeedKafkaAdapter adapter, String cursor) {
    String suffix = cursor == null ? "}" : ",\"cursor\":\"" + cursor + "\"}";
    return adapter.reply(request(BODY + suffix)).orElseThrow().value();
  }

  private static PublicReviewFeed feed(List<String> comments, MemoryCursors cursors) {
    var newest = Instant.parse("2027-01-01T09:00:00Z");
    var rows =
        IntStream.range(0, comments.size())
            .mapToObj(
                index ->
                    new PublicReviewRow(
                        PROVIDER.toString(),
                        new Cursor(newest.minusSeconds(index), UUID.randomUUID()),
                        new ReviewScores(4, 5, 5, 5),
                        List.of(
                            SERVICE_FOOD_DELICIOUS,
                            SERVICE_CONVENIENT,
                            STAFF_WELCOMING,
                            STAFF_HELPFUL,
                            ROOM_CLEAN,
                            ROOM_COMFORTABLE),
                        comments.get(index),
                        newest.minusSeconds(index)))
            .toList();
    var session = mock(ReviewShardRepository.Session.class);
    when(session.publicReviewRows(eq(PROVIDER.toString()), nullable(Cursor.class), anyInt()))
        .thenAnswer(
            call -> {
              Cursor after = call.getArgument(1);
              int limit = call.getArgument(2);
              return rows.stream()
                  .filter(
                      row ->
                          after == null || row.position().createdAt().isBefore(after.createdAt()))
                  .limit(limit)
                  .toList();
            });
    var shard = mock(ReviewShardRepository.class);
    when(shard.transaction(any()))
        .thenAnswer(
            call ->
                call.<Function<ReviewShardRepository.Session, Object>>getArgument(0)
                    .apply(session));
    return new PublicReviewFeed(Map.of(PROVIDER, List.of(shard)), cursors);
  }

  private static final class MemoryCursors implements PublicReviewFeed.Cursors {
    private final Map<UUID, Cursor> positions = new HashMap<>();

    @Override
    public Optional<Cursor> resolve(UUID provider, String token) {
      return Optional.ofNullable(positions.get(UUID.fromString(token)));
    }

    @Override
    public UUID issue(UUID provider, Cursor position) {
      UUID token = UUID.randomUUID();
      positions.put(token, position);
      return token;
    }
  }

  private static ConsumerRecord<String, byte[]> request(String payload) {
    var record =
        new ConsumerRecord<>(
            REQUEST_TOPIC, 0, 0, PROVIDER.toString(), payload.getBytes(StandardCharsets.UTF_8));
    header(record, "replyTo", REPLY_TOPIC);
    header(record, "correlationId", CORRELATION);
    header(record, "sentAt", "2027-01-01T09:00:00Z");
    header(record, "idempotencyKey", "0123456789abcdef");
    return record;
  }

  private static void header(ConsumerRecord<String, byte[]> record, String name, String value) {
    record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
  }
}
