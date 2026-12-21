package io.roomscanner.customer.discovery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.discovery.application.SearchProviders.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CatalogueBoundaryTest {
  private static final String ID = "01a1f640-bc00-7cf6-bcad-121d5cd73070";
  private static final Query QUERY =
      new Query(
          "Tokyo",
          "JP",
          "JP-TYO",
          null,
          Set.of(),
          Set.of(),
          Set.of(),
          2,
          new Stay(null, null, null, null, null),
          "first");

  private static Match result(String id, String code, StockBasis basis) {
    return new Match(
        id,
        "Tokyo Bay",
        Category.HOTEL,
        "Tokyo",
        "JP",
        code,
        Set.of(RoomType.DOUBLE_BED),
        Set.of(),
        basis,
        2,
        BigDecimal.TEN);
  }

  @Test
  void failsTheWholePageWithoutRewritingOwnerPaging() {
    var good = result(ID, "JP-TYO", StockBasis.CATALOGUE);
    for (Match bad :
        List.of(
            result(ID.toUpperCase(java.util.Locale.ROOT), "JP-TYO", StockBasis.CATALOGUE),
            result("not-an-id", "JP-TYO", StockBasis.CATALOGUE),
            result("01a1f640-bc00-7cf6-bcad-121d5cd73071", "JP-OSA", StockBasis.CATALOGUE),
            result(
                "01a1f640-bc00-7cf6-bcad-121d5cd73072", "JP-TYO", StockBasis.STAY_AVAILABILITY))) {
      reject(new Page(List.of(good, bad), null));
    }
    reject(null);
    reject(new Page(List.of(good), "first"));
    reject(new Page(List.of(good), " "));
    reject(new Page(List.of(), "next"));
    reject(new Page(List.of(good, good, good), null));
    for (Page valid : List.of(new Page(List.of(good), "next"), new Page(List.of(), null))) {
      assertThat(new SearchProviders(q -> valid).search(QUERY)).isSameAs(valid);
    }
  }

  private void reject(Page page) {
    assertThatThrownBy(() -> new SearchProviders(q -> page).search(QUERY))
        .isInstanceOf(SourceUnavailable.class);
  }
}
