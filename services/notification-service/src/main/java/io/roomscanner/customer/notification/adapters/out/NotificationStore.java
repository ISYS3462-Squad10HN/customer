package io.roomscanner.customer.notification.adapters.out;

import io.roomscanner.customer.notification.application.Delivery.*;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** One append commits both the inbox entry and the mail task. No cross-service reads. */
public final class NotificationStore {
  // Two seconds of serial checks plus one bounded request stays below the gateway's five seconds.
  private static final long HISTORY_CHECK_BUDGET = Duration.ofSeconds(2).toNanos();
  private final JdbcTemplate db;
  private final Clock clock;
  private final Eligibility eligibility;
  private final TransactionTemplate transaction;
  private final JsonMapper mapper = JsonMapper.builder().build();

  public NotificationStore(JdbcTemplate db, Clock clock, Eligibility eligibility) {
    this.db = db;
    this.clock = clock;
    this.eligibility = eligibility;
    transaction =
        new TransactionTemplate(
            new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));
  }

  private boolean allowed(Intent intent) {
    return intent.event() == null
        || eligibility.eligible(intent.recipient(), intent.event().eventId(), intent.intentId());
  }

  public Optional<UUID> accept(Intent intent) {
    if (!allowed(intent)) return Optional.empty();
    return transaction.execute(status -> append(intent));
  }

  private Optional<UUID> append(Intent intent) {
    // A sequence can advance before its transaction commits. Serialize only this recipient,
    // including the first concurrent delivery, before allocating a new sequence number.
    db.update(
        "INSERT INTO notification_recipient_lock(recipient) VALUES (?) ON CONFLICT DO NOTHING",
        intent.recipient());
    db.queryForObject(
        "SELECT recipient FROM notification_recipient_lock WHERE recipient=? FOR UPDATE",
        UUID.class,
        intent.recipient());
    var existing =
        db.query(
            "SELECT notification_id,payload FROM notification_delivery WHERE recipient=? AND"
                + " intent_id=?",
            (rs, row) -> {
              if (!mapper.readValue(rs.getString("payload"), Intent.class).equals(intent))
                throw new IllegalArgumentException("Conflicting replay");
              return rs.getObject("notification_id", UUID.class);
            },
            intent.recipient(),
            intent.intentId());
    if (!existing.isEmpty()) return Optional.of(existing.getFirst());
    // A cancelled booking never becomes confirmed again, so this confirmation arrived too late.
    if (intent.kind() == Kind.BOOKING_CONFIRMED
        && !sameBooking(intent, Kind.BOOKING_CANCELLED).isEmpty()) return Optional.empty();
    if (intent.kind() == Kind.BOOKING_CANCELLED) stopConfirmationMail(intent);
    UUID id = UUID.randomUUID();
    var now = Timestamp.from(clock.instant());
    db.update(
        "INSERT INTO"
            + " notification_delivery(notification_id,recipient,intent_id,kind,payload,created_at,in_inbox,mail_state,retry_at)"
            + " VALUES(?,?,?,?,?,?,?,?,?)",
        id,
        intent.recipient(),
        intent.intentId(),
        intent.kind().name(),
        mapper.writeValueAsString(intent),
        now,
        intent.kind().inbox,
        intent.needsMail() ? "PENDING" : "NONE",
        intent.needsMail() ? now : null);
    return Optional.of(id);
  }

  /** A worker that already claimed the mail checks this state again before it sends or retries. */
  private void stopConfirmationMail(Intent cancellation) {
    for (var confirmation : sameBooking(cancellation, Kind.BOOKING_CONFIRMED))
      db.update(
          "UPDATE notification_delivery SET mail_state='CANCELLED',retry_at=NULL WHERE"
              + " notification_id=? AND mail_state='PENDING'",
          confirmation);
  }

  private List<UUID> sameBooking(Intent intent, Kind kind) {
    return db
        .query(
            "SELECT notification_id,payload FROM notification_delivery WHERE recipient=? AND kind=?",
            (rs, row) ->
                Map.entry(
                    rs.getObject("notification_id", UUID.class),
                    mapper.readValue(rs.getString("payload"), Intent.class).bookingId()),
            intent.recipient(),
            kind.name())
        .stream()
        .filter(notice -> notice.getValue().equals(intent.bookingId()))
        .map(Map.Entry::getKey)
        .toList();
  }

  public Page inbox(UUID recipient, UUID cursor, int limit) {
    if (limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid limit");
    try {
      return readInbox(recipient, cursor, limit, false);
    } catch (EligibilityUnavailable unavailable) {
      // Keep unrelated booking notices available while Event or Commerce is unavailable.
      return readInbox(recipient, cursor, limit, true);
    }
  }

  private Page readInbox(UUID recipient, UUID cursor, int limit, boolean omitSuggestions) {
    List<Item> items = new ArrayList<>();
    long before = cursor == null ? Long.MAX_VALUE : position(recipient, cursor);
    int scanned = 0;
    int checks = 0;
    UUID lastScanned = null;
    long deadline = System.nanoTime() + HISTORY_CHECK_BUDGET;
    while (items.size() <= limit) {
      var rows = rows(recipient, before, false, 50, omitSuggestions);
      if (rows.isEmpty()) break;
      for (var row : rows) {
        var i = row.intent();
        if (scanned++ >= 100
            || (i.event() != null && checks++ >= 10)
            || (i.event() != null && System.nanoTime() - deadline >= 0)) {
          // An opaque, recipient-bound cursor lets an empty page make progress past denied rows.
          if (lastScanned == null) throw new EligibilityUnavailable();
          return new Page(List.copyOf(items), lastScanned);
        }
        before = row.seq();
        boolean visible = allowed(i);
        lastScanned = row.id();
        if (!visible) continue;
        if (items.size() == limit)
          return new Page(List.copyOf(items), items.getLast().notificationId());
        items.add(
            new Item(
                row.id(),
                i.kind(),
                i.kind().title,
                row.time(),
                row.read(),
                i.bookingId(),
                i.event(),
                i.topProviders()));
      }
    }
    return new Page(List.copyOf(items), null);
  }

  private record Row(long seq, UUID id, Intent intent, java.time.Instant time, boolean read) {}

  private List<Row> rows(UUID recipient, long boundary, boolean forward, int limit) {
    return rows(recipient, boundary, forward, limit, false);
  }

  private List<Row> rows(
      UUID recipient, long boundary, boolean forward, int limit, boolean omitSuggestions) {
    return db.query(
        "SELECT seq,notification_id,payload,created_at,is_read FROM notification_delivery WHERE"
            + " recipient=? AND in_inbox=true AND seq "
            + (forward ? "> ?" : "< ?")
            + (omitSuggestions ? " AND kind <> 'EVENT_ROOMS_SUGGESTED'" : "")
            + (forward ? " ORDER BY seq ASC" : " ORDER BY seq DESC")
            + " LIMIT ?",
        (rs, row) ->
            new Row(
                rs.getLong(1),
                rs.getObject(2, UUID.class),
                mapper.readValue(rs.getString(3), Intent.class),
                rs.getTimestamp(4).toInstant(),
                rs.getBoolean(5)),
        recipient,
        boundary,
        limit);
  }

  public long latest(UUID recipient) {
    return db.queryForObject(
        "SELECT COALESCE(MAX(seq),0) FROM notification_delivery WHERE recipient=? AND"
            + " in_inbox=true",
        Long.class,
        recipient);
  }

  public long position(UUID recipient, UUID id) {
    var positions =
        db.queryForList(
            "SELECT seq FROM notification_delivery WHERE recipient=? AND in_inbox=true AND"
                + " notification_id=?",
            Long.class,
            recipient,
            id);
    if (positions.isEmpty()) throw new IllegalArgumentException("Unknown cursor");
    return positions.getFirst();
  }

  public long push(UUID recipient, long after, java.util.function.Consumer<Hint> emit) {
    int checks = 0;
    for (var row : rows(recipient, after, true, 50)) {
      if (row.intent().event() != null && checks++ >= 5)
        return pushNonSuggestions(recipient, after, emit);
      try {
        if (allowed(row.intent())) emit.accept(new Hint(row.id(), row.intent().kind()));
      } catch (EligibilityUnavailable unavailable) {
        if (row.intent().event() == null) throw unavailable;
        // Skip unverified suggestions for this stream and keep booking hints moving.
        // The authorized snapshot recovers current suggestions on reconnect.
        return pushNonSuggestions(recipient, after, emit);
      }
      after = row.seq();
    }
    return after;
  }

  private long pushNonSuggestions(
      UUID recipient, long after, java.util.function.Consumer<Hint> emit) {
    for (var row : rows(recipient, after, true, 50, true)) {
      emit.accept(new Hint(row.id(), row.intent().kind()));
      after = row.seq();
    }
    return after;
  }

  public boolean markRead(UUID recipient, UUID id) {
    return db.update(
            "UPDATE notification_delivery SET is_read=true WHERE recipient=? AND notification_id=?"
                + " AND in_inbox=true",
            recipient,
            id)
        == 1;
  }

  /** The lease fences concurrent workers. The relay must handle an ambiguous acknowledgement. */
  public void deliverDue(Relay relay) {
    var now = clock.instant();
    var ids =
        db.queryForList(
            "SELECT notification_id FROM notification_delivery WHERE mail_state='PENDING' AND"
                + " retry_at<=? ORDER BY retry_at LIMIT 50",
            UUID.class,
            Timestamp.from(now));
    for (var id : ids) {
      // Named generated columns give PostgreSQL UPDATE ... RETURNING in the claim itself.
      // Include claim latency and reserve 30 seconds to persist the result before lease expiry.
      var sendBy = clock.instant().plusSeconds(90);
      var claim = new GeneratedKeyHolder();
      if (db.update(
              connection -> {
                var statement =
                    connection.prepareStatement(
                        "UPDATE notification_delivery SET attempts=attempts+1,retry_at=? WHERE"
                            + " notification_id=? AND mail_state='PENDING' AND retry_at<=?",
                        new String[] {"payload", "attempts", "retry_at"});
                var start = clock.instant();
                statement.setTimestamp(1, Timestamp.from(start.plusSeconds(120)));
                statement.setObject(2, id);
                statement.setTimestamp(3, Timestamp.from(start));
                return statement;
              },
              claim)
          != 1) continue;
      var row = Objects.requireNonNull(claim.getKeys());
      var i = mapper.readValue((String) row.get("payload"), Intent.class);
      int attempt = (Integer) row.get("attempts");
      if (!Boolean.TRUE.equals(
          db.queryForObject(
              "SELECT EXISTS(SELECT 1 FROM notification_delivery WHERE notification_id=? AND"
                  + " attempts=? AND mail_state='PENDING' AND retry_at>?)",
              Boolean.class,
              id,
              attempt,
              Timestamp.from(clock.instant())))) continue;
      MailResult result = MailResult.FAILED;
      if (attempt <= 3) {
        try {
          result =
              Objects.requireNonNull(
                  relay instanceof TimedRelay timed
                      ? timed.sendWithin(
                          i.recipient(),
                          i.intentId(),
                          i.kind(),
                          i.bookingId(),
                          java.time.Duration.between(clock.instant(), sendBy))
                      : relay.send(i.recipient(), i.intentId(), i.kind(), i.bookingId()));
        } catch (RuntimeException unavailable) {
          result = MailResult.RETRY;
        }
      }
      boolean again = result == MailResult.RETRY && attempt < 3;
      String state = again ? "PENDING" : result == MailResult.ACCEPTED ? "ACCEPTED" : "FAILED";
      db.update(
          "UPDATE notification_delivery SET mail_state=?,retry_at=? WHERE notification_id=? AND"
              + " attempts=? AND mail_state='PENDING' AND retry_at>?",
          state,
          again ? Timestamp.from(clock.instant().plusSeconds(30L * attempt)) : null,
          id,
          attempt,
          Timestamp.from(clock.instant()));
    }
  }
}
