package io.roomscanner.customer.event.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.event.adapters.out.markets.RegisteredMarketDirectory;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventFavouriteStore;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventStore;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcSuggestionPlanner;
import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import io.roomscanner.customer.event.application.EventAdministration.ScheduleChange;
import io.roomscanner.customer.event.application.EventCatalogue;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class CustomerEventControllerTest {
  private final UUID owner = UUID.randomUUID();
  private final RegionalEvent.Market seoul =
      new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
  private final JsonMapper json = JsonMapper.builder().build();
  private EmbeddedDatabase db;
  private MockMvc mvc;
  private CustomerEventController controller;
  private JdbcEventStore events;
  private JdbcClient sql;
  private RegionalEvent event;
  private TransactionTemplate tx;
  private boolean outage;
  private Optional<PremiumPeriod> period =
      Optional.of(new PremiumPeriod(Instant.EPOCH, Instant.MAX));

  @BeforeEach
  void setup() {
    db =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .addScript("db/event/V002__event_favourites.sql")
            .addScript("db/event/V003__suggestion_publication.sql")
            .build();
    tx = new TransactionTemplate(new DataSourceTransactionManager(db));
    sql = JdbcClient.create(db);
    events = new JdbcEventStore(sql, tx);
    event = insert(LocalDate.of(2099, 4, 12));
    var config = new CustomerEventConfiguration();
    var service =
        config.eventFavourites(
            db,
            customer -> {
              if (outage) throw new EventFavouriteService.EntitlementUnavailable();
              return period;
            });
    var catalogue = config.eventCatalogue(db, new RegisteredMarketDirectory("[]"), service);
    controller = new CustomerEventController(catalogue, service);
    mvc = MockMvcBuilders.standaloneSetup(controller).build();
  }

  @Test
  void retainedSharedMarketsCannotQueueAnUnsupportableFavourite() throws Exception {
    for (var market :
        java.util.List.of(
            new RegionalEvent.Market("Hanoi", "VN", "VN-HAN", ZoneId.of("Asia/Ho_Chi_Minh")),
            new RegionalEvent.Market("Bangkok", "TH", "TH-BKK", ZoneId.of("Asia/Bangkok")),
            new RegionalEvent.Market("Paris", "FR", "FR-PAR", ZoneId.of("Europe/Paris")),
            new RegionalEvent.Market("Berlin", "DE", "DE-BER", ZoneId.of("Europe/Berlin")),
            new RegionalEvent.Market("Tokyo", "JP", "JP-TYO", ZoneId.of("Asia/Seoul")))) {
      var shared =
          RegionalEvent.create(
              UUID.randomUUID(),
              new RegionalEvent.Details(
                  "Retained event",
                  "",
                  market,
                  LocalDate.of(2099, 4, 12),
                  LocalDate.of(2099, 4, 18)));
      events.insert(shared);
      String path = "/events/" + shared.id() + "/favorite";
      mvc.perform(user(put(path)))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.code").value("UNAVAILABLE"))
          .andExpect(jsonPath("$.notificationStatus").doesNotExist());
    }
    assertThat(
            sql.sql("SELECT COUNT(*) FROM regional_event_favourite").query(Integer.class).single())
        .isZero();
    assertThat(
            sql.sql("SELECT COUNT(*) FROM regional_event_suggestion_job")
                .query(Integer.class)
                .single())
        .isZero();
    // An old favourite remains removable but cannot promise a new suggestion or replan.
    mvc.perform(user(put(favorite()))).andExpect(status().isOk());
    var planner = new JdbcSuggestionPlanner(sql, tx);
    assertThat(planner.planNext(Instant.now())).isTrue();
    var details = event.details();
    var shared =
        event.update(
            new RegionalEvent.Details(
                details.name(),
                details.description(),
                new RegionalEvent.Market("Paris", "FR", "FR-PAR", ZoneId.of("Europe/Paris")),
                details.startDate(),
                details.endDate()));
    assertThat(events.replace(shared, event.revision(), ScheduleChange.SUPERSEDE)).isTrue();
    mvc.perform(user(put(favorite())))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("UNAVAILABLE"));
    mvc.perform(user(get("/events/favorites")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].cityCode").value("FR-PAR"));
    assertThat(planner.planNext(Instant.now())).isTrue();
    assertThat(
            sql.sql("SELECT status FROM regional_event_suggestion_job")
                .query(String.class)
                .single())
        .isEqualTo("CANCELLED");
    mvc.perform(user(delete(favorite()))).andExpect(status().isNoContent());
    mvc.perform(user(get("/events/favorites")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(0));
  }

  @Test
  void adminManagesRegisteredMarketsWithoutPremium() throws Exception {
    outage = true;
    var markets = new RegisteredMarketDirectory("[]");
    assertThat(markets.resolve(null, "JP", null)).isEmpty();
    assertThat(markets.resolve(null, null, "KR-SEL")).contains(seoul);
    assertThat(markets.resolve("Seoul", "JP", null)).isEmpty();
    assertThat(markets.resolve("Osaka", "JP", "JP-OSA")).isPresent();
    var admin =
        new EventAdminController(new EventAdminConfiguration().eventAdministration(db, markets));
    var app =
        MockMvcBuilders.standaloneSetup(controller, admin)
            .addFilters(new EventGatewaySession("event-fixture", java.time.Clock.systemUTC()))
            .build();
    String body =
        """
        {"name":"Lanterns","description":"Parade","city":" tokyo ","country":"JP",
         "cityCode":"JP-TYO","timeZone":"Asia/Tokyo","startDate":"2099-04-12","endDate":"2099-04-18"}
        """;
    for (String invalid :
        java.util.List.of(
            body.replace("JP-TYO", "KR-SEL"), body.replace("Asia/Tokyo", "Asia/Seoul"))) {
      app.perform(
              hop(post("/events").contentType("application/json").content(invalid), owner, "ADMIN"))
          .andExpect(status().isBadRequest());
    }
    var created =
        app.perform(
                hop(post("/events").contentType("application/json").content(body), owner, "ADMIN"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.city").value("Tokyo"))
            .andReturn()
            .getResponse();
    String id = json.readTree(created.getContentAsString()).get("eventId").asString();
    String path = "/events/" + id;
    app.perform(hop(get("/events?city=Tokyo&country=JP"), owner, "ADMIN"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].eventId").value(id));
    app.perform(hop(get(path), owner, "ADMIN"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.cityCode").value("JP-TYO"));
    app.perform(
            hop(
                patch(path)
                    .contentType("application/merge-patch+json")
                    .content(
                        """
                        {"name":"Seoul Lanterns","city":"Seoul","country":"KR","cityCode":"KR-SEL","timeZone":"Asia/Seoul"}
                        """),
                owner,
                "ADMIN"))
        .andExpect(status().isOk());
    app.perform(hop(get(path), owner, "ADMIN"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Seoul Lanterns"))
        .andExpect(jsonPath("$.cityCode").value("KR-SEL"));
    app.perform(hop(delete(path), owner, "CUSTOMER")).andExpect(status().isForbidden());
    app.perform(hop(delete(path), owner, "ADMIN")).andExpect(status().isNoContent());
    app.perform(hop(get(path), owner, "ADMIN")).andExpect(status().isNotFound());
  }

  @Test
  void privateGatewayHandoffPreservesCustomerAndAdminAuthorization() throws Exception {
    UUID other = UUID.randomUUID();
    var gateway = new EventGatewaySession("event-fixture", java.time.Clock.systemUTC());
    var app = MockMvcBuilders.standaloneSetup(controller).addFilters(gateway).build();
    app.perform(get("/events"))
        .andExpect(status().isUnauthorized())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .contentTypeCompatibleWith("application/json"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                .string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
        .andExpect(jsonPath("$.message").value("Sign in to continue."))
        .andExpect(jsonPath("$.traceId").isNotEmpty());
    app.perform(hop(put(favorite()), owner, "CUSTOMER")).andExpect(status().isOk());
    app.perform(hop(get("/events/favorites"), owner, "CUSTOMER"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].eventId").value(event.id().toString()));
    app.perform(hop(get("/events/favorites"), other, "CUSTOMER"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(0));
    app.perform(hop(delete(favorite()), other, "CUSTOMER")).andExpect(status().isNoContent());
    app.perform(hop(get("/events/favorites"), owner, "CUSTOMER"))
        .andExpect(jsonPath("$.items[0].eventId").value(event.id().toString()));

    period = Optional.empty();
    app.perform(hop(get(detail()), owner, "CUSTOMER")).andExpect(status().isForbidden());
    app.perform(hop(get(detail()), owner, "ADMIN")).andExpect(status().isOk());
    app.perform(hop(get(detail()), owner, "ADMIN").header("Authorization", "Bearer fixture"))
        .andExpect(status().isUnauthorized());
  }

  private MockHttpServletRequestBuilder hop(
      MockHttpServletRequestBuilder req, UUID customer, String role) {
    return req.header("X-Event-Gateway", "event-fixture")
        .header("X-Customer-Id", customer.toString())
        .header("X-Customer-Role", role)
        .header("X-Session-Id", UUID.randomUUID().toString())
        .header("X-Token-Id", UUID.randomUUID().toString())
        .header(
            "X-Session-Expires-At", Long.toString(Instant.now().plusSeconds(300).getEpochSecond()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "roomscanner.event.entitlements.enabled=false"})
  void withoutTheCommerceLinkTheServiceStartsAndProtectedRequestsAreUnavailable(String link) {
    new ApplicationContextRunner()
        .withUserConfiguration(CustomerEventConfiguration.class)
        .withBean(DataSource.class, () -> db)
        .withBean(MarketDirectory.class, () -> (city, country, code) -> Optional.of(seoul))
        .withPropertyValues("roomscanner.event.customer-http.enabled=true", link)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var catalogue = context.getBean(EventCatalogue.class);
              var favourites = context.getBean(EventFavouriteService.class);
              var app =
                  MockMvcBuilders.standaloneSetup(
                          new CustomerEventController(catalogue, favourites))
                      .build();
              app.perform(user(get("/events/favorites")))
                  .andExpect(status().isServiceUnavailable());
            });
  }

  @AfterEach
  void close() {
    db.shutdown();
  }

  private RegionalEvent insert(LocalDate day) {
    var item =
        RegionalEvent.create(
            UUID.randomUUID(),
            new RegionalEvent.Details("Festival", "Private details", seoul, day, day.plusDays(1)));
    events.insert(item);
    return item;
  }

  private MockHttpServletRequestBuilder user(MockHttpServletRequestBuilder req) {
    return req.principal(owner::toString);
  }

  private String detail() {
    return "/events/" + event.id();
  }

  private String favorite() {
    return detail() + "/favorite";
  }

  @Test
  void expiryDuringCatalogueReadLocksTheEvent() throws Exception {
    expireDuringRead()
        .perform(user(get("/events")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].isLocked").value(true))
        .andExpect(jsonPath("$.items[0].name").doesNotExist())
        .andExpect(jsonPath("$.items[0].isFavorite").doesNotExist());
  }

  @Test
  void expiryDuringDetailReadHidesTheEvent() throws Exception {
    expireDuringRead()
        .perform(user(get(detail())))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PREMIUM_REQUIRED"));
  }

  @Test
  void expiryDuringFavouritesReadHidesThePage() throws Exception {
    mvc.perform(user(put(favorite()))).andExpect(status().isOk());
    expireDuringRead()
        .perform(user(get("/events/favorites")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PREMIUM_REQUIRED"));
  }

  private MockMvc expireDuringRead() {
    var expiry = Instant.parse("2027-01-01T00:00:00Z");
    var clock = org.mockito.Mockito.mock(java.time.Clock.class);
    var now = new AtomicReference<>(expiry.minusNanos(1));
    var lookups = new AtomicInteger();
    org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> now.get());
    var catalogueStore = spy(events);
    var savedStore = spy(new JdbcEventFavouriteStore(sql, tx));
    Answer<Object> expireOnReturn =
        call -> {
          var result = call.callRealMethod();
          now.set(expiry);
          return result;
        };
    doAnswer(expireOnReturn).when(catalogueStore).page(owner, null, null, null, 11);
    doAnswer(expireOnReturn).when(catalogueStore).find(event.id());
    doAnswer(expireOnReturn).when(savedStore).list(owner, null, 10);
    var service =
        new EventFavouriteService(
            savedStore,
            customer -> {
              lookups.incrementAndGet();
              return Optional.of(new PremiumPeriod(Instant.EPOCH, expiry));
            },
            UUID::randomUUID,
            clock);
    var catalogue =
        new EventCatalogue(catalogueStore, (city, country, code) -> Optional.of(seoul), service);
    return MockMvcBuilders.standaloneSetup(new CustomerEventController(catalogue, service))
        .alwaysExpect(result -> assertThat(now.get()).isEqualTo(expiry))
        .alwaysExpect(result -> assertThat(lookups.get()).isOne())
        .build();
  }

  @Test
  void storageOutageDoesNotLookLikeAnEmptyCatalogueOrMissingEvent() throws Exception {
    sql.sql("DROP TABLE regional_event_suggestion_job").update();
    sql.sql("DROP TABLE regional_event_favourite").update();
    sql.sql("DROP TABLE regional_event_schedule_change").update();
    sql.sql("DROP TABLE regional_event").update();
    for (var req :
        java.util.List.of(
            get("/events"),
            get(detail()),
            get("/events/favorites"),
            put(favorite()),
            delete(favorite()))) {
      mvc.perform(user(req))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.code").value("UNAVAILABLE"))
          .andExpect(jsonPath("$.message").value("Events are temporarily unavailable."));
    }
  }

  @Test
  void noClientSuppliedIdentityOrRole() throws Exception {
    for (var req :
        java.util.List.of(
            get("/events"),
            get(detail()),
            get("/events/favorites"),
            put(favorite()),
            delete(favorite()))) {
      mvc.perform(req.header("X-Role", "ADMIN").header("X-Customer-Id", owner))
          .andExpect(status().isUnauthorized());
    }
    mvc.perform(get("/events").principal(() -> "unknown")).andExpect(status().isUnauthorized());
  }

  @Test
  void standardAndExpiredSeeOnlyTwoKeysAndAdminReadsWithoutPremium() throws Exception {
    period = Optional.empty();
    for (int i = 0; i < 2; i++) {
      var body =
          mvc.perform(user(get("/events")))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(json.readTree(body))
          .isEqualTo(
              json.readTree(
                  "{\"items\":[{\"eventId\":\""
                      + event.id()
                      + "\",\"isLocked\":true}],\"nextCursor\":null}"));
      mvc.perform(user(get(detail())).header("X-Role", "ADMIN")).andExpect(status().isForbidden());
      mvc.perform(user(get("/events/favorites"))).andExpect(status().isForbidden());
      mvc.perform(user(put(favorite()))).andExpect(status().isForbidden());
      period = Optional.of(new PremiumPeriod(Instant.EPOCH, Instant.EPOCH.plusSeconds(1)));
    }
    outage = true;
    for (String path : java.util.List.of("/events", detail())) {
      mvc.perform(
              user(get(path))
                  .with(
                      r -> {
                        r.addUserRole("ADMIN");
                        return r;
                      }))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath(path.equals("/events") ? "$.items[0].name" : "$.name").value("Festival"));
    }
  }

  @Test
  void putRetriesUseOneOwnerScopedFavouriteAndOneLocalJob() throws Exception {
    var first =
        mvc.perform(user(put(favorite())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notificationStatus").value("SCHEDULED"))
            .andExpect(jsonPath("$.notifyAt").value("2099-02-10T15:00:00Z"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    var planner = new JdbcSuggestionPlanner(sql, tx);
    assertThat(planner.planNext(Instant.now())).isTrue();
    assertThat(
            mvc.perform(user(put(favorite())))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString())
        .isEqualTo(first);
    assertThat(planner.planNext(Instant.now())).isFalse();
    mvc.perform(user(get(detail())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.description").value("Private details"));
    for (String path : java.util.List.of("/events", "/events/favorites")) {
      mvc.perform(user(get(path)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.items[0].eventId").value(event.id().toString()))
          .andExpect(jsonPath("$.items[0].isLocked").value(false))
          .andExpect(jsonPath("$.items[0].isFavorite").value(true));
    }
    mvc.perform(get("/events/favorites").principal(UUID.randomUUID()::toString))
        .andExpect(jsonPath("$.items").isEmpty());
    outage = true;
    for (var req :
        java.util.List.of(
            get("/events"), get(detail()), get("/events/favorites"), put(favorite()))) {
      mvc.perform(user(req))
          .andExpect(status().isServiceUnavailable())
          .andExpect(jsonPath("$.traceId").isNotEmpty());
    }
    mvc.perform(user(delete(favorite()))).andExpect(status().isNoContent());
    assertThat(
            sql.sql("SELECT status FROM regional_event_suggestion_job")
                .query(String.class)
                .single())
        .isEqualTo("CANCELLED");
  }

  @Test
  void deletedEventsDisappearFromBothLists() throws Exception {
    mvc.perform(user(put(favorite()))).andExpect(status().isOk());
    events.replace(event.remove(Instant.now()), event.revision(), ScheduleChange.CANCEL);
    for (String path : java.util.List.of("/events", "/events/favorites"))
      mvc.perform(user(get(path))).andExpect(jsonPath("$.items").isEmpty());
    for (var req :
        java.util.List.of(
            get(detail()), put(favorite()), delete(favorite()), get("/events/not-an-id")))
      mvc.perform(user(req)).andExpect(status().isNotFound());
  }

  @Test
  void filtersAndCursorRespectMarketAndLimit() throws Exception {
    insert(LocalDate.of(2099, 5, 1));
    String path = "/events?city=Seoul&country=KR&cityCode=KR-SEL&limit=1";
    var page =
        json.readTree(
            mvc.perform(user(get(path)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    mvc.perform(user(get(path + "&cursor=" + page.path("nextCursor").asString())))
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.nextCursor").isEmpty());
    mvc.perform(user(get("/events?cityCode=JP-TYO"))).andExpect(jsonPath("$.items").isEmpty());
    for (String query :
        java.util.List.of(
            "city=Ambiguous",
            "country=JP&cityCode=KR-SEL",
            "cursor=bad",
            "limit=51",
            "limit=0",
            "country=bad",
            "cityCode=bad",
            "limit=x"))
      mvc.perform(user(get("/events?" + query))).andExpect(status().isBadRequest());
  }

  @Test
  void immediateSaveWaitsForConfirmedPublicationAndRejectsStaleAcknowledgements() throws Exception {
    var today = LocalDate.now(seoul.timeZone());
    event = insert(today);
    assertQueued();
    assertThat(new JdbcSuggestionPlanner(sql, tx).planNext(Instant.now())).isTrue();
    var correlation = UUID.randomUUID();
    // Simulate the publisher reserving an attempt, then a delayed broker acknowledgement.
    sql.sql(
            "UPDATE regional_event_suggestion_job SET correlation_id = :id WHERE status ="
                + " 'SCHEDULED'")
        .param("id", correlation)
        .update();
    assertQueued();
    var store = new JdbcEventFavouriteStore(sql, tx);
    Instant published =
        Instant.now().plusSeconds(30).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    assertThat(store.confirmPublication(UUID.randomUUID(), published)).isFalse();
    assertThat(store.confirmPublication(correlation, published)).isTrue();
    assertThat(store.confirmPublication(correlation, published.plusSeconds(1))).isFalse();
    mvc.perform(user(put(favorite())))
        .andExpect(jsonPath("$.notificationStatus").value("REQUESTED"))
        .andExpect(jsonPath("$.notifyAt").value(published.toString()));
    mvc.perform(user(delete(favorite()))).andExpect(status().isNoContent());
    assertQueued();
    assertThat(store.confirmPublication(correlation, published)).isFalse();
    assertQueued();
  }

  private void assertQueued() throws Exception {
    mvc.perform(user(put(favorite())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.notificationStatus").value("SCHEDULED"))
        .andExpect(jsonPath("$.notifyAt").value(org.hamcrest.Matchers.nullValue()));
  }

  @Test
  void endedEventDoesNotSchedule() throws Exception {
    var today = LocalDate.now(seoul.timeZone());
    event = insert(today.minusDays(4));
    mvc.perform(user(put(favorite())))
        .andExpect(jsonPath("$.notificationStatus").value("EVENT_ENDED"))
        .andExpect(jsonPath("$.notifyAt").isEmpty());
  }
}
