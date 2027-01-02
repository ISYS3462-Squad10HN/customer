package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Hotel;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Item;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Position;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Preset;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Result;
import io.roomscanner.customer.reviews.application.HotelReviewPages.Status;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.PublicReviewRow;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import io.roomscanner.customer.reviews.domain.ReviewValidation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Local customer-authored review projection for a verified hotel, separate from local PP grants.
 */
public final class LocalHotelReviewReader implements HotelReviewPages.Reader {
  private static final Comparator<Cursor> POSITION =
      Comparator.comparing(Cursor::createdAt).thenComparing(cursor -> cursor.reviewId().toString());

  private final Sources sources;
  private final HotelReviewPages.PublicReviewIds publicIds;
  private final int maxPageBytes;

  public LocalHotelReviewReader(Sources sources, HotelReviewPages.PublicReviewIds publicIds) {
    this(sources, publicIds, HotelReviewPageBudget.MAX_BYTES);
  }

  LocalHotelReviewReader(
      Sources sources, HotelReviewPages.PublicReviewIds publicIds, int maxPageBytes) {
    this.maxPageBytes = HotelReviewPageBudget.checkedLimit(maxPageBytes);
    this.sources = Objects.requireNonNull(sources);
    this.publicIds = Objects.requireNonNull(publicIds);
  }

  /** An empty or incomplete authoritative shard set is unavailable, not a verified empty page. */
  @FunctionalInterface
  public interface Sources {
    Optional<List<ReviewShardRepository>> verifiedPrimaries(Hotel hotel);
  }

  private record After(Cursor cursor) implements Position {
    @Override
    public int retainedBytes() {
      return 64;
    }

    @Override
    public String toString() {
      return "LocalReviewPosition[redacted]";
    }
  }

  @Override
  public Result read(Hotel hotel, int limit, Position after) {
    if (limit < 1 || limit > HotelReviewPages.MAX_LIMIT)
      throw new IllegalArgumentException("Invalid page size");
    if (after != null && !(after instanceof After)) return Result.refusal(Status.INVALID_CURSOR);
    try {
      var primarySet = sources.verifiedPrimaries(hotel);
      if (primarySet.isEmpty()) return Result.refusal(Status.UNAVAILABLE);
      var primaries = List.copyOf(primarySet.get());
      if (primaries.isEmpty() || new HashSet<>(primaries).size() != primaries.size())
        return Result.refusal(Status.UNAVAILABLE);
      Cursor position = after instanceof After previous ? previous.cursor() : null;
      var rows = new ArrayList<PublicReviewRow>();
      var ids = new HashSet<UUID>();
      String provider = hotel.providerId().toString();
      for (var shard : primaries) {
        if (Thread.currentThread().isInterrupted()) return Result.refusal(Status.UNAVAILABLE);
        List<PublicReviewRow> rowsForShard =
            shard.transaction(tx -> tx.publicReviewRows(provider, position, limit + 1));
        if (rowsForShard.size() > limit + 1) return Result.refusal(Status.UNAVAILABLE);
        for (var row : rowsForShard) {
          if (!provider.equals(row.providerId())
              || !ids.add(row.position().reviewId())
              || (position != null && POSITION.compare(row.position(), position) >= 0))
            return Result.refusal(Status.UNAVAILABLE);
          rows.add(row);
        }
      }
      if (Thread.currentThread().isInterrupted()) return Result.refusal(Status.UNAVAILABLE);
      rows.sort(Comparator.comparing(PublicReviewRow::position, POSITION.reversed()));
      var page = rows.stream().limit(limit).map(row -> item(hotel, row)).toList();
      // A local seek can safely resume from the last emitted row; never advance past a row
      // that did not fit. A partner source cannot use this optimization.
      for (int count = page.size(); count >= 0; count--) {
        boolean more = rows.size() > count;
        if (count == 0 && more) return Result.refusal(Status.UNAVAILABLE);
        var prefix = page.subList(0, count);
        if (HotelReviewPageBudget.size(
                hotel.providerId(), hotel.cityCode(), HotelReviewPages.Source.LOCAL, prefix, more)
            <= maxPageBytes)
          return new Result(
              Status.AVAILABLE, prefix, more ? new After(rows.get(count - 1).position()) : null);
      }
      return Result.refusal(Status.UNAVAILABLE);
    } catch (RuntimeException unavailable) {
      return Result.refusal(Status.UNAVAILABLE);
    }
  }

  private Item item(Hotel hotel, PublicReviewRow row) {
    // Apply the same domain checks as the source responder, including legacy stored rows.
    ReviewValidation.validate(row.scores(), row.feedback(), row.comment());
    UUID privateId = row.position().reviewId();
    UUID publicId =
        publicIds
            .resolve(hotel, HotelReviewPages.Source.LOCAL, privateId)
            .filter(candidate -> !candidate.equals(privateId))
            .orElseThrow();
    if (row.updatedAt() == null || row.updatedAt().isBefore(row.position().createdAt()))
      throw new IllegalArgumentException("Missing review timestamp");
    var scores = new LinkedHashMap<String, Integer>();
    for (var category : RatingCategory.values()) {
      var score = row.scores().score(category);
      if (score != null) scores.put(category.name(), score);
    }
    return new Item(
        publicId,
        "Anonymous",
        row.scores().overall(),
        row.position().createdAt().toString(),
        row.updatedAt().toString(),
        row.comment(),
        scores.isEmpty() ? null : scores,
        row.feedback().stream()
            .map(option -> new Preset(option.category().name(), option.label()))
            .toList());
  }
}
