package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;

/** Outbound port: the owner's current price for a stay. */
public interface OwnerQuotes {
  record Offer(String providerName, String roomName, OwnerPrice price) {}

  Offer quote(Stay stay, boolean premium, boolean repriced);
}
