package io.roomscanner.customer.discovery.application;

import java.util.Set;

/** PP room markets. Expanded codes are accepted only in the Testing image. */
public final class ProviderMarkets {
  private static final Set<String> STOCK = Set.of("JP-TYO", "KR-SEL");

  private ProviderMarkets() {}

  public static boolean allows(String code, boolean testingMarkets) {
    return code != null
        && (STOCK.contains(code) || (testingMarkets && code.matches("(JP|KR)-[A-Z]{3}")));
  }
}
