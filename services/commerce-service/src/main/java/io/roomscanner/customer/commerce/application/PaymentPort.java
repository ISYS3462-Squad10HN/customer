package io.roomscanner.customer.commerce.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PaymentPort {
  record Result(
      String status,
      String reference,
      String account,
      String currency,
      long amountMinor,
      Instant capturedAt) {
    public Result(
        String status, String reference, String account, String currency, long amountMinor) {
      this(status, reference, account, currency, amountMinor, null);
    }
  }

  Result capture(UUID paymentId, String token, String currency, long amountMinor);

  /** Read the known object, or search by original attempt. Absence is not a decline. */
  Optional<Result> lookup(UUID paymentId, String providerReference);

  Optional<Result> lookupRefund(UUID actionId, String originalReference);

  Result settle(
      UUID actionId, String operation, String originalReference, String currency, long amountMinor);

  String account();
}
