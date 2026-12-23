package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;

/** Admission only: recovery, callback, entitlement and outbox processing remain enabled. */
public final class CheckoutAdmission {
  private CheckoutAdmission() {}

  public static void requireOpen(boolean enabled) {
    if (!enabled) {
      throw new CommerceError(
          503, "SERVICE_UNAVAILABLE", "New payments are paused. Check your existing payment.");
    }
  }
}
