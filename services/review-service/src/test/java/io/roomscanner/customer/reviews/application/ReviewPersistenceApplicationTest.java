package io.roomscanner.customer.reviews.application;

import org.junit.jupiter.api.Test;

class ReviewPersistenceApplicationTest {
  @Test
  void checksApplicationPolicyAndOwnership() {
    ReviewPersistenceChecks.run();
  }
}
