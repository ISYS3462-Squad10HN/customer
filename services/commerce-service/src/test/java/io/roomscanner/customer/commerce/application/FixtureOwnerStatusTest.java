package io.roomscanner.customer.commerce.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.FixtureOwnerService.BookingStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** BookingStatusReply @ API 65f71cf: FOUND, TERMINAL_REJECTION or UNKNOWN by CP order ID. */
class FixtureOwnerStatusTest extends CommerceDatabaseTest {
  private final FixtureOwnerService owner = new FixtureOwnerService(jdbc, new CommerceOutbox(jdbc));
  private final UUID order = Ids.next();

  private void holds(String status, long revision) {
    jdbc.update(
        "insert into commerce_demo_owner values(?,?,?,?)", order, Ids.next(), revision, status);
  }

  @Test
  void noRecordIsUnknownNeverARejection() {
    assertThat(owner.status(order)).isEqualTo(new BookingStatus("UNKNOWN", null, null));
  }

  @Test
  void aHeldReservationIsFoundWithItsRevision() {
    holds("CONFIRMED", 2);
    assertThat(owner.status(order)).isEqualTo(new BookingStatus("FOUND", 2L, "CONFIRMED"));
  }

  @Test
  void aRejectionIsTerminalWithoutAReservationStatus() {
    holds("REJECTED", 2);
    assertThat(owner.status(order)).isEqualTo(new BookingStatus("TERMINAL_REJECTION", 2L, null));
  }
}
