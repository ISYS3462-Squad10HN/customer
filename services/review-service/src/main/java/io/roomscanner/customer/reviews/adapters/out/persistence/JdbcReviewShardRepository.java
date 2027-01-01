package io.roomscanner.customer.reviews.adapters.out.persistence;

import io.roomscanner.customer.reviews.application.ReviewFailure;
import io.roomscanner.customer.reviews.application.ReviewFailure.Kind;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingInput;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewEligibility;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;

/** A single provider shard primary. The caller owns trusted routing and pool configuration. */
public final class JdbcReviewShardRepository implements ReviewShardRepository {
  private static final String REVIEW_SELECT =
      """
      SELECT r.*, ARRAY(SELECT f.option_code FROM review_feedback f
          WHERE f.review_id = r.review_id ORDER BY f.option_code) AS feedback_codes
      FROM review r
      """;

  private final DataSource source;

  public JdbcReviewShardRepository(DataSource source) {
    this.source = Objects.requireNonNull(source);
  }

  @Override
  public <T> T transaction(Function<Session, T> action) {
    try (Connection connection = source.getConnection()) {
      connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
      connection.setAutoCommit(false);
      try {
        try (var statement = connection.createStatement()) {
          statement.execute("SET LOCAL lock_timeout = '3s'");
          statement.execute("SET LOCAL statement_timeout = '5s'");
        }
        T result = action.apply(new JdbcSession(connection));
        connection.commit();
        return result;
      } catch (SQLException | RuntimeException | Error failure) {
        try {
          connection.rollback();
        } catch (SQLException rollback) {
          failure.addSuppressed(rollback);
        }
        throw failure;
      }
    } catch (SQLException failure) {
      // A connection failure during commit may be ambiguous. Do not retry writes here.
      throw new ReviewFailure(Kind.UNAVAILABLE, failure);
    }
  }

  @FunctionalInterface
  private interface Row<T> {
    T map(ResultSet result) throws SQLException;
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  private static Instant instant(ResultSet result, String column) throws SQLException {
    return result.getObject(column, OffsetDateTime.class).toInstant();
  }

  private static UUID uuid(ResultSet result, String column) throws SQLException {
    return result.getObject(column, UUID.class);
  }

  private static ReviewEligibility projection(ResultSet result) throws SQLException {
    String zone = result.getString("property_time_zone");
    return new ReviewEligibility(
        new BookingEligibilityEvidence(
            uuid(result, "order_id"),
            uuid(result, "customer_id"),
            result.getString("provider_id"),
            result.getLong("reservation_revision"),
            ReservationStatus.valueOf(result.getString("reservation_status")),
            result.getObject("eligible_from", LocalDate.class),
            zone == null ? null : ZoneId.of(zone)),
        result.getBoolean("conflicting_revision"),
        result.getLong("highest_observed_revision"));
  }

  private static List<FeedbackOption> feedback(ResultSet result) throws SQLException {
    var array = result.getArray("feedback_codes");
    try {
      return Arrays.stream((Object[]) array.getArray())
          .map(code -> FeedbackOption.valueOf(code.toString()))
          .toList();
    } finally {
      array.free();
    }
  }

  private static ReviewScores scores(ResultSet result) throws SQLException {
    return new ReviewScores(
        result.getInt("overall"),
        result.getObject("service", Integer.class),
        result.getObject("friendliness", Integer.class),
        result.getObject("room", Integer.class));
  }

  private static Review review(ResultSet result) throws SQLException {
    return new Review(
        uuid(result, "review_id"),
        uuid(result, "order_id"),
        result.getString("provider_id"),
        uuid(result, "customer_id"),
        scores(result),
        feedback(result),
        result.getString("comment"),
        instant(result, "created_at"),
        instant(result, "updated_at"));
  }

  private static final class JdbcSession implements Session {
    private final Connection connection;

    private JdbcSession(Connection connection) {
      this.connection = connection;
    }

    private PreparedStatement prepare(String sql, Object... arguments) throws SQLException {
      PreparedStatement statement = connection.prepareStatement(sql);
      try {
        for (int i = 0; i < arguments.length; i++) {
          statement.setObject(i + 1, arguments[i]);
        }
        return statement;
      } catch (SQLException failure) {
        try {
          statement.close();
        } catch (SQLException close) {
          failure.addSuppressed(close);
        }
        throw failure;
      }
    }

    private int execute(String sql, Object... arguments) {
      try (var statement = prepare(sql, arguments)) {
        return statement.executeUpdate();
      } catch (SQLException failure) {
        throw new ReviewFailure(Kind.UNAVAILABLE, failure);
      }
    }

    private <T> List<T> query(String sql, Row<T> mapper, Object... arguments) {
      try (var statement = prepare(sql, arguments);
          var result = statement.executeQuery()) {
        List<T> rows = new ArrayList<>();
        while (result.next()) {
          rows.add(mapper.map(result));
        }
        return List.copyOf(rows);
      } catch (SQLException | IllegalArgumentException | java.time.DateTimeException failure) {
        throw new ReviewFailure(Kind.UNAVAILABLE, failure);
      }
    }

