package io.roomscanner.customer.reviews.adapters.out.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "REVIEW_TEST_JDBC_URL", matches = ".+")
class PostgresReviewPersistenceTest {
  @Test
  void cancellationAndDuplicateRace() throws Exception {
    PostgresReviewPersistenceChecks.cancellationAndDuplicateRace();
  }

  @Test
  void ownedLifecycleAndIndex() throws Exception {
    PostgresReviewPersistenceChecks.ownedLifecycleAndIndex();
  }

  @Test
  void editArchiveAndRecreateRace() throws Exception {
    PostgresReviewPersistenceChecks.editArchiveAndRecreateRace();
  }
}
