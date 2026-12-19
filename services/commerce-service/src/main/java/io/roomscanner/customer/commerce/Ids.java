package io.roomscanner.customer.commerce;

import java.util.UUID;

public final class Ids {
  private Ids() {}

  public static UUID next() {
    var random = UUID.randomUUID();
    return new UUID(
        (System.currentTimeMillis() << 16) | 0x7000L | (random.getMostSignificantBits() & 0xfffL),
        random.getLeastSignificantBits());
  }
}
