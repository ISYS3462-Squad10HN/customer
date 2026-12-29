package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** V14 runs on a database that already holds quotes and paid orders. */
class ProviderExchangeMigrationTest extends CommerceDatabaseTest {
  @Test
  void anExistingOrderKeepsTheIdItsOwnerAlreadyKnows() {
    jdbc.execute("create database before_provider_exchange");
    var database = POSTGRES.getDatabase("postgres", "before_provider_exchange");
    var old = new JdbcTemplate(database);
    migrate(database, BEFORE_PROVIDER_EXCHANGE);
    UUID unpaidQuote = quote(old), paidQuote = quote(old), booking = Ids.next();
    book(old, paidQuote, booking);

    migrate(database, PROVIDER_EXCHANGE);

    assertThat(orderId(old, paidQuote)).isEqualTo(booking);
    assertThat(orderId(old, unpaidQuote)).isEqualTo(unpaidQuote);
  }

  @Test
  void providerExchangeAndRefundFollowUpUpgradePreserveTheOriginalPendingAction() {
    jdbc.execute("create database before_refund_follow_up");
    var database = POSTGRES.getDatabase("postgres", "before_refund_follow_up");
    var old = new JdbcTemplate(database);
    migrate(database, BEFORE_PROVIDER_EXCHANGE);
    UUID quote = quote(old), booking = Ids.next(), action = Ids.next();
    book(old, quote, booking);
    var payment =
        old.queryForObject(
            "select payment_id from commerce_booking where id=?", UUID.class, booking);
    old.update(
        "insert into commerce_settlement(action_id,operation,payment_id,original_reference,status,revision) values(?,'REFUND',?,'pi_existing','PENDING',1)",
        action,
        payment);
    migrate(database, PROVIDER_EXCHANGE);
    migrate(database, "V16__refund_follow_up.sql");
    assertThat(orderId(old, quote)).isEqualTo(booking);
    assertThat(
            old.queryForObject(
                "select pending_since from commerce_settlement where action_id=?",
                Timestamp.class,
                action))
        .isNotNull();
    var pendingSince = Timestamp.from(Instant.parse("2026-12-16T00:00:00Z"));
    var flagged = Timestamp.from(Instant.parse("2026-12-17T00:00:00Z"));
    old.update(
        "update commerce_settlement set pending_since=?,flagged_at=? where action_id=?",
        pendingSince,
        flagged,
        action);
    migrate(database, PROVIDER_EXCHANGE);
    migrate(database, "V16__refund_follow_up.sql");
    assertThat(orderId(old, quote)).isEqualTo(booking);
    assertThat(
            old.queryForMap(
                "select action_id,original_reference,status,revision,pending_since,flagged_at from commerce_settlement where action_id=?",
                action))
        .containsEntry("action_id", action)
        .containsEntry("original_reference", "pi_existing")
        .containsEntry("status", "PENDING")
        .containsEntry("revision", 1L)
        .containsEntry("pending_since", pendingSince)
        .containsEntry("flagged_at", flagged);
    assertThat(old.queryForObject("select count(*) from commerce_settlement", Long.class))
        .isEqualTo(1L);
  }

  /** A refunded booking's release is made ready too: Commerce then closes it without sending. */
  @ParameterizedTest
  @ValueSource(strings = {"CAPTURED", "REFUND_PENDING", "REFUNDED", "REFUND_FAILED"})
  void aReleaseThatWasNeverRequestedBeforeEscrowBecomesReadyOnce(String payment) {
    var name = "before_escrow_" + payment.toLowerCase(Locale.ROOT);
    jdbc.execute("create database " + name);
    var database = POSTGRES.getDatabase("postgres", name);
    var old = new JdbcTemplate(database);
    migrate(database, BEFORE_PROVIDER_EXCHANGE);
    UUID booking = Ids.next(), action = Ids.next();
    book(old, quote(old), booking);
    old.update("update commerce_payment set status=? where booking_id=?", payment, booking);
    old.update(
        """
        insert into commerce_settlement(action_id,operation,payment_id,original_reference,status)
        select ?,'RELEASE',payment_id,'pi_existing','PENDING' from commerce_booking where id=?
        """,
        action,
        booking);
    migrate(database, PROVIDER_EXCHANGE);
    migrate(database, "V16__refund_follow_up.sql");
    var status = "select status from commerce_settlement where action_id=?";

    migrate(database, "V18__escrow.sql");
    assertThat(old.queryForObject(status, String.class, action)).isEqualTo("READY");

    // The same script runs at every start, when a pending release may really have been sent.
    old.update("update commerce_settlement set status='PENDING' where action_id=?", action);
    migrate(database, "V18__escrow.sql");
    assertThat(old.queryForObject(status, String.class, action)).isEqualTo("PENDING");
  }

  private static UUID orderId(JdbcTemplate old, UUID quote) {
    return old.queryForObject("select order_id from commerce_quote where id=?", UUID.class, quote);
  }

  private static UUID quote(JdbcTemplate old) {
    UUID intent = Ids.next(), quote = Ids.next(), customer = Ids.next();
    old.update(
        "insert into commerce_intent(id,customer_id,current_handle) values(?,?,?)",
        intent,
        customer,
        quote);
    old.update(
        """
        insert into commerce_quote(id,intent_id,customer_id,provider_id,room_id,city_code,check_in,check_out,
          room_quantity,adults,children,owner_quote_id,room_name,premium,repriced,currency,amount_minor,
          discount_amount_minor,expires_at)
        values(?,?,?,?,?,'JP-TYO','2027-01-15','2027-01-18',1,2,0,'owner-1','room',false,false,'USD',11475,0,now())
        """,
        quote,
        intent,
        customer,
        Ids.next(),
        Ids.next());
    return quote;
  }

  private static void book(JdbcTemplate old, UUID quote, UUID booking) {
    var payment = Ids.next();
    old.update(
        """
        insert into commerce_booking(id,customer_id,payment_id,quote_id,provider_id,room_id,city_code,check_in,
          check_out,room_quantity,adults,children,room_name,currency,amount_minor,discount_amount_minor,status)
        select ?,customer_id,?,id,provider_id,room_id,city_code,check_in,check_out,1,2,0,'room','USD',11475,0,
          'RECONCILING_PAYMENT' from commerce_quote where id=?
        """,
        booking,
        payment,
        quote);
    old.update(
        """
        insert into commerce_payment(id,customer_id,booking_id,purpose,status,currency,amount_minor)
        select ?,customer_id,id,'BOOKING','PROCESSING','USD',11475 from commerce_booking where id=?
        """,
        payment,
        booking);
  }
}
