package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.BookingCheckoutService.Snapshot;
import io.roomscanner.customer.commerce.application.CommerceStore;
import io.roomscanner.customer.commerce.application.DeclineReason;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("commerce")
public class CommerceRepository implements CommerceStore {
  private final JdbcTemplate jdbc;

  public CommerceRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Always reserve and bind in the same transaction. A competing insert waits for its result. */
  public UUID reserveKey(UUID customerId, String operation, String key, String fingerprint) {
    if (key == null || key.isBlank() || key.length() < 16 || key.length() > 128) {
      throw new CommerceError(400, "VALIDATION_FAILED", "Use a 16–128 character idempotency key.");
    }
    int added =
        jdbc.update(
            """
      insert into commerce_booking_request(customer_id, operation, request_key, fingerprint)
      values (?, ?, ?, ?) on conflict do nothing
      """,
            customerId,
            operation,
            key,
            fingerprint);
    if (added == 1) return null;
    return jdbc.queryForObject(
        """
      select fingerprint, target from commerce_booking_request
      where customer_id=? and operation=? and request_key=?
      """,
        (row, n) -> {
          if (!fingerprint.equals(row.getString("fingerprint"))) {
            throw new CommerceError(
                409, "IDEMPOTENCY_CONFLICT", "This key was used for different details.");
          }
          return row.getObject("target", UUID.class);
        },
        customerId,
        operation,
        key);
  }

  public void bindKey(UUID customerId, String operation, String key, UUID target) {
    int updated =
        jdbc.update(
            """
      update commerce_booking_request set target=?
      where customer_id=? and operation=? and request_key=? and target is null
      """,
            target,
            customerId,
            operation,
            key);
    if (updated != 1) throw new IllegalStateException("Missing request key reservation");
  }

  /** Lock the mutable intent first. Read any payment in a subsequent READ COMMITTED statement. */
  public Snapshot lockQuote(UUID customerId, UUID handle) {
    return jdbc
        .query(
            """
      select q.*, i.current_handle, i.booking_id from commerce_quote q
      join commerce_intent i on i.id=q.intent_id
      where q.customer_id=? and q.id=? for update of i
      """,
            (row, n) -> {
              var price =
                  new OwnerPrice(
                      Currency.getInstance(row.getString("currency")),
                      row.getLong("amount_minor"),
                      row.getLong("discount_amount_minor"));
              var terms =
                  new OwnerTerms(
                      row.getString("owner_quote_id"),
                      price,
                      row.getTimestamp("expires_at").toInstant());
              var until = row.getTimestamp("membership_valid_until");
              return new Snapshot(
                  new AcceptedQuote(customerId, handle, stay(row), terms),
                  row.getObject("order_id", UUID.class),
                  row.getObject("intent_id", UUID.class),
                  row.getObject("current_handle", UUID.class),
                  row.getObject("booking_id", UUID.class),
                  row.getString("provider_name"),
                  row.getString("room_name"),
                  row.getString("discount_id"),
                  until == null ? null : until.toInstant(),
                  row.getBoolean("repriced"));
            },
            customerId,
            handle)
        .stream()
        .findFirst()
        .orElseThrow(() -> new CommerceError(404, "QUOTE_NOT_FOUND", "Quote not found."));
  }

  public void saveQuote(Snapshot snapshot, boolean initial) {
    var quote = snapshot.quote();
    var stay = quote.stay();
    var terms = quote.terms();
    var price = terms.price();
    if (initial) {
      jdbc.update(
          "insert into commerce_intent(id,customer_id,current_handle) values(?,?,?)",
          snapshot.intentId(),
          quote.customerId(),
          quote.handle());
    } else {
      jdbc.update(
          "update commerce_intent set current_handle=?,booking_id=null where id=?",
          quote.handle(),
          snapshot.intentId());
    }
    jdbc.update(
        """
      insert into commerce_quote(id,intent_id,customer_id,provider_id,room_id,city_code,
        check_in,check_out,room_quantity,adults,children,owner_quote_id,provider_name,room_name,premium,
        membership_valid_until,discount_id,repriced,currency,amount_minor,discount_amount_minor,expires_at,order_id)
      values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
      """,
        quote.handle(),
        snapshot.intentId(),
        quote.customerId(),
        stay.providerId(),
        stay.roomId(),
        stay.cityCode(),
        stay.checkInDate(),
        stay.checkOutDate(),
        stay.roomQuantity(),
        stay.adults(),
        stay.children(),
        terms.ownerQuoteId(),
        snapshot.providerName(),
        snapshot.roomName(),
        snapshot.validUntil() != null,
        snapshot.validUntil() == null ? null : Timestamp.from(snapshot.validUntil()),
        snapshot.discountId(),
        snapshot.repriced(),
        price.currency().getCurrencyCode(),
        price.amountMinor(),
        price.discountAmountMinor(),
        Timestamp.from(terms.expiresAt()),
        snapshot.orderId());
  }

