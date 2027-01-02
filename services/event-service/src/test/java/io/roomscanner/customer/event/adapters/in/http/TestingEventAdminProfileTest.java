package io.roomscanner.customer.event.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class TestingEventAdminProfileTest {
  private static final String SNAPSHOT =
      """
      [{"cityCode":"VN-HAN","countryCode":"VN","name":"Hanoi","squadCode":"SQUAD-9","timeZone":"Asia/Ho_Chi_Minh"},
       {"cityCode":"TH-BKK","countryCode":"TH","name":"Bangkok","squadCode":"SQUAD-9","timeZone":"Asia/Bangkok"},
       {"cityCode":"FR-PAR","countryCode":"FR","name":"Paris","squadCode":"SQUAD-4","timeZone":"Europe/Paris"},
       {"cityCode":"DE-BER","countryCode":"DE","name":"Berlin","squadCode":"SQUAD-4","timeZone":"Europe/Berlin"}]
      """;
  private static final String TOKYO =
      """
      {"name":"Lanterns","description":"Parade","city":"Tokyo","country":"JP",
       "cityCode":"JP-TYO","timeZone":"Asia/Tokyo","startDate":"2099-04-12","endDate":"2099-04-12"}
      """;
  private static final String[] MARKETS = {
    "Seoul,KR,KR-SEL,Asia/Seoul",
    "Hanoi,VN,VN-HAN,Asia/Ho_Chi_Minh",
    "Bangkok,TH,TH-BKK,Asia/Bangkok",
    "Paris,FR,FR-PAR,Europe/Paris",
    "Berlin,DE,DE-BER,Europe/Berlin"
  };

  @Test
  void testingOverlaySeparatesRegisteredCitiesFromWritableSuggestionMarkets() {
    var database =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .addScript("db/event/V002__event_favourites.sql")
            .build();
    try {
      new ApplicationContextRunner()
          .withInitializer(
              context -> {
                context.getEnvironment().setActiveProfiles("local", "testing-fixtures");
                ((AnnotationConfigApplicationContext) context)
                    .scan(
                        "io.roomscanner.customer.event.adapters.testing",
                        "io.roomscanner.customer.event.adapters.out.markets");
              })
          .withUserConfiguration(
              EventAdminConfiguration.class,
              CustomerEventConfiguration.class,
              EventAdminController.class,
              CustomerEventController.class)
          .withBean(DataSource.class, () -> database)
          .withPropertyValues(
              "roomscanner.event.admin-http.enabled=true",
              "roomscanner.event.customer-http.enabled=true",
              "roomscanner.event.pms-markets=" + SNAPSHOT.strip())
          .run(
              context -> {
                assertThat(context).hasSingleBean(MarketDirectory.class);
                var app =
                    MockMvcBuilders.standaloneSetup(
                            context.getBean(EventAdminController.class),
                            context.getBean(CustomerEventController.class))
                        .addFilters(new EventGatewaySession("event-fixture", Clock.systemUTC()))
                        .build();
                app.perform(post("/events").contentType("application/json").content(TOKYO))
                    .andExpect(status().isUnauthorized());
                app.perform(
                        hop(
                            post("/events").contentType("application/json").content(TOKYO),
                            "CUSTOMER"))
                    .andExpect(status().isForbidden());
                for (String invalid :
                    new String[] {
                      TOKYO.replace("Tokyo", "Osaka"),
                      TOKYO.replace("JP-TYO", "KR-SEL"),
                      TOKYO.replace("Asia/Tokyo", "Asia/Seoul")
                    }) {
                  app.perform(
                          hop(
                              post("/events").contentType("application/json").content(invalid),
                              "ADMIN"))
                      .andExpect(status().isBadRequest());
                }
                for (String valid :
                    new String[] {
                      TOKYO.replace("\"Tokyo\"", "\"Osaka\"").replace("JP-TYO", "JP-OSA"),
                      TOKYO
                          .replace("\"Tokyo\"", "\"Busan\"")
                          .replace("JP-TYO", "KR-PUS")
                          .replace("Asia/Tokyo", "Asia/Seoul")
                          .replace("JP", "KR")
                    }) {
                  app.perform(
                          hop(
                              post("/events").contentType("application/json").content(valid),
                              "ADMIN"))
                      .andExpect(status().isCreated());
                }
                var response =
                    app.perform(
                            hop(
                                post("/events").contentType("application/json").content(TOKYO),
                                "ADMIN"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.cityCode").value("JP-TYO"))
                        .andReturn()
                        .getResponse();
                String id =
                    JsonMapper.builder()
                        .build()
                        .readTree(response.getContentAsString())
                        .path("eventId")
                        .asString();
                String path = "/events/" + id;
                app.perform(hop(get("/events").param("city", "Tokyo"), "ADMIN"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].eventId").value(id));
                for (String market : MARKETS) {
                  var parts = market.split(",");
                  String move =
                      """
                      {"city":"%s","country":"%s","cityCode":"%s","timeZone":"%s"}
                      """
                          .formatted(parts[0], parts[1], parts[2], parts[3]);
                  assertThat(
                          context
                              .getBean(MarketDirectory.class)
                              .resolve(parts[0], parts[1], parts[2]))
                      .isPresent();
                  if (!parts[1].equals("KR")) {
                    String shared =
                        TOKYO
                            .replace("JP-TYO", parts[2])
                            .replace("Asia/Tokyo", parts[3])
                            .replace("Tokyo", parts[0])
                            .replace("JP", parts[1]);
                    app.perform(
                            hop(
                                post("/events").contentType("application/json").content(shared),
                                "ADMIN"))
                        .andExpect(status().isBadRequest());
                    app.perform(
                            hop(
                                patch(path)
                                    .contentType("application/merge-patch+json")
                                    .content(move),
                                "ADMIN"))
                        .andExpect(status().isBadRequest());
                    app.perform(hop(get(path), "ADMIN"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.cityCode").value("KR-SEL"));
                    continue;
                  }
                  app.perform(
                          hop(
                              patch(path).contentType("application/merge-patch+json").content(move),
                              "ADMIN"))
                      .andExpect(status().isOk());
                  app.perform(hop(get(path), "ADMIN"))
                      .andExpect(status().isOk())
                      .andExpect(jsonPath("$.cityCode").value(parts[2]))
                      .andExpect(jsonPath("$.timeZone").value(parts[3]))
                      .andExpect(jsonPath("$.startDate").value("2099-04-12"));
                  app.perform(
                          hop(
                              get("/events").param("city", parts[0]).param("country", parts[1]),
                              "ADMIN"))
                      .andExpect(status().isOk())
                      .andExpect(jsonPath("$.items[0].eventId").value(id));
                }
                app.perform(hop(delete(path), "ADMIN")).andExpect(status().isNoContent());
                app.perform(hop(get(path), "ADMIN")).andExpect(status().isNotFound());
              });
    } finally {
      database.shutdown();
    }
  }

  private static MockHttpServletRequestBuilder hop(
      MockHttpServletRequestBuilder request, String role) {
    return request
        .header("X-Event-Gateway", "event-fixture")
        .header("X-Customer-Id", UUID.randomUUID().toString())
        .header("X-Customer-Role", role)
        .header("X-Session-Id", UUID.randomUUID().toString())
        .header("X-Token-Id", UUID.randomUUID().toString())
        .header("X-Session-Expires-At", Instant.now().plusSeconds(300).getEpochSecond());
  }
}
