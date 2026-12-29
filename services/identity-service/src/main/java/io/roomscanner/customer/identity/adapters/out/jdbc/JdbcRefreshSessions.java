package io.roomscanner.customer.identity.adapters.out.jdbc;

import static io.roomscanner.customer.identity.adapters.out.jdbc.JdbcAccountDirectory.utc;

import io.roomscanner.customer.identity.application.AccountMoving;
import io.roomscanner.customer.identity.application.SessionPorts.RefreshSession;
import io.roomscanner.customer.identity.application.SessionPorts.RefreshSessions;
import io.roomscanner.customer.identity.application.SessionPorts.Rotation;
import io.roomscanner.customer.identity.application.SessionPorts.RotationOutcome;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.application.SsoPorts.ProviderIdentity;
import io.roomscanner.customer.identity.domain.AccountStatus;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Refresh sessions in one account shard. The account row is the lock for all of its sessions. */
public final class JdbcRefreshSessions implements RefreshSessions {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcRefreshSessions(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public boolean open(RefreshSession session, String passwordHash, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              // Same lock order as rotate and revokeFamily: the account first, then its sessions.
              lock(session.customerId());
              // A password reset may have finished while the old password was being verified. It
              // ended
              // every session that existed then, so a new one must not slip in behind it.
              // An SSO account has no password (#20): it opens a session only with no hash.
              boolean current =
                  passwordHash == null
                      ? sql.sql(
                                  """
                          SELECT COUNT(*) FROM customer_account
                          WHERE customer_id = :id AND auth_method <> 'LOCAL'
                              AND password_hash IS NULL AND status = 'ACTIVE'
                          """)
                              .param("id", session.customerId())
                              .query(Integer.class)
                              .single()
                          > 0
                      : sql.sql(
                                  """
                          SELECT COUNT(*) FROM customer_account
                          WHERE customer_id = :id AND password_hash = :hash
                          """)
                              .param("id", session.customerId())
                              .param("hash", passwordHash)
                              .query(Integer.class)
                              .single()
                          > 0;
              if (!current) {
                return false;
              }
              // Sign-in is a convenient moment to drop this customer's ended sessions.
              sql.sql("DELETE FROM refresh_session WHERE customer_id = :id AND expires_at <= :now")
                  .param("id", session.customerId())
                  .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
                  .update();
              insert(session);
              return true;
            }));
  }

  @Override
  public Optional<UUID> familyOf(UUID customerId, String tokenHash) {
    return sql.sql(
            """
            SELECT family_id FROM refresh_session
            WHERE token_hash = :hash AND customer_id = :id
            """)
        .param("hash", tokenHash)
        .param("id", customerId)
        .query(UUID.class)
        .optional();
  }

  @Override
  public Rotation rotate(
      UUID customerId,
      String tokenHash,
      UUID successorId,
      String successorHash,
      Clock clock,
      Duration grace) {
    return transactions.execute(
        status -> {
          Optional<LockedAccount> account = lock(customerId);
          // Read after the wait: the session may have ended while another request held the lock.
          Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
          // Read under the lock: a concurrent refresh or sign-out may have revoked it.
          Optional<StoredToken> stored = stored(customerId, tokenHash);
          if (account.isEmpty()
              || stored.isEmpty()
              || !now.isBefore(stored.get().expiresAt())
              || account.get().status() != AccountStatus.ACTIVE) {
            return Rotation.of(RotationOutcome.REJECTED);
          }
          StoredToken token = stored.get();
          if (token.revokedAt() != null && now.isBefore(token.revokedAt().plus(grace))) {
            return Rotation.of(RotationOutcome.REJECTED);
          }
          revoke(customerId, token.familyId(), now);
          if (token.revokedAt() != null) {
            return Rotation.of(RotationOutcome.REUSED);
          }
          insert(
              new RefreshSession(
                  successorId, customerId, successorHash, token.familyId(), token.expiresAt()));
          return new Rotation(
              RotationOutcome.ROTATED, account.get().identity(), now, token.expiresAt());
        });
  }

  @Override
  public boolean revokeFamily(UUID customerId, UUID familyId, Instant now) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              boolean here = lock(customerId).isPresent();
              revoke(customerId, familyId, now);
              return here;
            }));
  }

  private Optional<LockedAccount> lock(UUID customerId) {
    var account =
        sql.sql(
                """
                SELECT email, role, status, auth_method, migration_id FROM customer_account
                WHERE customer_id = :id FOR UPDATE
                """)
            .param("id", customerId)
            .query(
                (row, n) -> {
                  if (row.getObject("migration_id") != null) {
                    throw new AccountMoving();
                  }
                  return new LockedAccount(
                      new SessionIdentity(
                          customerId, row.getString("role"), row.getString("email")),
                      AccountStatus.valueOf(row.getString("status")),
                      "LOCAL".equals(row.getString("auth_method")));
                })
            .optional();
    // Only an SSO account has a provider identity. A local session never reads sso_identity, so it
    // also works on a shard that does not have V5 yet.
    return account.map(locked -> locked.local() ? locked : withProvider(customerId, locked));
  }

  private LockedAccount withProvider(UUID customerId, LockedAccount locked) {
    var identity = locked.identity();
    return sql.sql("SELECT issuer, subject, display_name FROM sso_identity WHERE customer_id = :id")
        .param("id", customerId)
        .query(
            (row, n) ->
                new ProviderIdentity(
                    row.getString("issuer"),
                    row.getString("subject"),
                    identity.email(),
                    row.getString("display_name")))
        .optional()
        .map(
            provider ->
                new LockedAccount(
                    new SessionIdentity(customerId, identity.role(), identity.email(), provider),
                    locked.status(),
                    false))
        .orElse(locked);
  }

  private Optional<StoredToken> stored(UUID customerId, String tokenHash) {
    return sql.sql(
            """
            SELECT family_id, expires_at, revoked_at FROM refresh_session
            WHERE token_hash = :hash AND customer_id = :id
            """)
        .param("hash", tokenHash)
        .param("id", customerId)
        .query(
            (row, n) -> {
              var revokedAt = row.getObject("revoked_at", OffsetDateTime.class);
              return new StoredToken(
                  row.getObject("family_id", UUID.class),
                  row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                  revokedAt == null ? null : revokedAt.toInstant());
            })
        .optional();
  }

  private void revoke(UUID customerId, UUID familyId, Instant now) {
    sql.sql(
            """
            UPDATE refresh_session SET revoked_at = :now
            WHERE customer_id = :id AND family_id = :family AND revoked_at IS NULL
            """)
        .param("now", utc(now), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("id", customerId)
        .param("family", familyId)
        .update();
  }

  private void insert(RefreshSession session) {
    sql.sql(
            """
            INSERT INTO refresh_session (session_id, customer_id, token_hash, family_id, expires_at)
            VALUES (:session, :id, :hash, :family, :expiresAt)
            """)
        .param("session", session.sessionId())
        .param("id", session.customerId())
        .param("hash", session.tokenHash())
        .param("family", session.familyId())
        .param("expiresAt", utc(session.expiresAt()), Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
  }

  private record LockedAccount(SessionIdentity identity, AccountStatus status, boolean local) {}

  private record StoredToken(UUID familyId, Instant expiresAt, Instant revokedAt) {}
}
