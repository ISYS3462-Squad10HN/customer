package io.roomscanner.customer.discovery.adapters.out.kafka;

import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

final class ProviderCatalogue implements SearchProviders.Catalogue {
  static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
          .build();

  interface Exchange {
    byte[] request(byte[] body) throws TimeoutException;
  }

  private final Exchange exchange;

  ProviderCatalogue(Exchange exchange) {
    this.exchange = exchange;
  }

  @Override
  public Page findExact(Query query) throws TimeoutException {
    return find(query, "EXACT");
  }

  RankedReply ranked(Query query) throws TimeoutException {
    return new RankedReply(SearchProviders.FULL_TEXT, find(query, SearchProviders.FULL_TEXT));
  }

  private Page find(Query query, String mode) throws TimeoutException {
    if (query.cityCode() == null || !Set.of("JP", "KR").contains(query.country()))
      throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
    var request = new LinkedHashMap<String, Object>();
    request.put("matchMode", mode);
    request.put("city", query.city());
    request.put("country", query.country());
    request.put("cityCode", query.cityCode());
    request.put("q", query.providerName());
    request.put("categories", query.categories());
    request.put("amenities", query.amenities());
    request.put("roomTypes", query.roomTypes());
    request.put("limit", query.limit());
    request.put("cursor", query.cursor());
    var stay = query.stay();
    request.put("checkInDate", stay.checkIn());
    request.put("checkOutDate", stay.checkOut());
    request.put("roomQuantity", stay.rooms());
    request.put("adults", stay.adults());
    request.put("children", stay.children());
    request.values().removeIf(Objects::isNull);
    var bytes = exchange.request(JSON.writeValueAsBytes(request));
    if (bytes == null || bytes.length > 262144) throw new SourceUnavailable();
    try {
      var reply = JSON.readValue(bytes, Reply.class);
      if (reply == null
          || !mode.equals(reply.matchMode())
          || reply.items() == null
          || reply.hasMore() == null
          || reply.hasMore() != (reply.nextCursor() != null)) throw new SourceUnavailable();
      if ("FAILURE".equals(reply.status())
          && reply.items().isEmpty()
          && !reply.hasMore()
          && reply.error() != null) {
        if ("ERR_INVALID_CURSOR".equals(reply.error().errorCode()))
          throw new InvalidSelection(InvalidSelection.Reason.CURSOR);
        if ("ERR_INVALID_LOCATION".equals(reply.error().errorCode()))
          throw new InvalidSelection(InvalidSelection.Reason.LOCATION);
        if ("ERR_INVALID_REQUEST".equals(reply.error().errorCode()))
          throw new InvalidSelection(InvalidSelection.Reason.REQUEST);
      }
      if (!"SUCCESS".equals(reply.status())
          || reply.error() != null
          || reply.items().size() > query.limit()) throw new SourceUnavailable();
      var basis = stay.checkIn() == null ? StockBasis.CATALOGUE : StockBasis.STAY_AVAILABILITY;
      return new Page(
          reply.items().stream().map(item -> item.match(basis)).toList(), reply.nextCursor());
    } catch (tools.jackson.core.JacksonException | NullPointerException malformed) {
      throw new SourceUnavailable();
    }
  }

  private record Reply(
      String matchMode,
      String status,
      List<Item> items,
      @com.fasterxml.jackson.annotation.JsonProperty(required = true) String nextCursor,
      Boolean hasMore,
      Failure error) {}

  private record Failure(String errorCode) {}

  private record Item(
      String providerId,
      String providerName,
      Category category,
      String city,
      String country,
      String cityCode,
      List<RoomType> offeredRoomTypes,
      List<Amenity> amenities,
      Integer totalAvailableRooms,
      BigDecimal startingPricePerNight,
      String sourceSquadId,
      Object overallRating,
      Object reviewCount) {
    Match match(StockBasis stockBasis) {
      if (sourceSquadId != null
          || overallRating != null
          || reviewCount != null
          || totalAvailableRooms == null
          || offeredRoomTypes == null
          || new HashSet<>(offeredRoomTypes).size() != offeredRoomTypes.size()
          || (amenities != null && new HashSet<>(amenities).size() != amenities.size()))
        throw new SourceUnavailable();
      return new Match(
          providerId,
          providerName,
          category,
          city,
          country,
          cityCode,
          Set.copyOf(offeredRoomTypes),
          amenities == null ? Set.of() : Set.copyOf(amenities),
          stockBasis,
          totalAvailableRooms,
          startingPricePerNight);
    }
  }
}
