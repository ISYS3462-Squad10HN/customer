package io.roomscanner.customer.commerce.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The payment-provider accounts that hotels are paid into. Any method can throw when it is down.
 */
public interface HotelAccounts {
  enum State {
    NOT_STARTED,
    ACTION_REQUIRED,
    IN_REVIEW,
    READY,
    RESTRICTED
  }

  /** A single-use link that opens the provider's personal details. Never store or log it. */
  record SetupLink(String url, Instant expiresAt) {}

  /** The payment provider definitely created nothing, so a later request may start again. */
  final class Refused extends RuntimeException {
    public Refused() {
      super("Payout account refused");
    }
  }

  boolean canPay(String countryCode);

  /** Finds an account whose creation reply was lost. Throws when the evidence is ambiguous. */
  Optional<String> find(UUID providerId);

  /** Repeating the same attempt never creates a second account. */
  String create(UUID attempt, UUID providerId, String countryCode, String contactEmail);

  State state(String account);

  SetupLink setupLink(String account);
}
