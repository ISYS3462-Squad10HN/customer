package io.roomscanner.customer.reviews.adapters.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import io.roomscanner.customer.reviews.application.CustomerReviewService;
import io.roomscanner.customer.reviews.application.PmsSourceReviewFeed;
import io.roomscanner.customer.reviews.application.ProviderRatingService;
import io.roomscanner.customer.reviews.application.PublicReviewFeed;
import io.roomscanner.customer.reviews.application.RatingCalculator;
import io.roomscanner.customer.reviews.application.ReviewContent;
import io.roomscanner.customer.reviews.application.ReviewEditPatch;
import io.roomscanner.customer.reviews.application.ReviewEligibilityProjectionService;
import io.roomscanner.customer.reviews.application.ReviewFailure;
import io.roomscanner.customer.reviews.application.ReviewFailure.Kind;
import io.roomscanner.customer.reviews.application.ReviewIndexDelivery;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.RatingInput;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/** Explicit disposable PostgreSQL acceptance suite. Never target a deployed database. */
final class PostgresReviewPersistenceChecks {
  static void publicReviewRowsPageByCreationAndSkipArchivedRows() throws Exception {
    try (var db = new Fixture()) {
      UUID firstOrder = UUID.randomUUID();
      UUID secondOrder = UUID.randomUUID();
      UUID firstId = UUID.fromString("f1111111-1111-4111-8111-111111111111");
      UUID secondId = UUID.fromString("01111111-1111-4111-8111-111111111111");
      db.projection.apply(evidence(firstOrder, 1, ReservationStatus.CONFIRMED));
      db.projection.apply(evidence(secondOrder, 1, ReservationStatus.CONFIRMED));
      var first = new CustomerReviewService(db.shard, CLOCK, () -> firstId);
      var second = new CustomerReviewService(db.shard, CLOCK, () -> secondId);
      first.create(OWNER, firstOrder, CONTENT);
      second.create(OWNER, secondOrder, CONTENT);
      var page = db.shard.transaction(tx -> tx.publicReviewRows(PROVIDER, null, 1));
      assertEquals(List.of(firstId), page.stream().map(r -> r.position().reviewId()).toList());

      second.edit(
          OWNER, secondId, old -> new ReviewContent(old.scores(), old.feedback(), "Café, 서울"));
      first.delete(OWNER, firstId);
      var next =
          db.shard.transaction(tx -> tx.publicReviewRows(PROVIDER, page.getFirst().position(), 1));
      assertEquals(List.of(secondId), next.stream().map(r -> r.position().reviewId()).toList());
      assertEquals("Café, 서울", next.getFirst().comment());
      assertEquals(
          List.of(secondId),
          db.shard.transaction(tx -> tx.publicReviewRows(PROVIDER, null, 10)).stream()
              .map(r -> r.position().reviewId())
              .toList());
      check(db.shard.transaction(tx -> tx.publicReviewRows("unrelated", null, 10)).isEmpty());
    }
  }

  static void pmsSourceReadsActualEditTimeAndSkipsArchivedRows() throws Exception {
    try (var db = new Fixture()) {
      var provider = UUID.fromString(PROVIDER);
      var firstId = UUID.fromString("f1111111-1111-4111-8111-111111111111");
      var secondId = UUID.fromString("01111111-1111-4111-8111-111111111111");
      var firstOrder = UUID.randomUUID();
      var secondOrder = UUID.randomUUID();
      var newerOrder = UUID.randomUUID();
      db.projection.apply(evidence(firstOrder, 1, ReservationStatus.CONFIRMED));
      db.projection.apply(evidence(secondOrder, 1, ReservationStatus.CONFIRMED));
      db.projection.apply(evidence(newerOrder, 1, ReservationStatus.CONFIRMED));
      new CustomerReviewService(db.shard, CLOCK, () -> firstId).create(OWNER, firstOrder, CONTENT);
      new CustomerReviewService(db.shard, CLOCK, () -> secondId)
          .create(OWNER, secondOrder, CONTENT);
      var cursors = new java.util.HashMap<UUID, ReviewShardRepository.Cursor>();
      var feed =
          new PmsSourceReviewFeed(
              Map.of(provider, List.of(db.shard)),
              new PmsSourceReviewFeed.Cursors() {
                @Override
                public java.util.Optional<ReviewShardRepository.Cursor> resolve(
                    UUID owner, String token) {
                  return provider.equals(owner)
                      ? java.util.Optional.ofNullable(cursors.get(UUID.fromString(token)))
                      : java.util.Optional.empty();
                }

                @Override
                public UUID issue(UUID owner, ReviewShardRepository.Cursor position) {
                  var token = UUID.randomUUID();
                  cursors.put(token, position);
                  return token;
                }
              },
              provider::equals);
      var first = feed.read(provider, null, 1, (rows, more) -> rows.size());
      assertEquals(PublicReviewFeed.Status.OK, first.status());
      assertEquals(firstId, first.items().getFirst().reviewId());
      assertEquals(CLOCK.instant(), first.items().getFirst().updatedAt());

      var editAt = CLOCK.instant().plusSeconds(60);
      var later =
          new CustomerReviewService(
              db.shard, Clock.fixed(editAt, ZoneOffset.UTC), UUID::randomUUID);
      later.edit(OWNER, secondId, old -> new ReviewContent(old.scores(), old.feedback(), null));
      later.delete(OWNER, firstId);
      var newest = later.create(OWNER, newerOrder, CONTENT);

      var next = feed.read(provider, first.nextCursor(), 10, (rows, more) -> rows.size());
      assertEquals(PublicReviewFeed.Status.OK, next.status());
      assertEquals(1, next.items().size());
      var item = next.items().getFirst();
      assertEquals(secondId, item.reviewId());
      assertEquals(CLOCK.instant(), item.createdAt());
      assertEquals(editAt, item.updatedAt());
      assertEquals(null, item.comment());
      assertEquals(
          Map.of(RatingCategory.SERVICE, 4, RatingCategory.ROOM, 3), item.subcategoryScores());
      assertEquals(
          List.of(
              new PmsSourceReviewFeed.Preset(
                  RatingCategory.SERVICE, FeedbackOption.SERVICE_CONVENIENT.label())),
          item.presetFeedback());
      assertEquals(null, next.nextCursor());
      later.delete(OWNER, secondId);
      assertEquals(
          List.of(newest.reviewId()),
          feed.read(provider, null, 10, (rows, more) -> rows.size()).items().stream()
              .map(PmsSourceReviewFeed.Item::reviewId)
              .toList());
    }
  }

