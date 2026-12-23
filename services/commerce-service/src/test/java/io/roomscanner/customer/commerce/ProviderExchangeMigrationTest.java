package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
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
