package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Scope;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Source;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Status;
import io.roomscanner.customer.reviews.application.HotelReviewPages.StoredPosition;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class HotelReviewPagesTest {
  private static final UUID ID = UUID.fromString("0e8c4a62-7b1d-4f93-a5c6-3d2e9b8f1a47");
  private static final UUID PUBLIC_ID = UUID.fromString("9a3f6d18-c4e2-4b70-8d15-6f1b7e0c3a92");
  private static final UUID A = UUID.fromString("f1111111-1111-4111-8111-111111111111");
  private static final UUID B = UUID.fromString("01111111-1111-4111-8111-111111111111");
  private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String CITY = "JP-TYO";
  private static final Hotel SHARED = new Hotel(ID, CITY, "SQUAD-10", true);
  private static final Hotel UNSHARED = new Hotel(ID, CITY, "SQUAD-10", false);
  private static final Instant CREATED = NOW.minus(Duration.ofHours(2));
  private static final Instant EDITED = NOW.minus(Duration.ofHours(1));

  @Test
  void missingWithdrawnAndMismatchedHotelsNeverCallSources() {
    var local = mock(HotelReviewPages.Reader.class);
    var partner = mock(HotelReviewPages.Reader.class);
    var cursors = mock(HotelReviewPages.Cursors.class);
    var missing = new HotelReviewPages((id, city) -> Optional.empty(), local, partner, cursors);
    assertEquals(Status.NOT_FOUND, missing.read(ID, CITY, Source.PARTNER, 10, null).status());
    var withdrawn =
        new HotelReviewPages((id, city) -> Optional.of(UNSHARED), local, partner, cursors);
    assertEquals(Status.NOT_SHARED, withdrawn.read(ID, CITY, Source.PARTNER, 10, null).status());
    var mismatched =
        new HotelReviewPages((id, city) -> Optional.of(SHARED), local, partner, cursors);
    assertEquals(
        Status.UNAVAILABLE, mismatched.read(ID, "KR-SEL", Source.LOCAL, 10, null).status());
    verifyNoInteractions(local, partner, cursors);
  }

  @Test
  void cursorExpiresAtBoundaryAndNeverCrossesProviderMarketOwnerOrSource() {
    var nano = new AtomicLong(100);
    var cursors = new EphemeralHotelReviewCursors(2, Duration.ofNanos(10), nano::get);
    var position = new StoredPosition(new Scope(ID, CITY, "SQUAD-10", Source.LOCAL), () -> 64);
    UUID token = cursors.issue(position);
    var local = mock(HotelReviewPages.Reader.class);
    var partner = mock(HotelReviewPages.Reader.class);
    var moved =
        new HotelReviewPages(
            (id, city) -> Optional.of(new Hotel(id, city, "SQUAD-9", true)),
            local,
            partner,
            cursors);
    assertEquals(Status.INVALID_CURSOR, moved.read(ID, CITY, Source.LOCAL, 10, token).status());
    var service =
        new HotelReviewPages(
            (id, city) -> Optional.of(new Hotel(id, city, "SQUAD-10", true)),
            local,
            partner,
            cursors);
    assertEquals(Status.INVALID_CURSOR, service.read(ID, CITY, Source.PARTNER, 10, token).status());
    assertEquals(
        Status.INVALID_CURSOR, service.read(ID, "KR-SEL", Source.LOCAL, 10, token).status());
    assertEquals(
        Status.INVALID_CURSOR, service.read(PUBLIC_ID, CITY, Source.LOCAL, 10, token).status());
    nano.set(109);
    assertEquals(Optional.of(position), cursors.resolve(token));
    nano.set(110);
    assertEquals(Status.INVALID_CURSOR, service.read(ID, CITY, Source.LOCAL, 10, token).status());
    verifyNoInteractions(local, partner);
  }

  @Test
  void boundsBothEntryCountAndRetainedContinuationBytes() {
    var cursors = new EphemeralHotelReviewCursors(2, Duration.ofSeconds(30));
    var scope = new Scope(ID, CITY, "SQUAD-10", Source.LOCAL);
    UUID a = cursors.issue(new StoredPosition(scope, () -> 64));
    UUID b = cursors.issue(new StoredPosition(scope, () -> 64));
    UUID c = cursors.issue(new StoredPosition(scope, () -> 64));
    assertTrue(cursors.resolve(a).isEmpty());
    assertTrue(cursors.resolve(b).isPresent());
    assertTrue(cursors.resolve(c).isPresent());
    UUID large = cursors.issue(new StoredPosition(scope, () -> 2 * 1024 * 1024));
    assertTrue(cursors.resolve(b).isEmpty());
    assertTrue(cursors.resolve(c).isEmpty());
    assertTrue(cursors.resolve(large).isPresent());
    assertThrows(
        IllegalArgumentException.class,
        () -> cursors.issue(new StoredPosition(scope, () -> 2 * 1024 * 1024 + 1)));
  }

  @Test
  void localPagesUseVerifiedActiveRowsAndNeverExposePrivateRowKey() {
    var first = new Cursor(CREATED, A);
    var second = new Cursor(CREATED, B);
    var left = mock(ReviewShardRepository.Session.class);
    var right = mock(ReviewShardRepository.Session.class);
    when(left.publicReviewRows(ID.toString(), null, 2))
        .thenReturn(List.of(row(second, "older tie")));
    when(right.publicReviewRows(ID.toString(), null, 2)).thenReturn(List.of(row(first, null)));
    when(left.publicReviewRows(ID.toString(), first, 2)).thenReturn(List.of(row(second, "edited")));
    var local =
        new LocalHotelReviewReader(
            hotel -> Optional.of(List.of(shard(left), shard(right))),
            (hotel, source, raw) -> Optional.of(PUBLIC_ID));
    var a = local.read(SHARED, 1, null);
    assertEquals(Status.AVAILABLE, a.status());
    assertEquals(PUBLIC_ID, a.items().getFirst().reviewId());
    assertNull(a.items().getFirst().comment());
    assertEquals(EDITED.toString(), a.items().getFirst().updatedAt());
    assertEquals("ROOM", a.items().getFirst().presetFeedback().getFirst().subcategory());
    assertNotNull(a.next());
    assertFalse(a.next().toString().contains(A.toString()));
    var b = local.read(SHARED, 1, a.next());
    assertEquals("edited", b.items().getFirst().comment());
    assertNull(b.next());

    var unsafeIdentity =
        new LocalHotelReviewReader(
            hotel -> Optional.of(List.of(shard(left), shard(right))),
            (hotel, source, raw) -> Optional.of(raw));
    assertEquals(Status.UNAVAILABLE, unsafeIdentity.read(SHARED, 1, null).status());
    var noRoute =
        new LocalHotelReviewReader(hotel -> Optional.empty(), (h, s, id) -> Optional.empty());
    assertEquals(Status.UNAVAILABLE, noRoute.read(SHARED, 1, null).status());
    when(right.publicReviewRows(ID.toString(), null, 2))
        .thenThrow(new IllegalStateException("shard down"));
    assertEquals(Status.UNAVAILABLE, local.read(SHARED, 1, null).status());
  }

  @Test
  void malformedLegacyLocalReviewFailsClosedWithoutIssuingContinuation() {
    var primary = mock(ReviewShardRepository.Session.class);
    var cursor = new Cursor(CREATED, A);
    var malformed = row(cursor, "word ".repeat(1_001));
    when(primary.publicReviewRows(ID.toString(), null, 2))
        .thenReturn(List.of(malformed, row(new Cursor(CREATED, B), null)));
    var local =
        new LocalHotelReviewReader(
            hotel -> Optional.of(List.of(shard(primary))), (h, s, raw) -> Optional.of(PUBLIC_ID));
    var cursors = mock(HotelReviewPages.Cursors.class);
    var partner = mock(HotelReviewPages.Reader.class);
    var page =
        new HotelReviewPages((id, city) -> Optional.of(SHARED), local, partner, cursors)
            .read(ID, CITY, Source.LOCAL, 1, null);
    assertEquals(Status.UNAVAILABLE, page.status());
    assertTrue(page.items().isEmpty());
    assertNull(page.nextCursor());
    verifyNoInteractions(cursors, partner);

    var invalidFeedback =
        new PublicReviewRow(
            ID.toString(),
            cursor,
            new ReviewScores(4, null, null, 1),
            List.of(FeedbackOption.ROOM_CLEAN),
            null,
            EDITED);
    when(primary.publicReviewRows(ID.toString(), null, 2))
        .thenReturn(List.of(invalidFeedback));
    assertEquals(Status.UNAVAILABLE, local.read(SHARED, 1, null).status());
  }

  @Test
  void pmsSourceReviewDiagnosticsDoNotExposeContentOrCursor() {
    var item =
        new PmsSourceReviewFeed.Item(
            A, 4, java.util.Map.of(), List.of(), "private review marker", CREATED, EDITED);
    var page =
        new PmsSourceReviewFeed.Result(
            PublicReviewFeed.Status.OK, List.of(item), "opaque continuation marker");
    assertEquals("PmsSourceReviewItem[redacted]", item.toString());
    assertEquals("PmsSourceReviewResult[status=OK]", page.toString());
  }

  @Test
  void localSummaryUsesAllVerifiedRowsAndKeepsFailureDistinctFromZero() {
    var primary = mock(ReviewShardRepository.Session.class);
    var repository = shard(primary);
    var summary =
        new LocalOwnHotelSummary("SQUAD-10", CLOCK, h -> Optional.of(List.of(repository)));
    assertEquals(0L, summary.read(SHARED).orElseThrow().reviewCount());
    when(primary.ratingRows(ID.toString()))
        .thenReturn(
            List.of(
                new io.roomscanner.customer.reviews.domain.RatingInput.Row(
                    A,
                    ID.toString(),
                    new ReviewScores(4, null, null, 5),
                    List.of(FeedbackOption.ROOM_CLEAN)),
                new io.roomscanner.customer.reviews.domain.RatingInput.Row(
                    B,
                    ID.toString(),
                    new ReviewScores(5, null, null, 5),
                    List.of(FeedbackOption.ROOM_CLEAN))));
    var rating = summary.read(SHARED).orElseThrow();
    assertEquals(new BigDecimal("4.5"), rating.overallAverage());
    assertEquals(2L, rating.reviewCount());
    assertEquals(NOW, rating.asOf());
    assertTrue(summary.read(new Hotel(ID, CITY, "SQUAD-4", true)).isEmpty());
    when(primary.ratingRows(ID.toString()))
        .thenThrow(new IllegalStateException("shard unavailable"));
    assertTrue(summary.read(SHARED).isEmpty());
  }

  @Test
  void combinesOneDecimalLocalRatingWithPartnerAndKeepsOldestAsOf() {
    var service =
        new OwnHotelRating(
            "SQUAD-10",
            "SQUAD-9",
            CLOCK,
            hotel -> Optional.of(rating("SQUAD-10", "4.04", 10, NOW)),
            hotel -> Optional.of(rating("SQUAD-9", "4.6", 30, CREATED)));
    var rating = service.read(SHARED);
    assertEquals(new BigDecimal("4.5"), rating.overallAverage());
    assertEquals(BigInteger.valueOf(40), rating.reviewCount());
    assertEquals(CREATED, rating.asOf());
    assertTrue(rating.missingSources().isEmpty());
    assertThrows(
        IllegalArgumentException.class, () -> service.read(new Hotel(ID, CITY, "SQUAD-4", true)));
  }

  @Test
  void acceptsExactly24HoursAndRefusesStaleOwnSquadAndUnverifiedZeros() {
    var partner = mock(OwnHotelRating.Source.class);
    var cutoff = NOW.minus(Duration.ofHours(24));
    when(partner.read(SHARED))
        .thenReturn(Optional.of(rating("SQUAD-9", null, 0, cutoff)))
        .thenReturn(Optional.of(rating("SQUAD-9", null, 0, cutoff.minusNanos(1))))
        .thenReturn(Optional.of(rating("SQUAD-10", null, 0, NOW)));
    var service =
        new OwnHotelRating(
            "SQUAD-10",
            "SQUAD-9",
            CLOCK,
            hotel -> Optional.of(rating("SQUAD-10", null, 0, NOW)),
            partner);
    var both = service.read(SHARED);
    assertEquals(BigInteger.ZERO, both.reviewCount());
    assertNull(both.overallAverage());
    assertEquals(cutoff, both.asOf());
    assertTrue(both.missingSources().isEmpty());
    assertEquals(Set.of("SQUAD-9"), service.read(SHARED).missingSources());
    assertEquals(Set.of("SQUAD-9"), service.read(SHARED).missingSources());
    assertTrue(service.read(UNSHARED).missingSources().isEmpty());
    verify(partner, never()).read(UNSHARED);
  }

  @Test
  void preservesPartialLocalRatingAndAllMissingNulls() {
    var fallback =
        new OwnHotelRating(
            "SQUAD-10",
            "SQUAD-9",
            CLOCK,
            hotel -> Optional.of(rating("SQUAD-10", "4.2", 20, EDITED)),
            hotel -> {
              throw new IllegalStateException("partner unavailable");
            });
    var partial = fallback.read(SHARED);
    assertEquals(new BigDecimal("4.2"), partial.overallAverage());
    assertEquals(BigInteger.valueOf(20), partial.reviewCount());
    assertEquals(EDITED, partial.asOf());
    assertEquals(Set.of("SQUAD-9"), partial.missingSources());
    var unavailable =
        new OwnHotelRating(
                "SQUAD-10", "SQUAD-9", CLOCK, h -> Optional.empty(), h -> Optional.empty())
            .read(SHARED);
    assertNull(unavailable.overallAverage());
    assertNull(unavailable.reviewCount());
    assertNull(unavailable.asOf());
    assertEquals(Set.of("SQUAD-9", "SQUAD-10"), unavailable.missingSources());
  }

  @Test
  void partnerPageMustFitWholeEnvelopeBeforeIssuingContinuation() {
    var first =
        new HotelReviewPages.Item(
            A,
            "Anonymous",
            4,
            CREATED.toString(),
            EDITED.toString(),
            "quoted \" text \uD83D\uDE00",
            null,
            List.of());
    var second =
        new HotelReviewPages.Item(
            B,
            "Anonymous",
            5,
            CREATED.toString(),
            EDITED.toString(),
            "second".repeat(30),
            null,
            List.of());
    var position = new StoredPosition(new Scope(ID, CITY, "SQUAD-10", Source.PARTNER), () -> 64);
    var cursors = spy(new EphemeralHotelReviewCursors(8, Duration.ofSeconds(30)));
    var old = cursors.issue(position);
    var nextPosition = (HotelReviewPages.Position) () -> 72;
    var partner = mock(HotelReviewPages.Reader.class);
    var local = mock(HotelReviewPages.Reader.class);
    when(partner.read(SHARED, 10, position.position()))
        .thenReturn(
            new HotelReviewPages.Result(Status.AVAILABLE, List.of(first, second), nextPosition));
    int bytes = HotelReviewPageBudget.size(ID, CITY, Source.PARTNER, List.of(first, second), true);
    assertTrue(bytes > HotelReviewPageBudget.size(ID, CITY, Source.PARTNER, List.of(first), true));
    var tooSmall =
        new HotelReviewPages((id, city) -> Optional.of(SHARED), local, partner, cursors, bytes - 1);
    var failed = tooSmall.read(ID, CITY, Source.PARTNER, 10, old);
    assertEquals(Status.UNAVAILABLE, failed.status());
    assertTrue(failed.items().isEmpty());
    assertNull(failed.nextCursor());
    assertEquals(Optional.of(position), cursors.resolve(old));
    verify(cursors, times(1)).issue(any());
    verifyNoInteractions(local);

    var fits =
        new HotelReviewPages((id, city) -> Optional.of(SHARED), local, partner, cursors, bytes);
    var page = fits.read(ID, CITY, Source.PARTNER, 10, old);
    assertEquals(Status.AVAILABLE, page.status());
    assertEquals(List.of(first, second), page.items());
    assertEquals(nextPosition, cursors.resolve(page.nextCursor()).orElseThrow().position());
    verify(cursors, times(2)).issue(any());

    clearInvocations(cursors);
    when(partner.read(SHARED, 10, null))
        .thenReturn(new HotelReviewPages.Result(Status.AVAILABLE, List.of(second), null));
    int singleBytes = HotelReviewPageBudget.size(ID, CITY, Source.PARTNER, List.of(second), false);
    var oneTooLarge =
        new HotelReviewPages(
            (id, city) -> Optional.of(SHARED), local, partner, cursors, singleBytes - 1);
    assertEquals(Status.UNAVAILABLE, oneTooLarge.read(ID, CITY, Source.PARTNER, 10, null).status());
    verifyNoInteractions(cursors);
  }

  @Test
  void localBudgetResumesAtLastEmittedItemAndRefusesAnOversizedFirstItem() {
    var first = new Cursor(CREATED, A);
    var second = new Cursor(CREATED, B);
    var left = mock(ReviewShardRepository.Session.class);
    var right = mock(ReviewShardRepository.Session.class);
    when(left.publicReviewRows(ID.toString(), null, 3))
        .thenReturn(List.of(row(second, "second".repeat(30))));
    when(right.publicReviewRows(ID.toString(), null, 3))
        .thenReturn(List.of(row(first, "first".repeat(30))));
    when(left.publicReviewRows(ID.toString(), first, 3))
        .thenReturn(List.of(row(second, "second".repeat(30))));
    var sources =
        (LocalHotelReviewReader.Sources) hotel -> Optional.of(List.of(shard(left), shard(right)));
    var mapper =
        (HotelReviewPages.PublicReviewIds)
            (h, s, id) ->
                Optional.of(
                    id.equals(A)
                        ? PUBLIC_ID
                        : UUID.fromString("3e8c4a62-7b1d-4f93-a5c6-3d2e9b8f1a47"));
    var full = new LocalHotelReviewReader(sources, mapper).read(SHARED, 2, null);
    assertEquals(Status.AVAILABLE, full.status());
    assertEquals(2, full.items().size());
    int budget =
        Math.max(
            HotelReviewPageBudget.size(
                ID, CITY, Source.LOCAL, List.of(full.items().getFirst()), true),
            HotelReviewPageBudget.size(
                ID, CITY, Source.LOCAL, List.of(full.items().getLast()), false));
    var limited = new LocalHotelReviewReader(sources, mapper, budget);
    var page = limited.read(SHARED, 2, null);
    assertEquals(List.of(full.items().getFirst()), page.items());
    assertNotNull(page.next());
    var remainder = limited.read(SHARED, 2, page.next());
    assertEquals(List.of(full.items().getLast()), remainder.items());
    assertNull(remainder.next());
    verify(left).publicReviewRows(ID.toString(), first, 3);

    int firstBytes =
        HotelReviewPageBudget.size(ID, CITY, Source.LOCAL, List.of(full.items().getFirst()), true);
    var tooSmall = new LocalHotelReviewReader(sources, mapper, firstBytes - 1);
    assertEquals(Status.UNAVAILABLE, tooSmall.read(SHARED, 2, null).status());
  }

  private static OwnHotelRating.Row rating(String squad, String average, long count, Instant asOf) {
    return new OwnHotelRating.Row(
        squad, average == null ? null : new BigDecimal(average), count, asOf);
  }

  private static PublicReviewRow row(Cursor position, String comment) {
    return new PublicReviewRow(
        ID.toString(),
        position,
        new ReviewScores(4, null, null, 5),
        List.of(FeedbackOption.ROOM_CLEAN),
        comment,
        EDITED);
  }

  private static ReviewShardRepository shard(ReviewShardRepository.Session session) {
    var repository = mock(ReviewShardRepository.class);
    when(repository.transaction(any()))
        .thenAnswer(
            call ->
                call.<Function<ReviewShardRepository.Session, Object>>getArgument(0)
                    .apply(session));
    return repository;
  }
}
