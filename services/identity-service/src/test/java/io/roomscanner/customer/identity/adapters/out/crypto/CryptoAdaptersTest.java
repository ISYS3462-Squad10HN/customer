package io.roomscanner.customer.identity.adapters.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class CryptoAdaptersTest {
  @Test
  void argon2idHashesAreSaltedAndVerifiable() {
    var hasher = new Argon2PasswordHasher();
    String first = hasher.hash("Synthetic1!");
    String second = hasher.hash("Synthetic1!");

    assertThat(first).startsWith("$argon2id$").doesNotContain("Synthetic1!");
    assertThat(first).isNotEqualTo(second);
    assertThat(hasher.matches("Synthetic1!", first)).isTrue();
    assertThat(hasher.matches("Synthetic2!", first)).isFalse();
  }

  @Test
  void sealedValuesRoundTripAndUseAFreshNonce() {
    var sealer = new AesGcmSecretSealer(new byte[32], new SecureRandom());
    byte[] first = sealer.seal("B1234567");
    byte[] second = sealer.seal("B1234567");

    assertThat(first).isNotEqualTo(second);
    assertThat(new String(first)).doesNotContain("B1234567");
    assertThat(sealer.open(first)).isEqualTo("B1234567");
  }

  @Test
  void tamperedOrForeignValuesAreRejected() {
    var sealer = new AesGcmSecretSealer(new byte[32], new SecureRandom());
    byte[] sealed = sealer.seal("B1234567");
    sealed[sealed.length - 1] ^= 1;
    assertThatThrownBy(() -> sealer.open(sealed)).isInstanceOf(IllegalArgumentException.class);

    byte[] otherKey = new byte[32];
    otherKey[0] = 1;
    byte[] foreign = new AesGcmSecretSealer(otherKey, new SecureRandom()).seal("B1234567");
    assertThatThrownBy(() -> sealer.open(foreign)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> sealer.open(new byte[] {2, 0}))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new AesGcmSecretSealer(new byte[16], new SecureRandom()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
