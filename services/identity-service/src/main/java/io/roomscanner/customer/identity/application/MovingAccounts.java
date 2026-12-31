package io.roomscanner.customer.identity.application;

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
   * Asks the shard that has the account. While it moves, both shards can have it and refuse changes
   * ({@link AccountMoving}), and then one of them no longer knows it. So no such answer counts
   * before the directory has been asked where the account is now. Even if it still names the same
   * shard, that shard is asked again, because the account can have arrived after the first time.
   *
   * @param first the route to try first, which can be outdated
   * @param route where the directory says the account is
   * @param missed whether the answer counts only if the account is there now
   * @throws AccountMoving when the account has not arrived in time
   */
  static <R, T> T follow(
      R first, Supplier<Optional<R>> route, Function<R, T> ask, Predicate<T> missed) {
    R asked = first;
    for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
      T answer = null;
      boolean moving = false;
      try {
        answer = ask.apply(asked);
        if (!missed.test(answer)) {
          return answer;
        }
      } catch (AccountMoving ex) {
        moving = true;
      }
      R now = route.get().orElse(asked);
      if (now.equals(asked)) {
        if (moving) {
          pause();
        } else if (attempt > 0) {
          // The directory named this shard before it was asked, and still does.
          return answer;
        }
      }
      asked = now;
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
