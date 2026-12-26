package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The customer's side of a stay in another squad's room, booked through the PMS.
 *
 * <p>Each step only records an order and the request to send. The answers arrive later in {@link
 * PartnerOutcomes}, so no customer request waits for a partner.
 */
@Service
@Profile("commerce")
@ConditionalOnProperty(name = "commerce.pms.kafka.enabled", havingValue = "true")
public class PartnerBookings {
  /** The PMS accepts a first create until three minutes after the quote expired. */
  public static final int CREATE_WINDOW_SECONDS = 180;

  /** The owner's proof that the replaced order was paid, so its payment page takes no more. */
  static final String PREVIOUS_ORDER_PAID = "PREVIOUS_ORDER_PAID";

  /** Without the customer's return, the agreement allows a create only this long after expiry. */
  private static final int RECOVERY_WINDOW_SECONDS = 60;

  private static final String KEY_SCOPE = "PARTNER_BOOKING";
  private static final Set<String> OWNERS = Set.of("SQUAD-4", "SQUAD-9");
  private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
  private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
  private static final Pattern E164 = Pattern.compile("\\+[1-9]\\d{6,14}");
  private static final int MAX_NIGHTS = 30;
  private static final int MAX_ROOMS = 20;
  private static final int MAX_NAME = 120;
  private static final int MAX_EMAIL = 254;
  private static final int MAX_REASON = 500;
  private static final JsonMapper JSON = new JsonMapper();

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final CommerceStore store;
  private final String returnOrigin;

  @Value("${commerce.checkout.enabled:true}")
  private boolean checkoutEnabled = true;

