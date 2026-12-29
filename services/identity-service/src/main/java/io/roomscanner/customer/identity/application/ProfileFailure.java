package io.roomscanner.customer.identity.application;

import java.io.Serial;

/** Why a profile could not be read or changed. */
public final class ProfileFailure extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 409: another account signs in with this phone number. */
    PHONE_TAKEN,
    /** 503: a store did not answer. */
    UNAVAILABLE
  }

  private final Kind kind;

  public ProfileFailure(Kind kind, Throwable cause) {
    super(kind.name(), cause);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
