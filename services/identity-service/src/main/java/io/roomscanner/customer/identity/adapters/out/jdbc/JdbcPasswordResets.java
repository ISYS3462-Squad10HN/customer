package io.roomscanner.customer.identity.adapters.out.jdbc;

import io.roomscanner.customer.identity.application.AccountMoving;
import io.roomscanner.customer.identity.application.PasswordResetPorts.ConfirmFailure;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordChange;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordResets;
import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Password reset links and the password change in one account shard (#19). */
public final class JdbcPasswordResets implements PasswordResets {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcPasswordResets(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public boolean queue(UUID customerId, ActivationToken token, OutboxMail mail, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // The account row is the lock shared with a reset, a refresh and a sign-in. A link
              // for an account that moves would end with the move (#97).
              boolean eligible =
                  sql.sql(
                          """
                          SELECT customer_id FROM customer_account
                          WHERE customer_id = :id AND email = :email AND auth_method = 'LOCAL'
                              AND status = 'ACTIVE' AND migration_id IS NULL FOR UPDATE
                          """)
                      .param("id", customerId)
                      .param("email", mail.recipient())
                      .query(UUID.class)
                      .optional()
                      .isPresent();
              if (!eligible || hasUsableQueuedMail(customerId, now)) {
                return false;
              }
              sql.sql(
                      """
                      DELETE FROM outbox WHERE customer_id = :id AND sent_at IS NULL
                          AND token_hash IN (SELECT token_hash FROM one_time_token
                              WHERE customer_id = :id AND purpose = 'PASSWORD_RESET'
                                  AND expires_at <= :now)
                      """)
                  .param("id", customerId)
                  .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                  .update();
              sql.sql(
                      """
                      DELETE FROM one_time_token WHERE customer_id = :id
                          AND purpose = 'PASSWORD_RESET' AND expires_at <= :now
                      """)
                  .param("id", customerId)
                  .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                  .update();
              JdbcAccountShard.insertLink(
                  sql, MailPurpose.PASSWORD_RESET, customerId, token, mail, now);
              return true;
            }));
  }

  private boolean hasUsableQueuedMail(UUID customerId, Instant now) {
    return sql.sql(
                """
                SELECT COUNT(*) FROM outbox o JOIN one_time_token t ON t.token_hash = o.token_hash
                WHERE o.customer_id = :id AND o.sent_at IS NULL AND t.purpose = 'PASSWORD_RESET'
                    AND t.used_at IS NULL AND t.expires_at > :now
                """)
            .param("id", customerId)
            .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
            .query(Integer.class)
            .single()
        > 0;
  }

  @Override
  public boolean complete(
      String tokenHash, String passwordHash, Clock clock, Consumer<PasswordChange> beforeCommit) {
    // True from the moment the link proves valid until only the commit is left. Before that, the
    // link may be spent, perhaps by an earlier attempt whose answer was lost. After it, the
    // database may have committed and only the acknowledgement may be missing.
    var unchanged = new AtomicBoolean();
    try {
      return change(tokenHash, passwordHash, clock, beforeCommit, unchanged);
    } catch (AccountMoving ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new ConfirmFailure(unchanged.get(), ex);
    }
  }

  private boolean change(
      String tokenHash,
      String passwordHash,
      Clock clock,
      Consumer<PasswordChange> beforeCommit,
      AtomicBoolean unchanged) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // The account first, as everywhere else, so requests take turns without deadlock.
              var account =
                  sql.sql(
                          """
                          SELECT customer_id, migration_id FROM customer_account
                          WHERE customer_id = (
                              SELECT customer_id FROM one_time_token
                              WHERE token_hash = :hash AND purpose = 'PASSWORD_RESET')
                              AND auth_method = 'LOCAL' AND status = 'ACTIVE' FOR UPDATE
                          """)
                      .param("hash", tokenHash)
                      .query(
                          (row, n) ->
                              new LockedAccount(
                                  row.getObject("customer_id", UUID.class),
                                  row.getObject("migration_id") != null))
                      .optional();
              if (account.isEmpty()) {
                return false;
              }
              UUID customerId = account.get().customerId();
              // Read after the wait: the link may have expired while another request held the lock.
              OffsetDateTime now = utc(clock.instant().truncatedTo(ChronoUnit.MICROS));
              int used =
                  sql.sql(
                          """
                          UPDATE one_time_token SET used_at = :now
                          WHERE token_hash = :hash AND used_at IS NULL AND expires_at > :now
                          """)
                      .param("now", now, Types.TIMESTAMP_WITH_TIMEZONE)
                      .param("hash", tokenHash)
                      .update();
              if (used == 0) {
                return false;
              }
              unchanged.set(true);
              if (account.get().moving()) {
                // Rolls the link back. It ends if the account leaves, and works again if it stays.
                throw new AccountMoving();
              }
              // One reset ends every other link, sent or still queued.
              sql.sql(
                      """
                      UPDATE one_time_token SET used_at = :now
                      WHERE customer_id = :id AND purpose = 'PASSWORD_RESET' AND used_at IS NULL
                      """)
                  .param("now", now, Types.TIMESTAMP_WITH_TIMEZONE)
                  .param("id", customerId)
                  .update();
              sql.sql(
                      """
                      UPDATE customer_account SET password_hash = :password, version = version + 1
                      WHERE customer_id = :id
                      """)
                  .param("password", passwordHash)
                  .param("id", customerId)
                  .update();
              var sessions =
                  sql.sql(
                          """
                          SELECT DISTINCT family_id FROM refresh_session
                          WHERE customer_id = :id AND revoked_at IS NULL AND expires_at > :now
                          """)
                      .param("id", customerId)
                      .param("now", now, Types.TIMESTAMP_WITH_TIMEZONE)
                      .query(UUID.class)
                      .list();
              sql.sql(
                      """
                      UPDATE refresh_session SET revoked_at = :now
                      WHERE customer_id = :id AND revoked_at IS NULL
                      """)
                  .param("now", now, Types.TIMESTAMP_WITH_TIMEZONE)
                  .param("id", customerId)
                  .update();
              beforeCommit.accept(new PasswordChange(customerId, sessions));
              unchanged.set(false);
              return true;
            }));
  }

  private record LockedAccount(UUID customerId, boolean moving) {}

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
