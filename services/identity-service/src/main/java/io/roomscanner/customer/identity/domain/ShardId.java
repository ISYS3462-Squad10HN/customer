package io.roomscanner.customer.identity.domain;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.zip.CRC32;

/**
 * Account shard, selected from the country of residence (Customer-Data-Model.md, "Account shard
 * key"). Japan goes to A and South Korea to B; any other country uses a stable hash of its code.
 */
public enum ShardId {
  A,
  B;

  public static ShardId forResidence(String country) {
    if (country == null || !country.matches("[A-Z]{2}")) {
      throw new IllegalArgumentException("Expected an ISO 3166-1 alpha-2 country code");
    }
    return switch (country) {
      case "JP" -> A;
      case "KR" -> B;
      default -> {
        // CRC32 is fixed by its specification, so the mapping never changes between releases.
        var crc = new CRC32();
        crc.update(country.getBytes(StandardCharsets.US_ASCII));
        yield crc.getValue() % 2 == 0 ? A : B;
      }
    };
  }

  public static Optional<ShardId> parse(String value) {
    for (ShardId shard : values()) {
      if (shard.name().equals(value)) {
        return Optional.of(shard);
      }
    }
    return Optional.empty();
  }
}
