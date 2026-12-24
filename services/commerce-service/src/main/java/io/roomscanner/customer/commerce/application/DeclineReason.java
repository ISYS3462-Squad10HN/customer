package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;

/**
 * Contract PaymentDeclineReason with the wording the customer sees. Provider text never leaves the
 * server. AUTHENTICATION_REQUIRED is reserved by the contract and deliberately absent.
 */
public enum DeclineReason {
  INSUFFICIENT_FUNDS("Your account has insufficient funds. Use a different payment method."),
  CARD_EXPIRED("Your card has expired. Use another card."),
  INVALID_PAYMENT_DETAILS("Check your card details and try again."),
  PAYMENT_METHOD_UNSUPPORTED("This payment method isn't supported. Use a different card."),
  ISSUER_DECLINED("Your bank declined the payment. Contact your bank or use a different method."),
  OTHER("Your payment was declined. Check your payment details or use a different method.");

  private final String message;

  DeclineReason(String message) {
    this.message = message;
  }

  public String message() {
    return message;
  }

  /** A null reason means no reliable mapping: the contract omits it and uses general wording. */
  public static CommerceError declined(DeclineReason reason) {
    return new CommerceError(
        402, "PAYMENT_DECLINED", (reason == null ? OTHER : reason).message, reason);
  }
}
