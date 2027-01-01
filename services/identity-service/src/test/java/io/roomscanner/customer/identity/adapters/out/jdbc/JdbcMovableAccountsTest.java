package io.roomscanner.customer.identity.adapters.out.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.identity.domain.ShardId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The tables that belong to an account (#97). The moves are in AccountMoveServiceTest. */
class JdbcMovableAccountsTest {
  /**
   * A new table has to be added to one of the two lists, or a move would lose its rows silently.
   */
  @Test
  void everyTableOfAnAccountMovesOrStaysBehindOnPurpose() {
    List<String> tables =
        new H2Stores()
            .shardSql(ShardId.A)
            .sql(
                """
                SELECT LOWER(table_name) FROM information_schema.columns
                WHERE LOWER(column_name) = 'customer_id' AND LOWER(table_schema) = 'public'
                """)
            .query(String.class)
            .list();

    List<String> known = new ArrayList<>(JdbcMovableAccounts.MOVES);
    known.addAll(JdbcMovableAccounts.STAYS);
    assertThat(tables).containsExactlyInAnyOrderElementsOf(known);
  }
}
