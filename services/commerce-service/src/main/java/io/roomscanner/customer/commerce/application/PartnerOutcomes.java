package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.math.BigDecimal;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Applies what the PMS and the room's owner say about an order.
 *
 * <p>Messages arrive late, twice and out of order. A price ends the quote, the first definite
 * create result stands, a cancelled order never reopens and the newest refund version wins. A
 * message that breaks the agreement changes nothing and is thrown back to the listener.
 */
@Service
@Profile("commerce-demo")
@ConditionalOnProperty(name = "commerce.pms.kafka.enabled", havingValue = "true")
public class PartnerOutcomes {
  private static final Logger LOG = LoggerFactory.getLogger(PartnerOutcomes.class);
  private static final Set<String> PAYPAL_HOSTS =
      Set.of("www.sandbox.paypal.com", "www.paypal.com");
  private static final Set<String> BOOKING_STATUSES =
      Set.of("PENDING_APPROVAL", "CONFIRMED", "CANCELLED");
  private static final Set<String> REFUND_STATUSES = Set.of("PENDING", "SUCCEEDED", "FAILED");

  /** A booked order only ever moves to the right. */
  private static final List<String> PROGRESS =
      List.of("OUTCOME_UNKNOWN", "PENDING_APPROVAL", "CONFIRMED", "NOT_BOOKED", "CANCELLED");

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final String paypalHost;

  public PartnerOutcomes(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      @Value("${commerce.pms.paypal-host:www.sandbox.paypal.com}") String paypalHost) {
    if (!PAYPAL_HOSTS.contains(paypalHost))
      throw new IllegalStateException("commerce.pms.paypal-host must be one of " + PAYPAL_HOSTS);
    this.jdbc = jdbc;
    this.tx = tx;
    this.paypalHost = paypalHost;
  }

  public record Money(String currency, String value) {}

  public record PaymentMode(String mode) {}

  public record Quote(
      UUID quoteId,
      UUID roomId,
      String squadCode,
      LocalDate checkIn,
      LocalDate checkOut,
      Integer nights,
      Integer quantity,
      Money pricePerNight,
      Money subtotal,
      Object discount,
      Money total,
      Instant expiresAt,
      PaymentMode payment,
      String paymentUrl,
      UUID paymentSessionId,
      String cancellationPolicy) {}

  public record Funds(
      String movement, String status, Money amount, String failureReason, Long version) {}

  public record Booking(
      UUID bookingId, UUID orderId, String status, String cancelledBy, Funds funds) {}

  public record Result(
      String result, UUID orderId, String pmsBookingId, Booking booking, Funds funds) {}

  public record Refusal(
      String code,
      boolean retryable,
      String reason,
      String denyReason,
      UUID orderId,
      String pmsBookingId) {}

  public record Outcome(
      UUID outcomeId,
      String type,
      UUID orderId,
      String pmsBookingId,
      String squadCode,
      UUID bookingId,
      String result,
      String failureCode,
      String denyReason,
      String cancelledBy,
      String reason,
      Booking booking,
      Funds funds,
      Long version) {}

  /** The order a message is about, read under its lock. */
  private record Held(
      UUID id,
      String squadCode,
      Stay stay,
      String status,
      Long amountMinor,
      String currency,
      String createResult,
      String pmsBookingId,
      UUID bookingId,
      String refund,
      long refundVersion) {
    boolean awaitsQuote() {
      return status.equals("QUOTE_PENDING") || status.equals("QUOTE_UNANSWERED");
    }

    boolean isBooking() {
      return PROGRESS.contains(status);
    }
  }

  public void quoted(UUID correlationId, Quote quote) {
    answer(
        correlationId,
        "QUOTE",
        order -> {
          if (!order.awaitsQuote()) return;
          requireAgreed(order, quote);
          jdbc.update(
              """
              update commerce_partner_order set status='QUOTED',failure_code=null,quote_id=?,
                payment_session_id=?,payment_url=?,amount_minor=?,currency=?,policy=?,expires_at=?
              where id=?
              """,
              quote.quoteId(),
              quote.paymentSessionId(),
              quote.paymentUrl(),
              minorUnits(quote.total()),
              quote.total().currency(),
              quote.cancellationPolicy(),
              Timestamp.from(quote.expiresAt()),
              order.id());
          finish(order.id(), "QUOTE");
        });
  }

  public void quoteRefused(UUID correlationId, Refusal refusal) {
    answer(
        correlationId,
        "QUOTE",
        order -> {
          if (!order.awaitsQuote()) return;
          // The reason says more than the code, for example that the earlier order was paid.
          var code = refusal.reason() == null ? refusal.code() : refusal.reason();
          jdbc.update(
              "update commerce_partner_order set failure_code=? where id=?", code, order.id());
          if (refusal.retryable()) {
            retrySooner(correlationId);
            return;
          }
          jdbc.update(
              "update commerce_partner_order set status='QUOTE_REFUSED',guest=null where id=?",
              order.id());
          finish(order.id(), "QUOTE");
        });
  }

