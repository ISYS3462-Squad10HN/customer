package io.roomscanner.customer.reviews.adapters.out.persistence;

import io.roomscanner.customer.reviews.application.ReviewFailure;
import io.roomscanner.customer.reviews.application.ReviewFailure.Kind;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.IndexChange;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/** Idempotent index delivery. Index entries are routing hints, never authorization. */
public final class JdbcCustomerReviewIndex {
  private final DataSource source;

  public JdbcCustomerReviewIndex(DataSource source) {
    this.source = Objects.requireNonNull(source);
  }

  /** A missing index row may mean delivery is pending; the shard remains authoritative. */
  public Optional<String> activeShard(UUID customerId, UUID reviewId) {
    Objects.requireNonNull(customerId);
    Objects.requireNonNull(reviewId);
    try (var connection = source.getConnection();
        var statement =
            connection.prepareStatement(
                "SELECT shard_id FROM customer_review_index WHERE customer_id = ? AND review_id = ? AND revision = 1")) {
      statement.setQueryTimeout(5);
      statement.setObject(1, customerId);
      statement.setObject(2, reviewId);
      try (var result = statement.executeQuery()) {
        return result.next() ? Optional.of(result.getString(1)) : Optional.empty();
      }
    } catch (SQLException failure) {
      throw new ReviewFailure(Kind.UNAVAILABLE, failure);
    }
  }

  public void apply(String shardId, IndexChange change) {
    if (shardId == null
        || shardId.isBlank()
        || (change.revision() != 1 && change.revision() != 2)) {
      throw new IllegalArgumentException("Invalid index change");
    }
    try (var connection = source.getConnection();
        var statement =
            connection.prepareStatement(
                """
            INSERT INTO customer_review_index AS existing
                (review_id, customer_id, provider_id, shard_id, created_at, revision)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (review_id) DO UPDATE SET revision = GREATEST(existing.revision, EXCLUDED.revision)
            WHERE existing.customer_id = EXCLUDED.customer_id
              AND existing.provider_id = EXCLUDED.provider_id
              AND existing.shard_id = EXCLUDED.shard_id
              AND existing.created_at = EXCLUDED.created_at
            """)) {
      connection.setAutoCommit(true);
      statement.setQueryTimeout(5);
      statement.setObject(1, change.reviewId());
      statement.setObject(2, change.customerId());
      statement.setString(3, change.providerId());
      statement.setString(4, shardId);
      statement.setObject(5, change.createdAt().atOffset(ZoneOffset.UTC));
      statement.setInt(6, change.revision());
      if (statement.executeUpdate() != 1) {
        throw new ReviewFailure(Kind.UNAVAILABLE);
      }
    } catch (SQLException failure) {
      throw new ReviewFailure(Kind.UNAVAILABLE, failure);
    }
  }
}
