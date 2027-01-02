package io.roomscanner.customer.reviews.adapters.out.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "REVIEW_TEST_JDBC_URL", matches = ".+")
class PostgresReviewPersistenceTest {
  @Test
  void publicFeedReadsActiveRowsInCreationOrder() throws Exception {
    PostgresReviewPersistenceChecks.publicReviewRowsPageByCreationAndSkipArchivedRows();
  }

  @Test
  void pmsSourceReadsActualEditTimeAndSkipsArchivedRows() throws Exception {
    PostgresReviewPersistenceChecks.pmsSourceReadsActualEditTimeAndSkipsArchivedRows();
  }

  @Test
  void ownedUxPatchesAndArchiveReachTheRatingWire() throws Exception {
    PostgresReviewPersistenceChecks.ownedUxPatchesAndArchiveReachTheRatingWire();
  }

  @Test
  void routedBatchReadsTwoShardsAndFailsOnRequiredOutage() throws Exception {
    PostgresReviewPersistenceChecks.routedBatchReadsTwoShardsAndFailsOnRequiredOutage();
  }

  @Test
  void fullProviderReadIncludesOlderReviewsAndReflectsEditsAndArchives() throws Exception {
    PostgresReviewPersistenceChecks
        .fullProviderReadIncludesOlderReviewsAndReflectsEditsAndArchives();
  }

  @Test
  void conflictRevisionSurvivesRestartAndDelayedSnapshots() throws Exception {
    PostgresReviewPersistenceChecks.conflictRevisionSurvivesRestartAndDelayedSnapshots();
  }

  @Test
  void aRebuiltProjectionSettlesOnTheLatestStateWhenAnOlderOneArrivesLast() throws Exception {
    PostgresReviewPersistenceChecks
        .aRebuiltProjectionSettlesOnTheLatestStateWhenAnOlderOneArrivesLast();
  }

  @Test
  void conflictingCommerceIdentitySurvivesRestart() throws Exception {
    PostgresReviewPersistenceChecks.conflictingCommerceIdentitySurvivesRestart();
  }

  @Test
  void observedRevisionMigrationPreservesRowsAndRefusesUnknownConflicts() throws Exception {
    PostgresReviewPersistenceChecks
        .observedRevisionMigrationPreservesRowsAndRefusesUnknownConflicts();
  }

  @Test
  void restartAfterIndexCommitAndAcknowledgementRollback() throws Exception {
    PostgresReviewPersistenceChecks.restartAfterIndexCommitAndAcknowledgementRollback();
  }

  @Test
  void failedIndexEntryDoesNotBlockHealthyEntries() throws Exception {
    PostgresReviewPersistenceChecks.failedIndexEntryDoesNotBlockHealthyEntries();
  }

  @Test
  void concurrentPatchesMergeLatestLockedFeedback() throws Exception {
    PostgresReviewPersistenceChecks.concurrentPatchesMergeLatestLockedFeedback();
  }

  @Test
  void lockTimeoutRollsBackAndAllowsSafeRetry() throws Exception {
    PostgresReviewPersistenceChecks.lockTimeoutRollsBackAndAllowsSafeRetry();
  }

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

  @Test
  void interruptedIndexDeliveryReplaysAfterRestart() throws Exception {
    PostgresReviewPersistenceChecks.interruptedIndexDeliveryReplaysAfterRestart();
  }

  @Test
  void earlyRefusalUsesLockedDateWithoutLeakingForeignEvidence() throws Exception {
    PostgresReviewPersistenceChecks.earlyRefusalUsesLockedDateWithoutLeakingForeignEvidence();
  }

  @Test
  void primaryRefusesIncompleteStorageUntilTheMigrationsArePresent() throws Exception {
    PostgresReviewPersistenceChecks.primaryRefusesIncompleteStorageUntilTheMigrationsArePresent();
  }

  @Test
  void commentMigrationPreservesRowsAndLongFeedbackThroughArchive() throws Exception {
    PostgresReviewPersistenceChecks.commentMigrationPreservesRowsAndLongFeedbackThroughArchive();
  }

  @Test
  void commentMigrationRefusesNonconformingLegacyRows() throws Exception {
    PostgresReviewPersistenceChecks.commentMigrationRefusesNonconformingLegacyRows();
  }
}
