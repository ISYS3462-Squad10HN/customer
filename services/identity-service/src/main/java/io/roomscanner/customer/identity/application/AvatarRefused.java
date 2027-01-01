package io.roomscanner.customer.identity.application;

import java.io.Serial;

/** An upload that cannot become a picture. The customer's old picture stays. */
public final class AvatarRefused extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 413: more bytes than an upload may have. */
    TOO_LARGE,
    /** 400: not a JPEG or PNG, broken, or too many pixels. */
    UNREADABLE
  }

  private final Kind kind;

  public AvatarRefused(Kind kind, Throwable cause) {
    super(kind.name(), cause, false, false);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
