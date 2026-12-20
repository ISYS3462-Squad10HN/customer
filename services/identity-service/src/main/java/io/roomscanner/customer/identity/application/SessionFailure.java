package io.roomscanner.customer.identity.application;

import java.io.Serial;

/** Why an existing session could not be refreshed or ended. */
public final class SessionFailure extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 401: the credential is missing, malformed, expired, revoked or already used. */
    UNAUTHENTICATED,
    /** 503: a store did not answer, so the session state is unknown. */
    UNAVAILABLE
  }

  private final Kind kind;

  public SessionFailure(Kind kind, Throwable cause) {
    super(kind.name(), cause);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
