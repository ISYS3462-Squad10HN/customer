package io.roomscanner.customer.commerce.application;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.roomscanner.customer.commerce.CommerceError;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Applies what the Provider Portal decided about a paid order, known by the order ID it was sent.
 */
@Service
@Profile("commerce")
public class OwnerDecisionService {
  private final JdbcTemplate jdbc;
  private final BookingOutcomeService outcomes;

  public OwnerDecisionService(JdbcTemplate jdbc, BookingOutcomeService outcomes) {
    this.jdbc = jdbc;
    this.outcomes = outcomes;
  }

  public record PaymentAction(String id, long amountMinor, String currency) {}

  /** The owner's IDs are opaque text. The action is null when no money moves. */
  public record Decision(
      long revision,
      String status,
      String bookingId,
      PaymentAction action,
      BookingOutcomeService.ReviewStart reviewStart) {}

  private record PaidBooking(UUID id, long amountMinor, String currency) {}

  public void apply(UUID orderId, Decision decision) {
    apply(orderId, decision, null);
  }

  public void applyOutcome(UUID orderId, Decision decision, UUID eventId) {
    apply(orderId, decision, java.util.Objects.requireNonNull(eventId));
  }

  private void apply(UUID orderId, Decision decision, UUID eventId) {
    var booking = paidBooking(orderId);
    var action = decision.action();
    // Only a full release or refund of the captured payment is supported.
    if (action != null
        && (action.amountMinor() != booking.amountMinor()
            || !action.currency().equals(booking.currency()))) {
      throw new CommerceError(
          409, "OUTCOME_MISMATCH", "The provider decision does not match this payment.");
    }
    outcomes.apply(
        booking.id(),
        decision.revision(),
        decision.status(),
        localId(decision.bookingId()),
        action == null ? null : localId(action.id()),
        decision.reviewStart(),
        eventId);
  }

  public void cancelRefused(UUID orderId, long outboxId) {
    outcomes.cancelRefused(paidBooking(orderId).id(), outboxId);
  }

  private PaidBooking paidBooking(UUID orderId) {
    return jdbc
        .query(
            """
            select b.id,b.amount_minor,b.currency from commerce_quote q
            join commerce_booking b on b.quote_id=q.id join commerce_payment p on p.id=b.payment_id
            where q.order_id=? and p.captured_at is not null
            """,
            (row, n) ->
                new PaidBooking(row.getObject(1, UUID.class), row.getLong(2), row.getString(3)),
            orderId)
        .stream()
        .findFirst()
        .orElseThrow(() -> new CommerceError(404, "BOOKING_NOT_FOUND", "Paid order not found."));
  }

  private UUID localId(String reference) {
    if (reference == null) return null;
    if (isPlainUuid(reference)) return UUID.fromString(reference);
    var id = UUID.nameUUIDFromBytes(("provider:" + reference).getBytes(UTF_8));
    jdbc.update(
        "insert into commerce_owner_reference(id,reference) values(?,?) on conflict do nothing",
        id,
        reference);
    return id;
  }

  private static boolean isPlainUuid(String reference) {
    try {
      return UUID.fromString(reference).toString().equals(reference);
    } catch (IllegalArgumentException other) {
      return false;
    }
  }
}
