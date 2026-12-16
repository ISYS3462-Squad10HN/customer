package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.PaymentPort;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The processor ledger is independent of the order transaction, so response loss is reproducible.
 */
@Component
@Profile("commerce-demo")
public class FixturePaymentAdapter implements PaymentPort {
  private final JdbcTemplate db;

  public FixturePaymentAdapter(JdbcTemplate db) {
    this.db = db;
  }

  @Override
  public String account() {
    return "acct_roomscanner_fixture";
  }

  @Override
  public Result capture(UUID id, String token, String currency, long amount) {
    var state =
        switch (token) {
          case "demo_success", "demo_lost" -> "SUCCESS";
          case "demo_pending" -> "PENDING";
          default -> "DECLINED";
        };
    var authorization =
        recordAction(
            id,
            "AUTHORIZE",
            null,
            currency,
            amount,
            "DECLINED".equals(state) ? "DECLINED" : "SUCCESS");
    if (!"SUCCESS".equals(authorization.status())) return authorization;
    if (!authorization.currency().equals(currency)
        || authorization.amountMinor() != amount
        || "DECLINED".equals(state)) throw new IllegalStateException("Conflicting authorization");
    var actual = recordAction(id, "CAPTURE", authorization.reference(), currency, amount, state);
    return "demo_lost".equals(token)
        ? new Result("PENDING", null, account(), currency, amount)
        : actual;
  }

  public Result complete(UUID id, String currency, long amount, boolean startPremium) {
    if (startPremium) return capture(id, "demo_success", currency, amount);
    return db.query(
        """
        update commerce_demo_processor set state='SUCCESS'
        where id=? and operation='CAPTURE' and state in ('PENDING','SUCCESS')
        returning reference, currency, amount_minor
        """,
        rs ->
            rs.next()
                ? new Result("SUCCESS", rs.getString(1), account(), rs.getString(2), rs.getLong(3))
                : new Result("PENDING", null, account(), currency, amount),
        id);
  }

  @Override
  public Result settle(UUID id, String operation, String original, String currency, long amount) {
    String required = "REVERSAL".equals(operation) ? "RELEASE" : "CAPTURE";
    var verified =
        db.queryForObject(
            """
       select exists (select 1 from commerce_demo_processor where reference=? and operation=? and state='SUCCESS'
          and currency=? and amount_minor>=?)""",
            Boolean.class,
            original,
            required,
            currency,
            amount);
    if (!Boolean.TRUE.equals(verified))
      return new Result("FAILED", null, account(), currency, amount);
    return recordAction(id, operation, original, currency, amount, "SUCCESS");
  }

  private Result recordAction(
      UUID id, String operation, String original, String currency, long amount, String state) {
    var reference = ("CAPTURE".equals(operation) ? "pi" : operation) + "_" + id;
    db.update(
        """
    insert into commerce_demo_processor(id,operation,original,reference,currency,amount_minor,state)
    values(?,?,?,?,?,?,?) on conflict(id,operation) do nothing""",
        id,
        operation,
        original,
        reference,
        currency,
        amount,
        state);
    return db.queryForObject(
        """
    select * from commerce_demo_processor where id=? and operation=? and original is not distinct from ?""",
        (row, n) ->
            new Result(
                row.getString("state"),
                row.getString("reference"),
                account(),
                row.getString("currency"),
                row.getLong("amount_minor")),
        id,
        operation,
        original);
  }
}
