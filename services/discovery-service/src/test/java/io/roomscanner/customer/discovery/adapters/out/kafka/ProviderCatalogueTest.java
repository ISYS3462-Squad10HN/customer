package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.*;

import io.roomscanner.customer.discovery.adapters.in.web.SearchQueryMapper;
import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ProviderCatalogueTest {
  private static final Query QUERY =
      SearchQueryMapper.map(
          "Tokyo",
          "JP",
          "JP-TYO",
          " hotel ",
          List.of("HOTEL"),
          List.of("DOUBLE_BED"),
          List.of("KITCHEN"),
          2);
  private static final String SEEDED = "0194e08c-8a21-7bd0-8c15-1e33cb4d3092";
  private static final String OK =
      """
 {"matchMode":"EXACT","status":"SUCCESS","items":[{"providerId":"0194e08c-8a21-7bd0-8c15-1e33cb4d3092","providerName":"Tokyo Hotel","city":"Tokyo","country":"JP","cityCode":"JP-TYO","category":"HOTEL","offeredRoomTypes":["DOUBLE_BED"],"amenities":["KITCHEN"],"totalAvailableRooms":3,"startingPricePerNight":55.20}],"hasMore":false,"nextCursor":null}
 """;

  private Page search(String response) {
    return new SearchProviders(
            new ProviderCatalogue(
                body -> {
                  var sent = new JsonMapper().readTree(body);
                  assertThat(sent.path("matchMode").asString()).isEqualTo("EXACT");
                  assertThat(sent.path("cityCode").asString()).isEqualTo("JP-TYO");
                  assertThat(sent.path("q").asString()).isEqualTo("hotel");
                  assertThat(sent.has("checkInDate")).isFalse();
                  return response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }))
        .search(QUERY);
  }

  @Test
  void acceptsMarkedExactReply() {
    var result = search(OK).matches().getFirst();
    assertThat(result.stockBasis()).isEqualTo(StockBasis.CATALOGUE);
    assertThat(result.fromPrice()).isEqualByComparingTo("55.20");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "874a8610-1a16-4afa-b5de-bf3b11ef2131", // existing listing, served under its mapped UUID
        "01a1f640-bc00-7cf6-bcad-121d5cd73070" // new seed
      })
  void keepsThePublicProviderIdExactlyAsTheOwnerIssuedIt(String id) {
    assertThat(search(OK.replace(SEEDED, id)).matches().getFirst().id()).isEqualTo(id);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "prv-874a8610-1a16-4afa-b5de-bf3b11ef2131",
        "prv-0001",
        "874a86101a164afab5debf3b11ef2131"
      })
  void refusesALegacyKeyThatTheOwnerHasNotMapped(String id) {
    assertThatThrownBy(() -> search(OK.replace(SEEDED, id))).isInstanceOf(SourceUnavailable.class);
  }

  @Test
  void malformedOrUnrelatedRepliesNeverLookLikeEmptyResults() {
    for (String invalid :
        List.of(
            "{}",
            OK.replace("EXACT", "OR"),
            OK.replace("false", "true"),
            OK.replace("JP-TYO", "JP-KYO"),
            OK.replace("55.20", "55.211"),
            OK.replace("HOTEL", "bogus"),
            OK.replace("3,\"starting", "null,\"starting"),
            "not-json")) {
      assertThatThrownBy(() -> search(invalid)).isInstanceOf(SourceUnavailable.class);
    }
  }

  @Test
  void distinguishesInvalidCursorFromMissingReply() {
    assertThatThrownBy(
            () ->
                search(
                    """
 {"matchMode":"EXACT","status":"FAILURE","error":{"errorCode":"ERR_INVALID_CURSOR"},"items":[],"nextCursor":null,"hasMore":false}
 """))
        .isInstanceOfSatisfying(
            InvalidSelection.class,
            e -> assertThat(e.reason()).isEqualTo(InvalidSelection.Reason.CURSOR));
    assertThatThrownBy(
            () ->
                new SearchProviders(
                        new ProviderCatalogue(
                            body -> {
                              throw new java.util.concurrent.TimeoutException();
                            }))
                    .search(QUERY))
        .isInstanceOf(SourceUnavailable.class);
  }

  @Test
  void echoedInvalidRequestIsAValidationFailure() {
    assertThatThrownBy(
            () ->
                search(
                    """
        {"matchMode":"EXACT","status":"FAILURE","items":[],"nextCursor":null,"hasMore":false,
        "error":{"errorCode":"ERR_INVALID_REQUEST","message":"Invalid search request."}}
        """))
        .isInstanceOfSatisfying(
            InvalidSelection.class,
            failure -> assertThat(failure.reason()).isEqualTo(InvalidSelection.Reason.REQUEST));
  }

  @Test
  void rankedModeRequiresItsOwnEchoEvenOnEmptyOrFailedPages() throws Exception {
    var adapter =
        new ProviderCatalogue(
            bytes -> {
              var wire = ProviderCatalogue.JSON.readTree(bytes);
              assertThat(wire.get("q").asString()).isEqualTo(QUERY.providerName());
              assertThat(wire.get("matchMode").asString()).isEqualTo("FULL_TEXT_V1");
              return OK.replace("EXACT", "FULL_TEXT_V1")
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
    assertThat(adapter.ranked(QUERY).matchMode()).isEqualTo("FULL_TEXT_V1");
    assertThatThrownBy(
            () ->
                new ProviderCatalogue(b -> OK.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .ranked(QUERY))
        .isInstanceOf(SourceUnavailable.class);
  }
}
