package io.roomscanner.customer.identity.adapters.out.crypto;

import io.roomscanner.customer.identity.application.RegistrationPorts.PasswordHasher;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Argon2id with Spring Security's current recommended parameters. Each hash holds 16 MiB while it
 * runs, so only a few run at once and the rest wait their turn. Without that limit, a handful of
 * simultaneous sign-ins use up a small heap, and every request in the service fails.
 */
public final class Argon2PasswordHasher implements PasswordHasher {
  private static final long HASH_BYTES = 16L * 1024 * 1024;

  // One limit for the process: registration, sign-in and password reset each have a hasher.
  private static final Semaphore TURNS =
      new Semaphore(
          atOnce(Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory()),
          true);

  private final PasswordEncoder encoder;
  private final Semaphore turns;

  public Argon2PasswordHasher() {
    this(Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8(), TURNS);
  }

  Argon2PasswordHasher(PasswordEncoder encoder, Semaphore turns) {
    this.encoder = encoder;
    this.turns = turns;
  }

  /** One per processor, because more would only share it, and at most a third of the heap. */
  static int atOnce(int processors, long heapBytes) {
    return (int) Math.max(1, Math.min(processors, heapBytes / 3 / HASH_BYTES));
  }

  @Override
  public String hash(String rawPassword) {
    return inTurn(() -> encoder.encode(rawPassword));
  }

  public boolean matches(String rawPassword, String hash) {
    return inTurn(() -> encoder.matches(rawPassword, hash));
  }

  /** The wait is bounded by the server's request threads. */
  private <T> T inTurn(Supplier<T> work) {
    turns.acquireUninterruptibly();
    try {
      return work.get();
    } finally {
      turns.release();
    }
  }
}
