package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.ReviewFailure.Kind;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingInput;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewEligibility;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Fast use-case checks; the fake is not a substitute for PostgreSQL transaction tests. */
public final class ReviewPersistenceChecks {
  private static final UUID ORDER = UUID.fromString("019af234-5100-7000-8d00-000000000001");
  private static final UUID OWNER = UUID.fromString("019af234-5100-7000-8d00-000000000002");
  private static final UUID OTHER = UUID.fromString("019af234-5100-7000-8d00-000000000003");
  private static final String PROVIDER = "10b585c2-146d-4be1-aefb-bffe77ba0749";
  private static final Instant MIDNIGHT = Instant.parse("2027-01-11T15:00:00Z");
  private static final ReviewContent CONTENT =
      new ReviewContent(
          new ReviewScores(5, 4, null, 3), List.of(FeedbackOption.SERVICE_CONVENIENT), "Good stay");

  private int checks;

  public static void main(String[] args) {
    System.out.println("Review application checks passed: " + run());
  }

  public static int run() {
    var test = new ReviewPersistenceChecks();
    test.exercise();
    return test.checks;
  }

  private void exercise() {
    exerciseIndexDelivery();
    var store = new FakeShard();
    var projection = new ReviewEligibilityProjectionService(store);
    var service = service(store, MIDNIGHT);
    fails(Kind.UNAUTHENTICATED, () -> service.create(null, ORDER, CONTENT));
    fails(Kind.UNAVAILABLE, () -> service.create(OWNER, ORDER, CONTENT));
    projection.apply(evidence(1, ReservationStatus.PENDING_APPROVAL, true));
    fails(Kind.INELIGIBLE, () -> service.create(OWNER, ORDER, CONTENT));
    projection.apply(evidence(2, ReservationStatus.CONFIRMED, false));
    fails(Kind.UNAVAILABLE, () -> service.create(OWNER, ORDER, CONTENT));
    var confirmed = evidence(3, ReservationStatus.CONFIRMED, true);
    projection.apply(confirmed);
    check(projection.apply(confirmed).equals(ReviewEligibility.initial(confirmed)));
    var foreign =
        fails(
            Kind.UNAVAILABLE,
            () -> service(store, MIDNIGHT.minusNanos(1)).create(OTHER, ORDER, CONTENT));
    check(foreign.isEligibilityUnavailable());
    check(foreign.eligibleFrom().isEmpty());
    // Even a preflight that proved ownership cannot authorize an insert after the locked
    // evidence changes. This artificial repository transition exercises the recheck.
    store.afterNextTransaction = () -> store.evidence.remove(ORDER);
    check(
        fails(Kind.UNAVAILABLE, () -> service.create(OWNER, ORDER, CONTENT))
            .isEligibilityUnavailable());
    check(store.active.isEmpty());
    projection.apply(confirmed);
    var early =
        fails(
            Kind.INELIGIBLE,
            () -> service(store, MIDNIGHT.minusNanos(1)).create(OWNER, ORDER, CONTENT));
    check(early.eligibleFrom().orElseThrow().equals(confirmed.eligibleFrom()));
    check(early.getMessage().equals(Kind.INELIGIBLE.name()));
    projection.apply(evidence(3, ReservationStatus.CANCELLED_BY_PROVIDER, false));
    fails(Kind.UNAVAILABLE, () -> service.create(OWNER, ORDER, CONTENT));
    projection.apply(evidence(4, ReservationStatus.CONFIRMED, true));
    // Simulate cancellation after preflight, before the transaction recheck.
    store.afterNextTransaction =
        () -> projection.apply(evidence(5, ReservationStatus.CANCELLED_BY_PROVIDER, false));
    check(
        fails(Kind.INELIGIBLE, () -> service.create(OWNER, ORDER, CONTENT))
            .eligibleFrom()
            .isEmpty());
    check(store.active.isEmpty());
    check(projection.apply(confirmed).evidence().appliedRevision() == 5);
    fails(Kind.INELIGIBLE, () -> service.create(OWNER, ORDER, CONTENT));

    // Independent scenario: an eligible order followed by normal lifecycle operations.
    var eligibleStore = new FakeShard();
    var eligibleProjection = new ReviewEligibilityProjectionService(eligibleStore);
    eligibleProjection.apply(confirmed);
    var eligible = service(eligibleStore, MIDNIGHT.plusNanos(1234));
    var review = eligible.create(OWNER, ORDER, CONTENT);
    check(review.providerId().equals(PROVIDER));
    check(review.createdAt().equals(MIDNIGHT.plusNanos(1000)));
    check(review.scores().overall() == 5 && review.scores().service() == 4);
    fails(Kind.CONFLICT, () -> eligible.create(OWNER, ORDER, CONTENT));
    fails(Kind.NOT_FOUND, () -> eligible.get(OTHER, review.reviewId()));
    fails(Kind.NOT_FOUND, () -> eligible.edit(OTHER, review.reviewId(), x -> x));
    fails(Kind.NOT_FOUND, () -> eligible.delete(OTHER, review.reviewId()));
    check(eligible.get(OWNER, review.reviewId()).equals(review));
    check(eligible.list(OWNER, null, 1).items().size() == 1);
    check(eligible.list(OTHER, null, 1).items().isEmpty());
    invalid(() -> eligible.list(OWNER, null, 0));
    invalid(() -> eligible.list(OWNER, null, 51));
    invalid(() -> new ReviewContent(new ReviewScores(5, 1, null, 3), CONTENT.feedback(), "x"));
    invalid(() -> new ReviewContent(CONTENT.scores(), CONTENT.feedback(), "word ".repeat(1001)));
    invalid(() -> new ReviewContent(CONTENT.scores(), CONTENT.feedback(), "bad\u0000text"));
    invalid(() -> new ReviewContent(CONTENT.scores(), CONTENT.feedback(), "\uD800"));
    exercisePatch(eligible, review);
    var updated =
        service(eligibleStore, MIDNIGHT.minusSeconds(5))
            .edit(
                OWNER,
                review.reviewId(),
                old -> new ReviewContent(new ReviewScores(3, 4, null, 3), old.feedback(), null));
    check(
        updated.reviewId().equals(review.reviewId())
            && updated.createdAt().equals(review.createdAt()));
    check(updated.updatedAt().equals(review.updatedAt()) && updated.comment() == null);
    check(updated.scores().overall() == 3 && updated.feedback().equals(review.feedback()));
    eligibleProjection.apply(evidence(4, ReservationStatus.CANCELLED_BY_CUSTOMER, false));
    check(eligible.get(OWNER, review.reviewId()).equals(updated));
    // Existing review policy is intentionally unchanged after cancellation.
    eligible.delete(OWNER, review.reviewId());
    check(eligibleStore.archived.get(review.reviewId()).equals(updated));
    check(eligibleStore.active.isEmpty());
    fails(Kind.NOT_FOUND, () -> eligible.get(OWNER, review.reviewId()));
    fails(Kind.NOT_FOUND, () -> eligible.delete(OWNER, review.reviewId()));
    check(eligible.list(OWNER, null, 1).items().isEmpty());
    fails(Kind.INELIGIBLE, () -> eligible.create(OWNER, ORDER, CONTENT));
    eligibleProjection.apply(evidence(5, ReservationStatus.CONFIRMED, true));
    fails(Kind.UNAVAILABLE, () -> eligible.create(OWNER, ORDER, CONTENT));
  }

