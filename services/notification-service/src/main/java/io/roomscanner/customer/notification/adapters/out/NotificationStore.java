package io.roomscanner.customer.notification.adapters.out;

import io.roomscanner.customer.notification.application.Delivery.*;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** One append commits both the inbox entry and the mail task. No cross-service reads. */
public final class NotificationStore {
  private final JdbcTemplate db;
  private final Clock clock;
  private final Eligibility eligibility;
  private final JsonMapper mapper = JsonMapper.builder().build();

  public NotificationStore(JdbcTemplate db, Clock clock, Eligibility eligibility) {
    this.db = db;
    this.clock = clock;
    this.eligibility = eligibility;
  }

  private boolean allowed(Intent intent) {
    return intent.event() == null
        || eligibility.eligible(intent.recipient(), intent.event().eventId());
  }

  private boolean visible(Intent intent) {
    try {
      return allowed(intent);
    } catch (EligibilityUnavailable unavailable) {
      // Defer private suggestions to the next authorised snapshot. Never hide a cancellation.
      return false;
    }
  }

  public Optional<UUID> accept(Intent intent) {
    if (!allowed(intent)) return Optional.empty();
    UUID id = UUID.randomUUID();
    var now = Timestamp.from(clock.instant());
    try {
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
          intent.kind().mail ? "PENDING" : "NONE",
          intent.kind().mail ? now : null);
      return Optional.of(id);
    } catch (DuplicateKeyException duplicate) {
      return db.queryForObject(
          "SELECT notification_id,payload FROM notification_delivery WHERE recipient=? AND"
              + " intent_id=?",
          (rs, row) -> {
            if (!mapper.readValue(rs.getString("payload"), Intent.class).equals(intent))
              throw new IllegalArgumentException("Conflicting replay");
            return Optional.of(rs.getObject("notification_id", UUID.class));
          },
          intent.recipient(),
          intent.intentId());
    }
  }

  public Page inbox(UUID recipient, UUID cursor, int limit) {
    if (limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid limit");
    List<Item> items = new ArrayList<>();
    long before = cursor == null ? Long.MAX_VALUE : position(recipient, cursor);
    while (items.size() <= limit) {
      var rows = rows(recipient, before, false, 50);
      if (rows.isEmpty()) break;
      for (var row : rows) {
        before = row.seq();
        var i = row.intent();
        if (!visible(i)) continue;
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
    return db.query(
        "SELECT seq,notification_id,payload,created_at,is_read FROM notification_delivery WHERE"
            + " recipient=? AND in_inbox=true AND seq "
            + (forward ? "> ? ORDER BY seq ASC" : "< ? ORDER BY seq DESC")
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
    for (var row : rows(recipient, after, true, 50)) {
      if (visible(row.intent())) emit.accept(new Hint(row.id(), row.intent().kind()));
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
      if (db.update(
              "UPDATE notification_delivery SET attempts=attempts+1,retry_at=? WHERE"
                  + " notification_id=? AND mail_state='PENDING' AND retry_at<=?",
              Timestamp.from(now.plusSeconds(120)),
              id,
              Timestamp.from(now))
          != 1) continue;
      var row =
          db.queryForMap(
              "SELECT payload,attempts FROM notification_delivery WHERE notification_id=?", id);
      var i = mapper.readValue((String) row.get("payload"), Intent.class);
      int attempt = (Integer) row.get("attempts");
      MailResult result = MailResult.FAILED;
      if (attempt <= 3) {
        try {
          result =
              Objects.requireNonNull(
                  relay.send(i.recipient(), i.intentId(), i.kind(), i.bookingId()));
        } catch (RuntimeException unavailable) {
          result = MailResult.RETRY;
        }
      }
      boolean again = result == MailResult.RETRY && attempt < 3;
      String state = again ? "PENDING" : result == MailResult.ACCEPTED ? "ACCEPTED" : "FAILED";
      db.update(
          "UPDATE notification_delivery SET mail_state=?,retry_at=? WHERE notification_id=? AND"
              + " attempts=?",
          state,
          again ? Timestamp.from(clock.instant().plusSeconds(30L * attempt)) : null,
          id,
          attempt);
    }
  }
}