  public PartnerBookings(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      CommerceStore store,
      @Value("${commerce.pms.return-origin:}") String returnOrigin) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.store = store;
    this.returnOrigin = requireOrigin(returnOrigin);
  }

  public record Guest(String fullName, String email, String phone, String countryCode) {}

  public record QuoteRequest(Stay stay, String squadCode, Guest guest, UUID replacesOrderId) {}

  public record Payment(String paymentUrl) {}

  /** The customer's word that they want this stay besides another one, at exactly this price. */
  public record SeparateStay(String squadCode, Long amountMinor, String currency) {}

  public record Order(
      UUID orderId,
      String squadCode,
      Stay stay,
      UUID replacesOrderId,
      String status,
      String failureCode,
      Long amountMinor,
      String currency,
      String cancellationPolicy,
      Instant expiresAt,
      String paymentStatus,
      String pmsBookingId,
      UUID bookingId,
      String cancellation,
      String cancellationRefusal,
      String denyReason,
      String cancelledBy,
      String cancellationReason,
      Long refundAmountMinor,
      String refundFailure,
      boolean paymentOpened) {}

  /** What a step decides on. Read under the order's lock. */
  private record Held(
      Order order,
      Guest guest,
      UUID quoteId,
      UUID paymentSessionId,
      String paymentUrl,
      boolean booked) {
    boolean isQuoted() {
      return order.status().equals("QUOTED");
    }

    boolean isPastExpiryBy(int seconds) {
      return !Instant.now().isBefore(order.expiresAt().plusSeconds(seconds));
    }
  }

  public List<Order> list(UUID customer) {
    return jdbc.query(
        "select * from commerce_partner_order where customer_id=? order by created_at desc,id desc",
        (row, n) -> order(row),
        customer);
  }

  public Order get(UUID customer, UUID id) {
    return jdbc
        .query(
            "select * from commerce_partner_order where customer_id=? and id=?",
            (row, n) -> order(row),
            customer,
            id)
        .stream()
        .findFirst()
        .orElseThrow(PartnerBookings::notFound);
  }

  /** Asks the owner for a price. The same key asks again when the owner never answered. */
  public Order quote(UUID customer, String key, QuoteRequest request) {
    validate(request);
    return tx.execute(
        ignored -> {
          var known =
              store.reserveKey(
                  customer, KEY_SCOPE, key, BookingCheckoutService.fingerprint(request));
          if (known != null) return askOnceMore(customer, known);
          CheckoutAdmission.requireOpen(checkoutEnabled);
          var id = Ids.next();
          var replaced = request.replacesOrderId();
          boolean sameOwner =
              replaced != null && supersede(customer, replaced, request.squadCode());
          insert(customer, id, request);
          enqueue(id, "QUOTE", quotePayload(id, request, sameOwner));
          store.bindKey(customer, KEY_SCOPE, key, id);
          return get(customer, id);
        });
  }

  public Order askAgain(UUID customer, UUID id) {
    return tx.execute(ignored -> askOnceMore(customer, id));
  }

  /**
   * Releases the owner's payment page to a customer who accepted the total and the policy.
   *
   * @param separateStay needed only while another payment page may still take a payment, or null
   */
  public Payment openPayment(UUID customer, UUID id, SeparateStay separateStay) {
    return tx.execute(
        ignored -> {
          var all = lockAll(customer);
          var held = all.get(id);
          if (held == null) throw notFound();
          if (held.order().status().equals("EXPIRED")
              || (held.isQuoted() && held.isPastExpiryBy(0)))
            throw new CommerceError(409, "QUOTE_EXPIRED", "This price expired. Ask for a new one.");
          if (!held.isQuoted()) throw changed();
          // Once opened, the customer may already have paid, so a pause no longer applies.
          CheckoutAdmission.requireOpen(checkoutEnabled || held.order().paymentOpened());
          if (!held.order().paymentOpened()) requireOnlyPaymentPage(held, all, separateStay);
          jdbc.update(
              "update commerce_partner_order set opened_at=coalesce(opened_at,now()) where id=?",
              id);
          return new Payment(held.paymentUrl());
        });
  }

  /**
   * Keeps this payment page closed while another one may still take the customer's money, unless
   * they confirmed that they want both stays. Leaving out the earlier order changes nothing.
   */
  private static void requireOnlyPaymentPage(
      Held held, Map<UUID, Held> all, SeparateStay separateStay) {
    var order = held.order();
    var openPages = openPages(all, order.squadCode());
    requireEarlierPagesClosed(order, all, openPages);
    var thisStay = new SeparateStay(order.squadCode(), order.amountMinor(), order.currency());
    if (!openPages.isEmpty() && !thisStay.equals(separateStay))
      throw new CommerceError(
          409,
          "SEPARATE_STAY_UNCONFIRMED",
          "Another payment isn't settled yet. Confirm that you want to pay for this stay too.");
  }

  /**
   * The customer came back from the owner's payment page. This proves nothing about the payment, so
   * the owner is asked to verify it and create the booking.
   */
  public Order paymentReturn(UUID customer, UUID id) {
    return tx.execute(
        ignored -> {
          var held = lock(customer, id);
          if (held.isQuoted()
              && held.order().paymentOpened()
              && !held.isPastExpiryBy(CREATE_WINDOW_SECONDS)) queueCreate(held);
          return get(customer, id);
        });
  }

  public Order cancel(UUID customer, UUID id, String reason) {
    if (reason != null && reason.length() > MAX_REASON)
      throw invalid("Use at most 500 characters for the reason.");
    return tx.execute(
        ignored -> {
          var held = lock(customer, id);
          var order = held.order();
          switch (order.status()) {
            case "CANCELLED" -> {
              return order;
            }
            case "QUOTED", "EXPIRED" -> {
              // Without the payment page nothing was paid, so there is nothing to cancel.
              if (!held.order().paymentOpened()) throw changed();
              giveUpBooking(id);
              requestCancel(order, reason);
            }
            case "OUTCOME_UNKNOWN", "PENDING_APPROVAL", "CONFIRMED" -> requestCancel(order, reason);
            default -> throw changed();
          }
          return get(customer, id);
        });
  }

  /** Books for customers who paid but never came back, and closes prices nobody used. */
  @Scheduled(fixedDelay = 10_000)
  public void closeExpiredQuotes() {
    tx.executeWithoutResult(
        ignored -> {
          for (var held : lockExpiredQuotes()) {
            if (!held.order().paymentOpened() || held.isPastExpiryBy(CREATE_WINDOW_SECONDS))
              expire(held.order().orderId());
            else if (!held.isPastExpiryBy(RECOVERY_WINDOW_SECONDS)) queueCreate(held);
          }
          lockForgottenRequests().forEach(this::expire);
        });
  }

  private List<Held> lockExpiredQuotes() {
    return jdbc.query(
        """
        select * from commerce_partner_order where status='QUOTED' and expires_at<=now()
        order by expires_at limit 100 for update skip locked
        """,
        (row, n) -> held(row));
  }

  /** A price nobody waits for any more. Expiring it also erases the guest's details. */
  private List<UUID> lockForgottenRequests() {
    return jdbc.queryForList(
        """
        select id from commerce_partner_order where status in ('QUOTE_PENDING','QUOTE_UNANSWERED')
          and created_at<now()-interval '1 day' limit 100 for update skip locked
        """,
        UUID.class);
  }

  private void expire(UUID id) {
    jdbc.update("update commerce_partner_order set status='EXPIRED',guest=null where id=?", id);
    jdbc.update("update commerce_partner_command set state='ANSWERED' where order_id=?", id);
  }

  private Order askOnceMore(UUID customer, UUID id) {
    if (lock(customer, id).order().status().equals("QUOTE_UNANSWERED")) {
      CheckoutAdmission.requireOpen(checkoutEnabled);
      jdbc.update(
          "update commerce_partner_order set status='QUOTE_PENDING',failure_code=null where id=?",
          id);
      restartQuote(id);
    }
    return get(customer, id);
  }

  /** A new round of attempts for the same request. The agreement allows this for prices only. */
  private void restartQuote(UUID id) {
    jdbc.update(
        """
        update commerce_partner_command set state='OPEN',attempt=0,due_at=now()
        where order_id=? and kind='QUOTE' and state='EXHAUSTED'
        """,
        id);
  }

  /**
   * Closes the earlier order before the owner is asked for the new price. Its payment can then
   * never start a booking, however late the replacement's answer arrives.
   *
   * @return whether the new price comes from the same owner, who closes the earlier payment page
   */
  private boolean supersede(UUID customer, UUID id, String newOwner) {
    var all = lockAll(customer);
    var held = all.get(id);
    if (held == null) throw notFound();
    requireReplaceable(held.order());
    boolean sameOwner = held.order().squadCode().equals(newOwner);
    var openPages = openPages(all, newOwner);
    // The same owner closes this order's page itself, but knows no page behind an unpriced order.
    if (!sameOwner && openPages.contains(id)) throw previousPaymentOpen();
    requireEarlierPagesClosed(held.order(), all, openPages);
    jdbc.update("update commerce_partner_order set status='SUPERSEDED',guest=null where id=?", id);
    return sameOwner;
  }

  private void requireReplaceable(Order earlier) {
    switch (earlier.status()) {
      case "QUOTED", "EXPIRED" -> {}
      case "SUPERSEDED" -> requireReplacementRefused(earlier.orderId());
      case "OUTCOME_UNKNOWN", "PENDING_APPROVAL", "CONFIRMED" ->
          throw new CommerceError(
              409, "ORDER_ALREADY_BOOKING", "The earlier order is already being booked.");
      default -> throw changed();
    }
  }

  /**
   * An expired price does not prove that its payment page closed. Only a page nobody opened, the
   * owner's own answer, or the refund of the whole amount is certain.
   */
  private static boolean mayStillTakePayment(Held held) {
    if (!held.order().paymentOpened() || held.booked()) return false;
    var order = held.order();
    return switch (order.paymentStatus()) {
      case "UNPAID" -> false;
      case "REFUNDED" -> !order.amountMinor().equals(order.refundAmountMinor());
      default -> true;
    };
  }

  /** The orders whose payment page stands in the way of a payment to this owner. */
  private static Set<UUID> openPages(Map<UUID, Held> all, String owner) {
    var open = new HashSet<UUID>();
    all.forEach(
        (id, held) -> {
          if (mayStillTakePayment(held)) open.add(id);
        });
    for (var newer : all.values()) {
      var earlier = all.get(newer.order().replacesOrderId());
      if (earlier == null || !earlier.order().squadCode().equals(newer.order().squadCode()))
        continue;
      // An owner closes its earlier page before it answers with the newer price.
      boolean isClosed = newer.quoteId() != null;
      // A paid page takes no second payment. Another owner still waits for the refund.
      boolean isSpent =
          newer.order().status().equals("QUOTE_REFUSED")
              && PREVIOUS_ORDER_PAID.equals(newer.order().failureCode())
              && newer.order().squadCode().equals(owner);
      if (isClosed || isSpent) open.remove(earlier.order().orderId());
    }
    return open;
  }

  private static void requireEarlierPagesClosed(
      Order order, Map<UUID, Held> all, Set<UUID> openPages) {
    for (var id = order.replacesOrderId(); id != null; id = all.get(id).order().replacesOrderId())
      if (openPages.contains(id)) throw previousPaymentOpen();
  }

  private void requireReplacementRefused(UUID id) {
    var replacements =
        jdbc.query(
            "select status,failure_code from commerce_partner_order where replaces_order_id=?",
            (row, n) -> Map.entry(row.getString(1), String.valueOf(row.getString(2))),
            id);
    for (var replacement : replacements) {
      if (!replacement.getKey().equals("QUOTE_REFUSED")) throw changed();
      if (replacement.getValue().equals(PREVIOUS_ORDER_PAID))
        throw new CommerceError(
            409,
            PREVIOUS_ORDER_PAID,
            "The earlier order was paid, so its owner refunds it. Ask for a new price instead.");
    }
  }

  /** From here on no return and no recovery job can start a booking for this order. */
  private void giveUpBooking(UUID id) {
    jdbc.update(
        "update commerce_partner_order set status='OUTCOME_UNKNOWN',guest=null where id=?", id);
  }

  /** A create that was never sent would only be cancelled again, so it is dropped. */
  private void dropUnsentCreate(UUID id) {
    jdbc.update(
        """
        update commerce_partner_command set state='ANSWERED',payload=payload-'customer'
        where order_id=? and kind='CREATE' and sent_at is null
        """,
        id);
  }

  private Instant firstCancelRequest(UUID id) {
    return jdbc.queryForObject(
            """
            update commerce_partner_order set cancel_requested_at=coalesce(cancel_requested_at,?)
            where id=? returning cancel_requested_at
            """,
            Timestamp.class,
            Timestamp.from(Instant.now().truncatedTo(ChronoUnit.MILLIS)),
            id)
        .toInstant();
  }

  private void requestCancel(Order order, String reason) {
    if ("REFUSED".equals(order.cancellation()))
      throw new CommerceError(
          409, "CANCELLATION_NOT_ALLOWED", "The owner refused to cancel this stay.");
    // The first request still counts, and the agreement allows no second round for it.
    if ("REQUESTED".equals(order.cancellation())) return;
    dropUnsentCreate(order.orderId());
    var payload = new LinkedHashMap<String, Object>();
    payload.put("orderId", order.orderId());
    if (order.pmsBookingId() != null) payload.put("pmsBookingId", order.pmsBookingId());
    if (order.bookingId() != null) payload.put("bookingId", order.bookingId());
    if (reason != null && !reason.isBlank()) payload.put("reason", reason);
    payload.put("requestedAt", firstCancelRequest(order.orderId()).toString());
    enqueue(order.orderId(), "CANCEL", payload);
    jdbc.update(
        """
        update commerce_partner_order set cancellation='REQUESTED',cancellation_refusal=null,
          cancellation_reason=? where id=?
        """,
        payload.get("reason"),
        order.orderId());
  }

  /** The decision to book and the exact message are stored together, so a crash loses neither. */
  private void queueCreate(Held held) {
    var order = held.order();
    var stay = order.stay();
    var payload = new LinkedHashMap<String, Object>();
    payload.put("orderId", order.orderId());
    payload.put("quoteId", held.quoteId());
    payload.put("customer", held.guest());
    payload.put("roomId", stay.roomId());
    payload.put("squadCode", order.squadCode());
    payload.put("checkIn", stay.checkInDate().toString());
    payload.put("checkOut", stay.checkOutDate().toString());
    payload.put("quantity", stay.roomQuantity());
    payload.put("adults", stay.adults());
    payload.put("children", stay.children());
    payload.put(
        "payment", Map.of("mode", "OWNER_COLLECTED", "paymentSessionId", held.paymentSessionId()));
    enqueue(order.orderId(), "CREATE", payload);
    jdbc.update(
        "update commerce_partner_order set status='OUTCOME_UNKNOWN',guest=null where id=?",
        order.orderId());
  }

  private Map<String, Object> quotePayload(UUID id, QuoteRequest request, boolean sameOwner) {
    var stay = request.stay();
    var returnUrl = returnOrigin + "/trips?partner=" + id;
    var payload = new LinkedHashMap<String, Object>();
    payload.put("roomId", stay.roomId());
    payload.put("squadCode", request.squadCode());
    payload.put("checkIn", stay.checkInDate().toString());
    payload.put("checkOut", stay.checkOutDate().toString());
    payload.put("quantity", stay.roomQuantity());
    payload.put("orderId", id);
    // Another owner cannot close a payment page it does not have.
    if (sameOwner) payload.put("replacesOrderId", request.replacesOrderId());
    payload.put("guests", Map.of("adults", stay.adults(), "children", stay.children()));
    payload.put("successUrl", returnUrl + "&payment=returned");
    payload.put("cancelUrl", returnUrl);
    return payload;
  }

  private void insert(UUID customer, UUID id, QuoteRequest request) {
    var stay = request.stay();
    jdbc.update(
        """
        insert into commerce_partner_order(id,customer_id,squad_code,provider_id,room_id,city_code,
          check_in,check_out,quantity,adults,children,guest,replaces_order_id)
        values (?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?)
        """,
        id,
        customer,
        request.squadCode(),
        stay.providerId(),
        stay.roomId(),
        stay.cityCode(),
        stay.checkInDate(),
        stay.checkOutDate(),
        stay.roomQuantity(),
        stay.adults(),
        stay.children(),
        JSON.writeValueAsString(request.guest()),
        request.replacesOrderId());
  }

  private void enqueue(UUID orderId, String kind, Map<String, Object> payload) {
    jdbc.update(
        """
        insert into commerce_partner_command(correlation_id,order_id,kind,payload)
        values (?,?,?,?::jsonb)
        """,
        UUID.randomUUID(),
        orderId,
        kind,
        JSON.writeValueAsString(payload));
  }

  private Held lock(UUID customer, UUID id) {
    return jdbc
        .query(
            "select * from commerce_partner_order where customer_id=? and id=? for update",
            (row, n) -> held(row),
            customer,
            id)
        .stream()
        .findFirst()
        .orElseThrow(PartnerBookings::notFound);
  }

  /**
   * One step at a time per customer, so that no second payment page opens unseen beside another.
   * The row locks keep the owners' answers out meanwhile.
   */
  private Map<UUID, Held> lockAll(UUID customer) {
    jdbc.query("select pg_advisory_xact_lock(hashtextextended(?::text,0))", row -> {}, customer);
    var all = new LinkedHashMap<UUID, Held>();
    jdbc.query(
            "select * from commerce_partner_order where customer_id=? order by id for update",
            (row, n) -> held(row),
            customer)
        .forEach(held -> all.put(held.order().orderId(), held));
    return all;
  }

  private static Held held(ResultSet row) throws SQLException {
    var guest = row.getString("guest");
    return new Held(
        order(row),
        guest == null ? null : JSON.readValue(guest, Guest.class),
        row.getObject("quote_id", UUID.class),
        row.getObject("payment_session_id", UUID.class),
        row.getString("payment_url"),
        "CREATED".equals(row.getString("create_result")));
  }

  private static Order order(ResultSet row) throws SQLException {
    var expiresAt = row.getTimestamp("expires_at");
    return new Order(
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
        row.getObject("replaces_order_id", UUID.class),
        row.getString("status"),
        row.getString("failure_code"),
        row.getObject("amount_minor", Long.class),
        row.getString("currency"),
        row.getString("policy"),
        expiresAt == null ? null : expiresAt.toInstant(),
        paymentStatus(row),
        row.getString("pms_booking_id"),
        row.getObject("booking_id", UUID.class),
        row.getString("cancellation"),
        row.getString("cancellation_refusal"),
        row.getString("deny_reason"),
        row.getString("cancelled_by"),
        row.getString("cancellation_reason"),
        row.getObject("refund_amount_minor", Long.class),
        row.getString("refund_failure"),
        row.getTimestamp("opened_at") != null);
  }

  /** Only the owner knows what was paid. Until it says so, an opened payment page is unverified. */
  private static String paymentStatus(ResultSet row) throws SQLException {
    var refund = row.getString("refund_status");
    if (refund != null)
      return switch (refund) {
        case "SUCCEEDED" -> "REFUNDED";
        case "FAILED" -> "REFUND_FAILED";
        default -> "REFUND_PENDING";
      };
    if ("CREATED".equals(row.getString("create_result"))) return "PAID";
    if ("PAYMENT_NOT_COMPLETED".equals(row.getString("failure_code"))) return "UNPAID";
    return row.getTimestamp("opened_at") == null ? "UNPAID" : "UNVERIFIED";
  }

  private static void validate(QuoteRequest request) {
    var stay = request.stay();
    if (stay == null) throw invalid("Choose a stay.");
    if (request.squadCode() == null || !OWNERS.contains(request.squadCode()))
      throw invalid("Choose a room from a partner squad.");
    if (ChronoUnit.DAYS.between(stay.checkInDate(), stay.checkOutDate()) > MAX_NIGHTS
        || stay.roomQuantity() > MAX_ROOMS) throw invalid("Book at most 30 nights and 20 rooms.");
    var guest = request.guest();
    if (guest == null
        || !isText(guest.fullName(), MAX_NAME)
        || !isText(guest.email(), MAX_EMAIL)
        || !EMAIL.matcher(guest.email()).matches()
        || guest.phone() == null
        || !E164.matcher(guest.phone()).matches()
        || guest.countryCode() == null
        || !COUNTRIES.contains(guest.countryCode()))
      throw invalid("Enter the guest's name, email, international phone number and country.");
  }

  private static boolean isText(String value, int limit) {
    return value != null && !value.isBlank() && value.length() <= limit;
  }

  /** The owner sends the customer back here, so anything but our own secure page is refused. */
  private static String requireOrigin(String origin) {
    var uri = URI.create(origin);
    boolean isLocal = "http".equals(uri.getScheme()) && "localhost".equals(uri.getHost());
    boolean isSecure = "https".equals(uri.getScheme()) && uri.getHost() != null;
    var port = uri.getPort() < 0 ? "" : ":" + uri.getPort();
    if (!(isLocal || isSecure) || !origin.equals(uri.getScheme() + "://" + uri.getHost() + port))
      throw new IllegalStateException(
          "PMS bookings need commerce.pms.return-origin, such as https://portal.example");
    return origin;
  }

  private static CommerceError invalid(String message) {
    return new CommerceError(400, "VALIDATION_FAILED", message);
  }

  private static CommerceError notFound() {
    return new CommerceError(404, "NOT_FOUND", "Order not found.");
  }

  private static CommerceError previousPaymentOpen() {
    return new CommerceError(
        409,
        "PREVIOUS_PAYMENT_OPEN",
        "The earlier payment page may still take a payment. Wait until its owner settles it, or ask for a separate stay.");
  }

  private static CommerceError changed() {
    return new CommerceError(409, "ORDER_CHANGED", "Check the current order before trying again.");
  }
}
