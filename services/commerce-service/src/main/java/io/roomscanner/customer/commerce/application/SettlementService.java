package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Full, owner-authorized settlements. Release, refund, transfer reversal and bank payout are
 * separate actions. Each is sent once; an unknown outcome is only ever read again.
 */
@Service
@Profile("commerce")
public class SettlementService {
  private static final Logger LOG = LoggerFactory.getLogger(SettlementService.class);

  /** Proposed internal investigation threshold, not a refund completion promise. */
  private static final Duration FOLLOW_UP = Duration.ofHours(24);

  /** A bank payout with a reference is in transit, which normally takes days. */
  private static final Duration PAYOUT_FOLLOW_UP = Duration.ofDays(7);

  /** How long an action that could not be sent yet waits before it is tried again. */
  private static final Duration RETRY_NOT_SENT = Duration.ofMinutes(1);

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final PaymentPort processor;
  private final CommerceOutbox outbox;
  private final Clock clock;

  @Value("${commerce.payout.wait-for-check-out:true}")
  private boolean payoutWaitsForCheckOut = true;

  public SettlementService(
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

  void authorize(UUID payment, String operation, UUID action) {
    if (action == null) throw conflict();
    int created =
        jdbc.update(
            """
      insert into commerce_settlement(action_id,operation,payment_id,original_reference)
        select ?,?,id,provider_reference from commerce_payment
        where id=? and captured_at is not null and processor_account=? and purpose='BOOKING'
        on conflict do nothing
      """,
            action,
            operation,
            payment,
            processor.account());
    if (created == 0) {
      var matches =
          jdbc.queryForObject(
              """
        select exists(select 1 from commerce_settlement where action_id=? and operation=? and payment_id=?)
        """,
              Boolean.class,
              action,
              operation,
              payment);
      if (!matches) throw conflict();
      return;
    }
    if ("REFUND".equals(operation)) {
      jdbc.update("update commerce_payment set status='REFUND_PENDING' where id=?", payment);
      jdbc.update(
          "update commerce_settlement set status='FAILED' where payment_id=? and operation in ('RELEASE','PAYOUT') and status='READY'",
          payment);
      reserveReversal(payment);
    }
  }

  private void reserveReversal(UUID payment) {
    jdbc.update(
        """
      insert into commerce_settlement(action_id,operation,payment_id,original_reference)
        select refund.action_id,'REVERSAL',refund.payment_id,transfer.result_reference
        from commerce_settlement refund join commerce_settlement transfer using(payment_id)
        where refund.payment_id=? and refund.operation='REFUND' and transfer.operation='RELEASE'
          and transfer.status='SUCCEEDED' on conflict do nothing
      """,
        payment);
  }

  /** Money for a hotel waits while a cancellation is being decided. */
  private static final String SENDABLE =
      """
      a.status='READY' and p.processor_account=? and (a.checked_at is null or a.checked_at<=?)
        and (a.operation not in ('RELEASE','PAYOUT') or b.status='CONFIRMED')
      """;

  private record Action(
      UUID action, String operation, String original, String currency, long amount) {}

  @Scheduled(fixedDelay = 5000)
  public void resume() {
    closeUnsentReleases();
    reservePayouts();
    var work =
        jdbc.queryForList(
            """
      select a.payment_id from commerce_settlement a
      join commerce_payment p on p.id=a.payment_id join commerce_booking b on b.id=p.booking_id
      where %s
      group by a.payment_id order by min(a.checked_at) nulls first limit 25
      """
                .formatted(SENDABLE),
            UUID.class,
            processor.account(),
            Timestamp.from(clock.instant().minus(RETRY_NOT_SENT)));
    for (var payment : work) {
      try {
        execute(payment);
      } catch (RuntimeException unresolved) {
        // One unusable result must not stop the other payments.
        LOG.warn("Settlement deferred: {}", verificationFailure(unresolved));
      }
    }
  }

  /**
   * A release that was never sent has nothing left to do once its booking is being refunded. Only
   * one saved before escrow can reach this state. The provider is told that no money needs to come
   * back.
   */
  private void closeUnsentReleases() {
    tx.executeWithoutResult(
        ignored -> {
          var closed =
              jdbc.queryForList(
                  """
                  update commerce_settlement a set status='FAILED' from commerce_payment p
                  where p.id=a.payment_id and a.operation='RELEASE' and a.status='READY'
                    and p.status in ('REFUND_PENDING','REFUNDED','REFUND_FAILED')
                  returning p.id,p.booking_id
                  """);
          for (var row : closed)
            for (var action : List.of("RELEASE", "REFUND"))
              publish((UUID) row.get("id"), (UUID) row.get("booking_id"), action);
        });
  }

  /**
   * The hotel keeps its money in the payment provider until the guest has checked out, so a
   * cancellation can still take the transfer back.
   */
  private void reservePayouts() {
    jdbc.update(
        """
        insert into commerce_settlement(action_id,operation,payment_id,original_reference)
        select t.action_id,'PAYOUT',p.id,t.result_reference
        from commerce_payment p join commerce_booking b on b.id=p.booking_id
        join commerce_settlement t on t.payment_id=p.id and t.operation='RELEASE'
        where p.status='RELEASED' and p.paid_out_at is null and p.processor_account=?
          and t.status='SUCCEEDED' and b.status='CONFIRMED' and (not ? or b.check_out<?)
        on conflict do nothing
        """,
        processor.account(),
        payoutWaitsForCheckOut,
        LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC));
  }