  private void exerciseIndexDelivery() {
    var store = new FakeShard();
    var id = UUID.randomUUID();
    var change = new ReviewShardRepository.IndexChange(id, OWNER, PROVIDER, MIDNIGHT, 1);
    store.pending = List.of(change);
    var delivered = new java.util.ArrayList<ReviewShardRepository.IndexChange>();
    var failing =
        new ReviewIndexDelivery(
            store,
            item -> {
              throw new ReviewFailure(Kind.UNAVAILABLE);
            });
    fails(Kind.UNAVAILABLE, () -> failing.deliver(1));
    check(store.pending.equals(List.of(change)));
    check(store.acknowledged == 0);
    var retry = new ReviewIndexDelivery(store, delivered::add);
    store.failAcknowledgement = true;
    fails(Kind.UNAVAILABLE, () -> retry.deliver(1));
    check(store.pending.equals(List.of(change)));
    check(delivered.equals(List.of(change)));
    store.failAcknowledgement = false;
    check(retry.deliver(1) == 1);
    check(delivered.equals(List.of(change, change)));
    check(store.acknowledged == 1);
    check(retry.deliver(1) == 0);
    // The archive can supersede an in-flight creation delivery.
    store.pending = List.of(change);
    var archive = new ReviewShardRepository.IndexChange(id, OWNER, PROVIDER, MIDNIGHT, 2);
    var raced = new ReviewIndexDelivery(store, item -> store.pending = List.of(archive));
    check(raced.deliver(1) == 1);
    check(store.pending.equals(List.of(archive)));
    check(retry.deliver(1) == 1);
    check(store.pending.isEmpty());
    check(delivered.getLast().revision() == 2);
  }

