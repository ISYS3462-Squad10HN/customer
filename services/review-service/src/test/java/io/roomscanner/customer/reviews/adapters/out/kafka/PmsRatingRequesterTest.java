package io.roomscanner.customer.reviews.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import io.roomscanner.customer.reviews.adapters.out.kafka.PmsRatingRequester.ErrorCode;
import io.roomscanner.customer.reviews.adapters.out.kafka.PmsRatingRequester.Reply;
import io.roomscanner.customer.reviews.adapters.out.kafka.PmsRatingRequester.Squad;
import io.roomscanner.customer.reviews.application.EphemeralHotelReviewCursors;
import io.roomscanner.customer.reviews.application.HotelReviewPages;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Source;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Status;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PmsRatingRequesterTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
  private static final PmsRatingRequester REQUESTER =
      new PmsRatingRequester(Squad.SQUAD_10, Clock.fixed(NOW, ZoneOffset.UTC));
  private static final UUID HOTEL = UUID.fromString("0e8c4a62-7b1d-4f93-a5c6-3d2e9b8f1a47");
  private static final UUID SECOND = UUID.fromString("9a3f6d18-c4e2-4b70-8d15-6f1b7e0c3a92");
  private static final UUID THIRD = UUID.fromString("5e2a8c4f-9b1d-4e7a-b3c6-8f0d2a5e9c17");
  private static final String CITY = "JP-TYO";
  private static final String UPSTREAM = "opaque-partner-token";

  @Test
  void readsOwnSharedSummaryThroughTheCodecAndNeverDispatchesForUnsharedOrForeignHotels() {
    var calls = new AtomicInteger();
    var reader =
        new PmsPartnerSummaryReader(
            REQUESTER,
            (q, deadline) -> {
              assertEquals(Duration.ofSeconds(5), deadline);
              var envelope = reply(q, "PartnerRatingSummaries");
              var payload = envelope.putObject("payload");
              var rows = payload.putArray("summaries");
              if (calls.getAndIncrement() == 0)
                addSummary(rows.addObject(), HOTEL, "SQUAD-9", new BigDecimal("4.8"), 5, NOW);
              payload.putArray("missingSources");
              return q.accept(record(q, JSON.writeValueAsBytes(envelope)));
            });
    assertTrue(reader.read(new Hotel(HOTEL, CITY, "SQUAD-10", false)).isEmpty());
    assertTrue(reader.read(new Hotel(HOTEL, CITY, "SQUAD-9", true)).isEmpty());
    assertEquals(0, calls.get());
    var owned = new Hotel(HOTEL, CITY, "SQUAD-10", true);
    var result = reader.read(owned).orElseThrow();
    assertEquals("SQUAD-9", result.squad());
    assertEquals(new BigDecimal("4.8"), result.overallAverage());
    assertTrue(reader.read(owned).isEmpty());
    assertTrue(
        new PmsPartnerSummaryReader(REQUESTER, (q, deadline) -> Optional.empty())
            .read(owned)
            .isEmpty());
  }

  @Test
  void distinguishesRemoteReviewFailuresAndNeverReadsWithoutConfirmedSharing() {
    var code = new java.util.concurrent.atomic.AtomicReference<>(ErrorCode.INVALID_CURSOR);
    var calls = new AtomicInteger();
    var reader =
        new PmsPartnerReviewReader(
            REQUESTER,
            Squad.SQUAD_9,
            (q, deadline) -> {
              calls.incrementAndGet();
              return Optional.of(new Reply.Error<>(code.get()));
            },
            (hotel, source, raw) -> Optional.empty());
    var hotel = new Hotel(HOTEL, CITY, "SQUAD-4", true);
    assertEquals(
        Status.NOT_SHARED,
        reader.read(new Hotel(HOTEL, CITY, "SQUAD-4", false), 10, null).status());
    assertEquals(Status.INVALID_CURSOR, reader.read(hotel, 10, () -> 64).status());
    assertEquals(0, calls.get());
    assertEquals(Status.INVALID_CURSOR, reader.read(hotel, 10, null).status());
    code.set(ErrorCode.PROVIDER_NOT_FOUND);
    assertEquals(Status.NOT_SHARED, reader.read(hotel, 10, null).status());
    code.set(ErrorCode.RATING_SOURCE_UNAVAILABLE);
    assertEquals(Status.UNAVAILABLE, reader.read(hotel, 10, null).status());
  }

  @Test
  void writesSeparateTopicKeysAndStableCorrelationOnResend() {
    var summary = REQUESTER.ownProviderSummaries(List.of(HOTEL, SECOND));
    var first = summary.send(1);
    var second = summary.send(2);
    var a = JSON.readTree(first.value());
    var b = JSON.readTree(second.value());
    assertEquals(PmsRatingRequester.SUMMARIES_REQUEST, first.topic());
    assertEquals(PmsRatingRequester.SUMMARIES_REPLY, a.path("replyTo").stringValue());
    assertEquals("SQUAD-10", a.path("squadCode").stringValue());
    assertEquals("CP", a.path("source").stringValue());
    assertEquals(1, a.path("version").intValue());
    assertEquals(first.key(), a.path("correlationId").stringValue());
    assertEquals(first.key(), second.key());
    assertEquals(a.path("correlationId"), b.path("correlationId"));
    assertNotEquals(a.path("messageId"), b.path("messageId"));
    assertEquals(2, b.path("attempt").intValue());
    assertEquals(HOTEL.toString(), b.path("payload").path("providerIds").path(0).stringValue());
    assertEquals(SECOND.toString(), b.path("payload").path("providerIds").path(1).stringValue());
    assertThrows(IllegalArgumentException.class, () -> summary.send(5));
    assertThrows(
        IllegalArgumentException.class,
        () -> REQUESTER.ownProviderSummaries(List.of(HOTEL, HOTEL)));

    var reviews = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, null).send(1);
    assertEquals(PmsRatingRequester.REVIEWS_REQUEST, reviews.topic());
    assertEquals(HOTEL.toString(), reviews.key());
    var body = JSON.readTree(reviews.value());
    assertEquals("SQUAD-9", body.path("payload").path("partnerSquadCode").stringValue());
    assertFalse(body.path("payload").has("cursor"));
    assertThrows(
        IllegalArgumentException.class,
        () -> REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_10, 10, null));
  }

  @Test
  void readsVerifiedZeroPreservesExactAsOfAndDoesNotCreateRowsForAnOmittedProvider() {
    var request = REQUESTER.ownProviderSummaries(List.of(HOTEL, SECOND, THIRD));
    var envelope = reply(request, "PartnerRatingSummaries");
    var payload = envelope.putObject("payload");
    var rows = payload.putArray("summaries");
    addSummary(rows.addObject(), HOTEL, "SQUAD-9", null, 0, NOW.minus(Duration.ofHours(24)));
    addSummary(
        rows.addObject(),
        SECOND,
        "SQUAD-9",
        new BigDecimal("4.6"),
        30,
        NOW.minus(Duration.ofHours(24)).minusNanos(1));
    payload.putArray("missingSources");
    var result = success(request, envelope);
    var verified = result.summaries().getFirst();
    assertEquals(0L, verified.reviewCount());
    assertNull(verified.overallAverage());
    assertEquals(NOW.minus(Duration.ofHours(24)), verified.asOf());
    assertEquals(
        Set.of(new PmsRatingRequester.Source(SECOND, Squad.SQUAD_9)), result.missingSources());
    assertFalse(
        result.missingSources().contains(new PmsRatingRequester.Source(THIRD, Squad.SQUAD_9)));
  }

  @Test
  void rejectsOwnSourceUnrequestedProviderFutureAndOverlappingMissingRows() {
    var q = REQUESTER.ownProviderSummaries(List.of(HOTEL));
    var envelope = reply(q, "PartnerRatingSummaries");
    var payload = envelope.putObject("payload");
    var row = payload.putArray("summaries").addObject();
    var absent = payload.putArray("missingSources");
    addSummary(row, HOTEL, "SQUAD-10", new BigDecimal("4.6"), 30, NOW);
    assertNotAccepted(q, envelope);
    addSummary(row, SECOND, "SQUAD-9", new BigDecimal("4.6"), 30, NOW);
    assertNotAccepted(q, envelope);
    addSummary(row, HOTEL, "SQUAD-9", new BigDecimal("4.6"), 30, NOW.plusNanos(1));
    assertNotAccepted(q, envelope);
    addSummary(row, HOTEL, "SQUAD-9", new BigDecimal("5.000000000000000000001"), 30, NOW);
    assertNotAccepted(q, envelope);
    addSummary(row, HOTEL, "SQUAD-9", new BigDecimal("4.6"), 30, NOW);
    assertEquals(
        new BigDecimal("4.6"), success(q, envelope).summaries().getFirst().overallAverage());
    absent.addObject().put("providerId", HOTEL.toString()).put("partnerSquadCode", "SQUAD-9");
    assertNotAccepted(q, envelope);
  }

  @Test
  void readsPresetOnlyPageWithOpaqueContinuationAndChecksScopeAndRequester() {
    var request = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, null);
    var envelope = reviewPage(request, UPSTREAM);
    var page = success(request, envelope);
    var review = page.items().getFirst();
    assertNull(review.comment());
    assertEquals("<b>Literal text</b>", review.presetFeedback().getFirst().label());
    assertEquals(1, review.subcategoryScores().size());
    assertFalse(review.toString().contains("Literal text"));
    assertFalse(page.next().toString().contains(UPSTREAM));
    var next = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, page.next());
    var body = JSON.readTree(next.send(1).value());
    assertEquals(UPSTREAM, body.path("payload").path("cursor").stringValue());
    assertThrows(
        IllegalArgumentException.class,
        () -> REQUESTER.partnerReviews(SECOND, Squad.SQUAD_9, 10, page.next()));
    var other = new PmsRatingRequester(Squad.SQUAD_9, Clock.fixed(NOW, ZoneOffset.UTC));
    assertThrows(
        IllegalArgumentException.class,
        () -> other.partnerReviews(HOTEL, Squad.SQUAD_10, 10, page.next()));
  }

  @Test
  void rejectsMalformedAndMisroutedReviewsRatherThanReturningAnEmptyPage() {
    var request = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, null);
    var envelope = reviewPage(request, null);
    var bytes = JSON.writeValueAsBytes(envelope);
    assertTrue(
        request
            .accept(new ConsumerRecord<>(request.replyTopic(), 0, 0L, SECOND.toString(), bytes))
            .isEmpty());
    assertTrue(
        request
            .accept(
                new ConsumerRecord<>(
                    PmsRatingRequester.SUMMARIES_REPLY, 0, 0L, HOTEL.toString(), bytes))
            .isEmpty());
    assertTrue(request.accept(record(request, new byte[] {(byte) 0xc3, 0x28})).isEmpty());
    assertTrue(request.accept(record(request, new byte[1_048_577])).isEmpty());
    assertTrue(
        request
            .accept(record(request, (new String(bytes, UTF_8) + " {}").getBytes(UTF_8)))
            .isEmpty());
    assertTrue(
        request
            .accept(
                record(
                    request,
                    ("{\"version\":1," + new String(bytes, UTF_8).substring(1)).getBytes(UTF_8)))
            .isEmpty());
    envelope.put("squadCode", "SQUAD-9");
    assertNotAccepted(request, envelope);
    envelope.put("squadCode", "SQUAD-10");
    envelope.put("source", "CP");
    assertNotAccepted(request, envelope);
    envelope.put("source", "PMS");
    envelope.put("correlationId", UUID.randomUUID().toString());
    assertNotAccepted(request, envelope);

    envelope = reviewPage(request, null);
    var items = envelope.path("payload").path("items").asArray();
    items.path(0).asObject().put("customerId", UUID.randomUUID().toString());
    assertNotAccepted(request, envelope);
    items.path(0).asObject().remove("customerId");
    items.add(items.path(0).deepCopy());
    assertNotAccepted(request, envelope);
  }

  @Test
  void rejectsContinuationsThatCannotProgressOrBeResent() {
    var request = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, null);
    var noProgress = reviewPage(request, UPSTREAM);
    noProgress.path("payload").asObject().putArray("items");
    assertNotAccepted(request, noProgress);
    assertNotAccepted(request, reviewPage(request, "x".repeat(65_000)));
    var page = success(request, reviewPage(request, UPSTREAM));
    var next = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, page.next());
    assertNotAccepted(next, reviewPage(next, null));
  }

  @Test
  void acceptsOnlyRecognizedErrorsAndCorrectUnavailableSource() {
    var request = REQUESTER.partnerReviews(HOTEL, Squad.SQUAD_9, 10, null);
    var envelope = reply(request, "PublicReviewPage").put("status", "ERROR").putNull("payload");
    var error = envelope.putObject("error");
    error
        .put("code", "RATING_SOURCE_UNAVAILABLE")
        .put("message", "private detail")
        .put("retryable", true);
    error.putObject("details").put("partnerSquadCode", "SQUAD-10");
    assertNotAccepted(request, envelope);
    error.path("details").asObject().put("partnerSquadCode", "SQUAD-9");
    var received = request.accept(record(request, JSON.writeValueAsBytes(envelope))).orElseThrow();
    assertEquals(new Reply.Error<>(ErrorCode.RATING_SOURCE_UNAVAILABLE), received);
    assertFalse(received.toString().contains("private detail"));
    error.put("retryable", false);
    assertNotAccepted(request, envelope);
    error.put("code", "INVALID_CURSOR");
    assertEquals(
        new Reply.Error<>(ErrorCode.INVALID_CURSOR),
        request.accept(record(request, JSON.writeValueAsBytes(envelope))).orElseThrow());
  }

  @Test
  void composesOnlyRequestedSourceAndWrapsPartnerCursorWithoutLeakingWireFields() {
    var brokerCalls = new AtomicInteger();
    var localCalls = new AtomicInteger();
    var partner =
        new PmsPartnerReviewReader(
            REQUESTER,
            Squad.SQUAD_9,
            (q, deadline) -> {
              assertEquals(Duration.ofSeconds(10), deadline);
              int call = brokerCalls.getAndIncrement();
              var sent = JSON.readTree(q.send(1).value()).path("payload");
              if (call == 0) {
                assertFalse(sent.has("cursor"));
                return q.accept(record(q, JSON.writeValueAsBytes(reviewPage(q, UPSTREAM))));
              }
              if (call == 1) {
                assertEquals(UPSTREAM, sent.path("cursor").stringValue());
                var older = reviewPage(q, null);
                older
                    .path("payload")
                    .path("items")
                    .path(0)
                    .asObject()
                    .put("createdAt", "2026-12-23T18:40:00Z")
                    .put("reviewId", "0e8c4a62-7b1d-4f93-a5c6-3d2e9b8f1a47");
                return q.accept(record(q, JSON.writeValueAsBytes(older)));
              }
              return Optional.empty();
            },
            (hotel, source, raw) -> Optional.of(THIRD));
    var service =
        new HotelReviewPages(
            (id, city) -> Optional.of(new Hotel(id, city, "SQUAD-4", true)),
            (hotel, limit, after) -> {
              localCalls.incrementAndGet();
              return new HotelReviewPages.Result(Status.AVAILABLE, List.of(), null);
            },
            partner,
            new EphemeralHotelReviewCursors(2, Duration.ofMinutes(1)));
    var first = service.read(HOTEL, CITY, Source.PARTNER, 10, null);
    assertEquals(Status.AVAILABLE, first.status());
    assertNotNull(first.nextCursor());
    var serialized = JSON.writeValueAsString(first);
    assertFalse(serialized.contains(UPSTREAM));
    assertFalse(serialized.contains("b74d1e3a-6c2f-4a85-9e0b-1d7f3c8a5e62"));
    assertFalse(serialized.contains("ownerSquad"));
    assertEquals(THIRD, first.items().getFirst().reviewId());
    assertEquals("2026-12-24T18:40:00Z", first.items().getFirst().updatedAt());
    assertEquals(
        Status.INVALID_CURSOR,
        service.read(HOTEL, CITY, Source.LOCAL, 10, first.nextCursor()).status());
    assertEquals(
        Status.INVALID_CURSOR,
        service.read(HOTEL, "KR-SEL", Source.PARTNER, 10, first.nextCursor()).status());
    assertEquals(
        Status.AVAILABLE,
        service.read(HOTEL, CITY, Source.PARTNER, 10, first.nextCursor()).status());
    assertEquals(Status.UNAVAILABLE, service.read(HOTEL, CITY, Source.PARTNER, 10, null).status());
    assertEquals(0, localCalls.get());
    assertEquals(3, brokerCalls.get());
    assertEquals(Status.AVAILABLE, service.read(HOTEL, CITY, Source.LOCAL, 10, null).status());
    assertEquals(1, localCalls.get());
  }

  private static ObjectNode reply(PmsRatingRequester.Request<?> q, String type) {
    var sent = JSON.readTree(q.send(1).value());
    return JSON.createObjectNode()
        .put("messageId", UUID.randomUUID().toString())
        .put("correlationId", sent.path("correlationId").stringValue())
        .put("type", type)
        .put("version", 1)
        .put("source", "PMS")
        .put("squadCode", "SQUAD-10")
        .put("sentAt", NOW.toString())
        .put("status", "OK");
  }

  private static ObjectNode reviewPage(PmsRatingRequester.ReviewRequest request, String cursor) {
    var envelope = reply(request, "PublicReviewPage");
    var payload = envelope.putObject("payload");
    var row =
        payload
            .putArray("items")
            .addObject()
            .put("reviewId", "b74d1e3a-6c2f-4a85-9e0b-1d7f3c8a5e62")
            .put("overall", 4)
            .putNull("comment")
            .put("reviewerName", "Anonymous")
            .put("createdAt", "2026-12-24T18:40:00Z")
            .put("updatedAt", "2026-12-24T18:40:00Z");
    row.putObject("subcategoryScores").put("SERVICE", 5);
    row.putArray("presetFeedback")
        .addObject()
        .put("subcategory", "SERVICE")
        .put("label", "<b>Literal text</b>");
    if (cursor == null) payload.putNull("nextCursor");
    else payload.put("nextCursor", cursor);
    return envelope;
  }

  private static void addSummary(
      ObjectNode row, UUID provider, String squad, BigDecimal average, long count, Instant asOf) {
    row.put("providerId", provider.toString())
        .put("partnerSquadCode", squad)
        .put("reviewCount", count)
        .put("asOf", asOf.toString());
    if (average == null) row.putNull("overallAverage");
    else row.put("overallAverage", average);
  }

  private static ConsumerRecord<String, byte[]> record(
      PmsRatingRequester.Request<?> request, byte[] body) {
    return new ConsumerRecord<>(request.replyTopic(), 0, 0L, request.send(1).key(), body);
  }

  private static void assertNotAccepted(
      PmsRatingRequester.Request<?> request, ObjectNode envelope) {
    assertTrue(request.accept(record(request, JSON.writeValueAsBytes(envelope))).isEmpty());
  }

  private static <T> T success(PmsRatingRequester.Request<T> request, ObjectNode envelope) {
    var reply = request.accept(record(request, JSON.writeValueAsBytes(envelope))).orElseThrow();
    return switch (reply) {
      case Reply.Success<T>(var value) -> value;
      case Reply.Error<T>(var code) -> throw new AssertionError(code);
    };
  }
}
