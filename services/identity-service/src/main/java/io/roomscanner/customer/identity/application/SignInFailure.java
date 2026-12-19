package io.roomscanner.customer.identity.application;

import java.io.Serial;
import java.time.Duration;
import java.util.Optional;

/** Why a sign-in did not create a session. */
public final class SignInFailure extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 401: unknown identifier or wrong password. The two are indistinguishable by design. */
    REJECTED,
    /** 403: correct password, but the account is not activated yet. */
    NOT_ACTIVATED,
    /** 423: too many failed attempts; see {@link #retryAfter()}. */
    LOCKED,
    /** 503: a store did not answer. Nothing was authenticated. */
    UNAVAILABLE
  }

  private final Kind kind;
  private final transient Duration retryAfter;

  private SignInFailure(Kind kind, Duration retryAfter, Throwable cause) {
    super(kind.name(), cause);
    this.kind = kind;
    this.retryAfter = retryAfter;
  }

  public static SignInFailure rejected() {
    return new SignInFailure(Kind.REJECTED, null, null);
  }

  public static SignInFailure notActivated() {
    return new SignInFailure(Kind.NOT_ACTIVATED, null, null);
  }

  public static SignInFailure locked(Duration retryAfter) {
    return new SignInFailure(Kind.LOCKED, retryAfter, null);
  }

  public static SignInFailure unavailable(Throwable cause) {
    return new SignInFailure(Kind.UNAVAILABLE, null, cause);
  }

  public Kind kind() {
    return kind;
  }

  public Optional<Duration> retryAfter() {
    return Optional.ofNullable(retryAfter);
  }
}
