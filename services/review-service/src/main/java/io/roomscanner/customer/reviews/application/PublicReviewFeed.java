package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToIntBiFunction;

/**
 * Public local Provider feed. Routes are supplied by the authenticated transport's grant policy.
 */
public final class PublicReviewFeed {
  public static final int MAX_LIMIT = 10;
  private static final Comparator<Cursor> POSITION =
      // PostgreSQL UUID ordering is unsigned, unlike Java's UUID.compareTo.
      Comparator.comparing(Cursor::createdAt).thenComparing(c -> c.reviewId().toString());

  private final Map<UUID, List<ReviewShardRepository>> authorizedRoutes;
  private final Cursors cursors;

  public PublicReviewFeed(
      Map<UUID, List<ReviewShardRepository>> authorizedRoutes, Cursors cursors) {
    var routes = new LinkedHashMap<UUID, List<ReviewShardRepository>>();
    authorizedRoutes.forEach(
        (provider, shards) -> {
          var copy = List.copyOf(shards);
          if (new HashSet<>(copy).size() != copy.size())
            throw new IllegalArgumentException("Duplicate public review route");
          routes.put(provider, copy);
        });
    this.authorizedRoutes = Map.copyOf(routes);
    this.cursors = Objects.requireNonNull(cursors);
  }

  public interface Cursors {
    Optional<Cursor> resolve(UUID provider, String token);

    UUID issue(UUID provider, Cursor position);
  }

  /** Chooses how many leading items fit, accounting for any continuation. */
  @FunctionalInterface
  public interface PageBudget {
    int prefixLength(List<Item> candidates, boolean moreRows);
  }

  public enum Status {
    OK,
    FORBIDDEN,
    INVALID_CURSOR,
    UNAVAILABLE
  }

  public record Preset(String subcategory, String label) {}

  public record Item(
      String alias,
      int overall,
      String createdAt,
      String comment,
      Map<String, Integer> subratings,
      List<Preset> presetFeedback) {}

  public record Result(Status status, List<Item> items, String nextCursor) {}

  record ProjectedResult<T>(Status status, List<T> items, String nextCursor) {}

  public Result read(UUID provider, String token, int limit) {
    return read(provider, token, limit, (candidates, moreRows) -> candidates.size());
  }

  public Result read(UUID provider, String token, int limit, PageBudget budget) {
    var page =
        readProjected(provider, token, limit, PublicReviewFeed::publicItem, budget::prefixLength);
    return new Result(page.status(), page.items(), page.nextCursor());
  }

  <T> ProjectedResult<T> readProjected(
      UUID provider,
      String token,
      int limit,
      Function<PublicReviewRow, T> projection,
      ToIntBiFunction<List<T>, Boolean> budget) {
    if (limit < 1 || limit > MAX_LIMIT)
      throw new IllegalArgumentException("Invalid public page limit");
    var shards = authorizedRoutes.get(provider);
    if (shards == null) return refusal(Status.FORBIDDEN);
    if (shards.isEmpty()) return refusal(Status.UNAVAILABLE);
    try {
      Cursor after = null;
      if (token != null) {
        var position = cursors.resolve(provider, token);
        if (position.isEmpty()) return refusal(Status.INVALID_CURSOR);
        after = position.get();
      }
      return page(provider, shards, after, limit, projection, budget);
    } catch (RuntimeException unavailable) {
      // A partial page could later hide rows behind its cursor. Retry the original request.
      return refusal(Status.UNAVAILABLE);
    }
  }

  private <T> ProjectedResult<T> page(
      UUID provider,
      List<ReviewShardRepository> shards,
      Cursor after,
      int limit,
      Function<PublicReviewRow, T> projection,
      ToIntBiFunction<List<T>, Boolean> budget) {
    var rows = new ArrayList<PublicReviewRow>();
    var identities = new HashSet<UUID>();
    for (var shard : shards) {
      requireActive();
      var slice =
          shard.transaction(tx -> tx.publicReviewRows(provider.toString(), after, limit + 1));
      if (slice.size() > limit + 1) return refusal(Status.UNAVAILABLE);
      for (var row : slice) {
        if (!provider.toString().equals(row.providerId())
            || !identities.add(row.position().reviewId())
            || (after != null && POSITION.compare(row.position(), after) >= 0)) {
          return refusal(Status.UNAVAILABLE);
        }
        rows.add(row);
      }
    }
    requireActive();
    rows.sort(Comparator.comparing(PublicReviewRow::position, POSITION.reversed()));
    if (rows.isEmpty()) return new ProjectedResult<>(Status.OK, List.of(), null);
    var candidates = rows.stream().limit(limit).map(projection).toList();
    int count = budget.applyAsInt(candidates, rows.size() > candidates.size());
    if (count <= 0 || count > candidates.size()) return refusal(Status.UNAVAILABLE);
    requireActive();
    String next =
        rows.size() > count
            ? cursors.issue(provider, rows.get(count - 1).position()).toString()
            : null;
    return new ProjectedResult<>(Status.OK, candidates.subList(0, count), next);
  }

  private static void requireActive() {
    if (Thread.currentThread().isInterrupted())
      throw new ReviewFailure(ReviewFailure.Kind.UNAVAILABLE);
  }

  private static <T> ProjectedResult<T> refusal(Status status) {
    return new ProjectedResult<>(status, List.of(), null);
  }

  private static Item publicItem(PublicReviewRow row) {
    var subratings = new LinkedHashMap<String, Integer>();
    for (var category : RatingCategory.values()) {
      var score = row.scores().score(category);
      if (score != null) subratings.put(category.name().toLowerCase(Locale.ROOT), score);
    }
    return new Item(
        "Anonymous",
        row.scores().overall(),
        row.position().createdAt().toString(),
        row.comment(),
        Map.copyOf(subratings),
        row.feedback().stream()
            .map(
                option ->
                    new Preset(option.category().name().toLowerCase(Locale.ROOT), option.label()))
            .toList());
  }
}
