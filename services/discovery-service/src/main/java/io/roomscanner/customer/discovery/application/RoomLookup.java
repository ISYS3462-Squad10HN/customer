package io.roomscanner.customer.discovery.application;

import io.roomscanner.customer.discovery.application.SearchProviders.Amenity;
import io.roomscanner.customer.discovery.application.SearchProviders.Category;
import io.roomscanner.customer.discovery.application.SearchProviders.RoomType;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/** A room link must resolve against its own market even without a previous search. */
public final class RoomLookup {
  private final Catalogue source;

  public RoomLookup(Catalogue source) {
    this.source = Objects.requireNonNull(source);
  }

  // Adapters must resolve a single validated owner and return only public listing fields.
  public interface Catalogue {
    Optional<Listing> list(Selection selection) throws TimeoutException;

    Optional<Detail> detail(Selection selection, UUID roomId) throws TimeoutException;
  }

  public record Selection(
      String cityCode,
      UUID providerId,
      LocalDate arrival,
      LocalDate departure,
      int quantity,
      boolean explicitQuantity,
      Integer adults,
      Integer children,
      UUID branchId) {
    public Selection(
        String cityCode, UUID providerId, LocalDate arrival, LocalDate departure, int quantity) {
      this(cityCode, providerId, arrival, departure, quantity, false, null, null, null);
    }

    public boolean hasDemand() {
      return adults != null || explicitQuantity;
    }
  }

  public static final class UnavailableStay extends RuntimeException {}

  public enum RoomRequestShape {
    PARTY_OR_SCOPED_QUANTITY,
    BRANCH_ONLY,
    BRANCHLESS_QUANTITY
  }

  /** A new revision on every route change, or null unless the route is verified for the shape. */
  @FunctionalInterface
  public interface CompatibleRoute {
    String verifiedRevision(RoomRequestShape shape);
  }

  public record Listing(
      String cityCode,
      UUID providerId,
      String providerName,
      Category category,
      List<Room> rooms,
      ProviderRating rating) {
    public Listing(
        String cityCode,
        UUID providerId,
        String providerName,
        Category category,
        List<Room> rooms) {
      this(cityCode, providerId, providerName, category, rooms, null);
    }

    public Listing {
      rooms = List.copyOf(rooms);
    }
  }

  public record Detail(String cityCode, UUID providerId, Room room) {}

  public enum Basis {
    CATALOGUE,
    STAY_AVAILABILITY
  }

  public record Discount(String policyId, String packageName, BigDecimal discountPercentage) {}

  public record Room(
      UUID roomId,
      UUID branchId,
      String branchAddress,
      String roomName,
      RoomType roomType,
      Basis basis,
      int quantity,
      BigDecimal pricePerNight,
      Set<Amenity> amenities,
      List<URI> images,
      Discount discount) {
    public Room {
      amenities = Set.copyOf(amenities);
      images = List.copyOf(images);
    }
  }

  public Optional<Listing> list(Selection query) throws TimeoutException {
    var result = source.list(query);
    if (result.isEmpty()) return result;
    var listing = result.get();
    if (!owns(query, listing.cityCode(), listing.providerId())) return Optional.empty();
    if (listing.providerName() == null
        || listing.providerName().isBlank()
        || listing.category() == null) throw new InvalidReply();
    var ids = new HashSet<UUID>();
    var addresses = new HashMap<UUID, Optional<String>>();
    for (Room room : listing.rooms()) {
      validate(query, room);
      if (!ids.add(room.roomId())) throw new InvalidReply();
      if (room.branchId() != null) {
        var address = Optional.ofNullable(room.branchAddress());
        var prior = addresses.putIfAbsent(room.branchId(), address);
        if (prior != null && !prior.equals(address)) throw new InvalidReply();
      }
    }
    return Optional.of(
        new Listing(
            listing.cityCode(),
            listing.providerId(),
            listing.providerName(),
            listing.category(),
            listing.rooms().stream().filter(room -> room.quantity() >= query.quantity()).toList(),
            listing.rating()));
  }

  public Optional<Room> detail(Selection query, UUID roomId) throws TimeoutException {
    return source
        .detail(query, roomId)
        .filter(
            reply -> {
              if (!owns(query, reply.cityCode(), reply.providerId())) return false;
              if (reply.room() == null || reply.room().roomId() == null) throw new InvalidReply();
              return roomId.equals(reply.room().roomId());
            })
        .map(
            reply -> {
              validate(query, reply.room());
              return reply.room();
            });
  }

  private static boolean owns(Selection q, String cityCode, UUID providerId) {
    return q.cityCode().equals(cityCode) && q.providerId().equals(providerId);
  }

  private static void validate(Selection query, Room room) {
    if (room.roomId() == null
        || room.roomName() == null
        || room.roomName().isBlank()
        || (room.branchAddress() != null && room.branchAddress().isBlank())
        || room.roomType() == null
        || room.basis() == null
        || room.quantity() < 0
        || room.pricePerNight() == null
        || room.pricePerNight().signum() < 0
        || room.pricePerNight().stripTrailingZeros().scale() > 2
        || room.images().stream().anyMatch(uri -> !uri.isAbsolute())) throw new InvalidReply();
    if (room.basis() == Basis.STAY_AVAILABILITY && query.arrival() == null)
      throw new InvalidReply();
    var policy = room.discount();
    if (policy != null
        && (room.basis() == Basis.CATALOGUE
            || policy.policyId() == null
            || policy.packageName() == null
            || policy.discountPercentage() == null
            || policy.discountPercentage().signum() <= 0
            || policy.discountPercentage().compareTo(BigDecimal.valueOf(100)) > 0))
      throw new InvalidReply();
  }

  public static final class InvalidReply extends RuntimeException {}
}
