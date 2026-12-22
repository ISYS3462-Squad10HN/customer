package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.application.CircuitBreaker.OpenException;
import io.roomscanner.customer.identity.application.CircuitBreaker.Settings;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** CP-LOGIN-U06: open, fail fast, probe and recover. */
class CircuitBreakerTest {
  final AtomicLong time = new AtomicLong(Long.MAX_VALUE - 5); // nanoTime may overflow
  final AtomicInteger calls = new AtomicInteger();
  final CircuitBreaker breaker =
      new CircuitBreaker("test", new Settings(3, Duration.ofSeconds(10)), time::get);

  void fail() {
    assertThatThrownBy(
            () ->
                breaker.call(
                    () -> {
                      calls.incrementAndGet();
                      throw new IllegalStateException("synthetic outage");
                    }))
        .hasMessage("synthetic outage");
  }

  String succeed() {
    return breaker.call(
        () -> {
          calls.incrementAndGet();
          return "ok";
        });
  }

  void pass(Duration duration) {
    time.addAndGet(duration.toNanos());
  }

  @Test
  void opensAfterConsecutiveFailuresAndStopsCallingTheDestination() {
    fail();
    fail();
    assertThat(succeed()).isEqualTo("ok");
    fail();
    fail();
    fail();
    assertThat(calls).hasValue(6);

    pass(Duration.ofMillis(9_999));
    assertThatThrownBy(this::succeed).isInstanceOf(OpenException.class);
    assertThat(calls).hasValue(6);
  }

  @Test
  void oneProbeDecidesWhetherToResume() {
    fail();
    fail();
    fail();
    pass(Duration.ofSeconds(10));
    fail();
    assertThatThrownBy(this::succeed).isInstanceOf(OpenException.class);

    pass(Duration.ofSeconds(10));
    String probe =
        breaker.call(
            () -> {
              // Other callers do not join the probe.
              assertThatThrownBy(this::succeed).isInstanceOf(OpenException.class);
              return "recovered";
            });
    assertThat(probe).isEqualTo("recovered");
    assertThat(succeed()).isEqualTo("ok");
    fail();
    assertThat(succeed()).isEqualTo("ok");
  }

  @Test
  void aSlowCallFromBeforeTheOutageDoesNotCloseTheBreaker() {
    String slow =
        breaker.call(
            () -> {
              fail();
              fail();
              fail();
              return "late";
            });
    assertThat(slow).isEqualTo("late");
    assertThatThrownBy(this::succeed).isInstanceOf(OpenException.class);
  }

  @Test
  void settingsMustBePositive() {
    assertThatThrownBy(() -> new Settings(0, Duration.ofSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Settings(1, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
