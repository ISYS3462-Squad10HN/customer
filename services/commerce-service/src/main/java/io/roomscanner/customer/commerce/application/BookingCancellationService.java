package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("commerce-demo")
public class BookingCancellationService {
  private static final Set<String> CANCELLABLE =
      Set.of("RECONCILING_DISPATCH", "AWAITING_PROVIDER", "PENDING_APPROVAL", "CONFIRMED");
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final CommerceStore repository;
  private final CommerceOutbox outbox;

  public BookingCancellationService(
      JdbcTemplate jdbc, TransactionTemplate tx, CommerceStore repository, CommerceOutbox outbox) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.repository = repository;
    this.outbox = outbox;
  }

  public void request(UUID customer, UUID booking, String key, String reason) {
    if (reason != null && reason.length() > 500)
      throw new CommerceError(
          400, "VALIDATION_FAILED", "Use at most 500 characters for the reason.");
    tx.executeWithoutResult(
        ignored -> {
          var fingerprint = booking + ":" + (reason == null ? "-" : "+" + reason);
          if (repository.reserveKey(customer, "CANCEL", key, fingerprint) != null) return;
          var rows =
              jdbc.queryForList(
                  """
          select b.status,p.captured_at from commerce_booking b join commerce_payment p on b.payment_id=p.id
          where b.id=? and b.customer_id=? and p.booking_id=b.id and p.customer_id=b.customer_id for update of b,p
          """,
                  booking,
                  customer);
          if (rows.isEmpty())
            throw new CommerceError(404, "BOOKING_NOT_FOUND", "Booking not found.");
          if (!CANCELLABLE.contains(rows.getFirst().get("status"))
              || rows.getFirst().get("captured_at") == null)
            throw new CommerceError(
                409, "CANCELLATION_NOT_AVAILABLE", "This order cannot currently be cancelled.");
          jdbc.update(
              "update commerce_booking set before_cancel=status,status='CANCELLATION_REQUESTED' where id=?",
              booking);
          String payload =
              jdbc.queryForObject(
                  """
          select jsonb_build_object('originSquadId','SQUAD-10','orderId',q.order_id,
          'bookingId',coalesce((select r.reference from commerce_owner_reference r where r.id=b.provider_booking_id),b.provider_booking_id::text),
          'customerId',b.customer_id,'cancelledBy','CUSTOMER','reason',?::text,
          'payment',jsonb_build_object('paymentId',p.id,'status','CAPTURED','currency',p.currency,
          'amountMinor',p.amount_minor,'providerReference',p.provider_reference,'capturedAt',p.captured_at))::text
          from commerce_booking b join commerce_payment p on b.payment_id=p.id
            join commerce_quote q on q.id=b.quote_id where b.id=?
          """,
                  String.class,
                  reason,
                  booking);
          outbox.enqueue("BOOKING_CANCEL", booking, booking + ":" + key, payload);
          repository.bindKey(customer, "CANCEL", key, booking);
        });
  }
}
