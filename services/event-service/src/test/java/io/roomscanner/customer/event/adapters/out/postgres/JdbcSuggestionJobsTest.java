package io.roomscanner.customer.event.adapters.out.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.event.adapters.in.kafka.EventSuggestionReplyAdapter;
import io.roomscanner.customer.event.adapters.out.kafka.EventSuggestionRequestAdapter;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Request;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcSuggestionJobsTest {
  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
  private final UUID event = UUID.randomUUID(),
      customer = UUID.randomUUID(),
      fav = UUID.randomUUID();
  private final ArrayList<Request> published = new ArrayList<>();
  private EmbeddedDatabase db;
  private JdbcClient sql;
  private TransactionTemplate tx;
  private JdbcEventFavouriteStore store;
  private boolean premium = true, outage;
  private JdbcSuggestionJobs jobs;
  private EventFavouriteService authority;
  private EventSuggestionReplyAdapter replies;

  @BeforeEach
  void setup() {
    db =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .addScript("db/event/V002__event_favourites.sql")
            .addScript("db/event/V003__suggestion_publication.sql")
            .addScript("db/event/V004__suggestion_exchange.sql")
            .build();
    sql = JdbcClient.create(db);
    tx = new TransactionTemplate(new DataSourceTransactionManager(db));
    store = new JdbcEventFavouriteStore(sql, tx);
    var market = new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
    new JdbcEventStore(sql, tx)
        .insert(
            RegionalEvent.create(
                event,
                new RegionalEvent.Details(
                    "Festival",
                    "Seoul",
                    market,
                    LocalDate.parse("2027-01-10"),
                    LocalDate.parse("2027-01-12"))));
    store.save(customer, event, fav, NOW).orElseThrow();
    new JdbcSuggestionPlanner(sql, tx).planNext(NOW);
    restart(0);
  }

  private void restart(long seconds) {
    var clock = Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC);
    var favourites =
        new EventFavouriteService(
            store,
            id -> {
              if (!id.equals(customer)) return Optional.empty();
              if (outage) throw new EntitlementUnavailable();
              return premium
                  ? Optional.of(new PremiumPeriod(NOW.minusSeconds(1), NOW.plusSeconds(2000000)))
                  : Optional.empty();
            },
            UUID::randomUUID,
            clock);
    authority = favourites;
    jobs = new JdbcSuggestionJobs(sql, tx, favourites, clock);
    replies = new EventSuggestionReplyAdapter(new ProviderSuggestionExchange(jobs, favourites));
  }

  @AfterEach
  void close() {
    db.shutdown();
  }

  private ConsumerRecord<String, byte[]> reply(Request request, String status) {
    var providers =
        status.equals("SUCCESS")
            ? """
            [{"providerId":"01a1f640-bc00-7816-b49d-46440c8b3ace","accommodationProviderName":"Seoul Group","name":"Riverside","type":"HOTEL","pricePerNight":52,"overallRating":4.9,"availableRooms":6.0}]
            """
            : "[]";
    var body =
        """
        {"favoriteId":"%s","eventId":"%s","eventCity":"%s","eventCountry":"%s","eventCityCode":"%s","status":"%s","publishedAt":"2027-01-01T00:01:00Z","topProviders":%s}
        """
            .formatted(
                fav,
                event,
                request.payload().eventCity(),
                request.payload().eventCountry(),
                request.payload().eventCityCode(),
                status,
                providers);
    var record =
        new ConsumerRecord<>(
            ProviderSuggestionExchange.REPLY_TOPIC,
            0,
            1L,
            fav.toString(),
            body.getBytes(StandardCharsets.UTF_8));
    record
        .headers()
        .add("correlationId", request.correlationId().toString().getBytes(StandardCharsets.UTF_8));
    return record;
  }

  private int intents() {
    return sql.sql(
            "SELECT COUNT(*) FROM regional_event_exchange WHERE delivery_body IS NOT NULL AND"
                + " recipient_id=:customer")
        .param("customer", customer)
        .query(Integer.class)
        .single();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"JP-OSA", "KR-PUS"})
  void registeredLocalCityDispatchesAndAcceptsEmptyOnce(String code) {
    var market = RegionalEvent.Market.localMarkets().get(code);
    sql.sql(
            "UPDATE regional_event SET country=:country, city_code=:code, city=:city, time_zone=:zone")
        .param("country", market.country())
        .param("code", code)
        .param("city", market.city())
        .param("zone", market.timeZone().getId())
        .update();
    assertThat(jobs.dispatchNext(published::add)).isTrue();
    var request = published.getFirst();
    assertThat(request.payload().eventCityCode()).isEqualTo(code);
    var result = reply(request, "NO_AVAILABLE_PROVIDERS");
    assertThat(replies.accept(result)).isTrue();
    assertThat(replies.accept(result)).isFalse();
  }

  @Test
  void mismatchedLocalCityCannotDispatch() {
    sql.sql("UPDATE regional_event SET city='Busan' WHERE city_code='KR-SEL'").update();
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(published).isEmpty();
    assertThat(
            sql.sql("SELECT COUNT(*) FROM regional_event_exchange").query(Integer.class).single())
        .isZero();
  }

  @Test
  void sharedJobsNeverSpendLocalAttemptsEvenAfterRestart() {
    sql.sql(
            "UPDATE regional_event SET country='VN',city_code='VN-HAN',city='Hanoi',time_zone='Asia/Ho_Chi_Minh'")
        .update();
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    restart(60);
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(published).isEmpty();
    assertThat(
            sql.sql("SELECT COUNT(*) FROM regional_event_exchange").query(Integer.class).single())
        .isZero();
    sql.sql(
            "UPDATE regional_event SET country='JP',city_code='JP-TYO',city='Tokyo',time_zone='Asia/Tokyo'")
        .update();
    assertThat(jobs.dispatchNext(published::add)).isTrue();
    assertThat(published.getFirst().payload().eventCityCode()).isEqualTo("JP-TYO");
  }

  @Test
  void timeoutAndRestartReuseOriginalRecordAndCompleteOnce() {
    assertThatThrownBy(
            () ->
                jobs.dispatchNext(
                    request -> {
                      published.add(request);
                      throw new IllegalStateException("unknown ack");
                    }))
        .isInstanceOf(IllegalStateException.class);
    var original = published.getFirst();
    assertThat(store.findCurrentSuggestion(original.correlationId())).isEmpty();
    assertThat(replies.accept(reply(original, "NO_AVAILABLE_PROVIDERS"))).isFalse();
    restart(59);
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    restart(60);
    assertThat(jobs.dispatchNext(published::add)).isTrue();
    assertThat(published.getLast()).isEqualTo(original);
    assertThat(new EventSuggestionRequestAdapter().outbound(original).key())
        .isEqualTo(fav.toString());
    restart(120);
    jobs.dispatchNext(published::add);
    assertThat(published).containsExactly(original, original, original);
    var response = reply(original, "NO_AVAILABLE_PROVIDERS");
    outage = true;
    assertThatThrownBy(() -> replies.accept(response)).isInstanceOf(EntitlementUnavailable.class);
    outage = false;
    assertThat(intents()).isZero();
    assertThat(replies.accept(response)).isTrue();
    restart(200);
    assertThat(replies.accept(response)).isFalse();
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(intents()).isOne();
  }

  @Test
  void premiumAndScheduleChecksProtectBothDirections() {
    restart(-1);
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    restart(0);
    outage = true;
    assertThatThrownBy(() -> jobs.dispatchNext(published::add))
        .isInstanceOf(EntitlementUnavailable.class);
    outage = false;
    premium = false;
    restart(60);
    jobs.dispatchNext(published::add);
    assertThat(published).isEmpty();
    premium = true;
    restart(120);
    jobs.dispatchNext(published::add);
    var response = reply(published.getFirst(), "NO_AVAILABLE_PROVIDERS");
    premium = false;
    assertThat(replies.accept(response)).isFalse();
    store.remove(customer, event);
    premium = true;
    restart(180);
    assertThat(replies.accept(response)).isFalse();
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(intents()).isZero();
  }

  @Test
  void successfulSeoulReplySurvivesRestartAndReplay() {
    jobs.dispatchNext(published::add);
    var response = reply(published.getFirst(), "SUCCESS");
    restart(60);
    assertThat(replies.accept(response)).isTrue();
    restart(120);
    assertThat(replies.accept(response)).isFalse();
    assertThat(intents()).isOne();
    assertThat(
            sql.sql("SELECT delivery_body FROM regional_event_exchange")
                .query(String.class)
                .single())
        .contains("KR-SEL", "Riverside", fav.toString());
  }

  @Test
  void lostInboxAcknowledgementReplaysTheSameMinimalIntent() {
    jobs.dispatchNext(published::add);
    var request = published.getFirst();
    assertThat(replies.accept(reply(request, "SUCCESS"))).isTrue();
    var sent = new ArrayList<String>();
    assertThatThrownBy(
            () ->
                jobs.deliverNext(
                    bytes -> {
                      sent.add(new String(bytes, StandardCharsets.UTF_8));
                      throw new IllegalStateException("unknown result");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(
            jobs.deliverNext(
                bytes -> {
                  throw new AssertionError();
                }))
        .isFalse();
    restart(60);
    assertThat(jobs.deliverNext(bytes -> sent.add(new String(bytes, StandardCharsets.UTF_8))))
        .isTrue();
    assertThat(sent).hasSize(2);
    assertThat(sent.getLast())
        .isEqualTo(sent.getFirst())
        .contains(
            "\"version\":1",
            request.correlationId().toString(),
            customer.toString(),
            event.toString(),
            "Festival",
            "2027-01-10",
            "KR-SEL",
            "Riverside")
        .doesNotContain("availableRooms", "favoriteId", fav.toString(), "publishedAt");
    restart(180);
    assertThat(
            jobs.deliverNext(
                bytes -> {
                  throw new AssertionError();
                }))
        .isFalse();
  }

  @Test
  void outageDefersAndExpirySuppressesDelivery() {
    jobs.dispatchNext(published::add);
    assertThat(replies.accept(reply(published.getFirst(), "NO_AVAILABLE_PROVIDERS"))).isTrue();
    outage = true;
    assertThatThrownBy(
            () ->
                jobs.deliverNext(
                    bytes -> {
                      throw new AssertionError();
                    }))
        .isInstanceOf(EntitlementUnavailable.class);
    restart(60);
    outage = false;
    premium = false;
    assertThat(
            jobs.deliverNext(
                bytes -> {
                  throw new AssertionError();
                }))
        .isTrue();
    assertThat(
            sql.sql("SELECT delivery_state FROM regional_event_exchange")
                .query(String.class)
                .single())
        .isEqualTo("SUPPRESSED");
  }

  @Test
  void neverMakeUpBrowserIdsForOpaquePartnerIds() {
    jobs.dispatchNext(published::add);
    var record = reply(published.getFirst(), "SUCCESS");
    var text =
        new String(record.value(), StandardCharsets.UTF_8)
            .replace("01a1f640-bc00-7816-b49d-46440c8b3ace", "hotel");
    var opaque =
        new ConsumerRecord<>(
            record.topic(), 0, 0L, record.key(), text.getBytes(StandardCharsets.UTF_8));
    record.headers().forEach(opaque.headers()::add);
    assertThat(replies.accept(opaque)).isTrue();
    assertThat(
            jobs.deliverNext(
                bytes -> {
                  throw new AssertionError();
                }))
        .isTrue();
    assertThat(
            sql.sql("SELECT delivery_state FROM regional_event_exchange")
                .query(String.class)
                .single())
        .isEqualTo("BLOCKED");
  }

  @Test
  void concurrentSuccessRepliesCreateOnlyOneIntent() throws Exception {
    jobs.dispatchNext(published::add);
    var request = published.getFirst();
    var start = new CountDownLatch(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      java.util.concurrent.Callable<Boolean> receive =
          () -> {
            var record = reply(request, "SUCCESS");
            start.countDown();
            assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
            return replies.accept(record);
          };
      var first = pool.submit(receive);
      var second = pool.submit(receive);
      assertThat(first.get(10, TimeUnit.SECONDS)).isNotEqualTo(second.get(10, TimeUnit.SECONDS));
      assertThat(intents()).isOne();
    }
  }

  @Test
  void stopsAtMidnightAfterTheLastDayInSeoul() {
    jobs.dispatchNext(published::add);
    restart(12 * 86400 - 9 * 3600);
    assertThat(replies.accept(reply(published.getFirst(), "SUCCESS"))).isFalse();
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(published).hasSize(1);
    assertThat(intents()).isZero();
  }

  @Test
  void invalidLocationFinishesWithoutNotification() {
    jobs.dispatchNext(published::add);
    var record = reply(published.getFirst(), "INVALID_LOCATION");
    assertThat(replies.accept(record)).isTrue();
    assertThat(replies.accept(record)).isFalse();
    assertThat(intents()).isZero();
  }

  @Test
  void anotherDispatcherCannotClaimWhileWaitingForTheBroker() throws Exception {
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var first =
          pool.submit(
              () ->
                  jobs.dispatchNext(
                      request -> {
                        entered.countDown();
                        try {
                          assertThat(finish.await(5, TimeUnit.SECONDS)).isTrue();
                        } catch (InterruptedException ex) {
                          throw new AssertionError(ex);
                        }
                      }));
      try {
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(jobs.dispatchNext(published::add)).isFalse();
        store.remove(customer, event);
      } finally {
        finish.countDown();
      }
      assertThat(first.get(5, TimeUnit.SECONDS)).isTrue();
      assertThat(
              sql.sql("SELECT status FROM regional_event_suggestion_job")
                  .query(String.class)
                  .single())
          .isEqualTo("CANCELLED");
    }
  }

  private ProviderSuggestionExchange.ReplyPayload empty(Request request) {
    var data = request.payload();
    return new ProviderSuggestionExchange.ReplyPayload(
        data.favoriteId(),
        data.eventId(),
        data.eventCity(),
        data.eventCountry(),
        data.eventCityCode(),
        ProviderSuggestionExchange.Status.NO_AVAILABLE_PROVIDERS,
        NOW,
        java.util.List.of());
  }

  @Test
  void lostAckAndExpiredCustomerCannotBlockAnotherReply() {
    assertThatThrownBy(
            () ->
                jobs.dispatchNext(
                    r -> {
                      published.add(r);
                      throw new IllegalStateException();
                    }))
        .isInstanceOf(IllegalStateException.class);
    var first = published.getFirst();
    assertThat(jobs.buffer(first.correlationId(), empty(first))).isTrue();
    premium = false;
    for (int i = 1; i <= 3; i++) {
      restart(60 * i);
      assertThat(jobs.dispatchNext(published::add)).isTrue();
    }
    restart(240);
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(jobs.processReply()).isFalse();
    // The H2 clock is independent of the fixed scheduler clock.
    sql.sql(
            "UPDATE regional_event_exchange SET retry_at=TIMESTAMP '2020-01-01"
                + " 00:00:00',reply_retry_at=TIMESTAMP '2020-01-01 00:00:00'")
        .update();
    assertThat(
            sql.sql("SELECT phase FROM regional_event_exchange_failures")
                .query(String.class)
                .single())
        .isEqualTo("REQUEST");
    assertThat(intents()).isZero();
    // Different customer, same market, same partition.
    var other = UUID.randomUUID();
    store.save(other, event, UUID.randomUUID(), NOW.plusSeconds(241));
    new JdbcSuggestionPlanner(sql, tx).planNext(NOW.plusSeconds(242));
    var clock = Clock.fixed(NOW.plusSeconds(243), ZoneOffset.UTC);
    var service =
        new EventFavouriteService(
            store,
            id ->
                id.equals(other)
                    ? Optional.of(new PremiumPeriod(NOW, NOW.plusSeconds(86400)))
                    : Optional.empty(),
            UUID::randomUUID,
            clock);
    var second = new JdbcSuggestionJobs(sql, tx, service, clock);
    assertThat(second.dispatchNext(published::add)).isTrue();
    var next = published.getLast();
    assertThat(second.buffer(next.correlationId(), empty(first))).isFalse();
    assertThat(second.buffer(next.correlationId(), empty(next))).isTrue();
    assertThat(second.processReply()).isTrue();
    assertThat(second.deliverNext(bytes -> true)).isTrue();
    assertThat(
            sql.sql("SELECT count(*) FROM regional_event_exchange WHERE received_body IS NOT NULL")
                .query(Integer.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void durableReplyAndDeliveryBudgetsSurviveRestartAndExplicitRecovery() {
    jobs.dispatchNext(published::add);
    var request = published.getFirst();
    var key = request.correlationId();
    for (int i = 1; i <= 3; i++) {
      restart(60 * i);
      jobs.dispatchNext(published::add);
    }
    restart(240);
    assertThat(jobs.dispatchNext(published::add)).isFalse();
    assertThat(jobs.buffer(key, empty(request))).isTrue();
    assertThat(jobs.buffer(key, empty(request))).isFalse();
    outage = true;
    for (int i = 4; i < 8; i++) {
      restart(60 * i);
      assertThat(jobs.processReply()).isTrue();
    }
    restart(480);
    assertThat(jobs.processReply()).isFalse();
    // The H2 clock is independent of the fixed scheduler clock.
    sql.sql(
            "UPDATE regional_event_exchange SET retry_at=TIMESTAMP '2020-01-01"
                + " 00:00:00',reply_retry_at=TIMESTAMP '2020-01-01 00:00:00'")
        .update();
    assertThat(
            sql.sql("SELECT phase FROM regional_event_exchange_failures")
                .query(String.class)
                .single())
        .isEqualTo("ELIGIBILITY");
    assertThat(intents()).isZero();
    outage = false;
    sql.sql("UPDATE regional_event_exchange SET reply_budget=reply_budget+1").update();
    assertThat(jobs.processReply()).isTrue();
    for (int i = 8; i < 12; i++) {
      restart(60 * i);
      assertThatThrownBy(
              () ->
                  jobs.deliverNext(
                      bytes -> {
                        throw new IllegalStateException();
                      }))
          .isInstanceOf(IllegalStateException.class);
    }
    restart(720);
    assertThat(jobs.deliverNext(bytes -> true)).isFalse();
    // The H2 clock is independent of the fixed scheduler clock.
    sql.sql(
            "UPDATE regional_event_exchange SET retry_at=TIMESTAMP '2020-01-01"
                + " 00:00:00',reply_retry_at=TIMESTAMP '2020-01-01 00:00:00'")
        .update();
    assertThat(
            sql.sql("SELECT phase FROM regional_event_exchange_failures")
                .query(String.class)
                .single())
        .isEqualTo("DELIVERY");
    sql.sql("UPDATE regional_event_exchange SET delivery_budget=delivery_budget+1").update();
    assertThat(
            jobs.deliverNext(
                bytes -> {
                  assertThat(new String(bytes, StandardCharsets.UTF_8)).contains(key.toString());
                  return true;
                }))
        .isTrue();
    assertThat(
            sql.sql("SELECT COUNT(*) FROM regional_event_exchange_failures")
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void originalCorrelationNeverAuthorizesAReplacementPlan() {
    jobs.dispatchNext(published::add);
    var old = published.getFirst().correlationId();
    sql.sql("UPDATE regional_event SET name='Renamed'").update();
    restart(1);
    assertThat(authority.authorizesSuggestion(customer, event, old)).isTrue();
    assertThat(authority.authorizesSuggestion(UUID.randomUUID(), event, old)).isFalse();
    assertThat(authority.authorizesSuggestion(customer, UUID.randomUUID(), old)).isFalse();
    store.remove(customer, event);
    store.save(customer, event, UUID.randomUUID(), NOW.plusSeconds(2));
    new JdbcSuggestionPlanner(sql, tx).planNext(NOW.plusSeconds(3));
    restart(4);
    jobs.dispatchNext(published::add);
    assertThat(authority.authorizesSuggestion(customer, event, old)).isFalse();
    var latest = published.getLast().correlationId();
    assertThat(authority.authorizesSuggestion(customer, event, latest)).isTrue();
    sql.sql("UPDATE regional_event SET schedule_version=schedule_version+1").update();
    assertThat(authority.authorizesSuggestion(customer, event, latest)).isFalse();
  }

  @Test
  void concurrentReplyAndHandoffWorkersOnlyClaimOnce() throws Exception {
    jobs.dispatchNext(published::add);
    var request = published.getFirst();
    var id = request.correlationId();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = new CountDownLatch(1);
      java.util.concurrent.Callable<Boolean> save =
          () -> {
            start.await();
            return jobs.buffer(id, empty(request));
          };
      var a = pool.submit(save);
      var b = pool.submit(save);
      start.countDown();
      assertThat(java.util.List.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
      var first = pool.submit(jobs::processReply);
      var second = pool.submit(jobs::processReply);
      assertThat(java.util.List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
      var calls = new java.util.concurrent.atomic.AtomicInteger();
      java.util.concurrent.Callable<Boolean> forward =
          () ->
              jobs.deliverNext(
                  bytes -> {
                    calls.incrementAndGet();
                    return true;
                  });
      var x = pool.submit(forward);
      var y = pool.submit(forward);
      assertThat(java.util.List.of(x.get(5, TimeUnit.SECONDS), y.get(5, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
      assertThat(calls.get()).isOne();
    }
  }

  @Test
  void revocationDuringPremiumLookupDeniesOldGeneration() {
    jobs.dispatchNext(published::add);
    var authorityDuringChange =
        new EventFavouriteService(
            store,
            id -> {
              store.remove(customer, event);
              return Optional.of(new PremiumPeriod(NOW.minusSeconds(60), NOW.plusSeconds(3600)));
            },
            UUID::randomUUID,
            Clock.fixed(NOW, ZoneOffset.UTC));
    assertThat(
            authorityDuringChange.authorizesSuggestion(
                customer, event, published.getFirst().correlationId()))
        .isFalse();
  }

  private EventFavouriteService lookupReturningAt(long millisFromExpiry) {
    Instant expiry = NOW.plusSeconds(30);
    Clock clock = org.mockito.Mockito.mock(Clock.class);
    var time = new java.util.concurrent.atomic.AtomicReference<>(expiry.minusMillis(2));
    org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> time.get());
    return new EventFavouriteService(
        store,
        id -> {
          time.set(expiry.plusMillis(millisFromExpiry));
          return Optional.of(new PremiumPeriod(NOW.minusSeconds(1), expiry));
        },
        UUID::randomUUID,
        clock);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(longs = {-1, 0, 1})
  void dispatchUsesPremiumAtLookupReturn(long millisFromExpiry) {
    var dispatcher =
        new JdbcSuggestionJobs(
            sql, tx, lookupReturningAt(millisFromExpiry), Clock.fixed(NOW, ZoneOffset.UTC));
    assertThat(dispatcher.dispatchNext(published::add)).isTrue();
    assertThat(published).hasSize(millisFromExpiry < 0 ? 1 : 0);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(longs = {-1, 0, 1})
  void authorizationAndDeliveryUsePremiumAtLookupReturn(long millisFromExpiry) {
    jobs.dispatchNext(published::add);
    var request = published.getFirst();
    var id = request.correlationId();
    boolean active = millisFromExpiry < 0;
    assertThat(lookupReturningAt(millisFromExpiry).authorizesSuggestion(customer, event, id))
        .isEqualTo(active);
    assertThat(lookupReturningAt(millisFromExpiry).eligibleSuggestionRecipient(id).isPresent())
        .isEqualTo(active);
    assertThat(replies.accept(reply(request, "SUCCESS"))).isTrue();
    var worker =
        new JdbcSuggestionJobs(
            sql, tx, lookupReturningAt(millisFromExpiry), Clock.fixed(NOW, ZoneOffset.UTC));
    var messages = new ArrayList<byte[]>();
    assertThat(worker.deliverNext(messages::add)).isTrue();
    assertThat(messages).hasSize(active ? 1 : 0);
    assertThat(
            sql.sql("SELECT delivery_state FROM regional_event_exchange")
                .query(String.class)
                .single())
        .isEqualTo(active ? "ACCEPTED" : "SUPPRESSED");
  }
}
