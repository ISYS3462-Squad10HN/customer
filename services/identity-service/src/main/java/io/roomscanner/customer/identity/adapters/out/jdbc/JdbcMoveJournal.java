package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.AccountMovePorts.LoginKey;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.AccountMovePorts.MoveJournal;
import io.roomscanner.customer.identity.application.AccountMovePorts.OpenMove;
import io.roomscanner.customer.identity.application.AccountMovePorts.Phase;
import io.roomscanner.customer.identity.application.AccountMoving;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.domain.ShardId;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Open account moves in the account directory (#97). */
public final class JdbcMoveJournal implements MoveJournal {
  private static final OpenMove BEFORE_ALL =
      new OpenMove(new Move(new UUID(0, 0), null, null, null), Instant.EPOCH);

  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcMoveJournal(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public boolean start(Move move, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // Every change of one customer's routing takes its turn on this row.
              Optional<Integer> version =
                  sql.sql(
                          """
                          SELECT routing_version FROM account_route
                          WHERE customer_id = :id AND shard_id = :from FOR UPDATE
                          """)
                      .param("id", move.customerId())
                      .param("from", move.from().name())
                      .query(Integer.class)
                      .optional();
              if (version.isEmpty()) {
                return false;
              }
              boolean open =
                  sql.sql("SELECT COUNT(*) FROM migration_journal WHERE customer_id = :id")
                          .param("id", move.customerId())
                          .query(Integer.class)
                          .single()
                      > 0;
              if (open) {
                throw new AccountMoving();
              }
              // A registration whose commit was lost can still be marked as reserved. It would be
              // settled with the fence of the old shard, so it has to be confirmed before the move.
              sql.sql("DELETE FROM registration_reservation WHERE customer_id = :id")
                  .param("id", move.customerId())
                  .update();
              sql.sql(
                      """
                      INSERT INTO migration_journal (migration_id, customer_id, source_shard,
                          target_shard, phase, expected_routing_version, started_at)
                      VALUES (:move, :id, :from, :to, 'COPYING', :version, :now)
                      """)
                  .param("move", move.id())
                  .param("id", move.customerId())
                  .param("from", move.from().name())
                  .param("to", move.to().name())
                  .param("version", version.get())
                  .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                  .update();
              return true;
            }));
  }

  @Override
  public boolean switchRoute(Move move, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              int switched =
                  sql.sql(
                          """
                          UPDATE account_route SET shard_id = :to, moved_at = :now,
                              routing_version = routing_version + 1
                          WHERE customer_id = :id AND shard_id = :from
                              AND routing_version = (SELECT expected_routing_version
                                  FROM migration_journal WHERE migration_id = :move)
                          """)
                      .param("to", move.to().name())
                      .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                      .param("id", move.customerId())
                      .param("from", move.from().name())
                      .param("move", move.id())
                      .update();
              int decided =
                  sql.sql(
                          """
                          UPDATE migration_journal SET phase = 'SWITCHED'
                          WHERE migration_id = :move AND phase = 'COPYING'
                          """)
                      .param("move", move.id())
                      .update();
              if (switched != 1 || decided != 1) {
                status.setRollbackOnly();
                return false;
              }
              return true;
            }));
  }

  @Override
  public Optional<Phase> decide(UUID moveId) {
    return transactions.execute(
        status -> {
          // Waits for a switch that is still running, and then leaves it alone.
          sql.sql(
                  """
                  UPDATE migration_journal SET phase = 'UNDOING'
                  WHERE migration_id = :move AND phase = 'COPYING'
                  """)
              .param("move", moveId)
              .update();
          return sql.sql("SELECT phase FROM migration_journal WHERE migration_id = :move")
              .param("move", moveId)
              .query(String.class)
              .optional()
              .map(Phase::valueOf);
        });
  }

  @Override
  public void end(UUID moveId) {
    sql.sql("DELETE FROM migration_journal WHERE migration_id = :move")
        .param("move", moveId)
        .update();
  }

  @Override
  public List<OpenMove> unfinished(Instant startedBy, OpenMove after, int limit) {
    OpenMove place = after == null ? BEFORE_ALL : after;
    // Two ranges of the index: the moves behind that place, and then the ones up to it.
    List<OpenMove> moves = new ArrayList<>(range(">", place, startedBy, limit));
    if (moves.size() < limit) {
      moves.addAll(range("<=", place, startedBy, limit - moves.size()));
    }
    return moves;
  }

  private List<OpenMove> range(String side, OpenMove place, Instant startedBy, int limit) {
    return sql.sql(
            """
            SELECT migration_id, customer_id, source_shard, target_shard, started_at
            FROM migration_journal
            WHERE started_at <= :startedBy
                AND (started_at, migration_id) %s (:placeTime, :placeMove)
            ORDER BY started_at, migration_id LIMIT :limit
            """
                .formatted(side))
        .param("startedBy", utc(startedBy), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("placeTime", utc(place.startedAt()), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("placeMove", place.move().id())
        .param("limit", limit)
        .query(
            (row, n) ->
                new OpenMove(
                    new Move(
                        row.getObject("migration_id", UUID.class),
                        row.getObject("customer_id", UUID.class),
                        ShardId.valueOf(row.getString("source_shard")),
                        ShardId.valueOf(row.getString("target_shard"))),
                    row.getObject("started_at", OffsetDateTime.class).toInstant()))
        .list();
  }

  @Override
  public List<LoginKey> loginKeys(UUID customerId) {
    return sql.sql(
            """
            SELECT identifier_type, normalized_value FROM login_identifier
            WHERE customer_id = :id
            """)
        .param("id", customerId)
        .query(
            (row, n) ->
                new LoginKey(
                    Identifier.valueOf(row.getString("identifier_type")),
                    row.getString("normalized_value")))
        .list();
  }
}
