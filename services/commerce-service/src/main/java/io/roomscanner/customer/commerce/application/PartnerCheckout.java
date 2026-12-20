package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.adapters.out.CommerceRepository;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Isolated PMS #16 rehearsal. The room owner alone supplies payment and refund outcomes. */
@Service
@Profile("commerce-demo")
public class PartnerCheckout {
  private final JdbcTemplate db;
  private final CommerceRepository requests;
  private final Clock clock;
  private static final ZoneId HOTEL = ZoneId.of("Asia/Ho_Chi_Minh");
  private static final String POLICY =
      "Full refund before check-in. Confirmed stays cannot be cancelled on or after check-in.";
  private static final String READ =
      """
    select id,quote_id,session_id,relay_id,reservation_id,check_in,check_out,quantity,adults,children,
    currency,amount_minor,expires_at,policy,status,funds,funds_version,requested_at,replaces,
    manual_refund_completed from commerce_demo_partner where customer_id=?
    """;

  public PartnerCheckout(JdbcTemplate db, CommerceRepository requests, Clock clock) {
    this.db = db;
    this.requests = requests;
    this.clock = clock;
  }

  public record QuoteRequest(Stay stay, UUID replacesOrderId) {}

  public record Order(
      UUID orderId,
      UUID quoteId,
      UUID paymentSessionId,
      String pmsBookingId,
      UUID bookingId,
      LocalDate checkInDate,
      LocalDate checkOutDate,
      int roomQuantity,
      int adults,
      int children,
      String currency,
      long amountMinor,
      Instant expiresAt,
      String cancellationPolicy,
      String status,
      String paymentStatus,
      long fundsVersion,
      Instant requestedAt,
      UUID replacesOrderId) {}

  public record Event(String action, UUID quoteId, UUID paymentSessionId, long version) {}

  private record StoredOrder(Order order, boolean manualRefundCompleted) {}

  private static Order read(java.sql.ResultSet row, int index) throws java.sql.SQLException {
    return readStored(row, index).order();
  }

  private static StoredOrder readStored(java.sql.ResultSet row, int index)
      throws java.sql.SQLException {
    Timestamp requested = row.getTimestamp("requested_at");
    Order order =
        new Order(
            row.getObject("id", UUID.class),
            row.getObject("quote_id", UUID.class),
            row.getObject("session_id", UUID.class),
            row.getString("relay_id"),
            row.getObject("reservation_id", UUID.class),
            row.getObject("check_in", LocalDate.class),
            row.getObject("check_out", LocalDate.class),
            row.getInt("quantity"),
            row.getInt("adults"),
            row.getInt("children"),
            row.getString("currency"),
            row.getLong("amount_minor"),
            row.getTimestamp("expires_at").toInstant(),
            row.getString("policy"),
            row.getString("status"),
            row.getString("funds"),
            row.getLong("funds_version"),
            requested == null ? null : requested.toInstant(),
            row.getObject("replaces", UUID.class));
    return new StoredOrder(order, row.getBoolean("manual_refund_completed"));
  }

  public List<Order> history(UUID customer) {
    return db.query(READ + " order by created_at desc", PartnerCheckout::read, customer);
  }

  public Order get(UUID customer, UUID id) {
    return getStored(customer, id).order();
  }

  private StoredOrder getStored(UUID customer, UUID id) {
    return db
        .query(READ + " and id=? for update", PartnerCheckout::readStored, customer, id)
        .stream()
        .findFirst()
        .orElseThrow(
            () -> new CommerceError(404, "NOT_FOUND", "This partner order is unavailable."));
  }

  @Transactional
  public Order quote(UUID customer, String key, QuoteRequest request) {
    UUID replay = requests.reserveKey(customer, "PARTNER_QUOTE", key, request.toString());
    if (replay != null) return get(customer, replay);
    Stay stay = request.stay();
    LocalDate today = LocalDate.now(clock.withZone(HOTEL));
    if (stay == null
        || !"VN-HAN".equals(stay.cityCode())
        || !stay.providerId().toString().equals("10b585c2-146d-4be1-aefb-bffe77ba0749")
        || !stay.roomId().toString().equals("8cc667ad-ddec-470a-98b5-a21a8eac2994")
        || stay.checkInDate().isBefore(today)
        || stay.checkOutDate().isAfter(today.plusYears(1))
        || stay.roomQuantity() > 4
        || (long) stay.adults() + stay.children() > 2 * stay.roomQuantity())
      throw new CommerceError(
          400, "INVALID_REQUEST", "Choose a future stay with one or two guests per room.");
    if (request.replacesOrderId() != null) {
      var previous = get(customer, request.replacesOrderId());
      if (!previous.paymentStatus().equals("UNPAID"))
        throw new CommerceError(
            409,
            "PREVIOUS_ORDER_PAID",
            "Check the earlier partner order in Trips before paying again.");
      if (!previous.status().equals("QUOTED")) throw conflict();
      db.update(
          "update commerce_demo_partner set status='SUPERSEDED' where id=?", previous.orderId());
    }
    UUID id = Ids.next();
    long total =
        5500L
            * ChronoUnit.DAYS.between(stay.checkInDate(), stay.checkOutDate())
            * stay.roomQuantity();
    db.update(
        """
      insert into commerce_demo_partner(id,customer_id,owner_squad,provider_id,room_id,city_code,
        quote_id,session_id,relay_id,replaces,check_in,check_out,quantity,adults,children,amount_minor,
        currency,policy,expires_at)
      values(?,?,'SQUAD-9',?,?,?,?,?,?,?,?,?,?,?,?,?,'USD',?,?)
      """,
        id,
        customer,
        stay.providerId(),
        stay.roomId(),
        stay.cityCode(),
        Ids.next(),
        Ids.next(),
        "demo-" + id,
        request.replacesOrderId(),
        stay.checkInDate(),
        stay.checkOutDate(),
        stay.roomQuantity(),
        stay.adults(),
        stay.children(),
        total,
        POLICY,
        Timestamp.from(clock.instant().plusSeconds(900)));
    requests.bindKey(customer, "PARTNER_QUOTE", key, id);
    return get(customer, id);
  }

