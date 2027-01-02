package io.roomscanner.customer.reviews.application;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Disabled public hotel review composition boundary. Read scope comes from Discovery, not from a
 * review caller's asserted ownership. Local and partner pages have separate cursors and failures.
 */
public final class HotelReviewPages {
  public static final int MAX_LIMIT = 10;
  private static final Pattern CITY = Pattern.compile("[A-Z]{2}-[A-Z]{3}");

  private final Hotels hotels;
  private final Reader local;
  private final Reader partner;
  private final Cursors cursors;
  private final int maxPageBytes;

  public HotelReviewPages(Hotels hotels, Reader local, Reader partner, Cursors cursors) {
    this(hotels, local, partner, cursors, HotelReviewPageBudget.MAX_BYTES);
  }

  HotelReviewPages(Hotels hotels, Reader local, Reader partner, Cursors cursors, int maxPageBytes) {
    this.maxPageBytes = HotelReviewPageBudget.checkedLimit(maxPageBytes);
    this.hotels = Objects.requireNonNull(hotels);
    this.local = Objects.requireNonNull(local);
    this.partner = Objects.requireNonNull(partner);
    this.cursors = Objects.requireNonNull(cursors);
  }

  public enum Source {
    LOCAL,
    PARTNER
  }

  public enum Status {
    AVAILABLE,
    NOT_FOUND,
    NOT_SHARED,
    INVALID_CURSOR,
    UNAVAILABLE
  }

  public record Hotel(UUID providerId, String cityCode, String ownerSquad, boolean sharedInPms) {}

  public record Scope(UUID providerId, String cityCode, String ownerSquad, Source source) {}

  public record Preset(String subcategory, String label) {}

  /** Public display fields only; reviewId is issued by the approved source-scoped mapper. */
  public record Item(
      UUID reviewId,
      String reviewerName,
      int overall,
      String createdAt,
      String updatedAt,
      String comment,
      Map<String, Integer> subcategoryScores,
      List<Preset> presetFeedback) {
    public Item {
      Objects.requireNonNull(reviewId);
      subcategoryScores = subcategoryScores == null ? null : Map.copyOf(subcategoryScores);
      presetFeedback = List.copyOf(presetFeedback);
    }

    @Override
    public String toString() {
      return "HotelReviewItem[redacted]";
    }
  }

  public record Page(
      UUID providerId,
      String cityCode,
      Source source,
      Status status,
      List<Item> items,
      UUID nextCursor) {
    public Page {
      Objects.requireNonNull(status);
      items = List.copyOf(items);
    }

    @Override
    public String toString() {
      return "HotelReviewPage[status=" + status + "]";
    }
  }

  /** Resolve a stable approved public identity within the validated hotel and source. */
  @FunctionalInterface
  public interface PublicReviewIds {
    Optional<UUID> resolve(Hotel hotel, Source source, UUID sourceReviewId);
  }

  /** May throw on a failed verified lookup. Empty means the hotel was positively absent. */
  @FunctionalInterface
  public interface Hotels {
    Optional<Hotel> find(UUID providerId, String cityCode);
  }

  /** Source-specific in-memory cursor data, never a browser response value. */
  public interface Position {
    int retainedBytes();
  }

  public record StoredPosition(Scope scope, Position position) {
    public StoredPosition {
      Objects.requireNonNull(scope);
      Objects.requireNonNull(position);
    }
  }

  /**
   * Runtime adapters must issue unpredictable expiring handles and bind one to the verified scope.
   * The page service rechecks scope before calling a reader.
   */
  public interface Cursors {
    Optional<StoredPosition> resolve(UUID handle);

    UUID issue(StoredPosition position);
  }

  @FunctionalInterface
  public interface Reader {
    Result read(Hotel hotel, int limit, Position after);
  }

  public record Result(Status status, List<Item> items, Position next) {
    public Result {
      Objects.requireNonNull(status);
      items = List.copyOf(items);
    }

    public static Result refusal(Status status) {
      if (status == Status.AVAILABLE) throw new IllegalArgumentException("Expected a refusal");
      return new Result(status, List.of(), null);
    }
  }

  public Page read(UUID providerId, String cityCode, Source source, int limit, UUID cursor) {
    Objects.requireNonNull(providerId);
    Objects.requireNonNull(source);
    if (cityCode == null || !CITY.matcher(cityCode).matches() || limit < 1 || limit > MAX_LIMIT)
      throw new IllegalArgumentException("Invalid hotel review request");
    try {
      var selection = hotels.find(providerId, cityCode);
      if (selection.isEmpty()) return noPage(Status.NOT_FOUND);
      var hotel = selection.get();
      if (!providerId.equals(hotel.providerId())
          || !cityCode.equals(hotel.cityCode())
          || hotel.ownerSquad() == null
          || !hotel.ownerSquad().matches("SQUAD-[0-9]+")) return noPage(Status.UNAVAILABLE);
      if (source == Source.PARTNER && !hotel.sharedInPms()) return noPage(Status.NOT_SHARED);
      var scope = new Scope(providerId, cityCode, hotel.ownerSquad(), source);
      Position after = null;
      if (cursor != null) {
        var stored = cursors.resolve(cursor);
        if (stored.isEmpty() || !scope.equals(stored.get().scope()))
          return noPage(Status.INVALID_CURSOR);
        after = stored.get().position();
      }
      var result = (source == Source.LOCAL ? local : partner).read(hotel, limit, after);
      if (result.status() != Status.AVAILABLE) return noPage(result.status());
      if (result.items().size() > limit
          || (result.next() != null && result.items().isEmpty())
          || result.items().stream().map(Item::reviewId).distinct().count()
              != result.items().size()) return noPage(Status.UNAVAILABLE);
      // A partner continuation belongs to the source page, not to individual items. Reject an
      // oversized page intact and do not allocate a cursor, trim it or consume the old handle.
      if (HotelReviewPageBudget.size(
              providerId, cityCode, source, result.items(), result.next() != null)
          > maxPageBytes) return noPage(Status.UNAVAILABLE);
      UUID next = null;
      if (result.next() != null) {
        next = Objects.requireNonNull(cursors.issue(new StoredPosition(scope, result.next())));
        if (next.equals(cursor)) return noPage(Status.UNAVAILABLE);
      }
      return new Page(providerId, cityCode, source, Status.AVAILABLE, result.items(), next);
    } catch (RuntimeException unavailable) {
      // Partial data or a failed request is never represented as a verified empty page.
      return noPage(Status.UNAVAILABLE);
    }
  }

  private static Page noPage(Status status) {
    return new Page(null, null, null, status, List.of(), null);
  }
}
