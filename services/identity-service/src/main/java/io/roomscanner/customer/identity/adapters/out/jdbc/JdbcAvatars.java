package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.AccountMoving;
import io.roomscanner.customer.identity.application.AvatarPorts.AvatarStore;
import java.sql.Types;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** The pictures of one account shard, beside the accounts they belong to (#102). */
public final class JdbcAvatars implements AvatarStore {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcAvatars(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public boolean save(UUID customerId, byte[] image, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // The account row is the lock for all its rows. A move holds it while it copies them.
              Optional<Boolean> moving =
                  sql.sql(
                          """
                          SELECT migration_id IS NOT NULL FROM customer_account
                          WHERE customer_id = :id FOR UPDATE
                          """)
                      .param("id", customerId)
                      .query(Boolean.class)
                      .optional();
              if (moving.isEmpty()) {
                return false;
              }
              if (moving.get()) {
                throw new AccountMoving();
              }
              if (write(
                      "UPDATE avatar SET image = :image, updated_at = :now WHERE customer_id = :id",
                      customerId,
                      image,
                      now)
                  == 0) {
                write(
                    "INSERT INTO avatar (customer_id, image, updated_at) VALUES (:id, :image, :now)",
                    customerId,
                    image,
                    now);
              }
              return true;
            }));
  }

  private int write(String statement, UUID customerId, byte[] image, Instant now) {
    return sql.sql(statement)
        .param("id", customerId)
        .param("image", image, Types.BINARY)
        .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
  }

  @Override
  public boolean exists(UUID customerId) {
    return sql.sql("SELECT COUNT(*) FROM avatar WHERE customer_id = :id")
            .param("id", customerId)
            .query(Integer.class)
            .single()
        == 1;
  }

  @Override
  public Optional<byte[]> find(UUID customerId) {
    return sql.sql("SELECT image FROM avatar WHERE customer_id = :id")
        .param("id", customerId)
        .query((row, n) -> row.getBytes("image"))
        .optional();
  }
}
