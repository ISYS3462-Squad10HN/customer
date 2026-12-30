package io.roomscanner.customer.commerce.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** A Stripe test-mode account, or the local fixture ledger when the demo runs without a key. */
public interface DemoPaymentProcessor extends PaymentPort {
  /**
   * A Premium card-form charge, collected at once. Attempt 1 shares the payment's idempotency key
   * with every other capture; a later attempt follows a refusal that proved nothing was charged.
   */
  default Result capture(UUID id, String token, String currency, long amount, int attempt) {
    return capture(id, token, currency, amount);
  }

  /** Finish a pending capture, or start Premium, as the provider would. */
  Result complete(UUID id, String reference, String currency, long amount, boolean startPremium);

  /** Capture time from the processor's own record, or null when it is not a verified capture. */
  Instant capturedAt(UUID id, String reference);

  /** True when the browser's card form can pay: only a real processor accepts its tokens. */
  boolean acceptsCardTokens();

  /** The client secret the browser needs for a bank challenge, only while one is pending. */
  Optional<String> nextActionSecret(UUID id, String reference);
}
