package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** What a request does when the account it needs moves to the other shard at that moment (#97). */
final class MovingAccounts {
  // A move is a few short database calls. If one stopped halfway, the answer is 503 after a second.
  private static final int ATTEMPTS = 20;
  private static final Duration PAUSE = Duration.ofMillis(50);

  private MovingAccounts() {}

  /**
   * Asks the shard that has the account. A shard that the account is leaving refuses changes
   * ({@link AccountMoving}) and then no longer knows it. So neither answer counts before the
   * directory has been asked where the account is now.
   *
   * @param first the shard to ask first
   * @param route where the directory says the account is
   * @param missed whether the answer could mean that the account is not in this shard
   * @throws AccountMoving when the account has not arrived in time
   */
  static <T> T follow(
      ShardId first,
      Supplier<Optional<ShardId>> route,
      Function<ShardId, T> ask,
      Predicate<T> missed) {
    ShardId shard = first;
    for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
      T answer = null;
      boolean moving = false;
      try {
        answer = ask.apply(shard);
        if (!missed.test(answer)) {
          return answer;
        }
      } catch (AccountMoving ex) {
        moving = true;
      }
      ShardId now = route.get().orElse(shard);
      if (now == shard) {
        if (!moving) {
          return answer;
        }
        pause();
      }
      shard = now;
    }
    throw new AccountMoving();
  }

  static void pause() {
    try {
      Thread.sleep(PAUSE);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AccountMoving();
    }
  }
}
