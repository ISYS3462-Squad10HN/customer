package io.roomscanner.customer.identity.adapters.out.jdbc;

import javax.sql.DataSource;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Checks that a database has every migration this version needs. Nothing applies them by itself,
 * and without one of them the service would start and then fail one request after the other.
 */
public final class JdbcMigrations {
  // Something of every migration in db/directory and db/shard. No row is read.
  private static final String DIRECTORY =
      """
      SELECT 1 FROM account_route, phone_change, migration_journal WHERE 1 = 0
      """;
  private static final String SHARD =
      """
      SELECT outbox.token_hash, outbox.mail_claim, customer_account.migration_id
      FROM customer_account, outbox, registration_fence, refresh_session, sso_identity,
          account_move_fence, avatar
      WHERE 1 = 0
      """;

  private JdbcMigrations() {}

  /**
   * @throws IllegalStateException when a migration is missing
   * @throws org.springframework.dao.DataAccessException when the database does not answer
   */
  public static void requireDirectory(DataSource source) {
    require(source, DIRECTORY, "db/directory");
  }

  /**
   * @throws IllegalStateException when a migration is missing
   * @throws org.springframework.dao.DataAccessException when the database does not answer
   */
  public static void requireShard(DataSource source) {
    require(source, SHARD, "db/shard");
  }

  private static void require(DataSource source, String query, String folder) {
    try {
      JdbcClient.create(source).sql(query).query().listOfRows();
    } catch (BadSqlGrammarException ex) {
      throw new IllegalStateException("A migration of " + folder + " was not applied", ex);
    }
  }
}
