package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The processor ledger is independent of the order transaction, so response loss is reproducible.
 */
@Component
@Profile("commerce-demo")
public class FixturePaymentAdapter implements DemoPaymentProcessor {
  private final JdbcTemplate db;
  private final Clock clock;

  public FixturePaymentAdapter(JdbcTemplate db, Clock clock) {
    this.db = db;
    this.clock = clock;
  }

  @Override
  public String account() {
    return "acct_roomscanner_fixture";
  }

  @Override
  public boolean acceptsCardTokens() {
    return false;
  }

  @Override
  public Optional<String> nextActionSecret(UUID id, String reference) {
    return Optional.empty();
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

  // The ledger records the hold and the collection in one step, so no hold is ever left open.
  @Override
  public Result collect(UUID id, String reference) {
    return lookup(id, reference).orElseThrow(() -> new IllegalStateException("Unknown payment"));
  }

  @Override
  public Result cancelHold(UUID id, String reference) {
    return collect(id, reference);
  }

  @Override
  public Optional<Result> lookup(UUID id, String providerReference) {
    return db
        .query(
            """
        select reference,state,currency,amount_minor,captured_at from commerce_demo_processor
        where id=? and reference=coalesce(?,reference)
          and (operation='CAPTURE' or (operation='AUTHORIZE' and state='DECLINED'))
        order by operation desc limit 1
        """,
            (row, n) ->
                new Result(
                    row.getString("state"),
                    row.getString("reference"),
                    account(),
                    row.getString("currency"),
                    row.getLong("amount_minor"),
                    captureTime(row)),
            id,
            providerReference)
        .stream()
        .findFirst();
  }

  @Override
  public Result complete(
      UUID id, String reference, String currency, long amount, boolean startPremium) {
    if (startPremium) return capture(id, "demo_success", currency, amount);
    return db.query(
        """
        update commerce_demo_processor
        set captured_at=case when state='PENDING' then ? else captured_at end,
          state='SUCCESS'
        where id=? and operation='CAPTURE' and state in ('PENDING','SUCCESS')
        returning reference, currency, amount_minor, captured_at
        """,
        rs ->
            rs.next()
                ? new Result(
                    "SUCCESS",
                    rs.getString(1),
                    account(),
                    rs.getString(2),
                    rs.getLong(3),
                    captureTime(rs))
                : new Result("PENDING", null, account(), currency, amount),
        now(),
        id);
  }

  // Commerce checks capture time against its own clock; a database clock can read ahead of it.
  private Timestamp now() {
    // PostgreSQL stores microseconds. Never let rounding persist a future instant.
    return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS));
  }

  /** Return evidence from the original capture, not when its callback arrived. */
  @Override
  public Instant capturedAt(UUID id, String reference) {
    return db.query(
        """
        select captured_at from commerce_demo_processor
        where id=? and operation='CAPTURE' and reference=? and state='SUCCESS'
        """,
        rs -> rs.next() ? captureTime(rs) : null,
        id,
        reference);
  }

  @Override
  public Optional<Result> lookupRefund(UUID actionId, String original) {
    return lookupTransfer(actionId, "REFUND", original, null);
  }

  @Override
  public Optional<Result> lookupTransfer(
      UUID actionId, String operation, String original, String known) {
    return db
        .query(
            """
        select state,reference,currency,amount_minor from commerce_demo_processor
        where operation=? and id=? and original=?""",
            (row, n) ->
                new Result(
                    row.getString(1),
                    row.getString(2),
                    account(),
                    row.getString(3),
                    row.getLong(4)),
            operation,
            actionId,
            original)
        .stream()
        .findFirst();
  }

  private static Instant captureTime(ResultSet rs) throws SQLException {
    var timestamp = rs.getTimestamp("captured_at");
    return timestamp == null ? null : timestamp.toInstant();
  }

  @Override
  public Result settle(UUID id, String operation, String original, String currency, long amount) {
    String required =
        "REVERSAL".equals(operation) || "PAYOUT".equals(operation) ? "RELEASE" : "CAPTURE";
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
    insert into commerce_demo_processor(id,operation,original,reference,currency,amount_minor,state,captured_at)
    values(?,?,?,?,?,?,?,case when ?='CAPTURE' and ?='SUCCESS' then ?::timestamptz end)
    on conflict(id,operation) do nothing""",
        id,
        operation,
        original,
        reference,
        currency,
        amount,
        state,
        operation,
        state,
        now());
    return db.queryForObject(
        """
    select * from commerce_demo_processor where id=? and operation=? and original is not distinct from ?""",
        (row, n) ->
            new Result(
                row.getString("state"),
                row.getString("reference"),
                account(),
                row.getString("currency"),
                row.getLong("amount_minor"),
                captureTime(row)),
        id,
        operation,
        original);
  }
}
