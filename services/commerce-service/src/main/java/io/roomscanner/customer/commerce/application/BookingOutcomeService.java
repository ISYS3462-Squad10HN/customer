package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Accepts normalized replies only from the trusted local provider adapter. */
@Service
@Profile("commerce-demo")
public class BookingOutcomeService {
  private static final Set<String> TERMINAL =
      Set.of("REJECTED", "CANCELLED_BY_PROVIDER", "CANCELLED_BY_CUSTOMER");
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final SettlementService settlement;
  private final CommerceOutbox outbox;

  public BookingOutcomeService(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      SettlementService settlement,
      CommerceOutbox outbox) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.settlement = settlement;
    this.outbox = outbox;
  }

  public void apply(
      UUID bookingId, long revision, String outcome, UUID providerBookingId, UUID action) {
    if ("OUTCOME_UNKNOWN".equals(outcome) || "BOOKING_NOT_FOUND".equals(outcome)) return;
    UUID payment =
        tx.execute(
            ignored -> {
              var rows =
                  jdbc.queryForList(
                      """
          select b.*,p.captured_at,p.released_at from commerce_booking b join commerce_payment p on p.id=b.payment_id
            and p.booking_id=b.id and p.customer_id=b.customer_id and p.currency=b.currency
            and p.amount_minor=b.amount_minor where b.id=? for update of b,p
          """,
                      bookingId);
              if (rows.isEmpty()) throw invalid();
              var booking = rows.getFirst();
              String state = (String) booking.get("status");
              if (TERMINAL.contains(state) || revision <= (long) booking.get("revision"))
                return null;
              if (booking.get("captured_at") == null || outcome == null) throw invalid();
              var previous = booking.get("provider_booking_id");
              if (previous != null && !previous.equals(providerBookingId)) throw invalid();
              boolean cancelling = state.equals("CANCELLATION_REQUESTED");
              String restore = (String) booking.get("before_cancel");
              String next = outcome;
              UUID paymentId = (UUID) booking.get("payment_id");
              switch (outcome) {
                case "CANCEL_REFUSED" -> {
                  if (!cancelling || action != null) throw invalid();
                  next = restore;
                  // A release may have completed while the owner was considering cancellation.
                  if ("CONFIRMED".equals(restore) && booking.get("released_at") != null)
                    settlement.notifyConfirmation(bookingId);
                }
                case "PENDING_APPROVAL" -> {
                  if (providerBookingId == null
                      || action != null
                      || "CONFIRMED".equals(cancelling ? restore : state)) throw invalid();
                  if (cancelling) {
                    restore = outcome;
                    next = state;
                  }
                }
                case "CONFIRMED" -> {
                  if (providerBookingId == null) throw invalid();
                  settlement.authorize(paymentId, "RELEASE", action);
                  if (cancelling) {
                    restore = outcome;
                    next = state;
                  }
                }
                case "REJECTED", "CANCELLED_BY_PROVIDER", "CANCELLED_BY_CUSTOMER" -> {
                  if ("REJECTED".equals(outcome)
                      && ("CONFIRMED".equals(cancelling ? restore : state)
                          || previous == null && providerBookingId != null)) throw invalid();
                  if ("CANCELLED_BY_CUSTOMER".equals(outcome) && !cancelling) throw invalid();
                  if ("CANCELLED_BY_PROVIDER".equals(outcome) && providerBookingId == null)
                    throw invalid();
                  settlement.authorize(paymentId, "REFUND", action);
                  outbox.enqueue(
                      "BOOKING_CANCELLED",
                      bookingId,
                      bookingId.toString(),
                      "{\"bookingId\":\"" + bookingId + "\",\"status\":\"" + outcome + "\"}");
                }
                default -> throw invalid();
              }
              jdbc.update(
                  """
        update commerce_booking set revision=?,status=?,provider_booking_id=?,before_cancel=? where id=?
        """,
                  revision,
                  next,
                  providerBookingId,
                  "CANCELLATION_REQUESTED".equals(next) ? restore : null,
                  bookingId);
              return paymentId;
            });
    if (payment != null) settlement.execute(payment);
  }

  private static CommerceError invalid() {
    return new CommerceError(
        409, "OUTCOME_MISMATCH", "The provider decision does not match this booking.");
  }
}