  /**
   * A lost acknowledgement never authorizes sending again. Each pass checks at most 50 actions,
   * least recently checked first, so a large backlog is worked through in turn.
   */
  @Scheduled(fixedDelay = 30000)
  public void reconcilePending() {
    try {
      lookUpPending();
      flagOverdue();
    } catch (RuntimeException unavailable) {
      // A batch-level query failure may leave no verified action ID. Let the scheduler try
      // again without passing a database or processor stack trace to the scheduled-task logger.
      LOG.warn("Settlement reconciliation deferred: {}", verificationFailure(unavailable));
    }
  }

  private void lookUpPending() {
    var pending =
        jdbc.queryForList(
            """
        with due as (
          select a.action_id,a.operation from commerce_settlement a
          join commerce_payment p on p.id=a.payment_id
          where a.status='PENDING' and p.processor_account=?
          order by a.checked_at nulls first, a.action_id limit 50
          for update of a skip locked
        )
        update commerce_settlement a
          set checked_at=now.at,pending_since=coalesce(a.pending_since,now.at)
          from due,(select ?::timestamptz as at) now
        where a.action_id=due.action_id and a.operation=due.operation
        returning a.action_id,a.operation,a.original_reference,a.result_reference
        """,
            processor.account(),
            Timestamp.from(clock.instant()));
    for (var command : pending) {
      var action = (UUID) command.get("action_id");
      var operation = (String) command.get("operation");
      var original = (String) command.get("original_reference");
      try {
        var found =
            "REFUND".equals(operation)
                ? processor.lookupRefund(action, original)
                : processor.lookupTransfer(
                    action, operation, original, (String) command.get("result_reference"));
        found
            .filter(
                result -> !"PENDING".equals(result.status()) || isAcceptedPayout(operation, result))
            .ifPresent(result -> resolve(action, operation, result));
      } catch (RuntimeException unresolved) {
        // One failed check must not block other actions or the follow-up below.
        LOG.warn(
            "{} verification pending for action {}: {}",
            operation,
            action,
            verificationFailure(unresolved));
      }
    }
  }

  private static boolean isAcceptedPayout(String operation, PaymentPort.Result result) {
    return "PAYOUT".equals(operation) && result.reference() != null;
  }

  /**
   * Flags each overdue action once, for a person to check. It sends nothing and changes no status,
   * so later lookups can still complete the original action.
   */
  private void flagOverdue() {
    var now = clock.instant();
    var overdue =
        jdbc.queryForList(
            """
        update commerce_settlement set flagged_at=?
        where status in ('PENDING','READY') and flagged_at is null
          and pending_since<=case when operation='PAYOUT' and result_reference is not null
            then ?::timestamptz else ?::timestamptz end
        returning action_id,operation
        """,
            Timestamp.from(now),
            Timestamp.from(now.minus(PAYOUT_FOLLOW_UP)),
            Timestamp.from(now.minus(FOLLOW_UP)));
    for (var row : overdue)
      LOG.error("{} needs a manual check, action {}", row.get("operation"), row.get("action_id"));
  }

  private static String verificationFailure(RuntimeException error) {
    // Do not log exception messages, stack traces, provider responses or database diagnostics.
    if (error instanceof CommerceError) return "RESULT_NOT_VERIFIED";
    if (error instanceof DataAccessException) return "DATA_ACCESS_UNAVAILABLE";
    return "PROCESSOR_LOOKUP_UNAVAILABLE";
  }

