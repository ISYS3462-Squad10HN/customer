package io.roomscanner.customer.identity.adapters.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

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
  void onlyAFewPasswordsAreHashedAtOnce() throws Exception {
    var running = new AtomicInteger();
    var most = new AtomicInteger();
    var slow =
        new PasswordEncoder() {
          @Override
          public String encode(CharSequence raw) {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
              Thread.sleep(20);
              return "h:" + raw;
            } catch (InterruptedException ex) {
              throw new IllegalStateException(ex);
            } finally {
              running.decrementAndGet();
            }
          }

          @Override
          public boolean matches(CharSequence raw, String hash) {
            return encode(raw).equals(hash);
          }
        };
    // Registration and sign-in hold separate hashers but share the limit.
    var turns = new Semaphore(2, true);
    var registration = new Argon2PasswordHasher(slow, turns);
    var signIn = new Argon2PasswordHasher(slow, turns);
    try (var pool = Executors.newFixedThreadPool(10)) {
      List<Future<Boolean>> answers = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        boolean even = i % 2 == 0;
        answers.add(
            pool.submit(
                () -> even ? registration.hash("p").equals("h:p") : signIn.matches("p", "h:p")));
      }
      for (var answer : answers) {
        assertThat(answer.get(10, TimeUnit.SECONDS)).isTrue();
      }
    }
    assertThat(most.get()).isEqualTo(2);
  }

  @Test
  void aFailedHashGivesItsTurnBack() {
    var turns = new Semaphore(1, true);
    var broken =
        new PasswordEncoder() {
          @Override
          public String encode(CharSequence raw) {
            throw new IllegalStateException("synthetic failure");
          }

          @Override
          public boolean matches(CharSequence raw, String hash) {
            throw new IllegalStateException("synthetic failure");
          }
        };
    assertThatThrownBy(() -> new Argon2PasswordHasher(broken, turns).hash("p"))
        .hasMessage("synthetic failure");
    assertThat(turns.availablePermits()).isEqualTo(1);
  }

  @Test
  void theLimitFollowsTheProcessorsAndTheHeap() {
    long mib = 1024 * 1024;
    // The Testing profile: one processor and a 128 MiB heap.
    assertThat(Argon2PasswordHasher.atOnce(1, 128 * mib)).isEqualTo(1);
    assertThat(Argon2PasswordHasher.atOnce(8, 128 * mib)).isEqualTo(2);
    assertThat(Argon2PasswordHasher.atOnce(4, 4096 * mib)).isEqualTo(4);
    assertThat(Argon2PasswordHasher.atOnce(8, 16 * mib)).isEqualTo(1);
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
