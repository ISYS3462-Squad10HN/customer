package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Simulates the other side of the local broker. It never contacts a partner or moves money. */
@Service
@Profile("commerce-demo")
public class FixtureOwnerService {
  private final JdbcTemplate db;
  private final CommerceOutbox outbox;

  public FixtureOwnerService(JdbcTemplate db, CommerceOutbox outbox) {
    this.db = db;
    this.outbox = outbox;
  }

  @Transactional
  public void request(UUID id, boolean cancel) {
    var rows =
        db.queryForList(
            """
        select b.status from commerce_booking b join commerce_payment p on b.payment_id=p.id
          where b.id=? and p.captured_at is not null for update of b""",
            id);
    if (rows.isEmpty()) return;
    if (cancel && !"CANCELLATION_REQUESTED".equals(rows.getFirst().get("status"))) return;
    if (!cancel) {
      if (db.update(
              "insert into commerce_demo_owner values(?,?,1,'PENDING_APPROVAL') on conflict do nothing",
              id,
              Ids.next())
          == 0) return;
    } else {
      db.update(
          """
        insert into commerce_demo_owner values(?,null,1,'CANCELLED_BY_CUSTOMER')
        on conflict(booking_id) do update set status='CANCELLED_BY_CUSTOMER',revision=commerce_demo_owner.revision+1
        where commerce_demo_owner.status in ('PENDING_APPROVAL','CONFIRMED')""",
          id);
    }
    relay(id);
  }

  /** BookingStatusReply (API 65f71cf) by CP order ID. No record is UNKNOWN, never a refusal. */
  public record BookingStatus(String result, Long revision, String bookingStatus) {}

  public BookingStatus status(UUID orderId) {
    var rows =
        db.queryForList(
            "select revision,status from commerce_demo_owner where booking_id=?", orderId);
    if (rows.isEmpty()) return new BookingStatus("UNKNOWN", null, null);
    long revision = (long) rows.getFirst().get("revision");
    String status = (String) rows.getFirst().get("status");
    return "REJECTED".equals(status)
        ? new BookingStatus("TERMINAL_REJECTION", revision, null)
        : new BookingStatus("FOUND", revision, status);
  }

  @Transactional
  public void decide(UUID customer, UUID id, String outcome) {
    var current =
        db.queryForList(
            "select status from commerce_booking where customer_id=? and id=? for update",
            String.class,
            customer,
            id);
    if (current.isEmpty()) throw new CommerceError(404, "NOT_FOUND", "Booking not found.");
    var expected =
        switch (outcome) {
          case "CONFIRMED", "REJECTED" -> "PENDING_APPROVAL";
          case "CANCELLED_BY_PROVIDER" -> "CONFIRMED";
          default -> throw new IllegalArgumentException();
        };
    int updated =
        db.update(
            "update commerce_demo_owner set status=?,revision=revision+1 where booking_id=? and status=?",
            outcome,
            id,
            expected);
    if (updated == 0) {
      if (Boolean.TRUE.equals(
          db.queryForObject(
              "select exists(select 1 from commerce_demo_owner where booking_id=? and status=?)",
              Boolean.class,
              id,
              outcome))) return;
      throw new CommerceError(
          409, "OUTCOME_MISMATCH", "Refresh the order to see its current status.");
    }
    relay(id);
  }

  private void relay(UUID id) {
    var row =
        db.queryForMap(
            """
        select o.revision, jsonb_build_object('status',o.status,'revision',o.revision,'reservation',o.reservation_id,
        'reviewEligibleFrom',b.check_in,
        'actionId',case when o.status='PENDING_APPROVAL' then null else gen_random_uuid() end)::text as payload
        from commerce_demo_owner o join commerce_booking b on b.id=o.booking_id where o.booking_id=?""",
            id);
    outbox.enqueue(
        "FIXTURE_OUTCOME", id, id + ":" + row.get("revision"), (String) row.get("payload"));
  }
}
