package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.RegistrationPorts.AbandonedRegistration;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountShard;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationOutcome;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.Fate;
import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;
import io.roomscanner.customer.identity.application.RegistrationPorts.NewAccount;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.PendingMail;
import io.roomscanner.customer.identity.application.SignInPorts.CredentialStore;
import io.roomscanner.customer.identity.application.SignInPorts.Credentials;
import io.roomscanner.customer.identity.application.SsoPorts.NewSsoAccount;
import io.roomscanner.customer.identity.application.SsoPorts.ProviderIdentity;
import io.roomscanner.customer.identity.application.SsoPorts.SsoAccount;
import io.roomscanner.customer.identity.application.SsoPorts.SsoAccounts;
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
public final class JdbcAccountShard implements AccountShard, CredentialStore, SsoAccounts {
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
          insertLink(
              sql, MailPurpose.ACTIVATION, account.customerId(), token, mail, account.createdAt());
        });
  }

  /**
   * The same fence as {@link #createPending}: a recovery that already claimed ABANDONED stops the
   * write. The account is active at once, because the provider verified the email (CP-REG-U03).
   */
  @Override
  public void createActive(NewSsoAccount account) {
    transactions.executeWithoutResult(
        status -> {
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
                      :passport, NULL, :method, 'CUSTOMER', 'ACTIVE', :createdAt)
                  """)
              .param("id", account.customerId())
              .param("email", account.email())
              .param("dialCode", account.dialCode())
              .param("phone", account.phoneNumber())
              .param("country", account.countryOfResidence())
              .param("birthday", account.birthday())
              .param("passport", account.passportNumberSealed(), Types.BINARY)
              .param("method", account.provider().name())
              .param("createdAt", utc(account.createdAt()), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
          ProviderIdentity identity = account.identity();
          sql.sql(
                  """
                  INSERT INTO sso_identity (customer_id, provider, issuer, subject, display_name,
                      linked_at)
                  VALUES (:id, :provider, :issuer, :subject, :name, :at)
                  """)
              .param("id", account.customerId())
              .param("provider", account.provider().name())
              .param("issuer", identity.issuer())
              .param("subject", identity.subject())
              .param("name", identity.name())
              .param("at", utc(account.createdAt()), Types.TIMESTAMP_WITH_TIMEZONE)
              .update();
        });
  }

  @Override
  public boolean exists(UUID customerId) {
    return sql.sql("SELECT COUNT(*) FROM customer_account WHERE customer_id = :id")
            .param("id", customerId)
            .query(Integer.class)
            .single()
        > 0;
  }

  @Override
  public Optional<SsoAccount> ssoAccount(UUID customerId, String issuer, String subject) {
    return sql.sql(
            """
            SELECT a.role, a.email, a.status, s.display_name
            FROM customer_account a JOIN sso_identity s ON s.customer_id = a.customer_id
            WHERE a.customer_id = :id AND a.auth_method <> 'LOCAL'
                AND s.issuer = :issuer AND s.subject = :subject
            """)
        .param("id", customerId)
        .param("issuer", issuer)
        .param("subject", subject)
        .query(
            (row, n) ->
                new SsoAccount(
                    customerId,
                    row.getString("role"),
                    row.getString("email"),
                    AccountStatus.valueOf(row.getString("status")),
                    new ProviderIdentity(
                        issuer, subject, row.getString("email"), row.getString("display_name"))))
        .optional();
  }

  /** Adds a one-time link and queues its message. Runs in the caller's transaction. */
  static void insertLink(
      JdbcClient sql,
      MailPurpose purpose,
      UUID customerId,
      ActivationToken token,
      OutboxMail mail,
      Instant now) {
    sql.sql(
            """
            INSERT INTO one_time_token (token_hash, customer_id, purpose, expires_at)
            VALUES (:hash, :id, :purpose, :expiresAt)
            """)
        .param("purpose", purpose.name())
        .param("hash", token.hash())
        .param("id", customerId)
        .param("expiresAt", utc(token.expiresAt()), Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
    sql.sql(
            """
            INSERT INTO outbox (message_id, customer_id, recipient, sealed_token, token_hash,
                created_at)
            VALUES (:messageId, :id, :recipient, :sealed, :hash, :createdAt)
            """)
        .param("messageId", mail.messageId())
        .param("id", customerId)
        .param("recipient", mail.recipient())
        .param("sealed", mail.sealedToken(), Types.BINARY)
        .param("hash", token.hash())
        .param("createdAt", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
  }

  @Override
  public boolean replaceActivation(
      UUID customerId, ActivationToken token, OutboxMail mail, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // The account row is the lock shared with activation and with other resends.
              boolean pending =
                  sql.sql(
                          """
                          SELECT customer_id FROM customer_account
                          WHERE customer_id = :id AND email = :email AND auth_method = 'LOCAL'
                              AND status = 'PENDING_ACTIVATION' FOR UPDATE
                          """)
                      .param("id", customerId)
                      .param("email", mail.recipient())
                      .query(UUID.class)
                      .optional()
                      .isPresent();
              if (!pending || hasUsableQueuedMail(customerId, now)) {
                return false;
              }
              sql.sql("DELETE FROM outbox WHERE customer_id = :id AND sent_at IS NULL")
                  .param("id", customerId)
                  .update();
              sql.sql(
                      """
                      DELETE FROM one_time_token
                      WHERE customer_id = :id AND purpose = 'ACTIVATION' AND used_at IS NULL
                      """)
                  .param("id", customerId)
                  .update();
              insertLink(sql, MailPurpose.ACTIVATION, customerId, token, mail, now);
              return true;
            }));
  }

  private boolean hasUsableQueuedMail(UUID customerId, Instant now) {
    return sql.sql(
                """
                SELECT COUNT(*) FROM outbox o JOIN one_time_token t ON t.token_hash = o.token_hash
                WHERE o.customer_id = :id AND o.sent_at IS NULL
                    AND t.used_at IS NULL AND t.expires_at > :now
                """)
            .param("id", customerId)
            .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
            .query(Integer.class)
            .single()
        > 0;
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
          // Lock the account first, as a resend does, so the two take turns without deadlock. The
          // token is read again under that lock: a concurrent activation or resend may have used or
          // removed it.
          sql.sql(
                  """
                  SELECT customer_id FROM customer_account WHERE customer_id = (
                      SELECT customer_id FROM one_time_token
                      WHERE token_hash = :hash AND purpose = 'ACTIVATION') FOR UPDATE
                  """)
              .param("hash", tokenHash)
              .query(UUID.class)
              .optional();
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
  public List<PendingMail> pendingMail(int limit, Instant now) {
    return sql.sql(
            """
            SELECT o.message_id, t.purpose, o.recipient, o.sealed_token, o.attempts
            FROM outbox o JOIN one_time_token t ON t.token_hash = o.token_hash
            WHERE o.sent_at IS NULL AND t.used_at IS NULL AND t.expires_at > :now
            AND (o.claimed_until IS NULL OR o.claimed_until <= :now)
            ORDER BY o.attempts, o.created_at LIMIT :limit
            """)
        .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("limit", limit)
        .query(
            (row, n) ->
                new PendingMail(
                    row.getObject("message_id", UUID.class),
                    MailPurpose.valueOf(row.getString("purpose")),
                    row.getString("recipient"),
                    row.getBytes("sealed_token"),
                    row.getInt("attempts")))
        .list();
  }

  @Override
  public boolean claimMail(UUID messageId, UUID claim, Instant now) {
    return sql.sql(
                """
                UPDATE outbox SET mail_claim = :claim, claimed_until = :until
                WHERE message_id = :id AND sent_at IS NULL
                  AND (claimed_until IS NULL OR claimed_until <= :now)
                  AND EXISTS (SELECT 1 FROM one_time_token t WHERE t.token_hash = outbox.token_hash
                              AND t.used_at IS NULL AND t.expires_at > :now)
                """)
            .param("claim", claim)
            .param("id", messageId)
            .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
            .param("until", utc(now.plusSeconds(120)), Types.TIMESTAMP_WITH_TIMEZONE)
            .update()
        == 1;
  }

  @Override
  public void markSent(UUID messageId, UUID claim, Instant now) {
    sql.sql(
            """
            UPDATE outbox SET sent_at = :now, sealed_token = NULL, mail_claim = NULL, claimed_until = NULL
            WHERE message_id = :id AND sent_at IS NULL AND mail_claim = :claim
            """)
        .param("claim", claim)
        .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("id", messageId)
        .update();
  }

  @Override
  public void recordFailedAttempt(UUID messageId, UUID claim) {
    sql.sql(
            """
            UPDATE outbox SET attempts = attempts + 1, mail_claim = NULL, claimed_until = NULL
            WHERE message_id = :id AND sent_at IS NULL AND mail_claim = :claim
            """)
        .param("claim", claim)
        .param("id", messageId)
        .update();
  }

  @Override
  public Optional<Credentials> credentials(UUID customerId) {
    return sql.sql(
            """
            SELECT customer_id, email, dial_code, phone_number, password_hash, status, role,
                migration_id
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
                    row.getString("role"),
                    row.getObject("migration_id") != null))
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