  static void ownedUxPatchesAndArchiveReachTheRatingWire() throws Exception {
    var json = new tools.jackson.databind.json.JsonMapper();
    Map<?, ?> fixture;
    try (var input =
        PostgresReviewPersistenceChecks.class.getResourceAsStream(
            "/compat/review-ux-patches.json")) {
      if (input == null) throw new IllegalStateException("Missing UX compatibility fixture");
      fixture = json.readValue(input, Map.class);
    }
    assertEquals("bbc6d18abbf305a4d035733ef4147a72803b1bfc", fixture.get("modelCommit"));
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var customer = service(db.shard);
      var review = customer.create(OWNER, order, CONTENT);
      var providerId = UUID.fromString(PROVIDER);
      var feed =
          new PublicReviewFeed(
              Map.of(providerId, List.of(db.shard)), mock(PublicReviewFeed.Cursors.class));
      var adapter =
          new io.roomscanner.customer.reviews.adapters.in.kafka.RatingKafkaAdapter(
              new ProviderRatingService(Map.of(PROVIDER, List.of(db.shard))));
      var request =
          new org.apache.kafka.clients.consumer.ConsumerRecord<String, byte[]>(
              io.roomscanner.customer.reviews.adapters.in.kafka.RatingKafkaAdapter.REQUEST_TOPIC,
              0,
              0,
              PROVIDER,
              json.writeValueAsBytes(Map.of("providerIds", List.of(PROVIDER))));
      String correlation = "0194e08c-8a21-7bd0-8c15-1e33cb4d0007";
      request.headers().add("correlationId", correlation.getBytes(StandardCharsets.UTF_8));
      request
          .headers()
          .add("idempotencyKey", "rating-compatibility-0001".getBytes(StandardCharsets.UTF_8));
      request
          .headers()
          .add(
              "replyTo",
              io.roomscanner.customer.reviews.adapters.in.kafka.RatingKafkaAdapter.REPLY_TOPIC
                  .getBytes(StandardCharsets.UTF_8));
      request.headers().add("sentAt", "2026-12-01T09:00:00Z".getBytes(StandardCharsets.UTF_8));
      assertEquals(
          5.0,
          json.readTree(adapter.reply(request).orElseThrow().value())
              .path("providers")
              .get(0)
              .path("overallRating")
              .asDouble());
      customer.edit(
          OWNER, review.reviewId(), ReviewEditPatch.from((Map<?, ?>) fixture.get("edit")));
      var response = adapter.reply(request).orElseThrow();
      var provider = json.readTree(response.value()).path("providers").get(0);
      assertEquals(2.0, provider.path("overallRating").asDouble());
      assertEquals(1, provider.path("overallRatingCount").asInt());
      assertEquals(1.0, provider.path("subcategories").get(0).path("averageScore").asDouble());
      assertEquals(
          100.0,
          provider
              .path("subcategories")
              .get(0)
              .path("presetOptions")
              .get(0)
              .path("percentage")
              .asDouble());
      var stored = customer.get(OWNER, review.reviewId());
      assertEquals(null, stored.comment());
      assertEquals(3, stored.scores().room());
      var page = feed.read(providerId, null, 10);
      assertEquals(PublicReviewFeed.Status.OK, page.status());
      assertEquals(1, page.items().size());
      var publicReview = page.items().getFirst();
      assertEquals(2, publicReview.overall());
      assertEquals(Map.of("service", 1, "room", 3), publicReview.subratings());
      assertEquals(
          List.of(new PublicReviewFeed.Preset("service", FeedbackOption.SERVICE_SLOW.label())),
          publicReview.presetFeedback());
      assertEquals(null, publicReview.comment());
      customer.edit(
          OWNER, review.reviewId(), ReviewEditPatch.from((Map<?, ?>) fixture.get("commentOnly")));
      assertEquals(2, customer.get(OWNER, review.reviewId()).scores().overall());
      assertEquals(
          "Follow-up comment", feed.read(providerId, null, 10).items().getFirst().comment());
      check(
          !new String(adapter.reply(request).orElseThrow().value(), StandardCharsets.UTF_8)
              .contains("Follow-up comment"));
      customer.delete(OWNER, review.reviewId());
      var empty =
          json.readTree(adapter.reply(request).orElseThrow().value()).path("providers").get(0);
      check(empty.path("overallRating").isNull());
      assertEquals(0, empty.path("overallRatingCount").asInt());
      assertEquals(0, empty.path("subcategories").size());
      assertEquals(
          new PublicReviewFeed.Result(PublicReviewFeed.Status.OK, List.of(), null),
          feed.read(providerId, null, 10));
      try (var connection = db.shardSource.getConnection();
          var statement = connection.createStatement()) {
        statement.execute("ALTER TABLE review_feedback RENAME TO missing_feedback");
      }
      var failure = json.readTree(adapter.reply(request).orElseThrow().value());
      assertEquals(
          "ERR_RATING_SHARD_UNAVAILABLE", failure.path("error").path("errorCode").asString());
      assertEquals(0, failure.path("providers").size());
      assertEquals(
          correlation,
          new String(
              response.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
    }
  }

  private static final UUID OWNER = UUID.fromString("019af234-5100-7000-8d00-000000000002");
  private static final UUID OTHER = UUID.fromString("019af234-5100-7000-8d00-000000000003");
  private static final String PROVIDER = "10b585c2-146d-4be1-aefb-bffe77ba0749";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2027-01-11T15:00:00Z"), ZoneOffset.UTC);
  private static final ReviewContent CONTENT =
      new ReviewContent(
          new ReviewScores(5, 4, null, 3),
          List.of(FeedbackOption.SERVICE_CONVENIENT),
          "Synthetic review");

  private static final String COMMENT_MIGRATION = "/db/migration/V3__review_comment_word_limit.sql";

  static void primaryRefusesIncompleteStorageUntilTheMigrationsArePresent() throws Exception {
    try (var db = new Fixture(false)) {
      var config = new ReviewPrimaryConfiguration();
      assertThrows(IllegalArgumentException.class, () -> config.reviewPrimary(db.shardSource, ""));
      String url = System.getenv("REVIEW_TEST_JDBC_URL");
      assertEquals(
          "Apply Reviews migrations V1 through V3 before enabling the primary",
          assertThrows(IllegalStateException.class, () -> config.reviewPrimary(db.shardSource, url))
              .getMessage());
      db.shardSource.migrate("/db/migration/V2__eligibility_observed_revision.sql");
      db.shardSource.migrate(COMMENT_MIGRATION);
      check(config.reviewPrimary(db.shardSource, url) instanceof JdbcReviewShardRepository);
    }
  }

  static void commentMigrationPreservesRowsAndLongFeedbackThroughArchive() throws Exception {
    try (var db = new Fixture(false)) {
      db.shardSource.migrate("/db/migration/V2__eligibility_observed_revision.sql");
      var service = new CustomerReviewService(db.shard, CLOCK, UUID::randomUUID);
      UUID oldOrder = UUID.randomUUID();
      db.projection.apply(evidence(oldOrder, 1, ReservationStatus.CONFIRMED));
      var oldReview = service.create(OWNER, oldOrder, CONTENT);
      String longReview = String.join(" ", java.util.Collections.nCopies(1000, "accommodation"));
      assertEquals(13999, longReview.length());
      assertEquals(
          "23514",
          assertThrows(
                  SQLException.class,
                  () -> updateStoredComment(db, oldReview.reviewId(), longReview))
              .getSQLState());

      db.shardSource.migrate(COMMENT_MIGRATION);
      assertEquals(oldReview, service.get(OWNER, oldReview.reviewId()));
      UUID newOrder = UUID.randomUUID();
      db.projection.apply(evidence(newOrder, 1, ReservationStatus.CONFIRMED));
      var created =
          service.create(
              OWNER, newOrder, new ReviewContent(CONTENT.scores(), CONTENT.feedback(), longReview));
      var restarted =
          new CustomerReviewService(
              new JdbcReviewShardRepository(db.shardSource), CLOCK, UUID::randomUUID);
      assertEquals(longReview, restarted.get(OWNER, created.reviewId()).comment());

      String mixed = "đẹp\tclean\n".repeat(499) + "quiet-room\u00a0東京";
      String tooMany = mixed + "\u3000extra";
      var edited =
          restarted.edit(
              OWNER,
              created.reviewId(),
              old -> new ReviewContent(old.scores(), old.feedback(), mixed));
      assertEquals(mixed, edited.comment());
      assertEquals(
          "23514",
          assertThrows(
                  SQLException.class, () -> updateStoredComment(db, created.reviewId(), tooMany))
              .getSQLState());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              restarted.edit(
                  OWNER,
                  created.reviewId(),
                  old -> new ReviewContent(old.scores(), old.feedback(), tooMany)));
      assertEquals(edited, restarted.get(OWNER, created.reviewId()));
      String archivedComment = "静かな宿\u0085" + longReview.substring(longReview.indexOf(' ') + 1);
      restarted.edit(
          OWNER,
          created.reviewId(),
          old -> new ReviewContent(old.scores(), old.feedback(), archivedComment));
      restarted.delete(OWNER, created.reviewId());
      fail(Kind.NOT_FOUND, () -> restarted.get(OWNER, created.reviewId()));
      var active = db.shard.transaction(tx -> tx.ratingRows(PROVIDER));
      assertEquals(List.of(ratingRow(oldReview)), active);
      try (var connection = db.shardSource.getConnection();
          var query =
              connection.prepareStatement(
                  "SELECT snapshot->>'comment' FROM review_archive WHERE review_id = ?")) {
        query.setObject(1, created.reviewId());
        try (var result = query.executeQuery()) {
          check(result.next());
          assertEquals(archivedComment, result.getString(1));
        }
      }
    }
  }

