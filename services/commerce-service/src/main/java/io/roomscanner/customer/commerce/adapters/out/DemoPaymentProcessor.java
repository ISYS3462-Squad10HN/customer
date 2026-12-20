package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.PaymentPort;
import java.time.Instant;
import java.util.UUID;

/** The demo controls drive either the local fixture ledger or a Stripe test-mode account. */
public interface DemoPaymentProcessor extends PaymentPort {
  /** Finish a pending capture, or start Premium, as the provider would. */
  Result complete(UUID id, String reference, String currency, long amount, boolean startPremium);

  /** Capture time from the processor's own record, or null when it is not a verified capture. */
  Instant capturedAt(UUID id, String reference);
}
