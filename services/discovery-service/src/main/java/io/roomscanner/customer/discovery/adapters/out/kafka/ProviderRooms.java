package io.roomscanner.customer.discovery.adapters.out.kafka;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.roomscanner.customer.discovery.application.RoomLookup.*;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import java.math.BigDecimal;
import java.net.URI;
import java.util.*;
import java.util.concurrent.TimeoutException;

/** The local PP must bind the original provider and city before the first quote. */
final class ProviderRooms
    implements io.roomscanner.customer.discovery.application.RoomLookup.Catalogue {
  private final ProviderCatalogue.Exchange exchange;
  private final boolean testingMarkets;
  private final CompatibleRoute route;

  ProviderRooms(ProviderCatalogue.Exchange exchange) {
    this(exchange, false);
  }

  ProviderRooms(ProviderCatalogue.Exchange exchange, boolean testingMarkets) {
    this(exchange, testingMarkets, () -> null);
  }

  ProviderRooms(
      ProviderCatalogue.Exchange exchange, boolean testingMarkets, CompatibleRoute route) {
    this.exchange = exchange;
    this.testingMarkets = testingMarkets;
    this.route = route;
  }

  @Override
  public Optional<Listing> list(Selection q) throws TimeoutException {
    return lookup(q, null);
  }

  @Override
  public Optional<Detail> detail(Selection q, UUID id) throws TimeoutException {
    return lookup(q, id).map(p -> new Detail(p.cityCode(), p.providerId(), p.rooms().getFirst()));
  }

  private Optional<Listing> lookup(Selection q, UUID id) throws TimeoutException {
    if (!io.roomscanner.customer.discovery.application.ProviderMarkets.allows(
        q.cityCode(), testingMarkets)) throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
    boolean extended = q.extended(id != null);
    var revision = extended ? route.verifiedRevision() : null;
    if (extended && (revision == null || revision.isBlank())) throw new InvalidReply();
    var request = new LinkedHashMap<String, Object>();
    request.put("cityCode", q.cityCode());
    request.put("providerId", q.providerId());
    if (id != null) request.put("roomId", id);
    if (q.arrival() != null) {
      request.put("checkInDate", q.arrival().toString());
      request.put("checkOutDate", q.departure().toString());
    }
    if (id == null || q.explicitQuantity()) request.put("roomQuantity", q.quantity());
    if (extended && q.adults() != null) {
      request.put("adults", q.adults());
      if (q.children() != null) request.put("children", q.children());
    }
    if (extended && q.branchId() != null) request.put("branchId", q.branchId());
    byte[] bytes = exchange.request(ProviderCatalogue.JSON.writeValueAsBytes(request));
    if (extended && !revision.equals(route.verifiedRevision())) throw new InvalidReply();
    if (bytes == null || bytes.length > 262144) throw new InvalidReply();
    try {
      var r = ProviderCatalogue.JSON.readValue(bytes, Response.class);
      if (!q.providerId().equals(uuid(r.providerId()))
          || !q.cityCode().equals(r.cityCode())
          || r.rooms() == null) throw new InvalidReply();
      if ("NOT_FOUND".equals(r.status()) && r.rooms().isEmpty()) {
        if (extended) {
          if (r.error() == null || !"ERR_ROOM_NOT_FOUND".equals(r.error().errorCode()))
            throw new InvalidReply();
          if (id != null) {
            if (!id.equals(uuid(r.roomId()))
                || (q.branchId() == null
                    ? r.branchId() != null
                    : !q.branchId().equals(uuid(r.branchId())))) throw new InvalidReply();
          } else if (r.roomId() != null || r.branchId() != null) throw new InvalidReply();
        }
        return Optional.empty();
      }
      if (extended
          && id != null
          && "FAILURE".equals(r.status())
          && r.rooms().isEmpty()
          && r.error() != null
          && "ERR_ROOM_UNAVAILABLE".equals(r.error().errorCode())) {
        var resolvedBranch = uuid(r.branchId());
        if (!id.equals(uuid(r.roomId()))
            || (q.branchId() != null && !q.branchId().equals(resolvedBranch)))
          throw new InvalidReply();
        throw new UnavailableStay();
      }
      if ("FAILURE".equals(r.status())
          && r.rooms().isEmpty()
          && r.error() != null
          && "ERR_INVALID_REQUEST".equals(r.error().errorCode()))
        throw new InvalidSelection(InvalidSelection.Reason.REQUEST);
      if (!"SUCCESS".equals(r.status()) || r.error() != null) throw new InvalidReply();
      var rooms = r.rooms().stream().map(x -> x.map(q.arrival() != null)).toList();
      if (id != null && (rooms.size() != 1 || !id.equals(rooms.getFirst().roomId())))
        throw new InvalidReply();
      if (id != null) {
        var room = rooms.getFirst();
        if ((r.roomId() != null && !id.equals(uuid(r.roomId())))
            || (r.branchId() != null && !uuid(r.branchId()).equals(room.branchId()))
            || (extended
                && (room.branchId() == null
                    || room.quantity() < q.quantity()
                    || (q.branchId() != null && !q.branchId().equals(room.branchId())))))
          throw new InvalidReply();
      }
      return Optional.of(
          new Listing(r.cityCode(), q.providerId(), r.providerName(), r.category(), rooms));
    } catch (InvalidSelection | UnavailableStay invalid) {
      throw invalid;
    } catch (RuntimeException malformed) {
      throw new InvalidReply();
    }
  }

  static UUID uuid(String raw) {
    UUID id = UUID.fromString(raw);
    if (!id.toString().equalsIgnoreCase(raw)) throw new InvalidReply();
    return id;
  }

  private record Response(
      String status,
      String cityCode,
      String providerId,
      String roomId,
      String branchId,
      String providerName,
      Category category,
      List<Row> rooms,
      Failure error) {}

  private record Failure(String errorCode, String message) {}

  private record Policy(
      String policyId,
      String packageName,
      BigDecimal discountPercentage,
      String eligibleMembership) {}

  private record Row(
      String roomId,
      String branchId,
      String branchAddress,
      String roomName,
      RoomType roomType,
      Integer availableQuantity,
      BigDecimal pricePerNight,
      List<Amenity> amenities,
      List<URI> images,
      @JsonProperty(required = true) Policy discountPolicy) {
    Room map(boolean stay) {
      var policy = discountPolicy;
      if (policy != null && !"PREMIUM".equals(policy.eligibleMembership()))
        throw new InvalidReply();
      if (new HashSet<>(amenities).size() != amenities.size()
          || images.size() > 10
          || images.stream()
              .anyMatch(
                  u ->
                      !"https".equalsIgnoreCase(u.getScheme())
                          || u.getHost() == null
                          || u.getUserInfo() != null)) throw new InvalidReply();
      return new Room(
          uuid(roomId),
          branchId == null ? null : uuid(branchId),
          branchAddress,
          roomName,
          roomType,
          stay ? Basis.STAY_AVAILABILITY : Basis.CATALOGUE,
          availableQuantity,
          pricePerNight,
          Set.copyOf(amenities),
          images,
          policy == null
              ? null
              : new Discount(policy.policyId(), policy.packageName(), policy.discountPercentage()));
    }
  }
}
