package io.roomscanner.customer.reviews.domain;

import static io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus.*;
import static io.roomscanner.customer.reviews.domain.ReviewEligibility.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

// FOUNDATION TEST: synthetic Commerce snapshots; no broker, database or partner.
class ReviewEligibilityFoundationTest {
  private static final UUID ORDER = new UUID(0, 1);
  private static final UUID CUSTOMER = new UUID(0, 2);
  private static final String PROVIDER = "provider-A";
  private static final LocalDate FIRST_DAY = LocalDate.parse("2027-01-12");
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final Instant MIDNIGHT = Instant.parse("2027-01-11T15:00:00Z");

  @Test
  void sharedTokyoFixtureRejectsEarlyAndStaleConfirmationAfterCancellation() {
    var confirmation = evidence(2, CONFIRMED, FIRST_DAY, TOKYO);
    var projection = ReviewEligibility.initial(confirmation);
    assertEquals(TOO_EARLY, evaluate(projection, MIDNIGHT.minusNanos(1)));
    assertEquals(ELIGIBLE, evaluate(projection, MIDNIGHT));
    assertSame(projection, projection.apply(evidence(2, CONFIRMED, FIRST_DAY, TOKYO)));

    // The pinned cancellation example has no reviewEligibleFrom.
    var cancelled = projection.apply(evidence(3, CANCELLED_BY_PROVIDER, null, TOKYO));
    assertEquals(3L, cancelled.evidence().appliedRevision());
    assertEquals(REVOKED, evaluate(cancelled, MIDNIGHT));
    assertSame(cancelled, cancelled.apply(confirmation));
    assertEquals(REVOKED, evaluate(cancelled.apply(confirmation), MIDNIGHT.plusSeconds(1)));
    assertSame(cancelled, cancelled.apply(evidence(3, CANCELLED_BY_PROVIDER, null, TOKYO)));
  }

  @Test
  void missingOrUnknownEvidenceIsUnavailableAndOwnershipIsCheckedFirst() {
    assertEquals(
        UNAVAILABLE, ReviewEligibility.evaluate(ORDER, CUSTOMER, Optional.empty(), MIDNIGHT));
    assertEquals(
        UNAVAILABLE,
        evaluate(ReviewEligibility.initial(evidence(2, CONFIRMED, null, TOKYO)), MIDNIGHT));
    assertEquals(
        UNAVAILABLE,
        evaluate(ReviewEligibility.initial(evidence(2, CONFIRMED, FIRST_DAY, null)), MIDNIGHT));
    assertEquals(
        UNAVAILABLE,
        evaluate(ReviewEligibility.initial(evidence(2, UNKNOWN, FIRST_DAY, TOKYO)), MIDNIGHT));
    var current = ReviewEligibility.initial(evidence(2, CONFIRMED, FIRST_DAY, TOKYO));
    assertEquals(
        UNAUTHORIZED, ReviewEligibility.evaluate(ORDER, null, Optional.of(current), MIDNIGHT));
    assertEquals(
        UNAUTHORIZED,
        ReviewEligibility.evaluate(ORDER, new UUID(0, 3), Optional.of(current), MIDNIGHT));
    assertEquals(
        UNAVAILABLE,
        ReviewEligibility.evaluate(new UUID(0, 9), CUSTOMER, Optional.of(current), MIDNIGHT));
  }

  @Test
  void pendingAndDefinitiveNegativeOutcomesNeverGrantEligibility() {
    assertEquals(
        NOT_CONFIRMED,
        evaluate(
            ReviewEligibility.initial(evidence(1, PENDING_APPROVAL, FIRST_DAY, TOKYO)), MIDNIGHT));
    assertEquals(
        UNAVAILABLE,
        evaluate(ReviewEligibility.initial(evidence(1, PENDING_APPROVAL, null, TOKYO)), MIDNIGHT));
    assertEquals(
        REVOKED,
        evaluate(
            ReviewEligibility.initial(evidence(3, CANCELLED_BY_CUSTOMER, null, null)), MIDNIGHT));
    assertEquals(
        REVOKED, evaluate(ReviewEligibility.initial(evidence(1, REJECTED, null, null)), MIDNIGHT));
  }