  private void exercisePatch(CustomerReviewService service, Review review) {
    var original = ReviewContent.from(review);
    var comment = new HashMap<String, Object>();
    comment.put("comment", null);
    check(ReviewEditPatch.from(comment).apply(original).comment() == null);
    check(ReviewEditPatch.from(Map.of("overall", 1)).apply(original).scores().overall() == 1);
    check(
        ReviewEditPatch.from(Map.of("overall", 1))
            .apply(original)
            .feedback()
            .equals(original.feedback()));
    var roomEdit = ReviewEditPatch.from(Map.of("subratings", Map.of("room", 4)));
    check(roomEdit.apply(original).scores().room() == 4);
    check(roomEdit.apply(original).scores().service() == 4);
    check(roomEdit.apply(original).scores().friendliness() == null);
    invalid(() -> ReviewEditPatch.from(Map.of("subratings", Map.of("service", 1))).apply(original));
    var replacement =
        ReviewEditPatch.from(
            Map.of(
                "subratings",
                Map.of("service", 1),
                "feedback",
                Map.of("service", List.of("SERVICE_SLOW"))));
    check(replacement.apply(original).feedback().equals(List.of(FeedbackOption.SERVICE_SLOW)));
    check(
        ReviewEditPatch.from(Map.of("feedback", Map.of("service", List.of())))
            .apply(original)
            .feedback()
            .isEmpty());
    invalid(() -> ReviewEditPatch.from(Map.of()));
    invalid(() -> ReviewEditPatch.from(Map.of("customerId", OTHER.toString())));
    invalid(() -> ReviewEditPatch.from(Map.of("providerId", "untrusted")));
    invalid(() -> ReviewEditPatch.from(Map.of("bookingId", ORDER.toString())));
    invalid(() -> ReviewEditPatch.from(Map.of("overall", "5")));
    invalid(() -> ReviewEditPatch.from(Map.of("overall", 6)));
    invalid(() -> ReviewEditPatch.from(Map.of("subratings", Map.of("overall", 1))));
    invalid(
        () -> ReviewEditPatch.from(Map.of("feedback", Map.of("service", List.of("ROOM_CLEAN")))));
    invalid(
        () ->
            ReviewEditPatch.from(Map.of("feedback", Map.of("service", List.of("SECRET_UNKNOWN")))));
    invalid(
        () ->
            ReviewEditPatch.from(
                Map.of("feedback", Map.of("service", List.of("SERVICE_SLOW", "SERVICE_SLOW")))));
    fails(Kind.NOT_FOUND, () -> service.edit(OTHER, review.reviewId(), replacement));
    invalid(
        () ->
            service.edit(
                OWNER,
                review.reviewId(),
                ReviewEditPatch.from(Map.of("subratings", Map.of("service", 1)))));
    check(service.get(OWNER, review.reviewId()).equals(review));
    var unordered =
        new ReviewContent(
            new ReviewScores(5, 4, null, 5),
            List.of(FeedbackOption.SERVICE_CONVENIENT, FeedbackOption.ROOM_CLEAN),
            null);
    check(
        unordered
            .feedback()
            .equals(List.of(FeedbackOption.ROOM_CLEAN, FeedbackOption.SERVICE_CONVENIENT)));
    var mutable = new java.util.ArrayList<>(List.of("SERVICE_FOOD_DELICIOUS"));
    var immutable = ReviewEditPatch.from(Map.of("feedback", Map.of("service", mutable)));
    mutable.clear();
    check(
        immutable
            .apply(original)
            .feedback()
            .equals(List.of(FeedbackOption.SERVICE_FOOD_DELICIOUS)));
  }

