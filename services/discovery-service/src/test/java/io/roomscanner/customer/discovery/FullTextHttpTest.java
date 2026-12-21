package io.roomscanner.customer.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.discovery.application.SearchProviders.*;
import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = FixtureDiscoveryApplication.NO_DATABASE)
@Import(FullTextHttpTest.FakeProvider.class)
class FullTextHttpTest {
  @LocalServerPort int port;

  @TestConfiguration
  static class FakeProvider {
    @Bean
    FullText ranked() {
      return q -> {
        assertThat(q.providerName()).isEqualTo("Single Bed Free WiFi Homestay");
        assertThat(q.amenities()).containsExactly(Amenity.FREE_WIFI);
        assertThat(q.stay().adults()).isEqualTo(2);
        assertThat(q.limit()).isEqualTo(1);
        boolean first = q.cursor() == null;
        if (!first) assertThat(q.cursor()).isEqualTo("rank2");
        var match =
            new Match(
                first
                    ? "01a1f640-bc00-7cf6-bcad-121d5cd73071"
                    : "01a1f640-bc00-7cf6-bcad-121d5cd73070",
                first ? "Z Inn" : "A Inn",
                Category.HOTEL,
                "Tokyo",
                "JP",
                "JP-TYO",
                Set.of(RoomType.SINGLE_TWIN_BED),
                Set.of(Amenity.FREE_WIFI),
                StockBasis.CATALOGUE,
                1,
                BigDecimal.TEN);
        return new RankedReply("FULL_TEXT_V1", new Page(List.of(match), first ? "rank2" : null));
      };
    }
  }

  @Test
  void forwardsCriteriaAndFollowsTheOwnerCursor() throws Exception {
    String url =
        "http://127.0.0.1:"
            + port
            + "/providers/search?city=Tokyo&country=JP&cityCode=JP-TYO&matchMode=FULL_TEXT_V1&q=Single+Bed+Free+WiFi+Homestay&amenities=FREE_WIFI&adults=2&limit=1";
    try (var client = HttpClient.newHttpClient()) {
      for (String name : List.of("Z Inn", "A Inn")) {
        var result =
            client.send(
                HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(200);
        var body = JsonMapper.builder().build().readTree(result.body());
        assertThat(body.path("matchMode").asText()).isEqualTo("FULL_TEXT_V1");
        assertThat(body.path("items").get(0).path("providerName").asText()).isEqualTo(name);
        assertThat(body.path("hasMore").asBoolean()).isEqualTo(name.equals("Z Inn"));
        url += "&cursor=" + body.path("nextCursor").asText();
      }
    }
  }
}