  @Transactional
  public Order apply(UUID customer, UUID id, String key, Event event) {
    return apply(customer, id, key, event, clock.instant());
  }

  @Transactional
  public Order apply(UUID customer, UUID id, String key, Event event, Instant receivedAt) {
    UUID replay = requests.reserveKey(customer, "PARTNER_EVENT", key, id + ":" + event);
    StoredOrder stored = getStored(customer, id);
    Order order = stored.order();
    if (replay != null) return order;
    if (!order.quoteId().equals(event.quoteId())
        || !order.paymentSessionId().equals(event.paymentSessionId())
        || event.version() != order.fundsVersion()
        || event.action() == null) throw conflict();
    if (stored.manualRefundCompleted()
        && List.of("REFUNDED", "REFUND_FAILED").contains(event.action())) {
      requests.bindKey(customer, "PARTNER_EVENT", key, id);
      return order;
    }
    var status = order.status();
    var funds = order.paymentStatus();
    boolean manualRefundCompleted = stored.manualRefundCompleted();
    var reservation = order.bookingId();
    Instant requested = order.requestedAt();
    switch (event.action()) {
      case "OWNER_PAID", "LOST_REPLY" -> {
        if (!status.equals("QUOTED")) throw conflict();
        if (receivedAt.isAfter(order.expiresAt())
            || order.checkInDate().isBefore(receivedAt.atZone(HOTEL).toLocalDate()))
          throw new CommerceError(
              409, "QUOTE_EXPIRED", "Refresh the quote before paying the owner.");
        funds = "PAID";
        status = "OUTCOME_UNKNOWN";
        if (event.action().equals("OWNER_PAID")) {
          status = "PENDING_APPROVAL";
          reservation = Ids.next();
        }
      }
      case "CREATE_RESOLVED" -> {
        if (!status.equals("OUTCOME_UNKNOWN")) throw conflict();
        status = "PENDING_APPROVAL";
        reservation = Ids.next();
      }
      case "BOOKING_CONFIRMED" -> {
        if (!status.equals("PENDING_APPROVAL")) throw conflict();
        status = "CONFIRMED";
      }
      case "CANCEL" -> {
        if (!List.of("OUTCOME_UNKNOWN", "PENDING_APPROVAL", "CONFIRMED").contains(status))
          throw conflict();
        requested = receivedAt;
        if (status.equals("CONFIRMED")
            && !order.checkInDate().isAfter(requested.atZone(HOTEL).toLocalDate()))
          throw new CommerceError(
              409,
              "CANCELLATION_NOT_ALLOWED",
              "Check-in has begun. The owner declined cancellation.");
        status = "CANCELLED";
        funds = "REFUND_PENDING";
      }
      case "REFUNDED", "REFUND_FAILED" -> {
        boolean manualCompletion =
            funds.equals("REFUND_FAILED") && event.action().equals("REFUNDED");
        if (!funds.equals("REFUND_PENDING")
            && !(funds.equals("REFUNDED") && event.action().equals("REFUND_FAILED"))
            && !manualCompletion) throw conflict();
        funds = event.action();
        manualRefundCompleted |= manualCompletion;
      }
      default -> throw new IllegalArgumentException();
    }
    db.update(
        """
      update commerce_demo_partner set status=?,funds=?,reservation_id=?,requested_at=?,
      manual_refund_completed=?,funds_version=funds_version+? where id=? and customer_id=?
      """,
        status,
        funds,
        reservation,
        requested == null ? null : Timestamp.from(requested),
        manualRefundCompleted,
        funds.equals(order.paymentStatus()) ? 0 : 1,
        id,
        customer);
    requests.bindKey(customer, "PARTNER_EVENT", key, id);
    return get(customer, id);
  }

  private static CommerceError conflict() {
    return new CommerceError(
        409, "ORDER_CHANGED", "Refresh this order to see the latest owner response.");
  }
}
