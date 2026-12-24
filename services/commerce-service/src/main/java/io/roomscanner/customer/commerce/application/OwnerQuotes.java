package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerTerms;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Instant;
import java.util.UUID;

/** Outbound port: the owner's price for a stay. */
public interface OwnerQuotes {
  /**
   * What the owner prices. The order ID stays with the order from this first question to its
   * refund.
   *
   * @param membershipValidUntil null for a customer without Premium
   * @param accepted the terms to confirm before a capture, or null when asking for a first price
   */
  record Ask(
      UUID orderId,
      Stay stay,
      Instant membershipValidUntil,
      boolean repriced,
      OwnerTerms accepted) {}

  /** The names are null when only confirming accepted terms. */
  record Offer(String providerName, String roomName, OwnerTerms terms, String appliedDiscountId) {}

  Offer quote(Ask ask);
}
