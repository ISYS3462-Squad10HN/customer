package io.roomscanner.customer.discovery.application;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public final class StayRules {
  private StayRules() {}

  /** The local JP/KR Provider applies this limit to dated catalogue requests. */
  public static boolean exceedsLocalLimit(String country, LocalDate arrival, LocalDate departure) {
    return ("JP".equals(country) || "KR".equals(country))
        && arrival != null
        && departure != null
        && ChronoUnit.DAYS.between(arrival, departure) > 30;
  }
}
