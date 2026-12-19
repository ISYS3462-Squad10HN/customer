package io.roomscanner.customer.identity.application;

import java.io.Serial;

/** A registration or activation request that cannot complete, mapped to the contract's errors. */
public final class RegistrationFailure extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 409 EMAIL_TAKEN. */
    EMAIL_TAKEN,
    /** 409 PHONE_TAKEN. */
    PHONE_TAKEN,
    /** 400: the activation token is not in the issued format. */
    MALFORMED_TOKEN,
    /** 410 TOKEN_EXPIRED: expired, already used or unknown. */
    TOKEN_GONE,
    /** 503: a store is unavailable; nothing visible was left behind. */
    UNAVAILABLE
  }

  private final Kind kind;

  public RegistrationFailure(Kind kind) {
    super(kind.name());
    this.kind = kind;
  }

  public RegistrationFailure(Kind kind, Throwable cause) {
    super(kind.name(), cause);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
