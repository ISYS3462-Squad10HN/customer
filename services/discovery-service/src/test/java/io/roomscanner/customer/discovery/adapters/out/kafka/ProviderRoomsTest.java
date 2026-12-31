package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.*;

import io.roomscanner.customer.discovery.application.RoomLookup;
import io.roomscanner.customer.discovery.application.RoomLookup.*;
import io.roomscanner.customer.discovery.application.SearchProviders.InvalidSelection;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class ProviderRoomsTest {
  private static final UUID PROVIDER = UUID.randomUUID(),
      ROOM = UUID.randomUUID(),
      BRANCH = UUID.randomUUID();
  private static final Selection STAY =
      new Selection(
          "JP-TYO", PROVIDER, LocalDate.parse("2027-01-03"), LocalDate.parse("2027-01-06"), 2);
  private static final String RESPONSE =
      """
      {"providerId":"%s","cityCode":"JP-TYO","status":"SUCCESS","providerName":"Lotus","category":"HOTEL",
      "rooms":[{"roomId":"%s","branchId":"%s","roomName":"Twin","roomType":"SINGLE_TWIN_BED","pricePerNight":15.10,
      "availableQuantity":3,"amenities":["FREE_WIFI"],"images":["https://example.org/a.jpg"],
      "discountPolicy":{"policyId":"plan","packageName":"Saver","discountPercentage":15,"eligibleMembership":"PREMIUM"}}]}
      """
          .formatted(PROVIDER, ROOM, BRANCH);

  private static ProviderRooms source(String data) {
    return new ProviderRooms(b -> data.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void expandedPpMarketsRequireTheTestingPolicy() throws Exception {
    var city = new Selection("JP-SPK", PROVIDER, null, null, 1);
    assertThatThrownBy(() -> source(RESPONSE).list(city)).isInstanceOf(InvalidSelection.class);
    var testing =
        new ProviderRooms(
            data -> RESPONSE.replace("JP-TYO", "JP-SPK").getBytes(StandardCharsets.UTF_8), true);
    assertThat(testing.list(city)).isPresent();
    var unknown = new Selection("US-NYC", PROVIDER, null, null, 1);
    assertThatThrownBy(() -> testing.list(unknown)).isInstanceOf(InvalidSelection.class);
  }

  @Test
  void exactStayAndColdDetailKeepTheOwnersSelection() throws Exception {
    var requests = new ArrayList<String>();
    var lookup =
        new RoomLookup(
            new ProviderRooms(
                data -> {
                  requests.add(new String(data, StandardCharsets.UTF_8));
                  return RESPONSE.getBytes(StandardCharsets.UTF_8);
                }));
    var item = lookup.list(STAY).orElseThrow().rooms().getFirst();
    assertThat(item.branchAddress()).isNull();
    assertThat(item.branchId()).isEqualTo(BRANCH);
    assertThat(item.discount().discountPercentage()).isEqualByComparingTo("15");
    assertThat(lookup.detail(STAY, ROOM)).contains(item);
    assertThat(requests.getFirst())
        .contains("JP-TYO", PROVIDER.toString(), "2027-01-03", "2027-01-06", "roomQuantity")
        .doesNotContain("roomId", "branchId");
    assertThat(requests.getLast())
        .contains(ROOM.toString())
        .doesNotContain("roomQuantity", "branchId");
  }

  @Test
  void catalogueIsNotAvailability() throws Exception {
    var noStay = new Selection("KR-SEL", PROVIDER, null, null, 1);
    var data = ProviderCatalogue.JSON.readTree(RESPONSE.replace("JP-TYO", "KR-SEL"));
    ((tools.jackson.databind.node.ObjectNode) data.at("/rooms/0")).putNull("discountPolicy");
    final String catalogue = ProviderCatalogue.JSON.writeValueAsString(data);
    var result =
        new RoomLookup(
                new ProviderRooms(
                    bytes -> {
                      assertThat(new String(bytes, StandardCharsets.UTF_8))
                          .doesNotContain("checkInDate", "checkOutDate");
                      return catalogue.getBytes(StandardCharsets.UTF_8);
                    }))
            .list(noStay)
            .orElseThrow();
    assertThat(result.rooms().getFirst().basis()).isEqualTo(Basis.CATALOGUE);
  }

  @Test
  void missingIsDifferentFromAnUnverifiableReply() throws Exception {
    var missing =
        ProviderCatalogue.JSON.writeValueAsString(
            Map.of(
                "status",
                "NOT_FOUND",
                "providerId",
                PROVIDER,
                "cityCode",
                "JP-TYO",
                "rooms",
                List.of()));
    assertThat(source(missing).detail(STAY, ROOM)).isEmpty();
    assertThatThrownBy(() -> source(RESPONSE).detail(STAY, UUID.randomUUID()))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                source(RESPONSE.replace(PROVIDER.toString(), UUID.randomUUID().toString()))
                    .list(STAY))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> source(RESPONSE.replace("JP-TYO", "KR-SEL")).list(STAY))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> source(RESPONSE.replace("PREMIUM", "STANDARD")).list(STAY))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> source(RESPONSE.replace("https://", "http://")).list(STAY))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(() -> new RoomLookup(source(RESPONSE.replace("15.10", "15.101"))).list(STAY))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                new ProviderRooms(
                        data -> {
                          throw new TimeoutException();
                        })
                    .list(STAY))
        .isInstanceOf(TimeoutException.class);
  }
}
