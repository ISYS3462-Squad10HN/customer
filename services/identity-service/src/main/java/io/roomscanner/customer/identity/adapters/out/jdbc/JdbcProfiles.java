package io.roomscanner.customer.identity.adapters.out.jdbc;

import io.roomscanner.customer.identity.application.AccountMoving;
import io.roomscanner.customer.identity.application.ProfilePorts.ProfileStore;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import java.sql.Types;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** Profiles in one account shard (#102). */
public final class JdbcProfiles implements ProfileStore {
  private final JdbcClient sql;
  private final TransactionOperations transactions;

  public JdbcProfiles(JdbcClient sql, TransactionOperations transactions) {
    this.sql = sql;
    this.transactions = transactions;
  }

  @Override
  public Optional<StoredProfile> find(UUID customerId) {
    return sql.sql(
            """
            SELECT email, auth_method, dial_code, phone_number, country_of_residence, birthday,
                passport_number_enc, version, migration_id
            FROM customer_account WHERE customer_id = :id
            """)
        .param("id", customerId)
        .query(
            (row, n) ->
                new StoredProfile(
                    customerId,
                    row.getString("email"),
                    row.getString("auth_method"),
                    new Phone(row.getString("dial_code"), row.getString("phone_number")),
                    row.getString("country_of_residence"),
                    row.getObject("birthday", LocalDate.class),
                    row.getBytes("passport_number_enc"),
                    row.getInt("version"),
                    row.getObject("migration_id") != null))
        .optional();
  }

  @Override
  public boolean update(StoredProfile edited) {
    int updated =
        sql.sql(
                """
                UPDATE customer_account SET dial_code = :dialCode, phone_number = :phone,
                    country_of_residence = :country, birthday = :birthday,
                    passport_number_enc = :passport, version = version + 1
                WHERE customer_id = :id AND version = :version AND migration_id IS NULL
                """)
            .param("dialCode", edited.phone().dialCode())
            .param("phone", edited.phone().number())
            .param("country", edited.countryOfResidence())
            .param("birthday", edited.birthday())
            .param("passport", edited.passportNumberSealed(), Types.BINARY)
            .param("id", edited.customerId())
            .param("version", edited.version())
            .update();
    if (updated == 0 && isMoving(edited.customerId())) {
      throw new AccountMoving();
    }
    return updated == 1;
  }

  private boolean isMoving(UUID customerId) {
    return sql.sql(
                """
                SELECT COUNT(*) FROM customer_account
                WHERE customer_id = :id AND migration_id IS NOT NULL
                """)
            .param("id", customerId)
            .query(Integer.class)
            .single()
        == 1;
  }

  @Override
  public Optional<Phone> settle(UUID customerId) {
    return transactions.execute(
        status -> {
          // Waits for an update that is still running, then makes every older read stale.
          sql.sql("UPDATE customer_account SET version = version + 1 WHERE customer_id = :id")
              .param("id", customerId)
              .update();
          if (isMoving(customerId)) {
            throw new AccountMoving();
          }
          return sql.sql(
                  "SELECT dial_code, phone_number FROM customer_account WHERE customer_id = :id")
              .param("id", customerId)
              .query((row, n) -> new Phone(row.getString(1), row.getString(2)))
              .optional();
        });
  }
}
