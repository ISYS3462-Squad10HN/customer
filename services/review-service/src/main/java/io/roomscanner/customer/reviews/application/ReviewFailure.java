package io.roomscanner.customer.reviews.application;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;

/** Internal failure category; HTTP mapping belongs to the authenticated adapter. */
public final class ReviewFailure extends RuntimeException {
  public enum Kind {
    UNAUTHENTICATED,
    NOT_FOUND,
    INELIGIBLE,
    CONFLICT,
    UNAVAILABLE
  }

  private final Kind kind;
  private final LocalDate eligibleFrom;
  private final boolean eligibilityUnavailable;

  public ReviewFailure(Kind kind) {
    super(kind.name());
    this.kind = kind;
    this.eligibleFrom = null;
    this.eligibilityUnavailable = false;
  }

  public ReviewFailure(Kind kind, Throwable cause) {
    super(kind.name(), cause);
    this.kind = kind;
    this.eligibleFrom = null;
    this.eligibilityUnavailable = false;
  }

  private ReviewFailure(LocalDate eligibleFrom) {
    super(Kind.INELIGIBLE.name());
    this.kind = Kind.INELIGIBLE;
    this.eligibleFrom = Objects.requireNonNull(eligibleFrom);
    this.eligibilityUnavailable = false;
  }

  /** Only a verified owner's TOO_EARLY decision supplies this date to the future HTTP mapper. */
  public static ReviewFailure tooEarly(LocalDate eligibleFrom) {
    return new ReviewFailure(eligibleFrom);
  }

  private ReviewFailure(boolean eligibilityUnavailable) {
    super(Kind.UNAVAILABLE.name());
    this.kind = Kind.UNAVAILABLE;
    this.eligibleFrom = null;
    this.eligibilityUnavailable = eligibilityUnavailable;
  }

  /** A known refusal before mutation, unlike an ambiguous database or network failure. */
  public static ReviewFailure eligibilityUnavailable() {
    return new ReviewFailure(true);
  }

  public boolean isEligibilityUnavailable() {
    return eligibilityUnavailable;
  }

  public Optional<LocalDate> eligibleFrom() {
    return Optional.ofNullable(eligibleFrom);
  }

  public Kind kind() {
    return kind;
  }
}
