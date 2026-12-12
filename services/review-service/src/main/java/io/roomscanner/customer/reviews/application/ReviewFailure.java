package io.roomscanner.customer.reviews.application;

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

  public ReviewFailure(Kind kind) {
    super(kind.name());
    this.kind = kind;
  }

  public ReviewFailure(Kind kind, Throwable cause) {
    super(kind.name(), cause);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
