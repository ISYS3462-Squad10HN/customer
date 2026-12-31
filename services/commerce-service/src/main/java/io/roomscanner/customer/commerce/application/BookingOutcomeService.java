package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Accepts normalized replies only from the trusted local provider adapter. */
@Service
@Profile("commerce")
public class BookingOutcomeService {
  private static final Set<String> TERMINAL =
      Set.of("REJECTED", "CANCELLED_BY_PROVIDER", "CANCELLED_BY_CUSTOMER");
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final SettlementService settlement;
  private final CommerceOutbox outbox;

  /** The first review date in a hotel's message, or no date when the hotel left it out. */
  public record ReviewStart(LocalDate date) {}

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
      UUID bookingId, long revision, String outcome, UUID namedBookingId, UUID action) {
    apply(bookingId, revision, outcome, namedBookingId, action, null, null);
  }

  /** A null review start means that this kind of message never carries one. */
  public void apply(
      UUID bookingId,
      long revision,
      String outcome,
      UUID namedBookingId,
      UUID action,
      ReviewStart reviewStart) {
    apply(bookingId, revision, outcome, namedBookingId, action, reviewStart, null);
  }

  void apply(
      UUID bookingId,
      long revision,
      String outcome,
      UUID namedBookingId,
      UUID action,
      ReviewStart reviewStart,
      UUID eventId) {
    if ("OUTCOME_UNKNOWN".equals(outcome) || "BOOKING_NOT_FOUND".equals(outcome)) return;
    UUID payment =
        tx.execute(
            ignored -> {
              var rows =
                  jdbc.queryForList(
                      """
          select b.*,p.captured_at from commerce_booking b join commerce_payment p on p.id=b.payment_id
            and p.booking_id=b.id and p.customer_id=b.customer_id and p.currency=b.currency
            and p.amount_minor=b.amount_minor where b.id=? for update of b,p
          """,
                      bookingId);
              if (rows.isEmpty()) throw invalid();
              var booking = rows.getFirst();
              // Persist PP's stable event ID in the same transaction as the order revision.
              // A retry after rollback is allowed; a committed duplicate never moves money.
              if (eventId != null
                  && jdbc.update(
                          "insert into commerce_inbox(source,event_id) values ('provider-outcome',?) on conflict do nothing",
                          eventId.toString())
                      == 0) return null;
              String state = (String) booking.get("status");
              if (TERMINAL.contains(state)) return null;
              if (revision <= (long) booking.get("revision")) {
                if ("CONFIRMED".equals(outcome) && reviewStart != null)
                  reconcileReviewStart(bookingId, revision, namedBookingId, reviewStart.date());
                return null;
              }
              if (booking.get("captured_at") == null || outcome == null) throw invalid();
              var previous = (UUID) booking.get("provider_booking_id");
              // A rejection never names a booking, even one that was waiting for approval.
              var providerBookingId =
                  namedBookingId == null && "REJECTED".equals(outcome) ? previous : namedBookingId;
              if (previous != null && !previous.equals(providerBookingId)) throw invalid();
              boolean cancelling = state.equals("CANCELLATION_REQUESTED");
              String restore = (String) booking.get("before_cancel");
              String next = outcome;
              UUID paymentId = (UUID) booking.get("payment_id");
              switch (outcome) {
                case "CANCEL_REFUSED" -> {
                  if (!cancelling || action != null) throw invalid();
                  next = restore;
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
        update commerce_booking set revision=?,status=?,provider_booking_id=?,before_cancel=?,
          review_eligible_from=case when ? then ?::date else review_eligible_from end,
          review_start_revision=case when ? then ? else review_start_revision end where id=?
        """,
                  revision,
                  next,
                  providerBookingId,
                  "CANCELLATION_REQUESTED".equals(next) ? restore : null,
                  reviewStart != null,
                  reviewStart == null ? null : reviewStart.date(),
                  reviewStart != null,
                  revision,
                  bookingId);
              if ("CONFIRMED".equals(next)) announceConfirmation(bookingId);
              return paymentId;
            });
    if (payment != null) settlement.execute(payment);
  }

  /**
   * A status reply can confirm a revision before the hotel's own confirmation arrives with the
   * review date. A valid earlier date may carry forward; an invalid earlier date is not a decision
   * for the new revision. A conflicting current-revision date clears the date, and the booking is
   * sent to Reviews again, which blocks a stay when one revision has two contents. No money moves
   * here.
   */
  private void reconcileReviewStart(
      UUID bookingId, long revision, UUID providerBookingId, LocalDate date) {
    jdbc.update(
        """
        with known as (
          select id,review_eligible_from as date,
            case when review_eligible_from is distinct from check_in and review_start_revision is distinct from revision
                or review_eligible_from=?::date then ?::date end as next
          from commerce_booking
          where id=? and revision=? and provider_booking_id=?
            and case status when 'CANCELLATION_REQUESTED' then before_cancel else status end='CONFIRMED'
        )
        update commerce_booking b set review_eligible_from=known.next,review_start_revision=b.revision,
          evidence_revision=case when known.next is distinct from known.date
            then least(b.evidence_revision,b.revision-1) else b.evidence_revision end
        from known where b.id=known.id
        """,
        date,
        date,
        bookingId,
        revision,
        providerBookingId);
  }

  /** A refused cancellation is not an order change, so the owner's revision stays as it is. */
  void cancelRefused(UUID bookingId, long outboxId) {
    tx.executeWithoutResult(
        ignored -> {
          // The refusal and its consumed-command receipt commit together. A replay of an older
          // cancellation must never restore a newly requested cancellation after a crash.
          int consumed =
              jdbc.update(
                  """
              insert into commerce_inbox(source,event_id)
              select 'local',id::text from commerce_outbox
              where id=? and kind='BOOKING_CANCEL' and aggregate_id=?
              on conflict do nothing
              """,
                  outboxId,
                  bookingId);
          if (consumed == 0) return;
          var restored =
              jdbc.queryForList(
                  """
        with refused as (
          select id,before_cancel from commerce_booking
          where id=? and status='CANCELLATION_REQUESTED' for update
        )
        update commerce_booking b set status=refused.before_cancel,before_cancel=null
        from refused where b.id=refused.id
        returning b.status='CONFIRMED'
        """,
                  Boolean.class,
                  bookingId);
          if (restored.contains(true)) announceConfirmation(bookingId);
        });
  }

  /**
   * Both teams agreed that the customer hears about a confirmed, paid stay at once, without waiting
   * for the hotel's money. The outbox keeps one confirmation per booking, so a repeat adds nothing.
   */
  private void announceConfirmation(UUID bookingId) {
    outbox.enqueue(
        "BOOKING_CONFIRMED",
        bookingId,
        bookingId.toString(),
        "{\"bookingId\":\"" + bookingId + "\"}");
  }

  private static CommerceError invalid() {
    return new CommerceError(
        409, "OUTCOME_MISMATCH", "The provider decision does not match this booking.");
  }
}
