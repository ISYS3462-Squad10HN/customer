package io.roomscanner.customer.event.adapters.in.http;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.event.application.EventAdministration;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class EventAdminControllerTest {
  @Test
  void servletRejectsBadBodiesAndMapsStorageFailures() throws Exception {
    for (String bad :
        new String[] {
          "[]",
          "{",
          WRITE.replace("KR-SEL", "JP-TYO"),
          WRITE.replace("2027-04-12", "2027-4-12"),
          WRITE.replace("Spring Festival", "")
        }) {
      mvc.perform(admin(post("/events").contentType("application/json").content(bad)))
          .andExpect(status().isBadRequest());
    }
    mvc.perform(admin(delete("/events/not-a-uuid"))).andExpect(status().isNotFound());
    store.unavailable = true;
    mvc.perform(admin(post("/events").contentType("application/json").content(WRITE)))
        .andExpect(status().isServiceUnavailable());
    mvc.perform(admin(delete("/events/{eventId}", ID))).andExpect(status().isNotFound());
  }

  @Test
  void optInConfigurationUsesTheOwnedStore() {
    var db =
        new org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .build();
    try {
      var configured =
          new EventAdminConfiguration()
              .eventAdministration(
                  db, (city, country, code) -> Optional.of(event().details().market()));
      var created =
          configured.create(
              EventAdministration.Actor.ADMIN,
              new EventAdministration.Create(
                  "Festival",
                  "Parade",
                  "Seoul",
                  "KR",
                  null,
                  "Asia/Seoul",
                  LocalDate.of(2027, 4, 12),
                  LocalDate.of(2027, 4, 18)));
      configured.remove(EventAdministration.Actor.ADMIN, created.id());
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> configured.remove(EventAdministration.Actor.ADMIN, created.id()))
          .isInstanceOf(EventAdministration.Rejected.class);
    } finally {
      db.shutdown();
    }
  }

  private static final UUID ID = UUID.fromString("d2f438bd-b0ed-4a8f-bec0-2ac6e27d0003");
  private static final String WRITE =
      """
            {"name":"Spring Festival","description":"Parade","city":"Seoul","country":"KR",
             "cityCode":"KR-SEL","timeZone":"Asia/Seoul","startDate":"2027-04-12","endDate":"2027-04-18"}
            """;
  private static final String PATCH = "application/merge-patch+json";
  private final MemoryStore store = new MemoryStore();
  private MockMvc mvc;
  private EventAdminController controller;

  @BeforeEach
  void setup() {
    var app =
        new EventAdministration(
            store,
            (city, country, code) -> Optional.of(event().details().market()),
            () -> ID,
            Clock.systemUTC());
    controller = new EventAdminController(app);
    mvc = MockMvcBuilders.standaloneSetup(controller).build();
  }

  @Test
  void createReturnsContractFieldsWithoutInternalRevision() throws Exception {
    mvc.perform(admin(post("/events").contentType("application/json").content(WRITE)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.cityCode").value("KR-SEL"))
        .andExpect(jsonPath("$.eventId").value(ID.toString()))
        .andExpect(jsonPath("$.startDate").value("2027-04-12"))
        .andExpect(jsonPath("$.revision").doesNotExist());
  }

  @Test
  void roleHeadersDoNotGrantAdminAccess() throws Exception {
    mvc.perform(
            post("/events")
                .header("X-Role", "ADMIN")
                .contentType("application/json")
                .content(WRITE))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    mvc.perform(
            delete("/events/{eventId}", ID).principal(() -> "customer").header("X-Role", "ADMIN"))
        .andExpect(status().isForbidden());
    org.assertj.core.api.Assertions.assertThat(store.saved).isNull();
  }

  @Test
  void patchRejectsNullUnknownAndEmptyBeforeApplication() throws Exception {
    for (String invalid :
        new String[] {
          "{}", "{\"startDate\":null}", "{\"unknown\":\"x\"}", "{\"startDate\":\"2027-02-30\"}"
        }) {
      mvc.perform(admin(patch("/events/{eventId}", ID).contentType(PATCH).content(invalid)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    org.assertj.core.api.Assertions.assertThat(store.saved).isNull();
  }

  @Test
  void patchAndDeleteRespectContractStatusCodes() throws Exception {
    store.saved = event();
    var patch =
        patch("/events/{eventId}", ID).contentType(PATCH).content("{\"description\":\"Parade\"}");
    mvc.perform(admin(patch)).andExpect(status().isOk());
    store.rejectWrite = true;
    mvc.perform(admin(patch)).andExpect(status().isServiceUnavailable());
    store.rejectWrite = false;
    mvc.perform(admin(delete("/events/{eventId}", ID))).andExpect(status().isNoContent());
    mvc.perform(admin(delete("/events/1-1-1-1-1"))).andExpect(status().isNotFound());
  }

  @Test
  void verifiedPrivateHopPreservesAdminWriteAuthorization() throws Exception {
    var gateway = new EventGatewaySession("event-fixture", Clock.systemUTC());
    var app = MockMvcBuilders.standaloneSetup(controller).addFilters(gateway).build();
    app.perform(
            hop(post("/events").contentType("application/json").content(WRITE), "CUSTOMER")
                .with(
                    r -> {
                      r.addUserRole("ADMIN");
                      return r;
                    }))
        .andExpect(status().isForbidden());
    org.assertj.core.api.Assertions.assertThat(store.saved).isNull();
    app.perform(hop(post("/events").contentType("application/json").content(WRITE), "ADMIN"))
        .andExpect(status().isCreated());
    app.perform(
            hop(
                patch("/events/{eventId}", ID)
                    .contentType(PATCH)
                    .content("{\"description\":\"Parade\"}"),
                "ADMIN"))
        .andExpect(status().isOk());
    app.perform(hop(delete("/events/{eventId}", ID), "CUSTOMER")).andExpect(status().isForbidden());
    app.perform(hop(delete("/events/{eventId}", ID), "ADMIN")).andExpect(status().isNoContent());
  }

  private MockHttpServletRequestBuilder hop(MockHttpServletRequestBuilder request, String role) {
    return request
        .header("X-Event-Gateway", "event-fixture")
        .header("X-Customer-Id", UUID.randomUUID().toString())
        .header("X-Customer-Role", role)
        .header("X-Session-Id", UUID.randomUUID().toString())
        .header("X-Token-Id", UUID.randomUUID().toString())
        .header(
            "X-Session-Expires-At",
            Long.toString(java.time.Instant.now().plusSeconds(300).getEpochSecond()));
  }

  private static RequestBuilder admin(MockHttpServletRequestBuilder request) {
    return request
        .principal(() -> "admin")
        .with(
            r -> {
              r.addUserRole("ADMIN");
              return r;
            });
  }

  private static final class MemoryStore implements EventAdministration.EventStore {
    RegionalEvent saved;
    boolean rejectWrite;
    boolean unavailable;

    @Override
    public Optional<RegionalEvent> find(UUID id) {
      return Optional.ofNullable(saved).filter(event -> id.equals(event.id()));
    }

    @Override
    public void insert(RegionalEvent event) {
      if (unavailable) {
        throw new org.springframework.dao.DataAccessResourceFailureException("Fixture unavailable");
      }
      saved = event;
    }

    @Override
    public boolean replace(
        RegionalEvent event, int revision, EventAdministration.ScheduleChange change) {
      if (rejectWrite || saved == null || saved.revision() != revision) {
        return false;
      }
      saved = event;
      return true;
    }
  }

  private static RegionalEvent event() {
    return RegionalEvent.create(
        ID,
        new RegionalEvent.Details(
            "Spring Festival",
            "Parade",
            new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul")),
            LocalDate.of(2027, 4, 12),
            LocalDate.of(2027, 4, 18)));
  }
}
