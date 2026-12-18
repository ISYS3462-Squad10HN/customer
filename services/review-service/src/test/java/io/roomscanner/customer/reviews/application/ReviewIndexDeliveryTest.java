package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.IndexChange;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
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

  @Test
  void interruptedWorkerDoesNotStartDatabaseOrIndexWork() {
    var repository = mock(ReviewShardRepository.class);
    Consumer<IndexChange> index = mock(Consumer.class);
    try {
      Thread.currentThread().interrupt();
      var failure =
          assertThrows(
              ReviewFailure.class, () -> new ReviewIndexDelivery(repository, index).deliver(10));
      assertEquals(ReviewFailure.Kind.UNAVAILABLE, failure.kind());
      assertTrue(Thread.currentThread().isInterrupted());
      verifyNoInteractions(repository, index);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void interruptionAfterIndexCommitLeavesAcknowledgementAndLaterEntriesPending() {
    var repository = mock(ReviewShardRepository.class);
    var session = session(repository);
    var first = change();
    var later = change();
    when(session.pendingIndexChanges(10)).thenReturn(List.of(first, later));
    var applied = new AtomicInteger();
    var delivery =
        new ReviewIndexDelivery(
            repository,
            item -> {
              applied.incrementAndGet();
              Thread.currentThread().interrupt();
            });
    try {
      assertThrows(ReviewFailure.class, () -> delivery.deliver(10));
      assertTrue(Thread.currentThread().isInterrupted());
      assertEquals(1, applied.get());
      verify(session, never()).acknowledgeIndexChange(any(), anyInt());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void interruptionBetweenEntriesPreservesCommittedProgressAndStopsTheNextApply() {
    var repository = mock(ReviewShardRepository.class);
    var session = session(repository);
    var first = change();
    var later = change();
    when(session.pendingIndexChanges(10)).thenReturn(List.of(first, later));
    Consumer<IndexChange> index = mock(Consumer.class);
    doAnswer(
            call -> {
              Thread.currentThread().interrupt();
              return null;
            })
        .when(session)
        .acknowledgeIndexChange(first.reviewId(), first.revision());
    try {
      assertThrows(
          ReviewFailure.class, () -> new ReviewIndexDelivery(repository, index).deliver(10));
      assertTrue(Thread.currentThread().isInterrupted());
      verify(index).accept(first);
      verify(index, never()).accept(later);
      verify(session).acknowledgeIndexChange(first.reviewId(), first.revision());
      verify(session, never()).acknowledgeIndexChange(later.reviewId(), later.revision());
    } finally {
      Thread.interrupted();
    }
  }

  private static ReviewShardRepository.Session session(ReviewShardRepository repository) {
    var session = mock(ReviewShardRepository.Session.class);
    when(repository.transaction(any()))
        .thenAnswer(
            call ->
                call.<Function<ReviewShardRepository.Session, Object>>getArgument(0)
                    .apply(session));
    return session;
  }

  private static IndexChange change() {
    return new IndexChange(
        UUID.randomUUID(), UUID.randomUUID(), "synthetic-provider", Instant.EPOCH, 1);
  }
}