  @Test
  void contradictoryRevisionFailsClosedUntilNewerEvidenceArrives() {
    var current = ReviewEligibility.initial(evidence(2, CONFIRMED, FIRST_DAY, TOKYO));
    var conflict = current.apply(evidence(2, CANCELLED_BY_PROVIDER, null, TOKYO));
    assertTrue(conflict.conflictingRevision());
    assertEquals(UNAVAILABLE, evaluate(conflict, MIDNIGHT));
    assertSame(conflict, conflict.apply(current.evidence()));
    assertEquals(
        REVOKED,
        evaluate(conflict.apply(evidence(3, CANCELLED_BY_PROVIDER, null, TOKYO)), MIDNIGHT));
    var unavailable = current.apply(evidence(3, UNKNOWN, null, null));
    assertEquals(UNAVAILABLE, evaluate(unavailable.apply(current.evidence()), MIDNIGHT));
  }

  @Test
  void higherNonterminalRevisionsCannotReopenDefinitivelyClosedOrders() {
    for (var status :
        new BookingEligibilityEvidence.ReservationStatus[] {
          REJECTED, CANCELLED_BY_CUSTOMER, CANCELLED_BY_PROVIDER
        }) {
      var terminal = ReviewEligibility.initial(evidence(3, status, null, null));
      for (var incoming :
          new BookingEligibilityEvidence.ReservationStatus[] {
            CONFIRMED, PENDING_APPROVAL, UNKNOWN
          }) {
        var conflict = terminal.apply(evidence(4, incoming, FIRST_DAY, TOKYO));
        assertTrue(conflict.conflictingRevision());
        assertEquals(terminal.evidence(), conflict.evidence());
        assertEquals(UNAVAILABLE, evaluate(conflict, MIDNIGHT));
        assertEquals(REVOKED, evaluate(conflict.apply(evidence(5, status, null, null)), MIDNIGHT));
      }
    }
  }

  @Test
  void rejectsMismatchedIdentityAndInvalidRevision() {
    var current = ReviewEligibility.initial(evidence(2, CONFIRMED, FIRST_DAY, TOKYO));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            current.apply(
                new BookingEligibilityEvidence(
                    new UUID(0, 9), CUSTOMER, PROVIDER, 3, CONFIRMED, FIRST_DAY, TOKYO)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            current.apply(
                new BookingEligibilityEvidence(
                    ORDER, new UUID(0, 9), PROVIDER, 3, CONFIRMED, FIRST_DAY, TOKYO)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            current.apply(
                new BookingEligibilityEvidence(
                    ORDER, CUSTOMER, "provider-B", 3, CONFIRMED, FIRST_DAY, TOKYO)));
    assertThrows(IllegalArgumentException.class, () -> evidence(0, CONFIRMED, FIRST_DAY, TOKYO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new BookingEligibilityEvidence(ORDER, CUSTOMER, " ", 2, CONFIRMED, FIRST_DAY, TOKYO));
  }

  @Test
  void delayedTerminalEvidenceCannotClearANewerQuarantinedRevision() {
    var terminal = ReviewEligibility.initial(evidence(3, CANCELLED_BY_PROVIDER, null, null));
    var conflict = terminal.apply(evidence(10, CONFIRMED, FIRST_DAY, TOKYO));
    assertEquals(10L, conflict.highestObservedRevision());
    assertEquals(UNAVAILABLE, evaluate(conflict, MIDNIGHT));
    // Revisions 4-9 are newer than the retained cancellation, but older than
    // the contradiction already observed at revision 10.
    assertSame(conflict, conflict.apply(evidence(9, CANCELLED_BY_PROVIDER, null, null)));
    assertSame(conflict, conflict.apply(evidence(10, CANCELLED_BY_PROVIDER, null, null)));
    assertEquals(
        REVOKED,
        evaluate(conflict.apply(evidence(11, CANCELLED_BY_PROVIDER, null, null)), MIDNIGHT));
  }

  @Test
  void rejectsImpossibleObservedRevisionMetadata() {
    var snapshot = evidence(3, CONFIRMED, FIRST_DAY, TOKYO);
    assertThrows(IllegalArgumentException.class, () -> new ReviewEligibility(snapshot, true, 2));
    assertThrows(IllegalArgumentException.class, () -> new ReviewEligibility(snapshot, false, 4));
  }

  private static BookingEligibilityEvidence evidence(
      long revision,
      BookingEligibilityEvidence.ReservationStatus status,
      LocalDate date,
      ZoneId zone) {
    return new BookingEligibilityEvidence(ORDER, CUSTOMER, PROVIDER, revision, status, date, zone);
  }

  private static ReviewEligibility.Decision evaluate(ReviewEligibility projection, Instant now) {
    return ReviewEligibility.evaluate(ORDER, CUSTOMER, Optional.of(projection), now);
  }
}
