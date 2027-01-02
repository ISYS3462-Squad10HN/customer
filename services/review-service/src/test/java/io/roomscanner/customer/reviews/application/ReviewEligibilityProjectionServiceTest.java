package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import io.roomscanner.customer.reviews.domain.ReviewEligibility;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ReviewEligibilityProjectionServiceTest {
  private static final UUID ORDER = UUID.fromString("019af234-5100-7000-8d00-000000000001");
  private static final UUID OWNER = UUID.fromString("019af234-5100-7000-8d00-000000000002");
  private static final UUID FOREIGN = UUID.fromString("019af234-5100-7000-8d00-000000000003");
  private static final String PROVIDER = "10b585c2-146d-4be1-aefb-bffe77ba0749";
  private static final Instant NOW = Instant.parse("2027-01-11T15:00:00Z");

  @Test
  void doesNotOverwriteTheOriginalIdentityOrReopenAfterStaleResends() {
    var stored = new AtomicReference<ReviewEligibility>();
    var projection = new ReviewEligibilityProjectionService(repository(stored));
    var confirmed = evidence(OWNER, 2, ReservationStatus.CONFIRMED);
    assertEquals(confirmed, projection.applyTrusted(confirmed).evidence());

    var quarantine = projection.applyTrusted(evidence(FOREIGN, 4, ReservationStatus.CONFIRMED));
    assertTrue(quarantine.conflictingRevision());
    assertEquals(confirmed, quarantine.evidence());
    assertEquals(4, quarantine.highestObservedRevision());
    assertEquals(ReviewEligibility.Decision.UNAVAILABLE, evaluate(stored.get(), OWNER));
    assertEquals(ReviewEligibility.Decision.UNAUTHORIZED, evaluate(stored.get(), FOREIGN));

    var restarted = new ReviewEligibilityProjectionService(repository(stored));
    assertEquals(quarantine, restarted.applyTrusted(confirmed));
    assertEquals(
        quarantine, restarted.applyTrusted(evidence(OWNER, 4, ReservationStatus.CONFIRMED)));
    assertEquals(
        ReviewEligibility.Decision.ELIGIBLE,
        evaluate(restarted.applyTrusted(evidence(OWNER, 5, ReservationStatus.CONFIRMED)), OWNER));
    var cancelled =
        restarted.applyTrusted(evidence(OWNER, 6, ReservationStatus.CANCELLED_BY_PROVIDER));
    assertEquals(ReviewEligibility.Decision.REVOKED, evaluate(cancelled, OWNER));
    assertEquals(cancelled, restarted.applyTrusted(confirmed));
  }

  private static ReviewEligibility.Decision evaluate(ReviewEligibility evidence, UUID customer) {
    return ReviewEligibility.evaluate(ORDER, customer, Optional.of(evidence), NOW);
  }

  private static ReviewShardRepository repository(AtomicReference<ReviewEligibility> stored) {
    var repo = mock(ReviewShardRepository.class);
    var session = mock(ReviewShardRepository.Session.class);
    when(repo.transaction(any()))
        .thenAnswer(
            call -> call.<Function<ReviewShardRepository.Session, ?>>getArgument(0).apply(session));
    when(session.initializeAndLock(any()))
        .thenAnswer(
            call ->
                stored.updateAndGet(
                    value ->
                        value == null ? ReviewEligibility.initial(call.getArgument(0)) : value));
    doAnswer(
            call -> {
              stored.set(call.getArgument(0));
              return null;
            })
        .when(session)
        .saveEligibility(any());
    return repo;
  }

  private static BookingEligibilityEvidence evidence(
      UUID customer, long revision, ReservationStatus status) {
    return new BookingEligibilityEvidence(
        ORDER,
        customer,
        PROVIDER,
        revision,
        status,
        status == ReservationStatus.CONFIRMED ? LocalDate.of(2027, 1, 12) : null,
        status == ReservationStatus.CONFIRMED ? ZoneId.of("Asia/Tokyo") : null);
  }
}
