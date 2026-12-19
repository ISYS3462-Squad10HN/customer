package io.roomscanner.customer.commerce;

public final class CommerceError extends RuntimeException {
  private final int status;
  private final String code;

  public CommerceError(int status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