    private static void one(int count) {
      if (count != 1) {
        throw new ReviewFailure(Kind.UNAVAILABLE);
      }
    }

    @Override
    public Optional<ReviewEligibility> eligibility(UUID orderId, boolean lock) {
      return query(
              "SELECT * FROM review_eligibility WHERE order_id = ?" + (lock ? " FOR UPDATE" : ""),
              JdbcReviewShardRepository::projection,
              orderId)
          .stream()
          .findFirst();
    }

    @Override
    public ReviewEligibility initializeAndLock(BookingEligibilityEvidence evidence) {
      execute(
          """
          INSERT INTO review_eligibility (order_id, customer_id, provider_id, reservation_revision,
              reservation_status, eligible_from, property_time_zone, highest_observed_revision)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (order_id) DO NOTHING
          """,
          evidence.orderId(),
          evidence.customerId(),
          evidence.providerId(),
          evidence.appliedRevision(),
          evidence.reservationStatus().name(),
          evidence.eligibleFrom(),
          zone(evidence),
          evidence.appliedRevision());
      return eligibility(evidence.orderId(), true)
          .orElseThrow(() -> new ReviewFailure(Kind.UNAVAILABLE));
    }

    private static String zone(BookingEligibilityEvidence evidence) {
      return evidence.propertyTimeZone() == null ? null : evidence.propertyTimeZone().getId();
    }

    @Override
    public void saveEligibility(ReviewEligibility projection) {
      var evidence = projection.evidence();
      one(
          execute(
              """
          UPDATE review_eligibility SET reservation_revision = ?, reservation_status = ?,
              eligible_from = ?, property_time_zone = ?, conflicting_revision = ?, highest_observed_revision = ?
          WHERE order_id = ? AND customer_id = ? AND provider_id = ?
          """,
              evidence.appliedRevision(),
              evidence.reservationStatus().name(),
              evidence.eligibleFrom(),
              zone(evidence),
              projection.conflictingRevision(),
              projection.highestObservedRevision(),
              evidence.orderId(),
              evidence.customerId(),
              evidence.providerId()));
    }

    @Override
    public void insert(Review review) {
      var scores = review.scores();
      // The application holds the order's projection row lock, shared with projection writers.
      // Until re-review policy is agreed, an archived order also conflicts.
      int inserted =
          execute(
              """
          INSERT INTO review (review_id, order_id, provider_id, customer_id, overall, service,
              friendliness, room, comment, created_at, updated_at)
          SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
          WHERE NOT EXISTS (SELECT 1 FROM review_archive WHERE order_id = ?)
          ON CONFLICT (order_id) DO NOTHING
          """,
              review.reviewId(),
              review.orderId(),
              review.providerId(),
              review.customerId(),
              scores.overall(),
              scores.service(),
              scores.friendliness(),
              scores.room(),
              review.comment(),
              utc(review.createdAt()),
              utc(review.updatedAt()),
              review.orderId());
      if (inserted == 0) {
        throw new ReviewFailure(Kind.CONFLICT);
      }
      saveFeedback(review);
      one(
          execute(
              """
          INSERT INTO review_index_change (review_id, customer_id, provider_id, created_at, revision)
          VALUES (?, ?, ?, ?, 1)
          """,
              review.reviewId(),
              review.customerId(),
              review.providerId(),
              utc(review.createdAt())));
    }

    private void saveFeedback(Review review) {
      for (FeedbackOption option : review.feedback()) {
        one(execute("INSERT INTO review_feedback VALUES (?, ?)", review.reviewId(), option.name()));
      }
    }

    @Override
    public Optional<Review> owned(UUID customerId, UUID reviewId, boolean lock) {
      // Lock in a separate statement so READ COMMITTED re-reads feedback after a concurrent edit.
      if (lock
          && query(
                  "SELECT review_id FROM review WHERE customer_id = ? AND review_id = ? FOR UPDATE",
                  result -> uuid(result, "review_id"),
                  customerId,
                  reviewId)
              .isEmpty()) {
        return Optional.empty();
      }
      return query(
              REVIEW_SELECT + " WHERE r.customer_id = ? AND r.review_id = ?",
              JdbcReviewShardRepository::review,
              customerId,
              reviewId)
          .stream()
          .findFirst();
    }

    @Override
    public void replace(Review review) {
      var scores = review.scores();
      one(
          execute(
              """
          UPDATE review SET overall = ?, service = ?, friendliness = ?, room = ?, comment = ?,
              updated_at = ? WHERE review_id = ? AND customer_id = ? AND order_id = ? AND provider_id = ?
          """,
              scores.overall(),
              scores.service(),
              scores.friendliness(),
              scores.room(),
              review.comment(),
              utc(review.updatedAt()),
              review.reviewId(),
              review.customerId(),
              review.orderId(),
              review.providerId()));
      execute("DELETE FROM review_feedback WHERE review_id = ?", review.reviewId());
      saveFeedback(review);
    }

