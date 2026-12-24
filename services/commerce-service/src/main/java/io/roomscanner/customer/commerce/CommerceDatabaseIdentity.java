package io.roomscanner.customer.commerce;

import io.roomscanner.customer.commerce.application.PaymentPort;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database, including its entitlements and outbox, belongs to exactly one runtime and processor
 * account. A previously used unmarked store cannot be attributed safely.
 */
@Component
@Profile("commerce")
@Lazy(false)
@DependsOnDatabaseInitialization
class CommerceDatabaseIdentity {
  CommerceDatabaseIdentity(
      JdbcTemplate db, TransactionTemplate tx, PaymentPort processor, Environment environment) {
    var mode = environment.matchesProfiles("commerce-demo") ? "DEMO" : "COMMERCE";
    var account = processor.account();
    if (account == null
        || !account.matches("acct_[A-Za-z0-9_]+")
        || ("COMMERCE".equals(mode) && "acct_roomscanner_fixture".equals(account))) {
      throw new IllegalStateException("Commerce processor account is invalid for this mode");
    }
    tx.executeWithoutResult(
        ignored -> {
          // Serialize first binding even when two deployments start on the same empty store.
          db.execute("lock table commerce_database_identity in exclusive mode");
          var rows =
              db.queryForList(
                  "select runtime_mode,processor_account from commerce_database_identity");
          if (rows.isEmpty()) {
            // Even a paymentless quote, fixture owner record or pending outbox is not safe to
            // attribute to a newly chosen payment mode. Do not modify legacy business records.
            var businessTables =
                db.queryForList(
                    """
                select format('%I.%I', schemaname, tablename)
                from pg_tables where schemaname=current_schema()
                and left(tablename, 9)='commerce_' and tablename<>'commerce_database_identity'
                """,
                    String.class);
            for (String table : businessTables) {
              // PostgreSQL format(%I) quotes the complete identifiers, including embedded quotes.
              if (Boolean.TRUE.equals(
                  db.queryForObject("select exists(select 1 from " + table + ")", Boolean.class))) {
                throw new IllegalStateException(
                    "Unmarked Commerce database contains existing records");
              }
            }
            db.update(
                "insert into commerce_database_identity(singleton,runtime_mode,processor_account) values(true,?,?)",
                mode,
                account);
          } else if (rows.size() != 1
              || !mode.equals(rows.getFirst().get("runtime_mode"))
              || !account.equals(rows.getFirst().get("processor_account"))) {
            throw new IllegalStateException(
                "Commerce database mode or processor account does not match");
          }
          if (Boolean.TRUE.equals(
              db.queryForObject(
                  """
              select exists(select 1 from commerce_payment where processor_account is not null and processor_account<>?)
                or exists(select 1 from commerce_payment where processor_account is null and
                  (capture_started_at is not null or provider_reference is not null or captured_at is not null
                      or status in ('CAPTURED','RELEASED','REFUND_PENDING','REFUND_FAILED','REFUNDED')))
              """,
                  Boolean.class,
                  account))) {
            throw new IllegalStateException(
                "Commerce payment has incompatible or missing processor provenance");
          }
          if ("COMMERCE".equals(mode)
              && Boolean.TRUE.equals(
                  db.queryForObject(
                      """
              select exists(select 1 from commerce_demo_processor)
                  or exists(select 1 from commerce_demo_owner)
                  or exists(select 1 from commerce_demo_partner)
              """,
                      Boolean.class))) {
            throw new IllegalStateException("Commerce database contains demo records");
          }
        });
  }
}