  /** Send one action at a time, so an interruption never strands an action that was not sent. */
  void execute(UUID payment) {
    for (var next = claim(payment); next.isPresent(); next = claim(payment)) send(next.get());
  }

  /** Claim in PostgreSQL before I/O. Timeouts stay pending until verified reconciliation. */
  private Optional<Action> claim(UUID payment) {
    var now = clock.instant();
    return tx
        .execute(
            ignored ->
                jdbc.query(
                    """
      with next as (
        select a.action_id,a.operation,p.currency,p.amount_minor
        from commerce_settlement a join commerce_payment p on p.id=a.payment_id
        join commerce_booking b on b.id=p.booking_id
        where p.id=? and %s
        order by a.operation limit 1 for update of a skip locked
      )
      update commerce_settlement a set status='PENDING',pending_since=coalesce(a.pending_since,?)
      from next where a.action_id=next.action_id and a.operation=next.operation
      returning a.action_id,a.operation,a.original_reference,next.currency,next.amount_minor
      """
                        .formatted(SENDABLE),
                    (r, n) ->
                        new Action(
                            r.getObject(1, UUID.class),
                            r.getString(2),
                            r.getString(3),
                            r.getString(4),
                            r.getLong(5)),
                    payment,
                    processor.account(),
                    Timestamp.from(now.minus(RETRY_NOT_SENT)),
                    Timestamp.from(now)))
        .stream()
        .findFirst();
  }

  private void send(Action command) {
    PaymentPort.Result result;
    try {
      result =
          processor.settle(
              command.action(),
              command.operation(),
              command.original(),
              command.currency(),
              command.amount());
    } catch (RuntimeException unavailable) {
      result =
          new PaymentPort.Result(
              "PENDING", null, processor.account(), command.currency(), command.amount());
    }
    resolve(command.action(), command.operation(), result);
  }

  public void resolve(UUID action, String operation, PaymentPort.Result result) {
    UUID payment =
        tx.execute(
            ignored -> {
              var actions =
                  jdbc.queryForList(
                      """
        select p.id,p.booking_id,p.processor_account,p.currency,p.amount_minor,p.status as payment_status,a.status,a.result_reference,b.status as booking_status,
          t.moved_currency,t.moved_amount_minor,t.moved_account
          from commerce_settlement a join commerce_payment p on a.payment_id=p.id
          join commerce_booking b on b.id=p.booking_id
          left join commerce_settlement t on t.payment_id=p.id and t.operation='RELEASE'
          where a.action_id=? and a.operation=?
          for update of b,p,a
        """,
                      action,
                      operation);
              if (actions.isEmpty()) throw conflict();
              var row = actions.getFirst();
              if (!"PENDING".equals(row.get("status"))) return null;
              if (result == null
                  || !processor.account().equals(result.account())
                  || !result.account().equals(row.get("processor_account"))
                  || !row.get("currency").equals(result.currency())
                  || !row.get("amount_minor").equals(result.amountMinor())
                  || row.get("result_reference") != null
                      && !row.get("result_reference").equals(result.reference())
                  || differsFromTransfer(result.moved(), row)) throw conflict();
              String status =
                  switch (result.status()) {
                    case "SUCCESS" -> "SUCCEEDED";
                    case "FAILED", "DECLINED" -> "FAILED";
                    case "PENDING" -> "PENDING";
                    // A refund that arrived meanwhile leaves nothing to send.
                    case "NOT_SENT" ->
                        sendable(operation, row.get("payment_status")) ? "READY" : "FAILED";
                    default -> throw conflict();
                  };
              boolean success = status.equals("SUCCEEDED");
              if (success && (result.reference() == null || result.reference().isBlank()))
                throw conflict();
              jdbc.update(
                  """
                  update commerce_settlement set status=?,result_reference=?,
                    moved_currency=?,moved_amount_minor=?,moved_account=?,
                    checked_at=coalesce(?,checked_at) where action_id=? and operation=?
                  """,
                  status,
                  result.reference(),
                  result.moved() == null ? null : result.moved().currency(),
                  result.moved() == null ? null : result.moved().amountMinor(),
                  result.moved() == null ? null : result.moved().hotelAccount(),
                  "READY".equals(status) ? Timestamp.from(clock.instant()) : null,
                  action,
                  operation);
              if ("READY".equals(status)) return null;
              if ("FAILED".equals(result.status()))
                LOG.error("{} was refused and needs a manual check, action {}", operation, action);
              UUID id = (UUID) row.get("id");
              UUID booking = (UUID) row.get("booking_id");
              if ("RELEASE".equals(operation)) {
                if (success) {
                  jdbc.update(
                      """
            update commerce_payment set released_at=?,status=case when status='CAPTURED' then 'RELEASED' else status end where id=?
            """,
                      Timestamp.from(clock.instant()),
                      id);
                  reserveReversal(id);
                  if ("CONFIRMED".equals(row.get("booking_status"))) notifyConfirmation(booking);
                }
                publish(id, booking, "RELEASE");
              } else if ("PAYOUT".equals(operation)) {
                if (success)
                  jdbc.update(
                      "update commerce_payment set paid_out_at=? where id=?",
                      Timestamp.from(clock.instant()),
                      id);
                return id;
              } else if ("REFUND".equals(operation) && !status.equals("PENDING")) {
                jdbc.update(
                    "update commerce_payment set status=?,refunded_at=? where id=?",
                    success ? "REFUNDED" : "REFUND_FAILED",
                    success ? Timestamp.from(clock.instant()) : null,
                    id);
                if (success) notifyCustomer("REFUND_COMPLETED", booking);
              }
              publish(id, booking, "REFUND");
              return id;
            });
    if (payment != null && operation.equals("RELEASE")) execute(payment);
  }

