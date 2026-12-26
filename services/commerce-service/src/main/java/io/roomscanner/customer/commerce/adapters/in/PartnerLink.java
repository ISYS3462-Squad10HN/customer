package io.roomscanner.customer.commerce.adapters.in;

/** Who answers for partner stays. The two modes return different orders, so the browser asks. */
public record PartnerLink(String mode) {
  static final PartnerLink PMS = new PartnerLink("PMS");
  static final PartnerLink SIMULATED = new PartnerLink("SIMULATED");
}
