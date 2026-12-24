package io.roomscanner.customer.commerce;

import io.roomscanner.customer.commerce.application.DeclineReason;

public final class CommerceError extends RuntimeException {
  private final int status;
  private final String code;
  private final DeclineReason reason;

  public CommerceError(int status, String code, String message) {
    this(status, code, message, null);
  }

  public CommerceError(int status, String code, String message, DeclineReason reason) {
    super(message);
    this.status = status;
    this.code = code;
    this.reason = reason;
  }

  /** The contract decline reason, or null when none applies. */
  public DeclineReason reason() {
    return reason;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
