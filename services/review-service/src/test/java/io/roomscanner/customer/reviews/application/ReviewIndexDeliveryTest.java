package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.IndexChange;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ReviewIndexDeliveryTest {
  @Test
  void healthyEntriesProgressAndAllFailuresRemainVisibleWithoutAcknowledgement() {
    var repository = mock(ReviewShardRepository.class);
    var session = mock(ReviewShardRepository.Session.class);
    when(repository.transaction(any()))
        .thenAnswer(
            call ->
                call.<Function<ReviewShardRepository.Session, Object>>getArgument(0)
                    .apply(session));
    var first = change();
    var healthy = change();
    var last = change();
    when(session.pendingIndexChanges(3)).thenReturn(List.of(first, healthy, last));
    var firstFailure = new ReviewFailure(ReviewFailure.Kind.UNAVAILABLE);
    var lastFailure = new ReviewFailure(ReviewFailure.Kind.UNAVAILABLE);
    var delivery =
        new ReviewIndexDelivery(
            repository,
            item -> {
              if (item.equals(first)) throw firstFailure;
              if (item.equals(last)) throw lastFailure;
            });
    assertSame(firstFailure, assertThrows(ReviewFailure.class, () -> delivery.deliver(3)));
    assertArrayEquals(new Throwable[] {lastFailure}, firstFailure.getSuppressed());
    verify(session).acknowledgeIndexChange(healthy.reviewId(), healthy.revision());
    verify(session, never()).acknowledgeIndexChange(eq(first.reviewId()), anyInt());
    verify(session, never()).acknowledgeIndexChange(eq(last.reviewId()), anyInt());
  }

  private static IndexChange change() {
    return new IndexChange(
        UUID.randomUUID(), UUID.randomUUID(), "synthetic-provider", Instant.EPOCH, 1);
  }
}
