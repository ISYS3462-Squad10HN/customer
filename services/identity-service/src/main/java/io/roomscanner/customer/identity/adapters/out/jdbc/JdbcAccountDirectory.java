package io.roomscanner.customer.identity.adapters.out.jdbc;

import io.roomscanner.customer.identity.application.RegistrationPorts.AccountDirectory;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountRoute;
import io.roomscanner.customer.identity.application.RegistrationPorts.Conflict;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SessionPorts.AccountLocator;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.application.SignInPorts.RouteDirectory;
import io.roomscanner.customer.identity.application.SsoPorts.SsoDirectory;
import io.roomscanner.customer.identity.domain.ShardId;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** The account directory database: routes and login identifiers only, no personal data. */
public final class JdbcAccountDirectory
    implements AccountDirectory, RouteDirectory, AccountLocator, SsoDirectory {
  // A conflicting owner can disappear between our failed insert and the lookup; retry then.
  private static final int ATTEMPTS = 3;
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcAccountDirectory(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public Optional<Conflict> reserve(
      UUID customerId, ShardId shard, String emailKey, String phoneKey, Instant now) {
    Map<Identifier, String> keys = new EnumMap<>(Identifier.class);
    keys.put(Identifier.EMAIL, emailKey);
    keys.put(Identifier.PHONE, phoneKey);
    return reserve(customerId, shard, keys, now);
  }

  /**
   * Reserves every given identifier for one new route, or none of them. Local registration gives
   * email and phone; SSO registration adds its provider identity (#20).
   */
  @Override
  public Optional<Conflict> reserve(
      UUID customerId, ShardId shard, Map<Identifier, String> keys, Instant now) {
    for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
      Identifier clash = tryReserve(customerId, shard, keys, now);
      if (clash == null) {
        return Optional.empty();
      }
      Optional<Conflict> owner = owner(clash, keys.get(clash));
      if (owner.isPresent()) {
        return owner;
      }
    }
    throw new IllegalStateException("Login identifiers kept changing during registration");
  }

  /** Returns null when reserved, or the identifier that is already claimed. */
  private Identifier tryReserve(
      UUID customerId, ShardId shard, Map<Identifier, String> keys, Instant now) {
    return transactions.execute(
        status -> {
          sql.sql(
                  """
                  INSERT INTO account_route (customer_id, shard_id) VALUES (:id, :shard)
                  """)
              .param("id", customerId)
              .param("shard", shard.name())
              .update();
          sql.sql(
                  """
                  INSERT INTO registration_reservation (customer_id, reserved_at)
                  VALUES (:id, :now)
                  """)
              .param("id", customerId)
              .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
          for (var key : keys.entrySet()) {
            Identifier type = key.getKey();
            try {
              sql.sql(
                      """
                      INSERT INTO login_identifier (identifier_type, normalized_value, customer_id)
                      VALUES (:type, :value, :id)
                      """)
                  .param("type", type.name())
                  .param("value", key.getValue())
                  .param("id", customerId)
                  .update();
            } catch (DuplicateKeyException ex) {
              status.setRollbackOnly();
              return type;
            }
          }
          return null;
        });
  }

  private Optional<Conflict> owner(Identifier type, String value) {
    return sql.sql(
            """
            SELECT r.customer_id, r.shard_id, p.reserved_at
            FROM login_identifier i
            JOIN account_route r ON r.customer_id = i.customer_id
            LEFT JOIN registration_reservation p ON p.customer_id = r.customer_id
            WHERE i.identifier_type = :type AND i.normalized_value = :value
            """)
        .param("type", type.name())
        .param("value", value)
        .query(
            (row, n) -> {
              var reservedAt = row.getObject("reserved_at", OffsetDateTime.class);
              return new Conflict(
                  type,
                  row.getObject("customer_id", UUID.class),
                  ShardId.valueOf(row.getString("shard_id")),
                  reservedAt == null,
                  reservedAt == null ? null : reservedAt.toInstant());
            })
        .optional();
  }

  @Override
  public Optional<AccountRoute> locate(String emailKey) {
    return owner(Identifier.EMAIL, emailKey)
        .map(owner -> new AccountRoute(owner.ownerId(), owner.ownerShard()));
  }

  @Override
  public void commit(UUID customerId) {
    sql.sql("DELETE FROM registration_reservation WHERE customer_id = :id")
        .param("id", customerId)
        .update();
  }

  @Override
  public boolean release(UUID customerId) {
    // Identifiers and the reservation cascade with the route.
    return sql.sql(
                """
                DELETE FROM account_route WHERE customer_id = :id AND EXISTS (
                    SELECT 1 FROM registration_reservation p WHERE p.customer_id = :id)
                """)
            .param("id", customerId)
            .update()
        > 0;
  }

  /**
   * Includes reserved routes: the shard decides whether the account exists, so a route whose commit
   * was lost still signs in, and a route still being registered finds no account.
   */
  @Override
  public Optional<Route> find(Identifier type, String key) {
    return sql.sql(
            """
            SELECT r.customer_id, r.shard_id FROM login_identifier i
            JOIN account_route r ON r.customer_id = i.customer_id
            WHERE i.identifier_type = :type AND i.normalized_value = :value
            """)
        .param("type", type.name())
        .param("value", key)
        .query(
            (row, n) ->
                new Route(
                    row.getObject("customer_id", UUID.class),
                    ShardId.valueOf(row.getString("shard_id"))))
        .optional();
  }

  @Override
  public Optional<ShardId> shardOf(UUID customerId) {
    return sql.sql("SELECT shard_id FROM account_route WHERE customer_id = :id")
        .param("id", customerId)
        .query(String.class)
        .optional()
        .map(ShardId::valueOf);
  }

  static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