  public void created(UUID correlationId, Result reply) {
    answer(
        correlationId,
        "CREATE",
        order -> {
          require(order.id().equals(reply.orderId()) && reply.result() != null);
          identify(order, reply.pmsBookingId(), null);
          switch (reply.result()) {
            // The outcome topic carries the final result, so there is nothing left to resend.
            case "OUTCOME_UNKNOWN" -> stopSending(order.id(), "CREATE");
            case "CREATED" -> {
              recordCreated(order, reply.booking());
              applyRefund(order, reply.booking().funds());
            }
            default -> throw unusable();
          }
        });
  }

  public void createRefused(UUID correlationId, Refusal refusal) {
    answer(
        correlationId,
        "CREATE",
        order -> {
          require(refusal.orderId() == null || refusal.orderId().equals(order.id()));
          if (refusal.retryable()) {
            retrySooner(correlationId);
            return;
          }
          identify(order, refusal.pmsBookingId(), null);
          recordNotBooked(order, refusal.code());
        });
  }

  public void cancelled(UUID correlationId, Result reply) {
    answer(
        correlationId,
        "CANCEL",
        order -> {
          require(order.id().equals(reply.orderId()) && reply.result() != null);
          identify(order, reply.pmsBookingId(), null);
          switch (reply.result()) {
            case "OUTCOME_UNKNOWN" -> stopSending(order.id(), "CANCEL");
            case "CANCELLED" -> {
              if (reply.booking() != null) identify(order, null, reply.booking().bookingId());
              recordCancelled(order, "CUSTOMER", null);
              applyRefund(order, reply.funds());
            }
            default -> throw unusable();
          }
        });
  }

  public void cancelRefused(UUID correlationId, Refusal refusal) {
    answer(
        correlationId,
        "CANCEL",
        order -> {
          if (refusal.retryable()) retrySooner(correlationId);
          else if (refusal.code().equals("BOOKING_NOT_FOUND") && order.createResult() == null)
            forgetCancellation(order);
          else recordCancelRefused(order, refusal.code(), refusal.denyReason());
        });
  }

  public void decided(Outcome outcome) {
    require(outcome.outcomeId() != null && outcome.orderId() != null && outcome.type() != null);
    tx.executeWithoutResult(
        ignored -> {
          var order = lock(outcome.orderId());
          require(order.squadCode().equals(outcome.squadCode()));
          int added =
              jdbc.update(
                  "insert into commerce_inbox(source,event_id) values ('pms',?) on conflict do nothing",
                  outcome.outcomeId().toString());
          if (added == 1) apply(order, outcome);
        });
  }

  private void apply(Held order, Outcome outcome) {
    require(order.isBooking() || outcome.type().equals("FUNDS_UPDATED"));
    identify(order, outcome.pmsBookingId(), outcome.bookingId());
    switch (outcome.type()) {
      case "CREATE_RESOLVED" -> recordResolved(order, outcome);
      case "BOOKING_CONFIRMED" -> {
        if (acceptsCreateResult(order, "CREATED")) advance(order, "CONFIRMED");
        finish(order.id(), "CREATE");
      }
      case "BOOKING_CANCELLED" -> recordCancelled(order, outcome.cancelledBy(), outcome.reason());
      case "CANCELLATION_REFUSED" ->
          recordCancelRefused(order, outcome.failureCode(), outcome.denyReason());
      case "FUNDS_UPDATED" -> require(isRefund(outcome.funds()));
      default -> throw unusable();
    }
    applyRefund(order, outcome.funds(), outcome.version());
  }

  private void recordResolved(Held order, Outcome outcome) {
    if ("CREATED".equals(outcome.result())) recordCreated(order, outcome.booking());
    else if ("FAILED".equals(outcome.result()) && outcome.failureCode() != null)
      recordNotBooked(order, outcome.failureCode());
    else throw unusable();
  }

  private void recordCreated(Held order, Booking booking) {
    require(
        booking != null
            && booking.bookingId() != null
            && order.id().equals(booking.orderId())
            && booking.status() != null
            && BOOKING_STATUSES.contains(booking.status()));
    if (!acceptsCreateResult(order, "CREATED")) return;
    identify(order, null, booking.bookingId());
    if (booking.status().equals("CANCELLED")) recordCancelled(order, booking.cancelledBy(), null);
    else advance(order, booking.status());
    finish(order.id(), "CREATE");
  }