    @Override
    public void archive(Review review, Instant archivedAt) {
      one(
          execute(
              """
          INSERT INTO review_archive (review_id, order_id, provider_id, customer_id, snapshot, archived_at)
          SELECT r.review_id, r.order_id, r.provider_id, r.customer_id,
              to_jsonb(r) || jsonb_build_object('feedback', COALESCE(
                  (SELECT jsonb_agg(f.option_code ORDER BY f.option_code)
                   FROM review_feedback f WHERE f.review_id = r.review_id), '[]'::jsonb)), ?
          FROM review r WHERE r.review_id = ? AND r.customer_id = ?
          """,
              utc(archivedAt),
              review.reviewId(),
              review.customerId()));
      one(
          execute(
              "DELETE FROM review WHERE review_id = ? AND customer_id = ?",
              review.reviewId(),
              review.customerId()));
      one(
          execute(
              "UPDATE review_index_change SET revision = 2 WHERE review_id = ? AND revision = 1",
              review.reviewId()));
    }

    @Override
    public Page listOwned(UUID customerId, Cursor cursor, int limit) {
      if (limit < 1 || limit > 50) {
        throw new IllegalArgumentException("Invalid page limit");
      }
      String sort = " ORDER BY r.created_at DESC, r.review_id DESC LIMIT ?";
      List<Review> rows =
          cursor == null
              ? query(
                  REVIEW_SELECT + " WHERE r.customer_id = ?" + sort,
                  JdbcReviewShardRepository::review,
                  customerId,
                  limit + 1)
              : query(
                  REVIEW_SELECT
                      + " WHERE r.customer_id = ? AND (r.created_at, r.review_id) < (?, ?)"
                      + sort,
                  JdbcReviewShardRepository::review,
                  customerId,
                  utc(cursor.createdAt()),
                  cursor.reviewId(),
                  limit + 1);
      if (rows.size() <= limit) {
        return new Page(rows, null);
      }
      Review last = rows.get(limit - 1);
      return new Page(rows.subList(0, limit), new Cursor(last.createdAt(), last.reviewId()));
    }

    @Override
    public List<PublicReviewRow> publicReviewRows(String providerId, Cursor cursor, int limit) {
      if (limit < 1 || limit > 11) throw new IllegalArgumentException("Invalid public page limit");
      String columns =
          """
          SELECT r.provider_id, r.created_at, r.review_id, r.overall, r.service,
                 r.friendliness, r.room, r.comment, r.updated_at,
                 ARRAY(SELECT f.option_code FROM review_feedback f
                     WHERE f.review_id = r.review_id ORDER BY f.option_code) AS feedback_codes
          FROM review r WHERE r.provider_id = ?
          """;
      String sort = " ORDER BY r.created_at DESC, r.review_id DESC LIMIT ?";
      Row<PublicReviewRow> row =
          result ->
              new PublicReviewRow(
                  result.getString("provider_id"),
                  new Cursor(instant(result, "created_at"), uuid(result, "review_id")),
                  scores(result),
                  feedback(result),
                  result.getString("comment"),
                  instant(result, "updated_at"));
      return cursor == null
          ? query(columns + sort, row, providerId, limit)
          : query(
              columns + " AND (r.created_at, r.review_id) < (?, ?)" + sort,
              row,
              providerId,
              utc(cursor.createdAt()),
              cursor.reviewId(),
              limit);
    }

    @Override
    public List<RatingInput.Row> ratingRows(String providerId) {
      return query(
          """
          SELECT r.review_id, r.provider_id, r.overall, r.service, r.friendliness, r.room,
              ARRAY(SELECT f.option_code FROM review_feedback f
                  WHERE f.review_id = r.review_id) AS feedback_codes
          FROM review r WHERE r.provider_id = ?
          """,
          row ->
              new RatingInput.Row(
                  uuid(row, "review_id"), row.getString("provider_id"), scores(row), feedback(row)),
          providerId);
    }

    @Override
    public List<IndexChange> pendingIndexChanges(int limit) {
      if (limit < 1 || limit > 100) {
        throw new IllegalArgumentException("Invalid index batch limit");
      }
      return query(
          "SELECT * FROM review_index_change WHERE delivered_revision < revision ORDER BY review_id LIMIT ?",
          row ->
              new IndexChange(
                  uuid(row, "review_id"),
                  uuid(row, "customer_id"),
                  row.getString("provider_id"),
                  instant(row, "created_at"),
                  row.getInt("revision")),
          limit);
    }

    @Override
    public void acknowledgeIndexChange(UUID reviewId, int revision) {
      if (revision != 1 && revision != 2) {
        throw new IllegalArgumentException("Invalid index revision");
      }
      // If archive superseded a create delivery, leave the new revision pending.
      execute(
          "UPDATE review_index_change SET delivered_revision = ? WHERE review_id = ? AND revision = ? AND delivered_revision < ?",
          revision,
          reviewId,
          revision,
          revision);
    }
  }
}