  public void claim(Snapshot snapshot, UUID bookingId, UUID paymentId) {
    var quote = snapshot.quote();
    var price = quote.terms().price();
    jdbc.update(
        """
      insert into commerce_booking(id,customer_id,quote_id,payment_id,status,check_in,check_out,
        currency,amount_minor,provider_id,room_id,city_code,room_quantity,adults,children,room_name,discount_amount_minor)
      select ?,customer_id,id,?,'RECONCILING_PAYMENT',check_in,check_out,
        currency,amount_minor,provider_id,room_id,city_code,room_quantity,adults,children,room_name,discount_amount_minor
      from commerce_quote where id=?
      """,
        bookingId,
        paymentId,
        quote.handle());
    jdbc.update(
        """
      insert into commerce_payment(id,customer_id,booking_id,purpose,currency,amount_minor,status)
      values(?,?,?,'BOOKING',?,?,'PROCESSING')
      """,
        paymentId,
        quote.customerId(),
        bookingId,
        price.currency().getCurrencyCode(),
        price.amountMinor());
    jdbc.update(
        "update commerce_intent set booking_id=? where id=?", bookingId, snapshot.intentId());
  }

  /**
   * A crash before the send claim leaves no reusable payment token. Never expire a sent attempt.
   */
  public void expireUnsent(Instant now) {
    jdbc.update(
        """
        with expired as (
          update commerce_payment p set status='FAILED', expired_unsent=true
          from commerce_booking b join commerce_quote q on q.id=b.quote_id
          where p.booking_id=b.id and p.id=b.payment_id and b.status='RECONCILING_PAYMENT'
            and p.status='PROCESSING' and p.capture_started_at is null and p.provider_reference is null
            and not p.reconciliation_capture_seen and q.expires_at<=?
          returning p.booking_id
        )
        update commerce_booking set status='REJECTED'
        where id in (select booking_id from expired) and status='RECONCILING_PAYMENT'
        """,
        Timestamp.from(now));
  }

  public DeclineReason declineReason(UUID paymentId) {
    String reason =
        jdbc.queryForObject(
            "select decline_reason from commerce_payment where id=?", String.class, paymentId);
    return reason == null ? null : DeclineReason.valueOf(reason);
  }

  public boolean expiredUnsent(UUID paymentId) {
    return jdbc.queryForObject(
        "select expired_unsent from commerce_payment where id=?", Boolean.class, paymentId);
  }

  private static final String BOOKINGS =
      """
    select b.*,case when p.status='RELEASED' and p.paid_out_at is not null then 'PAID_OUT'
        else p.status end as payment_status,q.provider_name,
      exists(select 1 from commerce_owner_reference r where r.id=b.provider_booking_id) as local_reference
    from commerce_booking b
    join commerce_quote q on q.id=b.quote_id and q.customer_id=b.customer_id
    join commerce_payment p on b.payment_id=p.id and b.customer_id=p.customer_id
    where b.customer_id=?
    """;

  public Booking find(UUID customerId, UUID bookingId) {
    return jdbc
        .query(BOOKINGS + " and b.id=?", CommerceRepository::booking, customerId, bookingId)
        .stream()
        .findFirst()
        .orElseThrow(() -> new CommerceError(404, "NOT_FOUND", "Order not found."));
  }

  public List<Booking> page(
      UUID customerId, String group, UUID before, int limit, LocalDate today) {
    String filter =
        switch (group) {
          case "PENDING_AND_ACTIVE" -> "b.check_out>=?";
          case "NOT_REVIEWED" -> "b.status='CONFIRMED' and b.check_in<=? and b.review_id is null";
          case "PAST" -> "b.check_out<? and b.review_id is not null";
          default -> throw new CommerceError(400, "VALIDATION_FAILED", "Invalid booking group.");
        };
    return jdbc.query(
        BOOKINGS
            + " and p.status not in ('FAILED','PROCESSING','REQUIRES_ACTION','AUTHORIZED') and "
            + filter
            + " and (?::uuid is null or b.id<?) order by b.id desc limit ?",
        CommerceRepository::booking,
        customerId,
        today,
        before,
        before,
        limit);
  }

  private static Stay stay(ResultSet row) throws SQLException {
    return new Stay(
        row.getObject("provider_id", UUID.class),
        row.getObject("room_id", UUID.class),
        row.getString("city_code"),
        row.getObject("check_in", LocalDate.class),
        row.getObject("check_out", LocalDate.class),
        row.getInt("room_quantity"),
        row.getInt("adults"),
        row.getInt("children"));
  }

  private static Booking booking(ResultSet row, int n) throws SQLException {
    var stay = stay(row);
    String status = row.getString("status");
    var fromHotel = row.getObject("review_eligible_from", LocalDate.class);
    return new Booking(
        row.getObject("id", UUID.class),
        row.getObject("payment_id", UUID.class),
        // The browser contract allows a UUID only. A stand-in for other text would mislead
        // reception.
        row.getBoolean("local_reference") ? null : row.getObject("provider_booking_id", UUID.class),
        stay.providerId(),
        stay.roomId(),
        row.getString("provider_name"),
        row.getString("room_name"),
        stay.checkInDate(),
        stay.checkOutDate(),
        stay.roomQuantity(),
        stay.adults(),
        stay.children(),
        status,
        row.getString("payment_status"),
        row.getString("currency"),
        row.getLong("amount_minor"),
        row.getLong("discount_amount_minor"),
        "CONFIRMED".equals(status) && stay.checkInDate().equals(fromHotel) ? fromHotel : null,
        row.getObject("review_id", UUID.class));
  }
}
