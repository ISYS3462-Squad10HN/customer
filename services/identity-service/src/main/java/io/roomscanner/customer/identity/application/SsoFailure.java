package io.roomscanner.customer.identity.application;

import java.io.Serial;

/** Why an SSO step stopped. The HTTP adapter maps each kind to the contract's status. */
public final class SsoFailure extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 400: the provider is not in the contract's list. */
    UNSUPPORTED_PROVIDER,
    /** 400: returnTo is not a relative path in this web app. */
    UNSAFE_RETURN,
    /** 400: the state is missing, forged, expired, replayed or from another provider. */
    INVALID_STATE,
    /** 400: the registration token is missing, forged, expired or already used. */
    INVALID_REGISTRATION,
    /** 401: the provider refused the code, or its identity failed a check. */
    DENIED,
    /** 409: another account already has the verified email. Nothing is linked. */
    EMAIL_TAKEN,
    /** 409: this provider identity already has an account. */
    ALREADY_REGISTERED,
    /** 503: the provider is not configured, unreachable, or a store is down. */
    UNAVAILABLE
  }

  private final Kind kind;

  public SsoFailure(Kind kind) {
    this(kind, null);
  }

  public SsoFailure(Kind kind, Throwable cause) {
    super(kind.name(), cause, false, false);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
