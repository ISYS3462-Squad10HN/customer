package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Commerce compares capture time with its own clock, so the fixture must stamp from that clock. */
class FixturePaymentAdapterTest extends CommerceDatabaseTest {
  // Far from the database clock: a capture stamped by PostgreSQL cannot match it by accident.
  private static final Instant NOW = Instant.parse("2026-01-02T03:04:05.678901999Z");
  private static final Instant STORED = Instant.parse("2026-01-02T03:04:05.678901Z");
  private final FixturePaymentAdapter processor =
      new FixturePaymentAdapter(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void aSuccessfulCaptureIsStampedWithTheApplicationClock() {
    var id = Ids.next();

    var result = processor.capture(id, "demo_success", "USD", 5000);

    assertThat(result.capturedAt()).isEqualTo(STORED);
    assertThat(processor.lookup(id, null).orElseThrow().capturedAt()).isEqualTo(STORED);
  }

  @Test
  void completingAPendingCaptureIsStampedWithTheApplicationClock() {
    var id = Ids.next();
    var pending = processor.capture(id, "demo_pending", "USD", 5000);
    assertThat(pending.capturedAt()).isNull();

    var completed = processor.complete(id, pending.reference(), "USD", 5000, false);

    assertThat(completed.capturedAt()).isEqualTo(STORED);
    assertThat(processor.capturedAt(id, completed.reference())).isEqualTo(STORED);
  }
}
