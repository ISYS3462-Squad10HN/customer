package io.roomscanner.customer.commerce.domain.booking;

import java.time.Instant;
import java.util.UUID;

/** Decision rules for POST /bookings against the pinned browser checkout contract. */
public final class CheckoutClaimPolicy {
  private CheckoutClaimPolicy() {}

  /**
   * The caller must supply only rows scoped to the authenticated customer. Read the key, handle and
   * intent under the same transaction that persists the selected decision. Refresh must serialize
   * on the same intent. Never store raw payment tokens in a fingerprint.
   */
  public static Decision decide(
      String requestFingerprint,
      KeyBinding byKey,
      Attempt byIntent,
      Quote quote,
      Instant now,
      OwnerCheck ownerCheck) {
    if (byKey != null) {
      return byKey.requestFingerprint().equals(requestFingerprint)
          ? new Replay(byKey.attempt(), false)
          : Refusal.IDEMPOTENCY_CONFLICT;
    }

    if (quote == null) {
      return Refusal.QUOTE_NOT_FOUND;
    }

    if (byIntent != null && byIntent.state() != AttemptState.DECLINED) {
      // Bind the new key to the same attempt and its own request fingerprint before returning.
      return new Replay(byIntent, true);
    }

    if (!quote.current()) {
      return Refusal.PRICE_CHANGED;
    }
    if (!now.isBefore(quote.expiresAt())) {
      return Refusal.QUOTE_EXPIRED;
    }
    if (ownerCheck == OwnerCheck.TERMS_CHANGED) {
      return Refusal.PRICE_CHANGED;
    }
    if (ownerCheck != OwnerCheck.MATCHED) {
      return Refusal.OWNER_UNAVAILABLE;
    }

    // The caller may invoke the gateway only after it durably inserts this new claim.
    return NewClaim.INSTANCE;
  }

  public record KeyBinding(String requestFingerprint, Attempt attempt) {}

  public record Attempt(UUID bookingId, UUID paymentId, AttemptState state) {}

  public record Quote(boolean current, Instant expiresAt) {}

  public enum AttemptState {
    PROCESSING,
    CAPTURED,
    DECLINED
  }

  public enum OwnerCheck {
    MATCHED,
    TERMS_CHANGED,
    UNAVAILABLE
  }

  public sealed interface Decision permits Replay, Refusal, NewClaim {}

  public record Replay(Attempt attempt, boolean bindNewKey) implements Decision {}

  public enum Refusal implements Decision {
    IDEMPOTENCY_CONFLICT,
    QUOTE_NOT_FOUND,
    PRICE_CHANGED,
    QUOTE_EXPIRED,
    OWNER_UNAVAILABLE
  }

  public enum NewClaim implements Decision {
    INSTANCE
  }
}