  static void commentMigrationRefusesNonconformingLegacyRows() throws Exception {
    try (var db = new Fixture(false)) {
      db.shardSource.migrate("/db/migration/V2__eligibility_observed_revision.sql");
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var service = new CustomerReviewService(db.shard, CLOCK, UUID::randomUUID);
      var review = service.create(OWNER, order, CONTENT);
      // Simulate an old write that bypassed the domain and passed the character cap.
      updateStoredComment(db, review.reviewId(), "a ".repeat(1001));
      assertEquals(
          "23514",
          assertThrows(SQLException.class, () -> db.shardSource.migrate(COMMENT_MIGRATION))
              .getSQLState());
      assertEquals(1, db.scalar("SELECT count(*) FROM review WHERE comment = repeat('a ', 1001)"));
      assertEquals(
          "23514",
          assertThrows(
                  SQLException.class,
                  () -> updateStoredComment(db, review.reviewId(), "a".repeat(10001)))
              .getSQLState());
    }
  }

  private static void updateStoredComment(Fixture db, UUID reviewId, String comment)
      throws SQLException {
    try (var connection = db.shardSource.getConnection();
        var update =
            connection.prepareStatement("UPDATE review SET comment = ? WHERE review_id = ?")) {
      update.setString(1, comment);
      update.setObject(2, reviewId);
      assertEquals(1, update.executeUpdate());
    }
  }

