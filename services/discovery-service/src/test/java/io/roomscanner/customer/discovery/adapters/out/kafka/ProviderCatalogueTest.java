package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.*;

import io.roomscanner.customer.discovery.adapters.in.web.SearchQueryMapper;
import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SearchProviders.*;
import java.util.List;
import org.junit.jupiter.api.Test;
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
}