  /** A take-back or bank payout must move exactly what the release recorded. */
  private static boolean differsFromTransfer(PaymentPort.Moved moved, Map<String, Object> row) {
    return moved != null
        && row.get("moved_account") != null
        && !moved.equals(
            new PaymentPort.Moved(
                (String) row.get("moved_currency"),
                (Long) row.get("moved_amount_minor"),
                (String) row.get("moved_account")));
  }

  private static boolean sendable(String operation, Object paymentStatus) {
    return switch (operation) {
      case "RELEASE" -> "CAPTURED".equals(paymentStatus);
      case "PAYOUT" -> "RELEASED".equals(paymentStatus);
      default -> true;
    };
  }

  void notifyConfirmation(UUID booking) {
    notifyCustomer("BOOKING_CONFIRMED", booking);
  }

  private void notifyCustomer(String kind, UUID booking) {
    outbox.enqueue(kind, booking, booking.toString(), "{\"bookingId\":\"" + booking + "\"}");
  }

  private void publish(UUID payment, UUID booking, String action) {
    var snapshots =
        jdbc.queryForList(
            """
      update commerce_settlement set revision=revision+1 where payment_id=? and operation=?
      returning action_id,revision
      """,
            payment,
            action);
    if (snapshots.isEmpty()) return;
    var record = snapshots.getFirst();
    String json =
        jdbc.queryForObject(
            """
      select jsonb_build_object('originSquadId','SQUAD-10','orderId',q.order_id,
        'bookingId',coalesce((select r.reference from commerce_owner_reference r where r.id=b.provider_booking_id),b.provider_booking_id::text),
        'paymentActionId',coalesce((select r.reference from commerce_owner_reference r where r.id=a.action_id),a.action_id::text),
        'action',a.operation,'amountMinor',p.amount_minor,'currency',p.currency,
        'settlementRevision',a.revision)
        ||jsonb_build_object(case when a.operation='REFUND' then 'customerRefund' else 'releaseResult' end,
          jsonb_strip_nulls(jsonb_build_object('status',case when a.status='READY' then 'PENDING' else a.status end,
            'providerReference',a.result_reference)))
        ||case when a.operation='REFUND' then jsonb_build_object('providerRecovery',
          jsonb_strip_nulls(jsonb_build_object('status',case
            when t.status is null or t.status='FAILED' then 'NOT_REQUIRED'
            when v.status in ('SUCCEEDED','FAILED') then v.status else 'PENDING' end,
            'providerReference',v.result_reference))) else '{}'::jsonb end
       from commerce_payment p join commerce_booking b on b.id=p.booking_id
       join commerce_quote q on q.id=b.quote_id
       join commerce_settlement a on a.payment_id=p.id
       left join commerce_settlement t on t.payment_id=p.id and t.operation='RELEASE'
       left join commerce_settlement v on v.payment_id=p.id and v.operation='REVERSAL'
       where p.id=? and a.operation=?
      """,
            String.class,
            payment,
            action);
    outbox.enqueue(
        "PAYMENT_SETTLEMENT",
        booking,
        record.get("action_id") + ":" + record.get("revision"),
        json);
  }

  private static CommerceError conflict() {
    return new CommerceError(409, "SETTLEMENT_CONFLICT", "The settlement could not be verified.");
  }
}
