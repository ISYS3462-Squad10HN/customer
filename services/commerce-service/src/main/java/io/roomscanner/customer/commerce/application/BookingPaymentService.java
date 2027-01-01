package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("commerce")
public class BookingPaymentService {
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final PaymentPort processor;
  private final CommerceOutbox outbox;
  private final Clock clock;

  public BookingPaymentService(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      PaymentPort processor,
      CommerceOutbox outbox,
      Clock clock) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.processor = processor;
    this.outbox = outbox;
    this.clock = clock;
  }

  public boolean cardInputAvailable(String publishableKey) {
    return processor instanceof DemoPaymentProcessor card
        && card.acceptsCardTokens()
        && publishableKey != null
        && publishableKey.matches("pk_test_[A-Za-z0-9_]+");
  }

  private static final String HELD = "AUTHORIZED";

  /** A collection that starts too close to the price's expiry could finish after it. */
  private static final Duration COLLECTION_MARGIN = Duration.ofSeconds(10);

  private record Amount(String currency, long minor) {}

  /** Commit the send claim first. A lost response can be reconciled, never resubmitted. */
  public void capture(UUID paymentId, String token) {
    var sentAt = Timestamp.from(clock.instant());
    var claim =
        jdbc.query(
            """
      update commerce_payment set capture_started_at=?, processor_account=?, card_attempts=?
      where id=? and purpose='BOOKING' and status='PROCESSING' and capture_started_at is null
        and not reconciliation_capture_seen
        and exists (select 1 from commerce_booking b join commerce_quote q on q.id=b.quote_id
          where b.id=commerce_payment.booking_id and b.payment_id=commerce_payment.id
            and b.status='RECONCILING_PAYMENT' and q.expires_at>?)
      returning currency,amount_minor
      """,
            (r, n) -> new Amount(r.getString(1), r.getLong(2)),
            sentAt,
            processor.account(),
            token.startsWith("ctoken_") ? 1 : 0,
            paymentId,
            sentAt);
    if (claim.isEmpty()) return;
    Amount amount = claim.getFirst();
    PaymentPort.Result result;
    try {
      result = processor.capture(paymentId, token, amount.currency(), amount.minor());
    } catch (PaymentPort.NotCharged refused) {
      result =
          new PaymentPort.Result(
              "DECLINED", null, processor.account(), amount.currency(), amount.minor());
    } catch (RuntimeException unavailable) {
      // The external operation may have succeeded. Keep the persisted attempt processing.
      return;
    }
    // A reply with no evidence must not overwrite a reference already recovered by lookup.
    if (result != null && "PENDING".equals(result.status()) && result.reference() == null) return;
    confirm(paymentId, result);
    if (isDecline(result) || HELD.equals(result.status())) {
      // An expired hold ends as a decline. Reconciliation can also commit a terminal outcome while
      // the capture call is in flight.
      var saved =
          jdbc.queryForMap(
              "select status, decline_reason from commerce_payment where id=?", paymentId);
      if ("FAILED".equals(saved.get("status"))) {
        var reason = (String) saved.get("decline_reason");
        throw DeclineReason.declined(reason == null ? null : DeclineReason.valueOf(reason));
      }
    }
  }

  private record Attempt(UUID id, String reference) {}

  /** Claim the oldest due checks atomically. No processor call runs under a row lock. */
  @Scheduled(fixedDelay = 30000)
  public void reconcileStale() {
    var now = clock.instant();
    var attempts =
        jdbc.query(
            """
        with due as (
          select id from commerce_payment
          where ((purpose='BOOKING' and status='PROCESSING')
              or (purpose='PREMIUM' and status='REQUIRES_ACTION' and not reconciliation_capture_seen))
            and capture_started_at is not null
            and reconciliation_capture_at is null and coalesce(reconcile_checked_at,capture_started_at)<=?
          order by coalesce(reconcile_checked_at,capture_started_at),id limit 50 for update skip locked
        )
        update commerce_payment p set reconcile_checked_at=? from due
        where p.id=due.id returning p.id,p.provider_reference
        """,
            (row, n) -> new Attempt(row.getObject(1, UUID.class), row.getString(2)),
            Timestamp.from(now.minusSeconds(60)),
            Timestamp.from(now));
    for (var attempt : attempts) {
      try {
        processor
            .lookup(attempt.id(), attempt.reference())
            .ifPresent(result -> confirm(attempt.id(), result));
      } catch (RuntimeException unresolved) {
        // A failed lookup or mismatched result cannot establish a decline or permit a new charge.
        System.getLogger(BookingPaymentService.class.getName())
            .log(
                System.Logger.Level.WARNING,
                "Capture lookup unresolved; keeping the original attempt");
      }
    }
  }

  private static boolean isDecline(PaymentPort.Result r) {
    return "DECLINED".equals(r.status()) || "FAILED".equals(r.status());
  }

  public void confirm(UUID paymentId, PaymentPort.Result result) {
    recordResult(paymentId, result, false);
    if (HELD.equals(result.status())) finishHold(paymentId, result.reference());
  }

  /** Collect held money while the price still stands. Otherwise give the hold up. */
  private void finishHold(UUID paymentId, String reference) {
    var waiting =
        jdbc.queryForList(
            """
            select booking_id from commerce_payment
            where id=? and status='PROCESSING' and authorized_at is not null
            """,
            UUID.class,
            paymentId);
    if (waiting.isEmpty()) return;
    boolean expired =
        !clock
            .instant()
            .plus(COLLECTION_MARGIN)
            .isBefore(quoteExpiry(waiting.getFirst(), paymentId));
    PaymentPort.Result outcome;
    try {
      outcome =
          expired
              ? processor.cancelHold(paymentId, reference)
              : processor.collect(paymentId, reference);
    } catch (RuntimeException unresolved) {
      // The hold is saved. Scheduled reconciliation reads its outcome and finishes it.
      System.getLogger(BookingPaymentService.class.getName())
          .log(System.Logger.Level.WARNING, "Held payment {0} is not finished yet", paymentId);
      return;
    }
    recordResult(paymentId, outcome, false);
  }

  public void confirmSignedWebhook(UUID paymentId, PaymentPort.Result result) {
    recordResult(paymentId, result, true);
  }

  private void recordResult(UUID paymentId, PaymentPort.Result result, boolean signedWebhook) {
    try {
      tx.executeWithoutResult(ignored -> apply(paymentId, result, signedWebhook));
    } catch (DuplicateKeyException duplicate) {
      throw mismatch();
    }
  }

  private Instant quoteExpiry(UUID bookingId, UUID paymentId) {
    var expiresAt =
        jdbc.queryForObject(
            """
        select q.expires_at from commerce_booking b join commerce_quote q on q.id=b.quote_id
        where b.id=? and b.payment_id=?
        """,
            Timestamp.class,
            bookingId,
            paymentId);
    if (expiresAt == null) throw mismatch();
    return expiresAt.toInstant();
  }

  public boolean quoteExpired(UUID bookingId, UUID paymentId) {
    return bookingId != null && !clock.instant().isBefore(quoteExpiry(bookingId, paymentId));
  }

  private void apply(UUID paymentId, PaymentPort.Result result, boolean signedWebhook) {
    var rows = jdbc.queryForList("select * from commerce_payment where id=? for update", paymentId);
    if (rows.isEmpty()) throw missing();
    var row = rows.getFirst();
    if (result == null
        || !processor.account().equals(result.account())
        || row.get("processor_account") != null
            && !row.get("processor_account").equals(result.account())
        || !row.get("currency").equals(result.currency())
        || !row.get("amount_minor").equals(result.amountMinor())
        || row.get("provider_reference") != null
            && !Objects.equals(row.get("provider_reference"), result.reference())) throw mismatch();
    String status = (String) row.get("status");
    if (!status.equals("PROCESSING") && !status.equals("REQUIRES_ACTION")) return;
    UUID bookingId = (UUID) row.get("booking_id");
    if (Boolean.TRUE.equals(row.get("reconciliation_capture_seen"))
        && !"SUCCESS".equals(result.status())) {
      // Verified success awaiting timing proof cannot be replaced by a stale pending/decline reply.
      return;
    }
    if (isDecline(result)) {
      jdbc.update(
          "update commerce_payment set status='FAILED',provider_reference=?,processor_account=?,decline_reason=? where id=?",
          result.reference(),
          result.account(),
          result.declineReason() == null ? null : result.declineReason().name(),
          paymentId);
      if (bookingId != null)
        jdbc.update("update commerce_booking set status='REJECTED' where id=?", bookingId);
      return;
    }
    if (HELD.equals(result.status())) {
      if (bookingId == null || result.reference() == null) throw mismatch();
      jdbc.update(
          """
          update commerce_payment set processor_account=?,provider_reference=?,
            authorized_at=coalesce(authorized_at,?) where id=?
          """,
          result.account(),
          result.reference(),
          Timestamp.from(clock.instant()),
          paymentId);
      return;
    }
    if ("PENDING".equals(result.status())) {
      jdbc.update(
          "update commerce_payment set processor_account=?,provider_reference=? where id=?",
          result.account(),
          result.reference(),
          paymentId);
      return;
    }
    if (!"SUCCESS".equals(result.status())
        || result.reference() == null
        || result.reference().isBlank()) throw mismatch();
    if (bookingId == null && !signedWebhook) {
      // Hold the original attempt for the signed event, even if a later lookup is stale.
      jdbc.update(
          """
          update commerce_payment set processor_account=?, provider_reference=?,
            capture_started_at=coalesce(capture_started_at, now()), reconciliation_capture_seen=true
          where id=?
          """,
          result.account(),
          result.reference(),
          paymentId);
      return;
    }
    var capturedAt = result.capturedAt();
    if (bookingId == null && (capturedAt == null || capturedAt.isAfter(clock.instant()))) {
      // Roll back the webhook inbox claim so the same event can be retried with evidence.
      throw new CommerceError(503, "SERVICE_UNAVAILABLE", "Premium payment time is unverified.");
    }
    if (bookingId != null) {
      var expiresAt = quoteExpiry(bookingId, paymentId);
      // A whole-second processor timestamp cannot prove capture before a fractional cutoff in that
      // second.
      boolean onTime =
          capturedAt != null
              && capturedAt.isBefore(expiresAt)
              && (capturedAt.getNano() != 0
                  || capturedAt.getEpochSecond() < expiresAt.getEpochSecond());
      // A time that has not happened yet proves nothing. Keep looking the same attempt up.
      boolean unverified = capturedAt == null || capturedAt.isAfter(clock.instant());
      if (unverified || !onTime) {
        if (!unverified && row.get("reconciliation_capture_at") == null)
          System.getLogger(BookingPaymentService.class.getName())
              .log(
                  System.Logger.Level.ERROR,
                  "Payment {0} was collected after its price expired and needs a manual check",
                  paymentId);
        // Retain evidence without requesting a reservation, a new charge or a refund.
        jdbc.update(
            """
            update commerce_payment set processor_account=?,provider_reference=?,
              reconciliation_capture_seen=true,
              reconciliation_capture_at=coalesce(reconciliation_capture_at,?) where id=?
            """,
            result.account(),
            result.reference(),
            unverified ? null : Timestamp.from(capturedAt),
            paymentId);
        return;
      }
      if (row.get("reconciliation_capture_at") != null) throw mismatch();
    }
    var until =
        bookingId == null
            ? Timestamp.from(capturedAt.atZone(ZoneOffset.UTC).plusYears(1).toInstant())
            : null;
    jdbc.update(
        """
       update commerce_payment set status='CAPTURED',processor_account=?,provider_reference=?,captured_at=?,valid_until=?
       where id=?
       """,
        result.account(),
        result.reference(),
        Timestamp.from(capturedAt),
        until,
        paymentId);
    if (bookingId == null) {
      var customer = (UUID) row.get("customer_id");
      outbox.enqueue(
          "MEMBERSHIP_ACTIVATED",
          customer,
          paymentId.toString(),
          "{\"customerId\":\"" + customer + "\",\"validUntil\":\"" + until.toInstant() + "\"}");
      return;
    }
    int changed =
        jdbc.update(
            """
      update commerce_booking set status='RECONCILING_DISPATCH'
      where id=? and payment_id=? and customer_id=? and currency=? and amount_minor=? and status='RECONCILING_PAYMENT'
      """,
            bookingId,
            paymentId,
            row.get("customer_id"),
            result.currency(),
            result.amountMinor());
    if (changed != 1) throw mismatch();
    String payload =
        jdbc.queryForObject(
            """
      select jsonb_strip_nulls(jsonb_build_object('originSquadId','SQUAD-10','orderId',q.order_id,'customerId',b.customer_id,
        'quoteId',q.owner_quote_id,'providerId',b.provider_id,'roomId',b.room_id,
        'checkInDate',b.check_in,'checkOutDate',b.check_out,'roomQuantity',b.room_quantity,
        'adults',b.adults,'children',b.children,'membershipTier',case when q.premium then 'PREMIUM' else 'STANDARD' end,
        'membershipValidUntil',q.membership_valid_until,
        'payment',jsonb_build_object('paymentId',p.id,'status',p.status,'amountMinor',p.amount_minor,
          'currency',p.currency,'providerReference',p.provider_reference,'capturedAt',p.captured_at)))::text
      from commerce_booking b join commerce_quote q on b.quote_id=q.id join commerce_payment p on b.payment_id=p.id
      where b.id=?
      """,
            String.class,
            bookingId);
    outbox.enqueue("BOOKING_CREATE", bookingId, bookingId.toString(), payload);
  }

  public Map<String, Object> read(UUID customer, UUID paymentId) {
    var result =
        jdbc.queryForList(
            """
      select id as "paymentId", purpose, booking_id as "bookingId",currency,amount_minor as "amountMinor",
        case when status='PROCESSING' and authorized_at is not null and not reconciliation_capture_seen
            then 'AUTHORIZED'
          when status='RELEASED' and paid_out_at is not null then 'PAID_OUT' else status end as status,
        case when refunded_at is null then 0 else amount_minor end as "refundedAmountMinor",
        case when purpose='PREMIUM' then 100 end as "amountUsd",
        case when purpose='PREMIUM' then status='REQUIRES_ACTION' and capture_started_at is not null end as "cardAttemptPending",
        authorized_at as "authorizedAt",captured_at as "capturedAt",released_at as "releasedAt",
        paid_out_at as "paidOutAt",refunded_at as "refundedAt",
        (select state from commerce_demo_processor d where d.id=commerce_payment.id
          and d.operation='AUTHORIZE') as "demoAuthorization"
        from commerce_payment where id=? and customer_id=?
      """,
            paymentId,
            customer);
    if (result.isEmpty()) throw missing();
    var view = result.getFirst();
    view.values().removeIf(Objects::isNull);
    return view;
  }

  private static CommerceError mismatch() {
    return new CommerceError(409, "PAYMENT_MISMATCH", "The payment details could not be verified.");
  }

  private static CommerceError missing() {
    return new CommerceError(404, "PAYMENT_NOT_FOUND", "Payment not found.");
  }
}
