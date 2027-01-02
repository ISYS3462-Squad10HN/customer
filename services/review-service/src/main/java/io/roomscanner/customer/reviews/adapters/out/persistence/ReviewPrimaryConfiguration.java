package io.roomscanner.customer.reviews.adapters.out.persistence;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reviews.storage.single-primary.enabled", havingValue = "true")
class ReviewPrimaryConfiguration {
  @Bean
  ReviewShardRepository reviewPrimary(
      DataSource source, @Value("${spring.datasource.url:}") String jdbcUrl) {
    // Only activate when operators have verified that this is the complete Reviews primary.
    // A default, embedded database, inferred shard or incomplete customer index is not sufficient.
    if (!jdbcUrl.startsWith("jdbc:postgresql://")) {
      throw new IllegalArgumentException("A configured Reviews PostgreSQL primary is required");
    }
    // A TCP-ready database with the wrong schema must never produce an apparently empty list.
    verifySchema(source);
    return new JdbcReviewShardRepository(source);
  }

  static void verifySchema(DataSource source) {
    try (var connection = source.getConnection();
        var statement = connection.createStatement()) {
      statement.setQueryTimeout(3);
      try (var result =
          statement.executeQuery(
              """
          SELECT to_regclass('review') IS NOT NULL
            AND to_regclass('review_eligibility') IS NOT NULL
            AND to_regclass('review_feedback') IS NOT NULL
            AND to_regclass('review_archive') IS NOT NULL
            AND to_regclass('review_index_change') IS NOT NULL
            AND EXISTS (SELECT 1 FROM pg_attribute
              WHERE attrelid = to_regclass('review_eligibility')
                AND attname = 'highest_observed_revision' AND NOT attisdropped)
            AND EXISTS (SELECT 1 FROM pg_constraint
              WHERE conrelid = to_regclass('review') AND convalidated
                AND conname = 'review_comment_word_limit')
          """)) {
        if (result.next() && result.getBoolean(1)) return;
      }
    } catch (SQLException unavailable) {
      // Do not expose connection strings or SQL errors in startup logs.
      throw new IllegalStateException("Could not verify the Reviews primary schema");
    }
    throw new IllegalStateException(
        "Apply Reviews migrations V1 through V3 before enabling the primary");
  }
}