  private static CustomerReviewService service(ReviewShardRepository store, Instant now) {
    return new CustomerReviewService(store, Clock.fixed(now, ZoneOffset.UTC), UUID::randomUUID);
  }

  private static BookingEligibilityEvidence evidence(
      long revision, ReservationStatus status, boolean dated) {
    return new BookingEligibilityEvidence(
        ORDER,
        OWNER,
        PROVIDER,
        revision,
        status,
        dated ? LocalDate.of(2027, 1, 12) : null,
        dated ? ZoneId.of("Asia/Tokyo") : null);
  }

  private void check(boolean condition) {
    if (!condition) throw new AssertionError("Application check " + (checks + 1) + " failed");
    checks++;
  }

  private ReviewFailure fails(Kind kind, Runnable action) {
    try {
      action.run();
      throw new AssertionError("Expected " + kind);
    } catch (ReviewFailure failure) {
      check(failure.kind() == kind);
      return failure;
    }
  }

  private void invalid(Runnable action) {
    try {
      action.run();
      throw new AssertionError("Expected invalid content");
    } catch (IllegalArgumentException expected) {
      checks++;
    }
  }

  static final class FakeShard implements ReviewShardRepository, ReviewShardRepository.Session {
    private final Map<UUID, ReviewEligibility> evidence = new HashMap<>();
    private final Map<UUID, Review> active = new HashMap<>();
    private final Map<UUID, Review> archived = new HashMap<>();
    private Runnable afterNextTransaction;
    private List<IndexChange> pending = List.of();
    private boolean failAcknowledgement;
    private int acknowledged;

    @Override
    public <T> T transaction(Function<Session, T> action) {
      T result = action.apply(this);
      var after = afterNextTransaction;
      afterNextTransaction = null;
      if (after != null) after.run();
      return result;
    }

    @Override
    public Optional<ReviewEligibility> eligibility(UUID orderId, boolean lock) {
      return Optional.ofNullable(evidence.get(orderId));
    }

    @Override
    public ReviewEligibility initializeAndLock(BookingEligibilityEvidence incoming) {
      return evidence.computeIfAbsent(
          incoming.orderId(), id -> ReviewEligibility.initial(incoming));
    }

    @Override
    public void saveEligibility(ReviewEligibility current) {
      evidence.put(current.evidence().orderId(), current);
    }

    @Override
    public void insert(Review review) {
      if (active.values().stream().anyMatch(r -> r.orderId().equals(review.orderId()))
          || archived.values().stream().anyMatch(r -> r.orderId().equals(review.orderId())))
        throw new ReviewFailure(Kind.CONFLICT);
      active.put(review.reviewId(), review);
    }

    @Override
    public Optional<Review> owned(UUID owner, UUID id, boolean lock) {
      return Optional.ofNullable(active.get(id)).filter(r -> r.customerId().equals(owner));
    }

    @Override
    public void replace(Review review) {
      active.put(review.reviewId(), review);
    }

    @Override
    public void archive(Review review, Instant at) {
      archived.put(review.reviewId(), active.remove(review.reviewId()));
    }

    @Override
    public Page listOwned(UUID owner, Cursor cursor, int limit) {
      return new Page(
          active.values().stream().filter(r -> r.customerId().equals(owner)).limit(limit).toList(),
          null);
    }

    @Override
    public List<PublicReviewRow> publicReviewRows(String provider, Cursor cursor, int limit) {
      throw new UnsupportedOperationException("Owned-review test store has no public feed");
    }

    @Override
    public List<RatingInput.Row> ratingRows(String provider) {
      return active.values().stream()
          .filter(r -> r.providerId().equals(provider))
          .map(r -> new RatingInput.Row(r.reviewId(), r.providerId(), r.scores(), r.feedback()))
          .toList();
    }

    @Override
    public List<IndexChange> pendingIndexChanges(int limit) {
      return pending.stream().limit(limit).toList();
    }

    @Override
    public void acknowledgeIndexChange(UUID id, int revision) {
      if (failAcknowledgement) throw new ReviewFailure(Kind.UNAVAILABLE);
      var remaining =
          pending.stream()
              .filter(change -> !change.reviewId().equals(id) || change.revision() != revision)
              .toList();
      acknowledged += pending.size() - remaining.size();
      pending = remaining;
    }
  }
}
