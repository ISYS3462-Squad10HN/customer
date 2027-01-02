package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.ReviewValidation;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.ToIntBiFunction;

/**
 * Proposed PMS-API-18 projection of this portal's active public reviews. Not registered at runtime.
 */
public final class PmsSourceReviewFeed {
  private final PublicReviewFeed pages;
  private final PublicIdentityApproval publicIds;

  /**
   * The caller supplies a complete, independently authorized PMS provider-to-shard map and PMS
   * cursors. Neither the local PP grant map nor its cursors authorize this operation.
   */
  public PmsSourceReviewFeed(
      Map<UUID, List<ReviewShardRepository>> authorizedRoutes,
      Cursors cursors,
      PublicIdentityApproval publicIds) {
    Objects.requireNonNull(cursors);
    this.publicIds = Objects.requireNonNull(publicIds);
    pages =
        new PublicReviewFeed(
            authorizedRoutes,
            new PublicReviewFeed.Cursors() {
              @Override
              public Optional<Cursor> resolve(UUID provider, String token) {
                return cursors.resolve(provider, token);
              }

              @Override
              public UUID issue(UUID provider, Cursor position) {
                return cursors.issue(provider, position);
              }
            });
  }

  /** Separate cursor namespace and expiry policy from the local PP public review feed. */
  public interface Cursors {
    Optional<Cursor> resolve(UUID provider, String token);

    UUID issue(UUID provider, Cursor position);
  }

  /**
   * Explicit approval that this provider's stable review UUID and edit time are public on PMS. The
   * contract sorts tied creation times by that UUID; replacing it changes page order.
   */
  @FunctionalInterface
  public interface PublicIdentityApproval {
    boolean allowed(UUID provider);
  }

  public record Preset(RatingCategory subcategory, String label) {}

  public record Item(
      UUID reviewId,
      int overall,
      Map<RatingCategory, Integer> subcategoryScores,
      List<Preset> presetFeedback,
      String comment,
      Instant createdAt,
      Instant updatedAt) {
    @Override
    public String toString() {
      return "PmsSourceReviewItem[redacted]";
    }
  }

  public record Result(PublicReviewFeed.Status status, List<Item> items, String nextCursor) {
    @Override
    public String toString() {
      return "PmsSourceReviewResult[status=" + status + "]";
    }
  }

  public Result read(
      UUID provider, String token, int limit, ToIntBiFunction<List<Item>, Boolean> budget) {
    if (!publicIds.allowed(provider))
      return new Result(PublicReviewFeed.Status.FORBIDDEN, List.of(), null);
    var page = pages.readProjected(provider, token, limit, PmsSourceReviewFeed::publicItem, budget);
    return new Result(page.status(), page.items(), page.nextCursor());
  }

  private static Item publicItem(PublicReviewRow row) {
    // Validate the actual projection, including legacy rows, rather than forwarding raw storage.
    ReviewValidation.validate(row.scores(), row.feedback(), row.comment());
    if (row.updatedAt() == null || row.updatedAt().isBefore(row.position().createdAt())) {
      throw new IllegalArgumentException("Invalid review edit timestamp");
    }
    var scores = new EnumMap<RatingCategory, Integer>(RatingCategory.class);
    for (var category : RatingCategory.values()) {
      var value = row.scores().score(category);
      if (value != null) scores.put(category, value);
    }
    return new Item(
        row.position().reviewId(),
        row.scores().overall(),
        Map.copyOf(scores),
        row.feedback().stream()
            .map(option -> new Preset(option.category(), option.label()))
            .toList(),
        row.comment(),
        row.position().createdAt(),
        row.updatedAt());
  }
}