  static void earlyRefusalUsesLockedDateWithoutLeakingForeignEvidence() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      LocalDate movedDate = LocalDate.of(2027, 1, 14);
      var moved =
          new BookingEligibilityEvidence(
              order,
              OWNER,
              PROVIDER,
              2,
              ReservationStatus.CONFIRMED,
              movedDate,
              ZoneId.of("Asia/Tokyo"));
      var changedAfterPreflight = afterFirstRead(db.shard, () -> db.projection.apply(moved));
      var early =
          assertThrows(
              ReviewFailure.class,
              () -> service(changedAfterPreflight).create(OWNER, order, CONTENT));
      assertEquals(Kind.INELIGIBLE, early.kind());
      assertEquals(movedDate, early.eligibleFrom().orElseThrow());
      assertEquals("INELIGIBLE", early.getMessage());
      check(db.count("review") == 0 && db.count("review_index_change") == 0);
      var foreign =
          assertThrows(ReviewFailure.class, () -> service(db.shard).create(OTHER, order, CONTENT));
      assertEquals(Kind.UNAVAILABLE, foreign.kind());
      check(foreign.isEligibilityUnavailable());
      check(foreign.eligibleFrom().isEmpty());
      var missing =
          assertThrows(
              ReviewFailure.class,
              () -> service(db.shard).create(OTHER, UUID.randomUUID(), CONTENT));
      assertEquals(foreign.kind(), missing.kind());
      check(missing.isEligibilityUnavailable() && missing.eligibleFrom().isEmpty());
      check(db.count("review") == 0 && db.count("review_index_change") == 0);
      db.projection.apply(evidence(order, 3, ReservationStatus.CANCELLED_BY_PROVIDER));
      var revoked =
          assertThrows(ReviewFailure.class, () -> service(db.shard).create(OWNER, order, CONTENT));
      assertEquals(Kind.INELIGIBLE, revoked.kind());
      check(revoked.eligibleFrom().isEmpty());
    }
  }

  static void fullProviderReadIncludesOlderReviewsAndReflectsEditsAndArchives() throws Exception {
    try (var db = new Fixture()) {
      var rows = new ArrayList<Review>();
      for (int i = 0; i < 105; i++) {
        UUID order = UUID.randomUUID();
        UUID owner = i == 104 ? OTHER : OWNER;
        db.projection.apply(
            new BookingEligibilityEvidence(
                order,
                owner,
                PROVIDER,
                1,
                ReservationStatus.CONFIRMED,
                LocalDate.of(2027, 1, 12),
                ZoneId.of("Asia/Tokyo")));
        var writer =
            new CustomerReviewService(
                db.shard,
                Clock.fixed(CLOCK.instant().plusSeconds(i), ZoneOffset.UTC),
                UUID::randomUUID);
        var content =
            new ReviewContent(
                i < 5 ? new ReviewScores(1, 1, 1, 1) : new ReviewScores(5, 4, null, 3),
                i < 5
                    ? List.of(FeedbackOption.SERVICE_SLOW)
                    : i < 55 ? List.of(FeedbackOption.SERVICE_CONVENIENT) : List.of(),
                "Synthetic provider statistics fixture");
        rows.add(writer.create(owner, order, content));
      }
      // Another provider on the same primary must never contribute to this read.
      String otherProvider = "20b585c2-146d-4be1-aefb-bffe77ba0749";
      UUID otherOrder = UUID.randomUUID();
      db.projection.apply(
          new BookingEligibilityEvidence(
              otherOrder,
              OWNER,
              otherProvider,
              1,
              ReservationStatus.CONFIRMED,
              LocalDate.of(2027, 1, 12),
              ZoneId.of("Asia/Tokyo")));
      var otherReview = service(db.shard).create(OWNER, otherOrder, CONTENT);
      var calculator = new RatingCalculator();
      var active = db.shard.transaction(tx -> tx.ratingRows(PROVIDER));
      assertEquals(105, active.size());
      assertEquals(
          rows.stream().map(PostgresReviewPersistenceChecks::ratingRow).collect(Collectors.toSet()),
          new HashSet<>(active));
      var full =
          new ProviderRatingService(Map.of(PROVIDER, List.of(db.shard)))
              .statistics(List.of(PROVIDER))
              .getFirst();
      assertEquals(calculator.calculate(PROVIDER, rows), full);
      assertEquals(new RatingCalculator.Score(105, new BigDecimal("4.8")), full.overall());
      assertEquals(
          new RatingCalculator.Score(105, new BigDecimal("3.9")),
          full.subcategories().get(RatingCategory.SERVICE).score());
      assertEquals(
          new RatingCalculator.Score(5, new BigDecimal("1.0")),
          full.subcategories().get(RatingCategory.FRIENDLINESS).score());
      assertEquals(
          new RatingCalculator.Score(105, new BigDecimal("2.9")),
          full.subcategories().get(RatingCategory.ROOM).score());
      assertEquals(
          new RatingCalculator.Preset(FeedbackOption.SERVICE_SLOW, 5, 5, new BigDecimal("100.0")),
          preset(full, FeedbackOption.SERVICE_SLOW));
      assertEquals(
          new RatingCalculator.Preset(
              FeedbackOption.SERVICE_CONVENIENT, 50, 100, new BigDecimal("50.0")),
          preset(full, FeedbackOption.SERVICE_CONVENIENT));
      var capped = calculator.calculateRecentAverages(PROVIDER, rows, 100);
      assertEquals(new RatingCalculator.Score(100, new BigDecimal("5.0")), capped.overall());
      assertEquals(
          new RatingCalculator.Score(100, new BigDecimal("4.0")),
          capped.subcategories().get(RatingCategory.SERVICE));
      assertEquals(
          new RatingCalculator.Score(0, null),
          capped.subcategories().get(RatingCategory.FRIENDLINESS));
      assertEquals(
          new RatingCalculator.Score(100, new BigDecimal("3.0")),
          capped.subcategories().get(RatingCategory.ROOM));

      // Reconstruct adapters so no retained Java list can stand in for the new database read.
      var restarted = new JdbcReviewShardRepository(db.shardSource);
      var customer = service(restarted);
      customer.edit(
          OWNER,
          rows.get(5).reviewId(),
          ReviewEditPatch.from(
              Map.of(
                  "overall",
                  1,
                  "subratings",
                  Map.of("service", 1),
                  "feedback",
                  Map.of("service", List.of("SERVICE_SLOW")))));
      var edited =
          new ProviderRatingService(Map.of(PROVIDER, List.of(restarted)))
              .statistics(List.of(PROVIDER))
              .getFirst();
      assertEquals(
          new RatingCalculator.Preset(FeedbackOption.SERVICE_SLOW, 6, 6, new BigDecimal("100.0")),
          preset(edited, FeedbackOption.SERVICE_SLOW));
      assertEquals(
          new RatingCalculator.Preset(
              FeedbackOption.SERVICE_CONVENIENT, 49, 99, new BigDecimal("49.5")),
          preset(edited, FeedbackOption.SERVICE_CONVENIENT));
      customer.delete(OWNER, rows.getFirst().reviewId());
      var afterArchive = restarted.transaction(tx -> tx.ratingRows(PROVIDER));
      assertEquals(104, afterArchive.size());
      check(
          afterArchive.stream()
              .noneMatch(review -> review.reviewId().equals(rows.getFirst().reviewId())));
      var archived =
          new ProviderRatingService(Map.of(PROVIDER, List.of(restarted)))
              .statistics(List.of(PROVIDER))
              .getFirst();
      assertEquals(
          new RatingCalculator.Score(4, new BigDecimal("1.0")),
          archived.subcategories().get(RatingCategory.FRIENDLINESS).score());
      assertEquals(
          new RatingCalculator.Preset(FeedbackOption.SERVICE_SLOW, 5, 5, new BigDecimal("100.0")),
          preset(archived, FeedbackOption.SERVICE_SLOW));
      assertEquals(
          new RatingCalculator.Preset(
              FeedbackOption.SERVICE_CONVENIENT, 49, 99, new BigDecimal("49.5")),
          preset(archived, FeedbackOption.SERVICE_CONVENIENT));
      fail(Kind.NOT_FOUND, () -> customer.get(OWNER, rows.getFirst().reviewId()));
      assertEquals(
          List.of(ratingRow(otherReview)),
          restarted.transaction(tx -> tx.ratingRows(otherProvider)));
      var empty =
          calculator.calculate(
              "unrated-provider", restarted.transaction(tx -> tx.ratingRows("unrated-provider")));
      assertEquals(new RatingCalculator.Score(0, null), empty.overall());
      check(empty.subcategories().isEmpty());
      // A required relation becoming unavailable must propagate a failed read, not a zero rating.
      try (var connection = db.shardSource.getConnection();
          var statement = connection.createStatement()) {
        statement.execute("ALTER TABLE review_feedback RENAME TO unavailable_feedback");
      }
      fail(
          Kind.UNAVAILABLE,
          () ->
              calculator.calculate(PROVIDER, restarted.transaction(tx -> tx.ratingRows(PROVIDER))));
    }
  }

  static void routedBatchReadsTwoShardsAndFailsOnRequiredOutage() throws Exception {
    try (var a = new Fixture();
        var b = new Fixture()) {
      String second = "prv-opaque-second";
      var routes =
          Map.of(
              PROVIDER,
              List.<ReviewShardRepository>of(a.shard),
              second,
              List.<ReviewShardRepository>of(b.shard));
      UUID firstOrder = UUID.randomUUID();
      UUID secondOrder = UUID.randomUUID();
      for (var pair :
          List.of(
              Map.entry(a, Map.entry(firstOrder, PROVIDER)),
              Map.entry(b, Map.entry(secondOrder, second)))) {
        pair.getKey()
            .projection
            .apply(
                new BookingEligibilityEvidence(
                    pair.getValue().getKey(),
                    OWNER,
                    pair.getValue().getValue(),
                    1,
                    ReservationStatus.CONFIRMED,
                    LocalDate.of(2027, 1, 12),
                    ZoneId.of("Asia/Tokyo")));
        service(pair.getKey().shard).create(OWNER, pair.getValue().getKey(), CONTENT);
      }
      var reader = new ProviderRatingService(routes);
      var result = reader.statistics(List.of(second, PROVIDER));
      assertEquals(
          List.of(second, PROVIDER),
          result.stream().map(RatingCalculator.Statistics::providerId).toList());
      assertEquals(1, result.getFirst().overall().count());
      assertEquals(1, result.getLast().overall().count());
      try (var connection = b.shardSource.getConnection();
          var statement = connection.createStatement()) {
        statement.execute("ALTER TABLE review_feedback RENAME TO missing_feedback");
      }
      fail(Kind.UNAVAILABLE, () -> reader.statistics(List.of(PROVIDER, second)));
      assertEquals(1, reader.statistics(List.of(PROVIDER)).getFirst().overall().count());
      try (var connection = b.shardSource.getConnection();
          var statement = connection.createStatement()) {
        statement.execute("ALTER TABLE missing_feedback RENAME TO review_feedback");
      }
      assertEquals(
          2, new ProviderRatingService(routes).statistics(List.of(PROVIDER, second)).size());
    }
  }

  private static RatingCalculator.Preset preset(
      RatingCalculator.Statistics statistics, FeedbackOption option) {
    return statistics.subcategories().get(option.category()).presets().stream()
        .filter(value -> value.option() == option)
        .findFirst()
        .orElseThrow();
  }

  static void conflictRevisionSurvivesRestartAndDelayedSnapshots() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 3, ReservationStatus.CANCELLED_BY_PROVIDER));
      var conflict = db.projection.apply(evidence(order, 10, ReservationStatus.CONFIRMED));
      check(conflict.highestObservedRevision() == 10);
      var restarted =
          new ReviewEligibilityProjectionService(new JdbcReviewShardRepository(db.shardSource));
      check(
          restarted
              .apply(evidence(order, 9, ReservationStatus.CANCELLED_BY_PROVIDER))
              .equals(conflict));
      check(
          restarted
              .apply(evidence(order, 10, ReservationStatus.CANCELLED_BY_PROVIDER))
              .equals(conflict));
      fail(Kind.UNAVAILABLE, () -> service(db.shard).create(OWNER, order, CONTENT));
      var laterConflict = restarted.apply(evidence(order, 11, ReservationStatus.UNKNOWN));
      check(laterConflict.highestObservedRevision() == 11);
      check(laterConflict.evidence().appliedRevision() == 3);
      check(
          restarted
              .apply(evidence(order, 10, ReservationStatus.CANCELLED_BY_PROVIDER))
              .equals(laterConflict));
      var resolved = restarted.apply(evidence(order, 12, ReservationStatus.CANCELLED_BY_PROVIDER));
      check(!resolved.conflictingRevision() && resolved.highestObservedRevision() == 12);
      fail(Kind.INELIGIBLE, () -> service(db.shard).create(OWNER, order, CONTENT));
      check(db.count("review") == 0);
    }
  }

  /** The order a new consumer reads: a leftover, Commerce's resend, then the leftover again. */
  static void aRebuiltProjectionSettlesOnTheLatestStateWhenAnOlderOneArrivesLast()
      throws Exception {
    try (var db = new Fixture()) {
      UUID cancelled = UUID.randomUUID();
      var beforeCancellation = evidence(cancelled, 2, ReservationStatus.CONFIRMED);
      db.projection.apply(beforeCancellation);
      db.projection.apply(evidence(cancelled, 3, ReservationStatus.CANCELLED_BY_CUSTOMER));
      var closed = db.projection.apply(beforeCancellation);
      assertEquals(3L, closed.evidence().appliedRevision());
      check(!closed.conflictingRevision());
      fail(Kind.INELIGIBLE, () -> service(db.shard).create(OWNER, cancelled, CONTENT));

      UUID confirmed = UUID.randomUUID();
      var beforeConfirmation = evidence(confirmed, 1, ReservationStatus.PENDING_APPROVAL);
      db.projection.apply(beforeConfirmation);
      db.projection.apply(evidence(confirmed, 2, ReservationStatus.CONFIRMED));
      var open = db.projection.apply(beforeConfirmation);
      assertEquals(ReservationStatus.CONFIRMED, open.evidence().reservationStatus());
      check(!open.conflictingRevision());
      service(db.shard).create(OWNER, confirmed, CONTENT);
    }
  }

  static void conflictingCommerceIdentitySurvivesRestart() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      var trusted = evidence(order, 2, ReservationStatus.CONFIRMED);
      db.projection.applyTrusted(trusted);
      var wrongOwner =
          new BookingEligibilityEvidence(
              order,
              UUID.randomUUID(),
              trusted.providerId(),
              4,
              trusted.reservationStatus(),
              trusted.eligibleFrom(),
              trusted.propertyTimeZone());
      var quarantine = db.projection.applyTrusted(wrongOwner);
      assertEquals(trusted, quarantine.evidence());
      assertEquals(4, quarantine.highestObservedRevision());
      check(quarantine.conflictingRevision());

      var reopened = new JdbcReviewShardRepository(db.shardSource);
      var projection = new ReviewEligibilityProjectionService(reopened);
      assertEquals(quarantine, projection.applyTrusted(trusted));
      assertEquals(
          quarantine, projection.applyTrusted(evidence(order, 4, ReservationStatus.CONFIRMED)));
      fail(Kind.UNAVAILABLE, () -> service(reopened).create(OWNER, order, CONTENT));

      var corrected = projection.applyTrusted(evidence(order, 5, ReservationStatus.CONFIRMED));
      check(!corrected.conflictingRevision());
      var review = service(reopened).create(OWNER, order, CONTENT);
      assertEquals(OWNER, review.customerId());
      assertEquals(PROVIDER, review.providerId());
    }
  }

  static void observedRevisionMigrationPreservesRowsAndRefusesUnknownConflicts() throws Exception {
    for (boolean conflict : new boolean[] {false, true}) {
      try (var db = new Fixture(false)) {
        UUID order = UUID.randomUUID();
        try (var connection = db.shardSource.getConnection();
            var statement =
                connection.prepareStatement(
                    """
                INSERT INTO review_eligibility (order_id, customer_id, provider_id,
                    reservation_revision, reservation_status, conflicting_revision)
                VALUES (?, ?, ?, 3, 'CANCELLED_BY_PROVIDER', ?)
                """)) {
          statement.setObject(1, order);
          statement.setObject(2, OWNER);
          statement.setString(3, PROVIDER);
          statement.setBoolean(4, conflict);
          statement.executeUpdate();
        }
        if (conflict) {
          try {
            db.shardSource.migrate("/db/migration/V2__eligibility_observed_revision.sql");
            throw new AssertionError("Migration guessed a missing conflict revision");
          } catch (SQLException expected) {
            check("23514".equals(expected.getSQLState()));
          }
          // Failed DDL and backfill roll back together; the original evidence remains.
          check(db.count("review_eligibility") == 1);
          check(
              db.scalar(
                      "SELECT count(*) FROM review_eligibility WHERE conflicting_revision AND reservation_revision = 3")
                  == 1);
          check(
              db.scalar(
                      "SELECT count(*) FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = 'review_eligibility' AND column_name = 'highest_observed_revision'")
                  == 0);
        } else {
          db.shardSource.migrate("/db/migration/V2__eligibility_observed_revision.sql");
          var restored = db.shard.transaction(tx -> tx.eligibility(order, false)).orElseThrow();
          check(restored.highestObservedRevision() == 3);
          check(restored.evidence().customerId().equals(OWNER));
          check(restored.evidence().reservationStatus() == ReservationStatus.CANCELLED_BY_PROVIDER);
          check(!restored.conflictingRevision());
          for (String update :
              List.of(
                  "UPDATE review_eligibility SET highest_observed_revision = 2",
                  "UPDATE review_eligibility SET reservation_revision = 4")) {
            try (var connection = db.shardSource.getConnection();
                var statement = connection.createStatement()) {
              try {
                statement.executeUpdate(update);
                throw new AssertionError("Invalid revision metadata committed");
              } catch (SQLException expected) {
                check("23514".equals(expected.getSQLState()));
              }
            }
          }
          check(
              db.shard
                  .transaction(tx -> tx.eligibility(order, false))
                  .orElseThrow()
                  .equals(restored));
        }
      }
    }
  }

  static void cancellationAndDuplicateRace() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 2, ReservationStatus.CONFIRMED));
      var observed = new CountDownLatch(1);
      var proceed = new CountDownLatch(1);
      var paused =
          afterFirstRead(
              db.shard,
              () -> {
                observed.countDown();
                await(proceed);
              });
      var executor = Executors.newFixedThreadPool(2);
      try {
        var attempt = executor.submit(() -> service(paused).create(OWNER, order, CONTENT));
        await(observed);
        db.projection.apply(evidence(order, 3, ReservationStatus.CANCELLED_BY_PROVIDER));
        proceed.countDown();
        try {
          attempt.get(10, TimeUnit.SECONDS);
          throw new AssertionError("Stale review committed");
        } catch (java.util.concurrent.ExecutionException failure) {
          check(
              failure.getCause() instanceof ReviewFailure review
                  && review.kind() == Kind.INELIGIBLE);
        }
        db.projection.apply(evidence(order, 2, ReservationStatus.CONFIRMED));
        check(
            db.shard
                    .transaction(tx -> tx.eligibility(order, false))
                    .orElseThrow()
                    .evidence()
                    .appliedRevision()
                == 3);
        check(db.count("review") == 0);
        var reopening = db.projection.apply(evidence(order, 4, ReservationStatus.CONFIRMED));
        check(reopening.conflictingRevision());
        check(reopening.evidence().appliedRevision() == 3);
        fail(Kind.UNAVAILABLE, () -> service(db.shard).create(OWNER, order, CONTENT));
        db.projection.apply(evidence(order, 5, ReservationStatus.CANCELLED_BY_PROVIDER));
        fail(Kind.INELIGIBLE, () -> service(db.shard).create(OWNER, order, CONTENT));
        UUID duplicate = UUID.randomUUID();
        db.projection.apply(evidence(duplicate, 1, ReservationStatus.CONFIRMED));
        var barrier = new CyclicBarrier(2);
        Runnable synchronize =
            () -> {
              try {
                barrier.await(5, TimeUnit.SECONDS);
              } catch (Exception failure) {
                throw new AssertionError("Barrier failed", failure);
              }
            };
        var first =
            executor.submit(
                () -> submit(service(afterFirstRead(db.shard, synchronize)), duplicate));
        var second =
            executor.submit(
                () -> submit(service(afterFirstRead(db.shard, synchronize)), duplicate));
        check(
            List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)).stream()
                .sorted()
                .toList()
                .equals(List.of("CONFLICT", "CREATED")));
        check(db.count("review") == 1);
        check(db.count("review_index_change") == 1);
      } finally {
        proceed.countDown();
        executor.shutdownNow();
        check(executor.awaitTermination(10, TimeUnit.SECONDS));
      }
    }
  }

  static void ownedLifecycleAndIndex() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var service = service(db.shard);
      var created = service.create(OWNER, order, CONTENT);
      check(db.count("feedback_option") == 18);
      try (var connection = db.shardSource.getConnection();
          var statement =
              connection.prepareStatement(
                  "SELECT category, star_group, label FROM feedback_option WHERE option_code = ?")) {
        for (var option : FeedbackOption.values()) {
          statement.setString(1, option.name());
          try (var row = statement.executeQuery()) {
            check(row.next());
            check(row.getString(1).equals(option.category().name()));
            check(row.getString(2).equals(option.band().code()));
            check(row.getString(3).equals(option.label()));
          }
        }
      }
      // A direct incompatible score update must fail the deferred database check.
      try (var connection = db.shardSource.getConnection();
          var statement =
              connection.prepareStatement("UPDATE review SET service = 1 WHERE review_id = ?")) {
        statement.setObject(1, created.reviewId());
        try {
          statement.executeUpdate();
          throw new AssertionError("Incompatible stored feedback was accepted");
        } catch (SQLException failure) {
          check("23514".equals(failure.getSQLState()));
        }
      }
      check(service.get(OWNER, created.reviewId()).equals(created));
      fail(Kind.NOT_FOUND, () -> service.get(OTHER, created.reviewId()));
      fail(Kind.NOT_FOUND, () -> service.edit(OTHER, created.reviewId(), old -> old));
      fail(Kind.NOT_FOUND, () -> service.delete(OTHER, created.reviewId()));
      check(service.list(OTHER, null, 10).items().isEmpty());
      var change = db.shard.transaction(tx -> tx.pendingIndexChanges(10)).getFirst();
      var delivery = new ReviewIndexDelivery(db.shard, item -> db.index.apply("shard-a", item));
      var failedDelivery =
          new ReviewIndexDelivery(
              db.shard,
              item -> {
                throw new ReviewFailure(Kind.UNAVAILABLE);
              });
      fail(Kind.UNAVAILABLE, () -> failedDelivery.deliver(10));
      check(db.shard.transaction(tx -> tx.pendingIndexChanges(10)).size() == 1);
      check(delivery.deliver(10) == 1);
      check(delivery.deliver(10) == 0);
      check(db.index.activeShard(OWNER, created.reviewId()).orElseThrow().equals("shard-a"));
      check(db.index.activeShard(OTHER, created.reviewId()).isEmpty());
      var updated =
          service.edit(
              OWNER,
              created.reviewId(),
              old ->
                  new ReviewContent(
                      new ReviewScores(2, 1, null, 3), List.of(FeedbackOption.SERVICE_SLOW), null));
      check(service.get(OWNER, created.reviewId()).equals(updated));
      assertEquals(
          List.of(ratingRow(updated)), db.shard.transaction(tx -> tx.ratingRows(PROVIDER)));
      // Create another review at the same timestamp: keyset cursor must distinguish UUIDs.
      UUID order2 = UUID.randomUUID();
      db.projection.apply(evidence(order2, 1, ReservationStatus.CONFIRMED));
      var second = service.create(OWNER, order2, CONTENT);
      var firstPage = service.list(OWNER, null, 1);
      var secondPage = service.list(OWNER, firstPage.nextCursor(), 1);
      check(firstPage.items().size() == 1 && secondPage.items().size() == 1);
      check(
          !firstPage
              .items()
              .getFirst()
              .reviewId()
              .equals(secondPage.items().getFirst().reviewId()));
      check(secondPage.nextCursor() == null);
      service.delete(OWNER, created.reviewId());
      fail(Kind.NOT_FOUND, () -> service.get(OWNER, created.reviewId()));
      fail(Kind.CONFLICT, () -> service.create(OWNER, order, CONTENT));
      check(db.count("review_archive") == 1);
      check(db.count("review_feedback") == 1);
      assertEquals(List.of(ratingRow(second)), db.shard.transaction(tx -> tx.ratingRows(PROVIDER)));
      check(
          db.scalar(
                  "SELECT count(*) FROM review_archive WHERE snapshot->>'overall' = '2' AND snapshot->'feedback' = '[\"SERVICE_SLOW\"]'::jsonb")
              == 1);
      db.shard.transaction(
          tx -> {
            tx.acknowledgeIndexChange(created.reviewId(), 1);
            return null;
          });
      check(delivery.deliver(10) == 2);
      db.index.apply("shard-a", change); // delayed creation cannot resurrect an archived locator
      check(db.index.activeShard(OWNER, created.reviewId()).isEmpty());
      fail(Kind.UNAVAILABLE, () -> db.index.apply("wrong-shard", change));
      // Force an archive failure after the archive insert/delete, then verify rollback.
      try (var connection = db.shardSource.getConnection();
          var statement =
              connection.prepareStatement("DELETE FROM review_index_change WHERE review_id = ?")) {
        statement.setObject(1, second.reviewId());
        check(statement.executeUpdate() == 1);
      }
      fail(Kind.UNAVAILABLE, () -> service.delete(OWNER, second.reviewId()));
      check(service.get(OWNER, second.reviewId()).equals(second));
      check(db.count("review_archive") == 1 && db.count("review_feedback") == 1);
    }
  }

  static void editArchiveAndRecreateRace() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var service = service(db.shard);
      var created = service.create(OWNER, order, CONTENT);
      var locked = new CountDownLatch(1);
      var release = new CountDownLatch(1);
      var executor = Executors.newFixedThreadPool(2);
      try {
        var edit =
            executor.submit(
                () ->
                    service.edit(
                        OWNER,
                        created.reviewId(),
                        old -> {
                          locked.countDown();
                          await(release);
                          return new ReviewContent(
                              old.scores(), old.feedback(), "Last committed edit");
                        }));
        await(locked);
        var archiveStarted = new CountDownLatch(1);
        var archive =
            executor.submit(
                () -> {
                  archiveStarted.countDown();
                  service.delete(OWNER, created.reviewId());
                });
        await(archiveStarted);
        release.countDown();
        edit.get(10, TimeUnit.SECONDS);
        archive.get(10, TimeUnit.SECONDS);
        check(
            db.scalar(
                    "SELECT count(*) FROM review_archive WHERE snapshot->>'comment' = 'Last committed edit'")
                == 1);
        fail(Kind.CONFLICT, () -> service.create(OWNER, order, CONTENT));
        fail(Kind.NOT_FOUND, () -> service.edit(OWNER, created.reviewId(), old -> old));
        UUID anotherOrder = UUID.randomUUID();
        db.projection.apply(evidence(anotherOrder, 1, ReservationStatus.CONFIRMED));
        var anotherReview = service.create(OWNER, anotherOrder, CONTENT);
        var archiveWritten = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var creationObserved = new CountDownLatch(1);
        var allowCreate = new CountDownLatch(1);
        try {
          var archiving =
              executor.submit(
                  () ->
                      db.shard.transaction(
                          tx -> {
                            tx.eligibility(anotherOrder, true).orElseThrow();
                            var current =
                                tx.owned(OWNER, anotherReview.reviewId(), true).orElseThrow();
                            tx.archive(current, CLOCK.instant());
                            archiveWritten.countDown();
                            await(allowCommit);
                            return null;
                          }));
          await(archiveWritten);
          var creating =
              executor.submit(
                  () ->
                      submit(
                          service(
                              afterFirstRead(
                                  db.shard,
                                  () -> {
                                    creationObserved.countDown();
                                    await(allowCreate);
                                  })),
                          anotherOrder));
          await(creationObserved);
          allowCommit.countDown();
          archiving.get(10, TimeUnit.SECONDS);
          allowCreate.countDown();
          check(creating.get(10, TimeUnit.SECONDS).equals("CONFLICT"));
          check(db.count("review") == 0 && db.count("review_archive") == 2);
        } finally {
          allowCommit.countDown();
          allowCreate.countDown();
        }
      } finally {
        release.countDown();
        executor.shutdownNow();
        check(executor.awaitTermination(10, TimeUnit.SECONDS));
      }
    }
  }

  static void interruptedIndexDeliveryReplaysAfterRestart() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var created = service(db.shard).create(OWNER, order, CONTENT);
      for (int revision = 1; revision <= 2; revision++) {
        if (revision == 2) service(db.shard).delete(OWNER, created.reviewId());
        var delivery =
            new ReviewIndexDelivery(
                db.shard,
                item -> {
                  db.index.apply("shard-a", item);
                  Thread.currentThread().interrupt();
                });
        try {
          fail(Kind.UNAVAILABLE, () -> delivery.deliver(10));
          check(Thread.currentThread().isInterrupted());
        } finally {
          Thread.interrupted();
        }
        check(db.index.activeShard(OWNER, created.reviewId()).isPresent() == (revision == 1));
        check(db.scalar("SELECT delivered_revision FROM review_index_change") == revision - 1);
        check(db.shard.transaction(tx -> tx.pendingIndexChanges(10)).size() == 1);
        var restartedShard = new JdbcReviewShardRepository(db.shardSource);
        var restartedIndex = new JdbcCustomerReviewIndex(db.indexSource);
        var replay =
            new ReviewIndexDelivery(restartedShard, item -> restartedIndex.apply("shard-a", item));
        check(replay.deliver(10) == 1);
        check(replay.deliver(10) == 0);
        check(db.scalar("SELECT delivered_revision FROM review_index_change") == revision);
        check(restartedIndex.activeShard(OWNER, created.reviewId()).isPresent() == (revision == 1));
      }
    }
  }

  static void restartAfterIndexCommitAndAcknowledgementRollback() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var created = service(db.shard).create(OWNER, order, CONTENT);
      var indexWritten = new AtomicBoolean();
      var failOnce = new AtomicBoolean(true);
      ReviewShardRepository uncertainAcknowledgement =
          new ReviewShardRepository() {
            @Override
            public <T> T transaction(Function<Session, T> action) {
              return db.shard.transaction(
                  tx -> {
                    T result = action.apply(tx);
                    if (indexWritten.get() && failOnce.getAndSet(false)) {
                      throw new ReviewFailure(Kind.UNAVAILABLE);
                    }
                    return result;
                  });
            }
          };
      var delivery =
          new ReviewIndexDelivery(
              uncertainAcknowledgement,
              item -> {
                db.index.apply("shard-a", item);
                indexWritten.set(true);
              });
      fail(Kind.UNAVAILABLE, () -> delivery.deliver(10));
      check(db.index.activeShard(OWNER, created.reviewId()).isPresent());
      check(db.shard.transaction(tx -> tx.pendingIndexChanges(10)).size() == 1);
      check(db.scalar("SELECT delivered_revision FROM review_index_change") == 0);
      // New adapters use new connections and reconstruct all state from the stores.
      var restartedShard = new JdbcReviewShardRepository(db.shardSource);
      var restartedIndex = new JdbcCustomerReviewIndex(db.indexSource);
      check(service(restartedShard).get(OWNER, created.reviewId()).equals(created));
      var restartedDelivery =
          new ReviewIndexDelivery(restartedShard, item -> restartedIndex.apply("shard-a", item));
      check(restartedDelivery.deliver(10) == 1);
      check(restartedDelivery.deliver(10) == 0);
      check(db.scalar("SELECT delivered_revision FROM review_index_change") == 1);
      service(restartedShard).delete(OWNER, created.reviewId());
      check(restartedDelivery.deliver(10) == 1);
      check(restartedIndex.activeShard(OWNER, created.reviewId()).isEmpty());
    }
  }

  static void failedIndexEntryDoesNotBlockHealthyEntries() throws Exception {
    try (var db = new Fixture()) {
      for (int i = 0; i < 2; i++) {
        UUID order = UUID.randomUUID();
        db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
        service(db.shard).create(OWNER, order, CONTENT);
      }
      var pending = db.shard.transaction(tx -> tx.pendingIndexChanges(10));
      var failed = pending.getFirst();
      var healthy = pending.getLast();
      var delivery =
          new ReviewIndexDelivery(
              db.shard,
              item -> {
                if (item.reviewId().equals(failed.reviewId()))
                  throw new ReviewFailure(Kind.UNAVAILABLE);
                db.index.apply("shard-a", item);
              });
      fail(Kind.UNAVAILABLE, () -> delivery.deliver(10));
      check(db.index.activeShard(OWNER, healthy.reviewId()).isPresent());
      check(db.index.activeShard(OWNER, failed.reviewId()).isEmpty());
      check(db.shard.transaction(tx -> tx.pendingIndexChanges(10)).equals(List.of(failed)));
      check(
          new ReviewIndexDelivery(db.shard, item -> db.index.apply("shard-a", item)).deliver(10)
              == 1);
      check(db.shard.transaction(tx -> tx.pendingIndexChanges(10)).isEmpty());
    }
  }

  static void concurrentPatchesMergeLatestLockedFeedback() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var reviews = service(db.shard);
      var created = reviews.create(OWNER, order, CONTENT);
      var locked = new CountDownLatch(1);
      var release = new CountDownLatch(1);
      var executor = Executors.newFixedThreadPool(2);
      try {
        var first =
            executor.submit(
                () ->
                    reviews.edit(
                        OWNER,
                        created.reviewId(),
                        current -> {
                          locked.countDown();
                          await(release);
                          return new ReviewContent(
                              new ReviewScores(5, 1, null, 3),
                              List.of(FeedbackOption.SERVICE_SLOW),
                              current.comment());
                        }));
        await(locked);
        var patch = ReviewEditPatch.from(Map.of("overall", 2));
        var second = executor.submit(() -> reviews.edit(OWNER, created.reviewId(), patch));
        awaitBlockedShard(db);
        release.countDown();
        first.get(10, TimeUnit.SECONDS);
        var merged = second.get(10, TimeUnit.SECONDS);
        check(merged.scores().overall() == 2 && merged.scores().service() == 1);
        check(merged.feedback().equals(List.of(FeedbackOption.SERVICE_SLOW)));
        check(reviews.get(OWNER, created.reviewId()).equals(merged));
      } finally {
        release.countDown();
        executor.shutdownNow();
        check(executor.awaitTermination(10, TimeUnit.SECONDS));
      }
    }
  }

  static void lockTimeoutRollsBackAndAllowsSafeRetry() throws Exception {
    try (var db = new Fixture()) {
      UUID order = UUID.randomUUID();
      db.projection.apply(evidence(order, 1, ReservationStatus.CONFIRMED));
      var reviews = service(db.shard);
      var created = reviews.create(OWNER, order, CONTENT);
      var locked = new CountDownLatch(1);
      var release = new CountDownLatch(1);
      var executor = Executors.newSingleThreadExecutor();
      try {
        var blocker =
            executor.submit(
                () ->
                    db.shard.transaction(
                        tx -> {
                          tx.owned(OWNER, created.reviewId(), true).orElseThrow();
                          locked.countDown();
                          await(release);
                          return null;
                        }));
        await(locked);
        var patch = ReviewEditPatch.from(Map.of("comment", "Retried synthetic edit"));
        fail(Kind.UNAVAILABLE, () -> reviews.edit(OWNER, created.reviewId(), patch));
        release.countDown();
        blocker.get(10, TimeUnit.SECONDS);
        check(reviews.get(OWNER, created.reviewId()).equals(created));
        check(
            reviews
                .edit(OWNER, created.reviewId(), patch)
                .comment()
                .equals("Retried synthetic edit"));
      } finally {
        release.countDown();
        executor.shutdownNow();
        check(executor.awaitTermination(10, TimeUnit.SECONDS));
      }
    }
  }

  private static void awaitBlockedShard(Fixture db) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (System.nanoTime() < deadline) {
      try (var connection = db.indexSource.getConnection();
          var statement =
              connection.prepareStatement(
                  "SELECT count(*) FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock'")) {
        statement.setString(1, db.shardSource.schema());
        try (var result = statement.executeQuery()) {
          check(result.next());
          if (result.getInt(1) > 0) return;
        }
      }
      Thread.sleep(10);
    }
    throw new AssertionError("Concurrent edit did not reach its database lock");
  }

  private static String submit(CustomerReviewService service, UUID order) {
    try {
      service.create(OWNER, order, CONTENT);
      return "CREATED";
    } catch (ReviewFailure failure) {
      return failure.kind().name();
    }
  }

  private static ReviewShardRepository afterFirstRead(
      ReviewShardRepository delegate, Runnable pause) {
    return new ReviewShardRepository() {
      private final AtomicBoolean first = new AtomicBoolean(true);

      @Override
      public <T> T transaction(Function<Session, T> action) {
        T result = delegate.transaction(action);
        if (first.getAndSet(false)) pause.run();
        return result;
      }
    };
  }

  private static BookingEligibilityEvidence evidence(
      UUID order, long revision, ReservationStatus status) {
    boolean confirmed = status == ReservationStatus.CONFIRMED;
    return new BookingEligibilityEvidence(
        order,
        OWNER,
        PROVIDER,
        revision,
        status,
        confirmed ? LocalDate.of(2027, 1, 12) : null,
        confirmed ? ZoneId.of("Asia/Tokyo") : null);
  }

  private static CustomerReviewService service(ReviewShardRepository repository) {
    return new CustomerReviewService(repository, CLOCK, UUID::randomUUID);
  }

  private static void await(CountDownLatch latch) {
    try {
      check(latch.await(5, TimeUnit.SECONDS));
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new AssertionError(failure);
    }
  }

  private static void check(boolean condition) {
    if (!condition) throw new AssertionError("PostgreSQL acceptance check failed");
  }

  private static void fail(Kind kind, Runnable operation) {
    try {
      operation.run();
      throw new AssertionError("Expected " + kind);
    } catch (ReviewFailure failure) {
      check(failure.kind() == kind);
    }
  }

  private static final class Fixture implements AutoCloseable {
    private final TestSource shardSource;
    private final TestSource indexSource;
    private final JdbcReviewShardRepository shard;
    private final JdbcCustomerReviewIndex index;
    private final ReviewEligibilityProjectionService projection;

    Fixture() throws Exception {
      this(true);
    }

    Fixture(boolean upgrade) throws Exception {
      String suffix = UUID.randomUUID().toString().replace("-", "");
      shardSource = new TestSource("rv_shard_" + suffix);
      indexSource = new TestSource("rv_index_" + suffix);
      try {
        shardSource.create("/db/migration/V1__review_shard.sql");
        if (upgrade) {
          shardSource.migrate("/db/migration/V2__eligibility_observed_revision.sql");
          shardSource.migrate(COMMENT_MIGRATION);
        }
        indexSource.create("/db/index/V1__customer_review_index.sql");
      } catch (Exception failure) {
        try {
          close();
        } catch (Exception cleanup) {
          failure.addSuppressed(cleanup);
        }
        throw failure;
      }
      shard = new JdbcReviewShardRepository(shardSource);
      index = new JdbcCustomerReviewIndex(indexSource);
      projection = new ReviewEligibilityProjectionService(shard);
    }

    int count(String table) throws SQLException {
      return scalar("SELECT count(*) FROM " + table);
    }

    int scalar(String sql) throws SQLException {
      try (var connection = shardSource.getConnection();
          var statement = connection.createStatement();
          var result = statement.executeQuery(sql)) {
        check(result.next());
        return result.getInt(1);
      }
    }

    @Override
    public void close() throws SQLException {
      try {
        shardSource.drop();
      } finally {
        indexSource.drop();
      }
    }
  }

  private static RatingInput.Row ratingRow(Review review) {
    return new RatingInput.Row(
        review.reviewId(), review.providerId(), review.scores(), review.feedback());
  }

  private record TestSource(String schema) implements DataSource {
    private Connection raw() throws SQLException {
      String url = System.getenv("REVIEW_TEST_JDBC_URL");
      // Require a disposable, dedicated local database, not an arbitrary JDBC target.
      // Do not accept query options that could override connection parameters.
      if (url == null || !url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]{1,5}/review_test")) {
        throw new IllegalStateException(
            "Use a dedicated loopback review_test database with an explicit port");
      }
      String user = System.getenv("REVIEW_TEST_JDBC_USER");
      String password = System.getenv("REVIEW_TEST_JDBC_PASSWORD");
      if (!"review_test".equals(user) || password == null || password.isBlank()) {
        throw new IllegalStateException(
            "Use the dedicated review_test role and a test-only password");
      }
      var properties = new Properties();
      properties.setProperty("user", user);
      properties.setProperty("password", password);
      properties.setProperty("connectTimeout", "5");
      properties.setProperty("socketTimeout", "15");
      properties.setProperty("ApplicationName", schema);
      return DriverManager.getConnection(url, properties);
    }

    void create(String resource) throws Exception {
      try (var connection = raw();
          var statement = connection.createStatement()) {
        statement.execute("CREATE SCHEMA " + schema);
      }
      migrate(resource);
    }

    void migrate(String resource) throws Exception {
      try (var input = PostgresReviewPersistenceChecks.class.getResourceAsStream(resource);
          var connection = getConnection();
          var statement = connection.createStatement()) {
        if (input == null) throw new IllegalStateException("Missing migration " + resource);
        statement.execute(new String(input.readAllBytes(), StandardCharsets.UTF_8));
      }
    }

    void drop() throws SQLException {
      try (var connection = raw();
          var statement = connection.createStatement()) {
        statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
      }
    }

    @Override
    public Connection getConnection() throws SQLException {
      var connection = raw();
      try {
        connection.setSchema(schema);
        try (var statement = connection.createStatement()) {
          statement.execute("SET statement_timeout = '10s'");
          statement.execute("SET lock_timeout = '3s'");
        }
        return connection;
      } catch (SQLException failure) {
        try {
          connection.close();
        } catch (SQLException close) {
          failure.addSuppressed(close);
        }
        throw failure;
      }
    }

    @Override
    public Connection getConnection(String user, String password) throws SQLException {
      throw new SQLFeatureNotSupportedException();
    }

    @Override
    public PrintWriter getLogWriter() {
      return null;
    }

    @Override
    public void setLogWriter(PrintWriter writer) throws SQLException {
      throw new SQLFeatureNotSupportedException();
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
      throw new SQLFeatureNotSupportedException();
    }

    @Override
    public int getLoginTimeout() {
      return 0;
    }

    @Override
    public Logger getParentLogger() {
      return Logger.getLogger("review-test");
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
      throw new SQLFeatureNotSupportedException();
    }

    @Override
    public boolean isWrapperFor(Class<?> type) {
      return false;
    }
  }
}
