package io.roomscanner.customer.discovery;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.discovery.application.RoomLookup.Catalogue;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
      "discovery.catalogue.testing-markets=true"
    })
class TestingRoomLookupHttpTest {
  @MockitoBean Catalogue catalogue;
  @LocalServerPort int port;

  @Test
  void expandedMarketsReachCatalogueOnlyWhenTestingIsEnabled() throws Exception {
    when(catalogue.list(any())).thenReturn(Optional.empty());
    var client = java.net.http.HttpClient.newHttpClient();
    var path = "/providers/00000000-0000-0000-0000-000000000001/rooms?cityCode=";
    var request =
        java.net.http.HttpRequest.newBuilder(
                java.net.URI.create("http://localhost:" + port + path + "JP-SPK"))
            .GET()
            .build();
    var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.discarding());
    org.assertj.core.api.Assertions.assertThat(response.statusCode()).isEqualTo(404);
    verify(catalogue).list(any());
  }
}
