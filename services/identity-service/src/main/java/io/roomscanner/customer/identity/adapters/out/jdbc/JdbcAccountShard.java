package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.RegistrationPorts.AbandonedRegistration;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountShard;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationOutcome;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.Fate;
import io.roomscanner.customer.identity.application.RegistrationPorts.NewAccount;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.PendingMail;
import io.roomscanner.customer.identity.application.SignInPorts.CredentialStore;
import io.roomscanner.customer.identity.application.SignInPorts.Credentials;
import io.roomscanner.customer.identity.domain.AccountStatus;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** One account shard database. */
public final class JdbcAccountShard implements AccountShard, CredentialStore {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcAccountShard(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public void createPending(NewAccount account, ActivationToken token, OutboxMail mail) {
    transactions.executeWithoutResult(
        status -> {
          // First statement: the fence row lock makes a concurrent settle wait for this
          // transaction, and an ABANDONED row already there stops the write.
          try {
            sql.sql(
                    """
                    INSERT INTO registration_fence (customer_id, outcome, decided_at)
                    VALUES (:id, 'CREATED', :at)
                    """)
                .param("id", account.customerId())
                .param("at", utc(account.createdAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
          } catch (DuplicateKeyException abandoned) {
            throw new AbandonedRegistration();
          }
          sql.sql(
                  """
                  INSERT INTO customer_account (customer_id, email, dial_code,
                      phone_number, country_of_residence, birthday, passport_number_enc,
                      password_hash, auth_method, role, status, created_at)
                  VALUES (:id, :email, :dialCode, :phone, :country, :birthday,
                      :passport, :hash, 'LOCAL', 'CUSTOMER', 'PENDING_ACTIVATION', :createdAt)
                  """)
              .param("id", account.customerId())
              .param("email", account.email())
              .param("dialCode", account.dialCode())
              .param("phone", account.phoneNumber())
              .param("country", account.countryOfResidence())
              .param("birthday", account.birthday())
              .param("passport", account.passportNumberSealed(), Types.BINARY)
              .param("hash", account.passwordHash())
              .param("createdAt", utc(account.createdAt()), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
          sql.sql(
                  """
                  INSERT INTO one_time_token (token_hash, customer_id, purpose, expires_at)
                  VALUES (:hash, :id, 'ACTIVATION', :expiresAt)
                  """)
              .param("hash", token.hash())
              .param("id", account.customerId())
              .param("expiresAt", utc(token.expiresAt()), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
          sql.sql(
                  """
                  INSERT INTO outbox (message_id, customer_id, recipient,
                      sealed_token, created_at)
                  VALUES (:messageId, :id, :recipient, :sealed, :createdAt)
                  """)
              .param("messageId", mail.messageId())
              .param("id", account.customerId())
              .param("recipient", mail.recipient())
              .param("sealed", mail.sealedToken(), Types.BINARY)
              .param("createdAt", utc(account.createdAt()), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
        });
  }

  @Override
  public Fate settle(UUID customerId, Instant now) {
    return transactions.execute(
        status -> {
          // Waits on a writer's uncommitted CREATED row, then does nothing if it committed.
          sql.sql(
                  """
                  INSERT INTO registration_fence (customer_id, outcome, decided_at)
                  VALUES (:id, 'ABANDONED', :now) ON CONFLICT DO NOTHING
                  """)
              .param("id", customerId)
              .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
          return Fate.valueOf(
              sql.sql("SELECT outcome FROM registration_fence WHERE customer_id = :id")
                  .param("id", customerId)
                  .query(String.class)
                  .single());
        });
  }

  @Override
  public ActivationOutcome consumeActivation(String tokenHash, Instant now) {
    return transactions.execute(
        status -> {
          // The row lock makes concurrent activations of one token take turns; the second sees
          // used_at and changes nothing.
          var token =
              sql.sql(
                      """
                      SELECT customer_id, expires_at, used_at FROM one_time_token
                      WHERE token_hash = :hash AND purpose = 'ACTIVATION' FOR UPDATE
                      """)
                  .param("hash", tokenHash)
                  .query(
                      (row, n) ->
                          new LockedToken(
                              row.getObject("customer_id", UUID.class),
                              row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                              row.getObject("used_at", OffsetDateTime.class) != null))
                  .optional();
          if (token.isEmpty() || token.get().used() || !now.isBefore(token.get().expiresAt())) {
            return ActivationOutcome.GONE;
          }
          sql.sql("UPDATE one_time_token SET used_at = :now WHERE token_hash = :hash")
              .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
              .param("hash", tokenHash)
              .update();
          sql.sql(
                  """
                  UPDATE customer_account SET status = 'ACTIVE', version = version + 1
                  WHERE customer_id = :id AND status = 'PENDING_ACTIVATION'
                  """)
              .param("id", token.get().customerId())
              .update();
          return ActivationOutcome.ACTIVATED;
        });
  }

  @Override
  public List<PendingMail> pendingMail(int limit) {
    return sql.sql(
            """
            SELECT message_id, recipient, sealed_token, attempts FROM outbox
            WHERE sent_at IS NULL ORDER BY attempts, created_at LIMIT :limit
            """)
        .param("limit", limit)
        .query(
            (row, n) ->
                new PendingMail(
                    row.getObject("message_id", UUID.class),
                    row.getString("recipient"),
                    row.getBytes("sealed_token"),
                    row.getInt("attempts")))
        .list();
  }

  @Override
  public void markSent(UUID messageId, Instant now) {
    sql.sql(
            """
            UPDATE outbox SET sent_at = :now, sealed_token = NULL
            WHERE message_id = :id AND sent_at IS NULL
            """)
        .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("id", messageId)
        .update();
  }

  @Override
  public void recordFailedAttempt(UUID messageId) {
    sql.sql(
            """
            UPDATE outbox SET attempts = attempts + 1
            WHERE message_id = :id AND sent_at IS NULL
            """)
        .param("id", messageId)
        .update();
  }

  @Override
  public Optional<Credentials> credentials(UUID customerId) {
    return sql.sql(
            """
            SELECT customer_id, email, dial_code, phone_number, password_hash, status, role
            FROM customer_account WHERE customer_id = :id AND auth_method = 'LOCAL'
            """)
        .param("id", customerId)
        .query(
            (row, n) ->
                new Credentials(
                    row.getObject("customer_id", UUID.class),
                    row.getString("email"),
                    RegistrationPolicy.phoneKey(
                        row.getString("dial_code"), row.getString("phone_number")),
                    row.getString("password_hash"),
                    AccountStatus.valueOf(row.getString("status")),
                    row.getString("role")))
        .optional();
  }

  /** Test and diagnostic read of the stored account status. */
  public String status(UUID customerId) {
    return sql.sql("SELECT status FROM customer_account WHERE customer_id = :id")
        .param("id", customerId)
        .query(String.class)
        .single();
  }

  private record LockedToken(UUID customerId, Instant expiresAt, boolean used) {}
}
