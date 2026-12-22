package io.roomscanner.customer.identity.application;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Fails fast while one login destination is down (CP-LOGIN-U06, #95). Each destination has its own
 * breaker, so an outage of one account shard leaves the other usable.
 *
 * <ul>
 *   <li>Closed: calls pass. A run of failures with no success in between opens the breaker.
 *   <li>Open: calls fail at once, without reaching the destination, until the wait is over.
 *   <li>Half-open: one call probes the destination while the others still fail at once. Success
 *       closes the breaker; failure opens it for another wait.
 * </ul>
 *
 * <p>Only an exception counts as a failure. "No such account" is a normal answer.
 */
public final class CircuitBreaker {
  private static final Logger LOG = Logger.getLogger(CircuitBreaker.class.getName());

  /**
   * @param failures consecutive failures that open the breaker
   * @param openFor how long it stays open before a probe
   */
  public record Settings(int failures, Duration openFor) {
    public static final Settings LOGIN = new Settings(3, Duration.ofSeconds(10));

    public Settings {
      if (failures < 1 || !openFor.isPositive()) {
        throw new IllegalArgumentException("Breaker settings must be positive");
      }
    }
  }

  /** The destination was not called. */
  public static final class OpenException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    OpenException(String destination) {
      super("Circuit open: " + destination);
    }
  }

  private enum State {
    CLOSED,
    OPEN,
    HALF_OPEN
  }

  private final String destination;
  private final Settings settings;
  private final LongSupplier nanoTime;
  private State state = State.CLOSED;
  private int failures;
  private long openedAt;
  // Increases on every state change, so a slow call from an earlier state changes nothing.
  private long generation;

  /**
   * @param nanoTime a monotonic source such as {@link System#nanoTime}, so a corrected wall clock
   *     cannot shorten or extend the wait
   */
  public CircuitBreaker(String destination, Settings settings, LongSupplier nanoTime) {
    this.destination = Objects.requireNonNull(destination);
    this.settings = Objects.requireNonNull(settings);
    this.nanoTime = Objects.requireNonNull(nanoTime);
  }

  /**
   * @throws OpenException without calling the destination, while the breaker is open
   */
  public <T> T call(Supplier<T> work) {
    long permit = enter();
    boolean answered = false;
    try {
      T result = work.get();
      answered = true;
      return result;
    } finally {
      leave(permit, answered);
    }
  }

  private synchronized long enter() {
    if (state == State.OPEN && nanoTime.getAsLong() - openedAt >= settings.openFor().toNanos()) {
      become(State.HALF_OPEN);
      return generation;
    }
    if (state != State.CLOSED) {
      throw new OpenException(destination);
    }
    return generation;
  }

  private synchronized void leave(long permit, boolean answered) {
    if (permit != generation) {
      return;
    }
    if (answered) {
      failures = 0;
      if (state == State.HALF_OPEN) {
        become(State.CLOSED);
      }
    } else if (state == State.HALF_OPEN || ++failures >= settings.failures()) {
      openedAt = nanoTime.getAsLong();
      become(State.OPEN);
    }
  }

  private void become(State next) {
    state = next;
    failures = 0;
    generation++;
    LOG.log(Level.WARNING, "Login destination {0}: circuit {1}", new Object[] {destination, next});
  }
}
