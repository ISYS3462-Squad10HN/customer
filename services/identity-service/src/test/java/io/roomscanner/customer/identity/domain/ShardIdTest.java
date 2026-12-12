package io.roomscanner.customer.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ShardIdTest {
  @Test
  void operatingCountriesHaveFixedShards() {
    assertThat(ShardId.forResidence("JP")).isEqualTo(ShardId.A);
    assertThat(ShardId.forResidence("KR")).isEqualTo(ShardId.B);
  }

  @Test
  void otherCountriesMapStablyAndUseBothShards() {
    Set<ShardId> used =
        Arrays.stream(Locale.getISOCountries())
            .map(ShardId::forResidence)
            .collect(Collectors.toSet());
    assertThat(used).containsExactlyInAnyOrder(ShardId.A, ShardId.B);
    // Pinned values: changing the hash would strand existing accounts on the wrong shard.
    // CRC32("VN") = 1012696250 (even), CRC32("TH") = 3876143885 (odd).
    assertThat(ShardId.forResidence("VN")).isEqualTo(ShardId.A);
    assertThat(ShardId.forResidence("TH")).isEqualTo(ShardId.B);
  }

  @Test
  void rejectsMalformedCountriesAndParsesOnlyKnownShards() {
    assertThatThrownBy(() -> ShardId.forResidence("jp"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ShardId.forResidence(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(ShardId.parse("A")).contains(ShardId.A);
    assertThat(ShardId.parse("C")).isEmpty();
    assertThat(ShardId.parse(null)).isEmpty();
  }
}
