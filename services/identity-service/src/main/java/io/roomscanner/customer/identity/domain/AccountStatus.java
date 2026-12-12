package io.roomscanner.customer.identity.domain;

public enum AccountStatus {
  PENDING_ACTIVATION,
  ACTIVE;

  /** Password login is denied before activation and allowed after it (CP-REG-S03). */
  public boolean allowsPasswordLogin() {
    return this == ACTIVE;
  }
}
