package io.roomscanner.customer.commerce.application;

import java.util.UUID;

public interface PaymentPort {
  record Result(
      String status, String reference, String account, String currency, long amountMinor) {}

  Result capture(UUID paymentId, String token, String currency, long amountMinor);

  Result settle(
      UUID actionId, String operation, String originalReference, String currency, long amountMinor);

  String account();
}