  private void recordNotBooked(Held order, String code) {
    boolean isFirstResult = order.createResult() == null;
    if (!acceptsCreateResult(order, "FAILED") || !isFirstResult) return;
    finish(order.id(), "CREATE");
    if (order.status().equals("CANCELLED")) return;
    jdbc.update(
        "update commerce_partner_order set failure_code=?,cancellation=null where id=?",
        code,
        order.id());
    advance(order, "NOT_BOOKED");
    finish(order.id(), "CANCEL");
  }

  /** Keeps the first definite create result. A different later one is reported, not applied. */
  private boolean acceptsCreateResult(Held order, String result) {
    if (order.createResult() == null) {
      jdbc.update(
          "update commerce_partner_order set create_result=? where id=?", result, order.id());
      return true;
    }
    if (order.createResult().equals(result)) return true;
    LOG.error("Order {} got two create results. The first one stays.", order.id());
    return false;
  }

  /** The customer's own reason never stands in for the one a hotel left out. */
  private void recordCancelled(Held order, String cancelledBy, String reason) {
    require("CUSTOMER".equals(cancelledBy) || "RECEPTIONIST".equals(cancelledBy));
    jdbc.update(
        """
        update commerce_partner_order set cancelled_by=coalesce(cancelled_by,?),
          cancellation_reason=case when cancelled_by is null and ?='RECEPTIONIST' then ?
            else coalesce(?,cancellation_reason) end where id=?
        """,
        cancelledBy,
        cancelledBy,
        reason,
        reason,
        order.id());
    advance(order, "CANCELLED");
    finish(order.id(), "CREATE");
    finish(order.id(), "CANCEL");
  }

  private void recordCancelRefused(Held order, String code, String denyReason) {
    require(code != null);
    if (order.status().equals("CANCELLED")) return;
    jdbc.update(
        """
        update commerce_partner_order set cancellation='REFUSED',cancellation_refusal=?,deny_reason=?
        where id=?
        """,
        code,
        denyReason,
        order.id());
    finish(order.id(), "CANCEL");
  }

  /** The PMS has not seen the create yet. The customer may ask again, as a new request. */
  private void forgetCancellation(Held order) {
    if (order.status().equals("CANCELLED")) return;
    jdbc.update(
        "delete from commerce_partner_command where order_id=? and kind='CANCEL'", order.id());
    jdbc.update(
        """
        update commerce_partner_order set cancellation=null,cancellation_refusal='BOOKING_NOT_FOUND'
        where id=?
        """,
        order.id());
  }

  private static boolean isRefund(Funds funds) {
    return funds != null && "OWNER_REFUND".equals(funds.movement());
  }

  /** Answers carry the version inside the funds. Outcomes carry it beside them. */
  private void applyRefund(Held order, Funds funds) {
    applyRefund(order, funds, funds == null ? null : funds.version());
  }

  private void applyRefund(Held order, Funds funds, Long version) {
    // No movement means no refund news. It never undoes a refund.
    if (funds == null || "NONE".equals(funds.movement())) return;
    require(
        isRefund(funds)
            && version != null
            && version > 0
            && funds.status() != null
            && REFUND_STATUSES.contains(funds.status())
            && order.amountMinor() != null);
    long amount = minorUnits(funds.amount());
    require(order.currency().equals(funds.amount().currency()) && amount <= order.amountMinor());
    var content = refundContent(funds.status(), amount, funds.failureReason());
    if (version == order.refundVersion() && !content.equals(order.refund()))
      LOG.error("Order {} got two refund messages with one version. The first stays.", order.id());
    if (version <= order.refundVersion()) return;
    jdbc.update(
        """
        update commerce_partner_order set refund_status=?,refund_amount_minor=?,refund_failure=?,
          refund_version=? where id=?
        """,
        funds.status(),
        amount,
        funds.failureReason(),
        version,
        order.id());
  }

  private static String refundContent(String status, long amount, String failure) {
    return status + ":" + amount + ":" + failure;
  }

  private void requireAgreed(Held order, Quote quote) {
    var stay = order.stay();
    int nights = Math.toIntExact(ChronoUnit.DAYS.between(stay.checkInDate(), stay.checkOutDate()));
    require(
        quote.quoteId() != null
            && quote.paymentSessionId() != null
            && quote.expiresAt() != null
            && stay.roomId().equals(quote.roomId())
            && order.squadCode().equals(quote.squadCode())
            && stay.checkInDate().equals(quote.checkIn())
            && stay.checkOutDate().equals(quote.checkOut())
            && Objects.equals(quote.nights(), nights)
            && Objects.equals(quote.quantity(), stay.roomQuantity())
            && quote.discount() == null
            && quote.payment() != null
            && "OWNER_COLLECTED".equals(quote.payment().mode())
            && quote.cancellationPolicy() != null
            && !quote.cancellationPolicy().isBlank());
    long total = minorUnits(quote.total());
    long perNight = minorUnits(quote.pricePerNight());
    require(
        quote.total().equals(quote.subtotal())
            && quote.total().currency().equals(quote.pricePerNight().currency())
            && total == Math.multiplyExact(perNight, (long) nights * stay.roomQuantity()));
    requireOwnersPaymentPage(order.squadCode(), quote.paymentUrl());
  }

