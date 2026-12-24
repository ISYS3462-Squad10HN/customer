package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.RatingInput;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Full local PP statistics over an immutable, trusted provider-to-primary mapping. */
public final class ProviderRatingService {
  private final Map<String, List<ReviewShardRepository>> routes;
  private final RatingCalculator calculator = new RatingCalculator();

  public ProviderRatingService(Map<String, List<ReviewShardRepository>> routes) {
    if (routes == null || routes.isEmpty())
      throw new IllegalArgumentException("Rating routes are required");
    var copy = new LinkedHashMap<String, List<ReviewShardRepository>>();
    routes.forEach(
        (provider, shards) -> {
          if (provider == null
              || provider.isBlank()
              || shards == null
              || shards.isEmpty()
              || shards.stream().anyMatch(java.util.Objects::isNull)
              || new HashSet<>(shards).size() != shards.size()) {
            throw new IllegalArgumentException("Invalid rating route");
          }
          copy.put(provider, List.copyOf(shards));
        });
    this.routes = Map.copyOf(copy);
  }

  public List<RatingCalculator.Statistics> statistics(List<String> providerIds) {
    var requested = providerIds == null ? null : new ArrayList<>(providerIds);
    validate(requested);
    requireActive();
    // Resolve the entire batch before touching any store. An unknown route is not an unrated
    // provider.
    for (String provider : requested) {
      if (!routes.containsKey(provider)) throw unavailable();
    }
    try {
      var results = new ArrayList<RatingCalculator.Statistics>();
      var identities = new HashSet<UUID>();
      for (String provider : requested) {
        var rows = new ArrayList<RatingInput.Row>();
        for (ReviewShardRepository shard : routes.get(provider)) {
          requireActive();
          var active = shard.transaction(tx -> tx.ratingRows(provider));
          requireActive();
          for (RatingInput.Row row : active) {
            if (!provider.equals(row.providerId()) || !identities.add(row.reviewId())) {
              throw unavailable();
            }
            rows.add(row);
          }
        }
        results.add(calculator.calculate(provider, rows));
      }
      requireActive();
      return List.copyOf(results);
    } catch (RuntimeException failure) {
      // No partial reply, fabricated zero, physical route or database exception escapes this
      // boundary.
      throw unavailable();
    }
  }

  public static void validate(List<String> providerIds) {
    if (providerIds == null
        || providerIds.isEmpty()
        || providerIds.size() > 100
        || providerIds.stream().anyMatch(id -> id == null || id.isBlank())
        || new HashSet<>(providerIds).size() != providerIds.size()) {
      throw new IllegalArgumentException("Expected 1 to 100 distinct provider IDs");
    }
  }

  private static ReviewFailure unavailable() {
    return new ReviewFailure(ReviewFailure.Kind.UNAVAILABLE);
  }

  private static void requireActive() {
    if (Thread.currentThread().isInterrupted()) throw unavailable();
  }
}
