package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.AccountMovePorts.AccountCopy;
import io.roomscanner.customer.identity.application.AccountMovePorts.MovableAccounts;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import java.sql.Types;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** One account shard, as the old or the new home of an account that moves (#97). */
public final class JdbcMovableAccounts implements MovableAccounts {
  /**
   * What moves, in the order of the foreign keys. Every column moves with its row, so a new column
   * needs no change here. A new table does.
   */
  static final List<String> MOVES =
      List.of("customer_account", "sso_identity", "refresh_session", "avatar");

  /**
   * What stays behind. A reset link names the shard that issued it, so it ends with the move, and
   * so does the message that carries it. The fence only guards the registration that is over.
   */
  static final List<String> STAYS = List.of("one_time_token", "outbox", "registration_fence");

  private final JdbcOperations jdbc;
  private final JdbcClient sql;
  private final TransactionOperations transactions;
  private final JdbcProfiles profiles;

  public JdbcMovableAccounts(JdbcOperations jdbc, TransactionOperations transactions) {
    this.jdbc = jdbc;
    this.sql = JdbcClient.create(jdbc);
    this.transactions = transactions;
    this.profiles = new JdbcProfiles(sql, transactions);
  }

  @Override
  public Optional<AccountCopy> freeze(Move move, int version) {
    return transactions.execute(
        status -> {
          // The account row is the lock for all its rows, so this waits for changes still running.
          boolean unchanged =
              sql.sql(
                      """
                      SELECT customer_id FROM customer_account
                      WHERE customer_id = :id AND version = :version AND migration_id IS NULL
                      FOR UPDATE
                      """)
                  .param("id", move.customerId())
                  .param("version", version)
                  .query(UUID.class)
                  .optional()
                  .isPresent();
          if (!unchanged) {
            return Optional.<AccountCopy>empty();
          }
          AccountCopy account = read(move.customerId());
          markMoving(move);
          return Optional.of(account);
        });
  }

  @Override
  public boolean copy(Move move, AccountCopy account, StoredProfile edited, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // Whoever gives up the move waits here for the copy, or was first and stops it.
              if (!claimFence(move, "COPIED", now)) {
                return false;
              }
              MOVES.forEach(table -> insert(table, account.tables().get(table)));
              if (!comparable(read(move.customerId())).equals(comparable(account))) {
                throw new IllegalStateException("The copy differs from the account");
              }
              if (!profiles.update(edited)) {
                throw new IllegalStateException("The edit does not fit the copy");
              }
              markMoving(move);
              return true;
            }));
  }

  /** From now on every change to the account is refused in this shard. */
  private void markMoving(Move move) {
    sql.sql("UPDATE customer_account SET migration_id = :move WHERE customer_id = :id")
        .param("move", move.id())
        .param("id", move.customerId())
        .update();
  }

  @Override
  public boolean open(Move move) {
    int opened =
        sql.sql(
                """
                UPDATE customer_account SET migration_id = NULL
                WHERE customer_id = :id AND migration_id = :move
                """)
            .param("id", move.customerId())
            .param("move", move.id())
            .update();
    // A repeat finds an open account, or one that a newer move has frozen again.
    return opened == 1
        || sql.sql("SELECT COUNT(*) FROM customer_account WHERE customer_id = :id")
                .param("id", move.customerId())
                .query(Integer.class)
                .single()
            == 1;
  }

  @Override
  public void remove(Move move) {
    // Sessions, links and messages go with the account.
    sql.sql("DELETE FROM customer_account WHERE customer_id = :id AND migration_id = :move")
        .param("id", move.customerId())
        .param("move", move.id())
        .update();
  }

  @Override
  public void unfreeze(Move move) {
    // The new version also refuses a freeze of this move that has not arrived yet.
    sql.sql(
            """
            UPDATE customer_account SET migration_id = NULL, version = version + 1
            WHERE customer_id = :id AND (migration_id = :move OR migration_id IS NULL)
            """)
        .param("id", move.customerId())
        .param("move", move.id())
        .update();
  }

  @Override
  public void discard(Move move, Instant now) {
    transactions.executeWithoutResult(
        status -> {
          if (claimFence(move, "ABANDONED", now)) {
            // Nothing was copied, and nothing can be from now on.
            return;
          }
          // Only the call that turns COPIED into ABANDONED removes the account, so a late repeat
          // cannot remove one that a newer move has brought here.
          int copied =
              sql.sql(
                      """
                      UPDATE account_move_fence SET outcome = 'ABANDONED', decided_at = :now
                      WHERE migration_id = :move AND outcome = 'COPIED'
                      """)
                  .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                  .param("move", move.id())
                  .update();
          if (copied == 1) {
            remove(move);
          }
        });
  }

  /** Returns false when the fence of this move was written before. Waits for one being written. */
  private boolean claimFence(Move move, String outcome, Instant now) {
    return sql.sql(
                """
                INSERT INTO account_move_fence (migration_id, outcome, decided_at)
                VALUES (:move, :outcome, :now) ON CONFLICT DO NOTHING
                """)
            .param("move", move.id())
            .param("outcome", outcome)
            .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
            .update()
        == 1;
  }

  private AccountCopy read(UUID customerId) {
    Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
    for (String table : MOVES) {
      tables.put(
          table,
          sql.sql("SELECT * FROM " + table + " WHERE customer_id = :id")
              .param("id", customerId)
              .query()
              .listOfRows());
    }
    return new AccountCopy(tables);
  }

  private void insert(String table, List<Map<String, Object>> rows) {
    if (rows.isEmpty()) {
      return;
    }
    var columns = rows.getFirst().keySet();
    // One batch: a customer who comes back often has hundreds of refresh sessions.
    jdbc.batchUpdate(
        "INSERT INTO %s (%s) VALUES (%s)"
            .formatted(
                table,
                String.join(", ", columns),
                String.join(", ", Collections.nCopies(columns.size(), "?"))),
        rows.stream().map(row -> row.values().toArray()).toList());
  }

  /** The rows of each table without their order, and with byte arrays that can be compared. */
  private static Map<String, Set<Map<String, Object>>> comparable(AccountCopy account) {
    Map<String, Set<Map<String, Object>>> tables = new HashMap<>();
    account
        .tables()
        .forEach(
            (table, rows) -> {
              Set<Map<String, Object>> values = new HashSet<>();
              for (Map<String, Object> row : rows) {
                Map<String, Object> value = new HashMap<>(row);
                value.replaceAll(
                    (column, stored) ->
                        stored instanceof byte[] bytes ? HexFormat.of().formatHex(bytes) : stored);
                values.add(value);
              }
              tables.put(table, values);
            });
    return tables;
  }
}