  /** The customer enters payment details there, so only the owner's agreed host is accepted. */
  private void requireOwnersPaymentPage(String squadCode, String url) {
    require(url != null);
    var page = URI.create(url);
    var agreedHost = squadCode.equals("SQUAD-4") ? "checkout.stripe.com" : paypalHost;
    require(
        "https".equals(page.getScheme())
            && agreedHost.equals(page.getHost())
            && page.getUserInfo() == null
            && page.getPort() == -1);
  }

  private static long minorUnits(Money money) {
    require(money != null && money.currency() != null && money.value() != null);
    int digits = Currency.getInstance(money.currency()).getDefaultFractionDigits();
    try {
      long minor = new BigDecimal(money.value()).movePointRight(digits).longValueExact();
      require(minor > 0);
      return minor;
    } catch (ArithmeticException notAnExactAmount) {
      throw unusable();
    }
  }

  private void advance(Held order, String status) {
    if (PROGRESS.indexOf(status) > PROGRESS.indexOf(order.status()))
      jdbc.update("update commerce_partner_order set status=? where id=?", status, order.id());
  }

  /** Learns the partner's IDs. One order never belongs to two bookings. */
  private void identify(Held order, String pmsBookingId, UUID bookingId) {
    require(
        pmsBookingId == null
            || order.pmsBookingId() == null
            || pmsBookingId.equals(order.pmsBookingId()));
    require(bookingId == null || order.bookingId() == null || bookingId.equals(order.bookingId()));
    jdbc.update(
        """
        update commerce_partner_order set pms_booking_id=coalesce(pms_booking_id,?),
          booking_id=coalesce(booking_id,?) where id=?
        """,
        pmsBookingId,
        bookingId,
        order.id());
  }

  /** The guest's details were only needed to resend the create, so they go with it. */
  private void finish(UUID orderId, String kind) {
    jdbc.update(
        """
        update commerce_partner_command set state='ANSWERED',payload=payload-'customer'
        where order_id=? and kind=?
        """,
        orderId,
        kind);
  }

  private void stopSending(UUID orderId, String kind) {
    jdbc.update(
        """
        update commerce_partner_command set state='EXHAUSTED',payload=payload-'customer'
        where order_id=? and kind=? and state='OPEN'
        """,
        orderId,
        kind);
  }

  /** The PMS asked for a retry, so the rest of the ten-second wait for an answer is skipped. */
  private void retrySooner(UUID correlationId) {
    jdbc.update(
        """
        update commerce_partner_command set due_at=least(due_at,
          now()+(case when attempt<4 then 2^attempt else 0 end)*interval '1 second')
        where correlation_id=? and state='OPEN'
        """,
        correlationId);
  }

  private interface Change {
    void apply(Held order);
  }

  private void answer(UUID correlationId, String kind, Change change) {
    tx.executeWithoutResult(
        ignored -> {
          var orders =
              jdbc.queryForList(
                  "select order_id from commerce_partner_command where correlation_id=? and kind=?",
                  UUID.class,
                  correlationId,
                  kind);
          if (orders.isEmpty()) LOG.debug("Ignored an unmatched PMS {} answer", kind);
          else change.apply(lock(orders.getFirst()));
        });
  }

  private Held lock(UUID orderId) {
    return jdbc
        .query(
            "select * from commerce_partner_order where id=? for update",
            (row, n) ->
                new Held(
                    row.getObject("id", UUID.class),
                    row.getString("squad_code"),
                    new Stay(
                        row.getObject("provider_id", UUID.class),
                        row.getObject("room_id", UUID.class),
                        row.getString("city_code"),
                        row.getObject("check_in", LocalDate.class),
                        row.getObject("check_out", LocalDate.class),
                        row.getInt("quantity"),
                        row.getInt("adults"),
                        row.getInt("children")),
                    row.getString("status"),
                    row.getObject("amount_minor", Long.class),
                    row.getString("currency"),
                    row.getString("create_result"),
                    row.getString("pms_booking_id"),
                    row.getObject("booking_id", UUID.class),
                    refundContent(
                        row.getString("refund_status"),
                        row.getLong("refund_amount_minor"),
                        row.getString("refund_failure")),
                    row.getLong("refund_version")),
            orderId)
        .stream()
        .findFirst()
        .orElseThrow(PartnerOutcomes::unusable);
  }

  private static void require(boolean isAgreed) {
    if (!isAgreed) throw unusable();
  }

  private static IllegalArgumentException unusable() {
    return new IllegalArgumentException("The message does not match the PMS agreement");
  }
}
