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
  void partyLookupRequiresCompatibleRouteBeforeSendAndAfterReply() throws Exception {
    var selection = new Selection("JP-TYO", PROVIDER, null, null, 1, true, 2, 1, BRANCH);
    var route = new java.util.concurrent.atomic.AtomicReference<String>();
    var requests = new ArrayList<tools.jackson.databind.JsonNode>();
    var adapter =
        new ProviderRooms(
            body -> {
              requests.add(ProviderCatalogue.JSON.readTree(body));
              route.set("changed-route");
              return RESPONSE.getBytes(StandardCharsets.UTF_8);
            },
            false,
            shape -> route.get());
    assertThatThrownBy(() -> adapter.detail(selection, ROOM)).isInstanceOf(InvalidReply.class);
    assertThat(requests).isEmpty();
    route.set("verified-route");
    assertThatThrownBy(() -> adapter.detail(selection, ROOM)).isInstanceOf(InvalidReply.class);
    assertThat(requests).hasSize(1);
    var sent = requests.getFirst();
    assertThat(sent.path("roomQuantity").asInt()).isEqualTo(1);
    assertThat(sent.path("adults").asInt()).isEqualTo(2);
    assertThat(sent.path("children").asInt()).isEqualTo(1);
    assertThat(sent.path("branchId").asString()).isEqualTo(BRANCH.toString());
  }

  @Test
  void partyRefusalRequiresExactScopeAndSuccessfulEchoesCannotContradictRoom() {
    var selection = new Selection("JP-TYO", PROVIDER, null, null, 1, true, 2, 1, BRANCH);
    var refusal =
        """
        {"status":"FAILURE","providerId":"%s","cityCode":"JP-TYO","roomId":"%s","branchId":"%s",
        "rooms":[],"error":{"errorCode":"ERR_ROOM_UNAVAILABLE","message":"Room unavailable"}}
        """
            .formatted(PROVIDER, ROOM, BRANCH);
    assertThatThrownBy(() -> compatible(refusal).detail(selection, ROOM))
        .isInstanceOf(UnavailableStay.class);
    assertThatThrownBy(
            () ->
                compatible(refusal.replace(BRANCH.toString(), PROVIDER.toString()))
                    .detail(selection, ROOM))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                compatible(refusal.replace("\"branchId\":\"" + BRANCH + "\",", ""))
                    .detail(selection, ROOM))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                compatible(
                        RESPONSE.replace(
                            "\"status\":\"SUCCESS\"",
                            "\"status\":\"SUCCESS\",\"roomId\":\"" + PROVIDER + "\""))
                    .detail(STAY, ROOM))
        .isInstanceOf(InvalidReply.class);
  }

  private static ProviderRooms compatible(String reply) {
    return new ProviderRooms(
        body -> reply.getBytes(StandardCharsets.UTF_8), false, shape -> "verified-route");
  }

  @Test
  void extendedNotFoundMustEchoRequestedBranchWithoutLeakingAnAlternative() throws Exception {
    var selection = new Selection("JP-TYO", PROVIDER, null, null, 1, true, null, null, BRANCH);
    var reply =
        """
        {"status":"NOT_FOUND","providerId":"%s","cityCode":"JP-TYO","roomId":"%s","branchId":"%s",
        "rooms":[],"error":{"errorCode":"ERR_ROOM_NOT_FOUND","message":"Room not found"}}
        """
            .formatted(PROVIDER, ROOM, BRANCH);
    assertThat(compatible(reply).detail(selection, ROOM)).isEmpty();
    assertThatThrownBy(
            () ->
                compatible(reply.replace(BRANCH.toString(), PROVIDER.toString()))
                    .detail(selection, ROOM))
        .isInstanceOf(InvalidReply.class);
  }

  @Test
  void aCompatibleQuantityOnlyColdLinkNeverInventsGuests() throws Exception {
    var selection =
        new Selection(
            "JP-TYO", PROVIDER, STAY.arrival(), STAY.departure(), 2, true, null, null, null);
    var adapter =
        new ProviderRooms(
            body -> {
              var sent = ProviderCatalogue.JSON.readTree(body);
              assertThat(sent.path("roomQuantity").asInt()).isEqualTo(2);
              assertThat(sent.has("adults") || sent.has("children") || sent.has("branchId"))
                  .isFalse();
              return RESPONSE.getBytes(StandardCharsets.UTF_8);
            },
            false,
            shape -> "verified-route");
    assertThat(adapter.detail(selection, ROOM)).isPresent();
  }

  @Test
  void genericProofCannotAuthorizeAnExplicitQuantityWithNoPartyOrBranch() {
    var selection = new Selection("JP-TYO", PROVIDER, null, null, 2, true, null, null, null);
    var requests = new ArrayList<byte[]>();
    var adapter =
        new ProviderRooms(
            body -> {
              requests.add(body);
              return RESPONSE.getBytes(StandardCharsets.UTF_8);
            },
            false,
            shape -> shape == RoomRequestShape.PARTY_OR_SCOPED_QUANTITY ? "generic" : null);
    assertThatThrownBy(() -> adapter.detail(selection, ROOM)).isInstanceOf(InvalidReply.class);
    assertThat(requests).isEmpty();
  }

  @Test
  void branchOnlyColdDetailUsesItsProofAndPreservesZeroStock() throws Exception {
    var selection =
        new Selection(
            "JP-TYO", PROVIDER, STAY.arrival(), STAY.departure(), 1, false, null, null, BRANCH);
    var requests = new ArrayList<tools.jackson.databind.JsonNode>();
    var revision = new java.util.concurrent.atomic.AtomicReference<String>();
    var changeDuringRequest = new java.util.concurrent.atomic.AtomicBoolean();
    var adapter =
        new ProviderRooms(
            body -> {
              requests.add(ProviderCatalogue.JSON.readTree(body));
              if (changeDuringRequest.get()) revision.set(null);
              return RESPONSE
                  .replace("\"availableQuantity\":3", "\"availableQuantity\":0")
                  .getBytes(StandardCharsets.UTF_8);
            },
            false,
            shape -> shape == RoomRequestShape.BRANCH_ONLY ? revision.get() : null);
    assertThat(adapter.detail(selection, ROOM).orElseThrow().room().quantity()).isZero();
    assertThat(requests.getFirst().has("branchId")).isFalse();
    revision.set("branch-ready");
    assertThat(adapter.detail(selection, ROOM).orElseThrow().room().quantity()).isZero();
    var sent = requests.getLast();
    assertThat(sent.path("branchId").asString()).isEqualTo(BRANCH.toString());
    assertThat(sent.has("roomQuantity") || sent.has("adults") || sent.has("children")).isFalse();
    changeDuringRequest.set(true);
    assertThatThrownBy(() -> adapter.detail(selection, ROOM)).isInstanceOf(InvalidReply.class);
  }

  @Test
  void legacyNotFoundAcceptsAbsentEchoesButRejectsContradictoryScopeAndType() throws Exception {
    var missing =
        """
        {"status":"NOT_FOUND","cityCode":"JP-TYO","providerId":"%s","rooms":[]}
        """
            .formatted(PROVIDER);
    assertThat(source(missing).detail(STAY, ROOM)).isEmpty();
    assertThatThrownBy(
            () ->
                source(missing.replace("\"rooms\"", "\"roomId\":\"" + PROVIDER + "\",\"rooms\""))
                    .detail(STAY, ROOM))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                source(missing.replace("\"rooms\"", "\"branchId\":\"" + BRANCH + "\",\"rooms\""))
                    .detail(STAY, ROOM))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                source(
                        missing.replace(
                            "\"rooms\"",
                            "\"error\":{\"errorCode\":\"ERR_INVALID_REQUEST\"},\"rooms\""))
                    .detail(STAY, ROOM))
        .isInstanceOf(InvalidReply.class);
  }

  @Test
  void aPartyCanMatchNoRoomsWithoutChangingProviderIdentity() throws Exception {
    var selection = new Selection("JP-TYO", PROVIDER, null, null, 1, false, 2, null, null);
    var reply =
        """
        {"status":"SUCCESS","providerId":"%s","cityCode":"JP-TYO","providerName":"Lotus",
        "category":"HOTEL","rooms":[]}
        """
            .formatted(PROVIDER);
    var lookup = new RoomLookup(compatible(reply));
    assertThat(lookup.list(selection).orElseThrow().rooms()).isEmpty();
    assertThatThrownBy(() -> new RoomLookup(compatible(reply.replace("Lotus", ""))).list(selection))
        .isInstanceOf(InvalidReply.class);
  }

  @Test
  void registeredLocalCityLinksUseScopedRoomsWithoutRequiringTestingPolicy() throws Exception {
    for (String code : List.of("JP-OSA", "JP-KYO", "KR-PUS", "KR-CJU")) {
      var city = new Selection(code, PROVIDER, null, null, 1);
      var scoped = source(RESPONSE.replace("JP-TYO", code));
      assertThat(scoped.list(city)).isPresent();
      assertThat(scoped.detail(city, ROOM)).isPresent();
      assertThatThrownBy(() -> source(RESPONSE).list(city)).isInstanceOf(InvalidReply.class);
    }
    for (String unknown : List.of("JP-ZZZ", "VN-HAN", "US-NYC")) {
      var city = new Selection(unknown, PROVIDER, null, null, 1);
      assertThatThrownBy(() -> source(RESPONSE).list(city)).isInstanceOf(InvalidSelection.class);
    }
    try (var input =
        io.roomscanner.customer.discovery.application.ProviderMarkets.class.getResourceAsStream(
            "/pp-local-event-city-directory.tsv")) {
      assertThat(input).isNotNull();
      assertThat(
              java.util.HexFormat.of()
                  .formatHex(
                      java.security.MessageDigest.getInstance("SHA-256")
                          .digest(input.readAllBytes())))
          .isEqualTo("c0cb291b4c74838621a63ef39b5889de83dcbf7ca2117427deda61833617b577");
    }
    var fixture = new Selection("JP-ZZZ", PROVIDER, null, null, 1);
    var testing =
        new ProviderRooms(
            data -> RESPONSE.replace("JP-TYO", "JP-ZZZ").getBytes(StandardCharsets.UTF_8), true);
    assertThat(testing.list(fixture)).isPresent();
  }

  @Test
  void onlyAnIdentityBoundInvalidRequestIsAValidationFailure() {
    var refused =
        """
        {"providerId":"%s","cityCode":"JP-TYO","status":"FAILURE","rooms":[],
        "error":{"errorCode":"ERR_INVALID_REQUEST","message":"Invalid room request."}}
        """
            .formatted(PROVIDER);
    assertThatThrownBy(() -> source(refused).list(STAY))
        .isInstanceOfSatisfying(
            InvalidSelection.class,
            failure -> assertThat(failure.reason()).isEqualTo(InvalidSelection.Reason.REQUEST));
    assertThatThrownBy(() -> source(refused.replace("JP-TYO", "KR-SEL")).list(STAY))
        .isInstanceOf(InvalidReply.class);
    assertThatThrownBy(
            () ->
                source(refused.replace("ERR_INVALID_REQUEST", "ERR_SOURCE_UNAVAILABLE")).list(STAY))
        .isInstanceOf(InvalidReply.class);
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

  private static String scopedNotFound() {
    return ProviderCatalogue.JSON.writeValueAsString(
        Map.of(
            "status",
            "NOT_FOUND",
            "providerId",
            PROVIDER,
            "cityCode",
            "JP-TYO",
            "rooms",
            List.of(),
            "error",
            Map.of("errorCode", "ERR_ROOM_NOT_FOUND", "message", "Provider or room not found.")));
  }

  @Test
  void cityScopedTypedNotFoundDoesNotRetryUnscoped() throws Exception {
    var requests = new ArrayList<String>();
    var lookup =
        new RoomLookup(
            new ProviderRooms(
                bytes -> {
                  requests.add(new String(bytes, StandardCharsets.UTF_8));
                  return scopedNotFound().getBytes(StandardCharsets.UTF_8);
                }));

    assertThat(lookup.detail(STAY, ROOM)).isEmpty();
    assertThat(requests)
        .singleElement()
        .satisfies(request -> assertThat(request).contains("JP-TYO", ROOM.toString()));
    assertThat(lookup.list(STAY)).isEmpty();
    assertThat(requests).hasSize(2);
    assertThat(requests.getLast()).contains("JP-TYO", PROVIDER.toString()).doesNotContain("roomId");
  }

  @Test
  void successAndTypedNotFoundWithoutTheOriginalCityAreUnverifiable() {
    for (String response : List.of(RESPONSE, scopedNotFound())) {
      var missingCity =
          (tools.jackson.databind.node.ObjectNode) ProviderCatalogue.JSON.readTree(response);
      missingCity.remove("cityCode");
      var wrongCity =
          (tools.jackson.databind.node.ObjectNode) ProviderCatalogue.JSON.readTree(response);
      wrongCity.put("cityCode", "KR-SEL");
      for (String unverified : List.of(missingCity.toString(), wrongCity.toString())) {
        var requests = new ArrayList<String>();
        var lookup =
            new RoomLookup(
                new ProviderRooms(
                    bytes -> {
                      requests.add(new String(bytes, StandardCharsets.UTF_8));
                      return unverified.getBytes(StandardCharsets.UTF_8);
                    }));
        assertThatThrownBy(() -> lookup.detail(STAY, ROOM)).isInstanceOf(InvalidReply.class);
        assertThat(requests)
            .singleElement()
            .satisfies(request -> assertThat(request).contains("JP-TYO", ROOM.toString()));
        assertThatThrownBy(() -> lookup.list(STAY)).isInstanceOf(InvalidReply.class);
        assertThat(requests).hasSize(2);
        assertThat(requests.getLast())
            .contains("JP-TYO", PROVIDER.toString())
            .doesNotContain("roomId");
      }
    }
  }

  @Test
  void scopedSoldOutDetailKeepsTheRoomWhileTheAvailableListIsEmpty() throws Exception {
    var detail = ProviderCatalogue.JSON.readTree(RESPONSE);
    ((tools.jackson.databind.node.ObjectNode) detail.at("/rooms/0")).put("availableQuantity", 0);
    var listing =
        (tools.jackson.databind.node.ObjectNode) ProviderCatalogue.JSON.readTree(RESPONSE);
    listing.putArray("rooms");
    var requests = new ArrayList<String>();
    var lookup =
        new RoomLookup(
            new ProviderRooms(
                bytes -> {
                  String request = new String(bytes, StandardCharsets.UTF_8);
                  requests.add(request);
                  var reply =
                      ProviderCatalogue.JSON.readTree(bytes).has("roomId") ? detail : listing;
                  return ProviderCatalogue.JSON.writeValueAsBytes(reply);
                }));
    var soldOut = lookup.detail(STAY, ROOM).orElseThrow();
    assertThat(soldOut.roomId()).isEqualTo(ROOM);
    assertThat(soldOut.quantity()).isZero();
    assertThat(soldOut.basis()).isEqualTo(Basis.STAY_AVAILABILITY);
    assertThat(soldOut.discount()).isNotNull();
    assertThat(lookup.list(STAY).orElseThrow().rooms()).isEmpty();
    assertThat(requests).hasSize(2);
    assertThat(requests.getFirst())
        .contains("JP-TYO", ROOM.toString())
        .doesNotContain("roomQuantity");
    assertThat(requests.getLast()).contains("JP-TYO", "roomQuantity").doesNotContain("roomId");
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
