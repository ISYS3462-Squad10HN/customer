package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.PublicReviewFeed.Status;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class PublicReviewFeedTest {
  private static final UUID PROVIDER = UUID.fromString("ed775348-b577-470b-b13d-5f0491fedcd0");
  private static final UUID OTHER = UUID.fromString("146e8139-8204-4ac5-848c-e65dba0b5c80");
  private static final Instant DATE = Instant.parse("2027-01-01T09:00:00Z");
  private static final Cursor FIRST =
      new Cursor(DATE, UUID.fromString("f1111111-1111-4111-8111-111111111111"));
  private static final Cursor SECOND =
      new Cursor(DATE, UUID.fromString("01111111-1111-4111-8111-111111111111"));
  private static final UUID TOKEN = UUID.fromString("a1111111-1111-4111-8111-111111111111");

  @Test
  void mergesBoundedPagesInDatabaseOrderAndUsesOpaqueProviderBoundCursor() {
    var left = mock(ReviewShardRepository.Session.class);
    var right = mock(ReviewShardRepository.Session.class);
    var cursor = mock(PublicReviewFeed.Cursors.class);
    when(left.publicReviewRows(PROVIDER.toString(), null, 2))
        .thenReturn(List.of(row(SECOND, "Earlier tie")));
    when(right.publicReviewRows(PROVIDER.toString(), null, 2))
        .thenReturn(List.of(row(FIRST, "Tiếng Việt — 서울")));
    when(cursor.issue(PROVIDER, FIRST)).thenReturn(TOKEN);
    when(cursor.resolve(PROVIDER, TOKEN.toString())).thenReturn(Optional.of(FIRST));
    when(left.publicReviewRows(PROVIDER.toString(), FIRST, 2))
        .thenReturn(List.of(row(SECOND, "Edited without moving")));
    var feed = new PublicReviewFeed(Map.of(PROVIDER, List.of(shard(left), shard(right))), cursor);

    var page = feed.read(PROVIDER, null, 1);
    assertEquals(Status.OK, page.status());
    assertEquals(TOKEN.toString(), page.nextCursor());
    assertEquals("Tiếng Việt — 서울", page.items().getFirst().comment());
    assertEquals("Anonymous", page.items().getFirst().alias());
    assertEquals(Map.of("room", 5), page.items().getFirst().subratings());
    assertEquals(
        List.of(new PublicReviewFeed.Preset("room", "The room was spotless")),
        page.items().getFirst().presetFeedback());

    var next = feed.read(PROVIDER, page.nextCursor(), 1);
    assertEquals("Edited without moving", next.items().getFirst().comment());
    assertNull(next.nextCursor());
    assertEquals(Status.FORBIDDEN, feed.read(OTHER, page.nextCursor(), 1).status());
    verify(cursor, never()).resolve(OTHER, TOKEN.toString());
  }

  @Test
  void separatesAnEmptyPageAnInvalidCursorAndRequiredShardFailure() {
    var healthy = mock(ReviewShardRepository.Session.class);
    var failing = mock(ReviewShardRepository.Session.class);
    var cursors = mock(PublicReviewFeed.Cursors.class);
    var healthyOnly = new PublicReviewFeed(Map.of(PROVIDER, List.of(shard(healthy))), cursors);
    when(cursors.resolve(PROVIDER, "expired")).thenReturn(Optional.empty());
    assertEquals(Status.INVALID_CURSOR, healthyOnly.read(PROVIDER, "expired", 10).status());
    verifyNoInteractions(healthy);
    assertEquals(Status.OK, healthyOnly.read(PROVIDER, null, 10).status());

    when(healthy.publicReviewRows(PROVIDER.toString(), null, 11))
        .thenReturn(List.of(row(FIRST, "present")));
    when(failing.publicReviewRows(PROVIDER.toString(), null, 11))
        .thenThrow(new ReviewFailure(ReviewFailure.Kind.UNAVAILABLE));
    var combined =
        new PublicReviewFeed(Map.of(PROVIDER, List.of(shard(healthy), shard(failing))), cursors);
    var unavailable = combined.read(PROVIDER, null, 10);
    assertEquals(Status.UNAVAILABLE, unavailable.status());
    assertTrue(unavailable.items().isEmpty());
    assertNull(unavailable.nextCursor());
    verify(cursors, never()).issue(any(), any());
  }

  private static PublicReviewRow row(Cursor position, String comment) {
    return new PublicReviewRow(
        PROVIDER.toString(),
        position,
        new ReviewScores(4, null, null, 5),
        List.of(FeedbackOption.ROOM_CLEAN),
        comment,
        position.createdAt());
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
