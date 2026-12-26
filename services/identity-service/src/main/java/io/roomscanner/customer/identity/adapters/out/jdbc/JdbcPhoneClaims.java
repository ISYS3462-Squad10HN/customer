package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.ProfilePorts.OpenChange;
import io.roomscanner.customer.identity.application.ProfilePorts.PhoneClaims;
import io.roomscanner.customer.identity.domain.ShardId;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Phone changes in the account directory (#102). */
public final class JdbcPhoneClaims implements PhoneClaims {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcPhoneClaims(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public boolean claim(UUID customerId, String phoneKey, UUID changeId, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              takeTurn(customerId);
              // Waits for another account that is claiming the same number right now.
              sql.sql(
                      """
                      INSERT INTO login_identifier (identifier_type, normalized_value, customer_id)
                      VALUES ('PHONE', :phone, :id) ON CONFLICT DO NOTHING
                      """)
                  .param("phone", phoneKey)
                  .param("id", customerId)
                  .update();
              boolean ours =
                  sql.sql(
                              """
                              SELECT COUNT(*) FROM login_identifier WHERE identifier_type = 'PHONE'
                                  AND normalized_value = :phone AND customer_id = :id
                              """)
                          .param("phone", phoneKey)
                          .param("id", customerId)
                          .query(Integer.class)
                          .single()
                      == 1;
              if (!ours) {
                status.setRollbackOnly();
                return false;
              }
              sql.sql("DELETE FROM phone_change WHERE customer_id = :id")
                  .param("id", customerId)
                  .update();
              sql.sql(
                      """
                      INSERT INTO phone_change (customer_id, change_id, started_at)
                      VALUES (:id, :change, :now)
                      """)
                  .param("id", customerId)
                  .param("change", changeId)
                  .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                  .update();
              return true;
            }));
  }

  @Override
  public boolean finish(UUID customerId, UUID changeId, String phoneKey) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              takeTurn(customerId);
              boolean latest =
                  sql.sql(
                              """
                              DELETE FROM phone_change
                              WHERE customer_id = :id AND change_id = :change
                              """)
                          .param("id", customerId)
                          .param("change", changeId)
                          .update()
                      == 1;
              if (latest) {
                sql.sql(
                        """
                        DELETE FROM login_identifier WHERE customer_id = :id
                            AND identifier_type = 'PHONE' AND normalized_value <> :phone
                        """)
                    .param("id", customerId)
                    .param("phone", phoneKey)
                    .update();
              }
              return latest;
            }));
  }

  @Override
  public List<OpenChange> unfinished(ShardId shard, Instant startedBy, int limit) {
    return sql.sql(
            """
            SELECT c.customer_id, c.change_id FROM phone_change c
            JOIN account_route r ON r.customer_id = c.customer_id
            WHERE r.shard_id = :shard AND c.started_at <= :startedBy
            ORDER BY COALESCE(c.tried_at, c.started_at), c.started_at LIMIT :limit
            """)
        .param("shard", shard.name())
        .param("startedBy", utc(startedBy), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("limit", limit)
        .query(
            (row, n) ->
                new OpenChange(
                    row.getObject("customer_id", UUID.class),
                    row.getObject("change_id", UUID.class)))
        .list();
  }

  @Override
  public boolean retry(OpenChange change, Instant now) {
    return sql.sql(
                """
                UPDATE phone_change SET tried_at = :now
                WHERE customer_id = :id AND change_id = :change
                """)
            .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
            .param("id", change.customerId())
            .param("change", change.changeId())
            .update()
        == 1;
  }

  /** Changes of one customer take turns on the route row. */
  private void takeTurn(UUID customerId) {
    sql.sql("SELECT customer_id FROM account_route WHERE customer_id = :id FOR UPDATE")
        .param("id", customerId)
        .query(UUID.class)
        .optional();
  }
}
