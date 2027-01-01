package io.roomscanner.customer.notification;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.notification.adapters.in.NotificationController.Sessions;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.*;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "notification.delivery.enabled=true",
      "notification.suggestions.enabled=true",
      "notification.inbox.enabled=true",
      "spring.main.banner-mode=off"
    })
@EnabledIfEnvironmentVariable(named = "NOTIFICATION_TEST_JDBC_URL", matches = ".+")
class NotificationPostgresTest {
  private static final UUID SEOUL_USER = UUID.randomUUID(), FESTIVAL = UUID.randomUUID();
  private static final java.util.concurrent.atomic.AtomicBoolean eligible =
      new java.util.concurrent.atomic.AtomicBoolean(true);
  private static final UUID LIVE = UUID.randomUUID();
  private static final UUID ALICE = UUID.randomUUID(), BOB = UUID.randomUUID();
  private static final String SCHEMA = "test_" + UUID.randomUUID().toString().replace("-", "");
  @LocalServerPort int port;
  @Autowired NotificationStore store;
  @Autowired io.roomscanner.customer.notification.adapters.in.SuggestionReceiver receiver;
  private static final UUID HANDOFF = UUID.randomUUID();

  @Test
  void privateSuggestionReplayPersistsOnceWithoutMail() {
    var id = UUID.randomUUID();
    var body =
        """
        {"version":1,"intentId":"%s","recipient":"%s","event":{"eventId":"%s","name":"Festival","city":"Seoul","country":"KR","cityCode":"KR-SEL","startDate":"2027-01-10"},"topProviders":[{"providerId":"01a1f640-bc00-7816-b49d-46440c8b3ace","accommodationProviderName":"Seoul Group","name":"Riverside","type":"HOTEL","logoUrl":null,"pricePerNight":52,"overallRating":4.9}]}
        """
            .formatted(id, HANDOFF, FESTIVAL);
    var bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    assertThat(receiver.accept(bytes)).isTrue();
    assertThat(receiver.accept(bytes)).isTrue();
    assertThat(
            receiver.accept(
                body.replace(HANDOFF.toString(), BOB.toString())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        .isFalse();
    for (var invalid :
        List.of(
            body.replace("\"version\":1", "\"version\":2"),
            body.replace("\"version\":1", "\"kind\":\"ACTIVATION\",\"version\":1"),
            body + body)) {
      Assertions.assertThrows(
          IllegalArgumentException.class,
          () -> receiver.accept(invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notification_delivery WHERE intent_id=? AND in_inbox AND"
                    + " mail_state='NONE' AND kind='EVENT_ROOMS_SUGGESTED'",
                Integer.class,
                id))
        .isOne();
    var hints = new ArrayList<Hint>();
    store.push(HANDOFF, 0, hints::add);
    assertThat(hints).hasSize(1);
  }

  @Autowired JdbcTemplate jdbc;
  final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

  @TestConfiguration(proxyBeanMethods = false)
  static class Fixtures {
    static final UUID recoveryUser = UUID.randomUUID();
    static final UUID reconnectUser = UUID.randomUUID();
    static final UUID slowUser = UUID.randomUUID();
    static final UUID streamUser = UUID.randomUUID();
    static final AtomicInteger outageChecks = new AtomicInteger();
    static volatile boolean streamUnavailable;
    static final Map<UUID, UUID> current = new ConcurrentHashMap<>();
    static volatile boolean unavailable;
    static volatile boolean slow;

    @Bean
    io.roomscanner.customer.notification.adapters.in.SuggestionReceiver.EventSource eventSource() {
      return () -> true;
    }

    @Bean
    DataSource testDataSource() {
      String url = System.getenv("NOTIFICATION_TEST_JDBC_URL");
      if (!url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]{1,5}/notification_test"))
        throw new IllegalArgumentException(
            "Use a disposable notification_test database on loopback");
      var source =
          new DriverManagerDataSource(
              url,
              System.getenv("NOTIFICATION_TEST_JDBC_USER"),
              System.getenv("NOTIFICATION_TEST_JDBC_PASSWORD"));
      new JdbcTemplate(source).execute("CREATE SCHEMA " + SCHEMA);
      source.setUrl(url + "?currentSchema=" + SCHEMA);
      new ResourceDatabasePopulator(
              new ClassPathResource("db/migration/V1__notification_delivery.sql"),
              new ClassPathResource("db/migration/V2__recipient_order.sql"))
          .execute(source);
      return source;
    }

    @Bean
    Eligibility eligibility() {
      return (recipient, event, correlation) -> {
        if (recipient.equals(recoveryUser)
            || recipient.equals(slowUser)
            || recipient.equals(streamUser)) {
          if (unavailable) throw new EligibilityUnavailable();
          if (streamUnavailable && recipient.equals(streamUser)) {
            outageChecks.incrementAndGet();
            try {
              Thread.sleep(800);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            throw new EligibilityUnavailable();
          }
          if (slow && recipient.equals(slowUser)) {
            try {
              Thread.sleep(800);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              throw new EligibilityUnavailable();
            }
          }
          return correlation.equals(current.get(event));
        }
        return event.equals(FESTIVAL)
            && (recipient.equals(HANDOFF) || (recipient.equals(SEOUL_USER) && eligible.get()));
      };
    }

    @Bean
    Sessions sessions(HttpServletRequest request) {
      return () -> {
        var owner =
            switch (request.getHeader("Authorization")) {
              case "Bearer test-alice" -> ALICE;
              case "Bearer test-seoul" -> SEOUL_USER;
              case "Bearer test-live" -> LIVE;
              case "Bearer test-recovery" -> recoveryUser;
              case "Bearer test-slow" -> slowUser;
              case "Bearer test-stream" -> streamUser;
              case "Bearer test-reconnect" -> reconnectUser;
              case "Bearer test-bob" -> BOB;
              case null, default -> null;
            };
        return () -> owner;
      };
    }
  }

  @Test
  void resumedWorkerCannotBorrowTheNextAttemptOrUndoAcceptance() {
    var now =
        java.time.Clock.fixed(
            java.time.Instant.parse("2030-01-01T00:00:00Z"), java.time.ZoneOffset.UTC);
    var first = new NotificationStore(jdbc, now, (u, e, correlation) -> false);
    var second =
        new NotificationStore(
            jdbc,
            java.time.Clock.offset(now, Duration.ofSeconds(121)),
            (u, e, correlation) -> false);
    var key = UUID.randomUUID();
    var id =
        first
            .accept(
                new Intent(
                    UUID.randomUUID(),
                    key,
                    Kind.BOOKING_CONFIRMED,
                    UUID.randomUUID(),
                    null,
                    List.of()))
            .orElseThrow();
    var sends = new AtomicInteger();
    // Suspend A exactly after its UPDATE commits and before it examines the returned values.
    var paused =
        new JdbcTemplate(Objects.requireNonNull(jdbc.getDataSource())) {
          @Override
          public int update(
              org.springframework.jdbc.core.PreparedStatementCreator sql,
              org.springframework.jdbc.support.KeyHolder keys) {
            int result = super.update(sql, keys);
            second.deliverDue(
                (u, k, t, b) -> {
                  assertThat(k).isEqualTo(key);
                  sends.incrementAndGet();
                  return MailResult.ACCEPTED;
                });
            return result;
          }
        };
    new NotificationStore(paused, now, (u, e, correlation) -> false)
        .deliverDue(
            (u, k, t, b) -> {
              sends.incrementAndGet();
              return MailResult.RETRY;
            });
    assertThat(sends.get()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT attempts FROM notification_delivery WHERE notification_id=?",
                Integer.class,
                id))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT mail_state FROM notification_delivery WHERE notification_id=?",
                String.class,
                id))
        .isEqualTo("ACCEPTED");
  }

  @Test
  void delayedRelayResultCannotReopenAnAcceptedMessage() {
    var now =
        java.time.Clock.fixed(
            java.time.Instant.parse("2030-01-01T00:00:00Z"), java.time.ZoneOffset.UTC);
    var a = new NotificationStore(jdbc, now, (u, e, correlation) -> false);
    var b =
        new NotificationStore(
            jdbc,
            java.time.Clock.offset(now, Duration.ofSeconds(121)),
            (u, e, correlation) -> false);
    var id =
        a.accept(
                new Intent(
                    UUID.randomUUID(), UUID.randomUUID(), Kind.ACTIVATION, null, null, List.of()))
            .orElseThrow();
    a.deliverDue(
        (user, key, kind, booking) -> {
          b.deliverDue(
              (u, k, t, order) -> {
                assertThat(k).isEqualTo(key);
                return MailResult.ACCEPTED;
              });
          return MailResult.RETRY;
        });
    assertThat(
            jdbc.queryForObject(
                "SELECT mail_state FROM notification_delivery WHERE notification_id=?",
                String.class,
                id))
        .isEqualTo("ACCEPTED");
  }

  private Intent cancellation(UUID user) {
    return new Intent(
        user, UUID.randomUUID(), Kind.BOOKING_CANCELLED, UUID.randomUUID(), null, List.of());
  }

  @Test
  void uncommittedWriteCannotBeOvertakenOnLivePollOrLastEventIdReplay() throws Exception {
    var recipient = UUID.randomUUID();
    var baseline = store.accept(cancellation(recipient)).orElseThrow();
    long cursor = store.position(recipient, baseline);
    var tx =
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                Objects.requireNonNull(jdbc.getDataSource())));
    var pending = new CompletableFuture<UUID>();
    var pid = new CompletableFuture<Integer>();
    var release = new CompletableFuture<Void>();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var writer =
          pool.submit(
              () ->
                  tx.executeWithoutResult(
                      status -> {
                        pid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                        pending.complete(store.accept(cancellation(recipient)).orElseThrow());
                        release.orTimeout(20, TimeUnit.SECONDS).join();
                      }));
      Future<UUID> following;
      UUID first;
      var live = new ArrayList<Hint>();
      try {
        first = pending.get(8, TimeUnit.SECONDS);
        following = pool.submit(() -> store.accept(cancellation(recipient)).orElseThrow());
        // Observe a real wait on the first transaction instead of assuming a thread schedule.
        org.awaitility.Awaitility.await()
            .atMost(Duration.ofSeconds(8))
            .until(
                () ->
                    Boolean.TRUE.equals(
                        jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE ? ="
                                + " ANY(pg_blocking_pids(pid)))",
                            Boolean.class,
                            pid.join())));
        assertThat(store.push(recipient, cursor, live::add)).isEqualTo(cursor);
        assertThat(live).isEmpty();
        assertThat(store.accept(cancellation(UUID.randomUUID()))).isPresent();
      } finally {
        release.complete(null);
      }
      writer.get(8, TimeUnit.SECONDS);
      UUID second = following.get(8, TimeUnit.SECONDS);
      long last = store.push(recipient, cursor, live::add);
      store.push(recipient, last, live::add);
      assertThat(live).extracting(Hint::notificationId).containsExactly(first, second);
      var replay = new ArrayList<Hint>();
      store.push(recipient, store.position(recipient, first), replay::add);
      assertThat(replay).extracting(Hint::notificationId).containsExactly(second);
    }
  }

  @AfterAll
  static void clean(@Autowired JdbcTemplate db) {
    db.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
  }

  HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/notifications" + path))
        .timeout(Duration.ofSeconds(8));
  }

  private Provider hotel(UUID id, String name, String amount, String rating) {
    return new Provider(
        id,
        "Seoul Stays",
        name,
        "HOTEL",
        null,
        new java.math.BigDecimal(amount),
        new java.math.BigDecimal(rating));
  }

  @Test
  void seoulReplayKeepsPartnerRankAndHidesWithdrawnSuggestions() throws Exception {
    var event =
        new Event(
            FESTIVAL,
            "Seoul winter festival",
            "Seoul",
            "KR",
            "KR-SEL",
            java.time.LocalDate.of(2027, 1, 10));
    var first = hotel(UUID.randomUUID(), "Riverside", "52.00", "4.90");
    var second = hotel(UUID.randomUUID(), "Market", "49.99", "4.8");
    var key = UUID.randomUUID();
    var intent =
        new Intent(
            SEOUL_USER, key, Kind.EVENT_ROOMS_SUGGESTED, null, event, List.of(first, second));
    var id = store.accept(intent).orElseThrow();
    var replay =
        new Intent(
            SEOUL_USER,
            key,
            Kind.EVENT_ROOMS_SUGGESTED,
            null,
            event,
            List.of(hotel(first.providerId(), first.name(), "52", "4.9"), second));
    assertThat(store.accept(replay)).contains(id);
    var changed =
        new Intent(
            SEOUL_USER,
            key,
            Kind.EVENT_ROOMS_SUGGESTED,
            null,
            event,
            List.of(hotel(first.providerId(), first.name(), "52.01", "4.9"), second));
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.accept(changed))
        .hasMessage("Conflicting replay");
    var reordered =
        new Intent(
            SEOUL_USER, key, Kind.EVENT_ROOMS_SUGGESTED, null, event, List.of(second, first));
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.accept(reordered))
        .hasMessage("Conflicting replay");
    var get = request("").header("Authorization", "Bearer test-seoul").build();
    var mapper = JsonMapper.builder().build();
    var page =
        mapper.readValue(client.send(get, HttpResponse.BodyHandlers.ofString()).body(), Page.class);
    assertThat(page.items()).hasSize(1);
    var item = page.items().getFirst();
    assertThat(item.notificationId()).isEqualTo(id);
    assertThat(item.event()).isEqualTo(event);
    assertThat(item.topProviders())
        .extracting(Provider::providerId)
        .containsExactly(first.providerId(), second.providerId());
    assertThat(item.topProviders().getFirst().pricePerNight()).isEqualByComparingTo("52.00");
    eligible.set(false);
    try {
      assertThat(store.accept(replay)).isEmpty();
      assertThat(
              mapper
                  .readValue(
                      client.send(get, HttpResponse.BodyHandlers.ofString()).body(), Page.class)
                  .items())
          .isEmpty();
      var hints = new ArrayList<Hint>();
      store.push(SEOUL_USER, 0, hints::add);
      assertThat(hints).isEmpty();
    } finally {
      eligible.set(true);
    }
  }

  @Test
  void openStreamPushesNewCancellationWithoutAnotherPageRequest() throws Exception {
    var response =
        client.send(
            request("/stream").header("Authorization", "Bearer test-live").build(),
            HttpResponse.BodyHandlers.ofLines());
    try (var lines = response.body()) {
      assertThat(response.statusCode()).isEqualTo(200);
      var iter = lines.iterator();
      assertThat(iter.next()).isEqualTo(":ready");
      UUID booking = UUID.randomUUID();
      UUID id =
          store
              .accept(
                  new Intent(
                      LIVE, UUID.randomUUID(), Kind.BOOKING_CANCELLED, booking, null, List.of()))
              .orElseThrow();
      try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
        var next =
            pool.submit(
                () -> {
                  while (iter.hasNext()) {
                    String line = iter.next();
                    if (line.startsWith("data:")) return line.substring(5);
                  }
                  throw new AssertionError("Stream closed without a hint");
                });
        try {
          var payload = next.get(8, TimeUnit.SECONDS);
          assertThat(JsonMapper.builder().build().readValue(payload, Hint.class))
              .isEqualTo(new Hint(id, Kind.BOOKING_CANCELLED));
          assertThat(payload).doesNotContain(booking.toString(), LIVE.toString(), "title");
        } finally {
          next.cancel(true);
        }
      }
    }
  }

  @Test
  void concurrentReplaysCreateOneEmailAndOnePrivateSnapshot() throws Exception {
    var booking = UUID.randomUUID();
    var intent =
        new Intent(ALICE, UUID.randomUUID(), Kind.BOOKING_CONFIRMED, booking, null, List.of());
    UUID id;
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks = new ArrayList<Future<UUID>>();
      for (int i = 0; i < 4; i++) tasks.add(pool.submit(() -> store.accept(intent).orElseThrow()));
      id = tasks.getFirst().get(10, TimeUnit.SECONDS);
      for (var result : tasks) assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo(id);
      var count = new AtomicInteger();
      Relay relay =
          (u, key, kind, b) -> {
            assertThat(u).isEqualTo(ALICE);
            assertThat(key).isEqualTo(intent.intentId());
            count.incrementAndGet();
            return MailResult.ACCEPTED;
          };
      var first = pool.submit(() -> store.deliverDue(relay));
      var second = pool.submit(() -> store.deliverDue(relay));
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
      assertThat(count.get()).isEqualTo(1);
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT mail_state FROM notification_delivery WHERE notification_id=?",
                String.class,
                id))
        .isEqualTo("ACCEPTED");
    var string = HttpResponse.BodyHandlers.ofString();
    assertThat(client.send(request("").build(), string).statusCode()).isEqualTo(401);
    var bob = client.send(request("").header("Authorization", "Bearer test-bob").build(), string);
    assertThat(bob.statusCode()).isEqualTo(200);
    assertThat(bob.body()).contains("\"items\":[]").doesNotContain(id.toString());
    var cancelled =
        store
            .accept(
                new Intent(
                    ALICE, UUID.randomUUID(), Kind.BOOKING_CANCELLED, booking, null, List.of()))
            .orElseThrow();
    var mapper = JsonMapper.builder().build();
    var alice =
        client.send(
            request("?limit=1").header("Authorization", "Bearer test-alice").build(), string);
    assertThat(alice.statusCode()).isEqualTo(200);
    assertThat(alice.headers().firstValue("Cache-Control")).contains("no-store");
    var page = mapper.readValue(alice.body(), Page.class);
    assertThat(page.nextCursor()).isEqualTo(cancelled);
    assertThat(page.items().getFirst().type()).isEqualTo(Kind.BOOKING_CANCELLED);
    var next =
        client.send(
            request("?limit=1&cursor=" + page.nextCursor())
                .header("Authorization", "Bearer test-alice")
                .build(),
            string);
    assertThat(mapper.readValue(next.body(), Page.class).items())
        .extracting(Item::notificationId)
        .containsExactly(id);
    var stream =
        client.send(
            request("/stream")
                .header("Authorization", "Bearer test-alice")
                .header("Last-Event-ID", id.toString())
                .build(),
            HttpResponse.BodyHandlers.ofLines());
    try (var lines = stream.body()) {
      assertThat(stream.statusCode()).isEqualTo(200);
      String frame =
          lines.takeWhile(s -> !s.isEmpty()).collect(java.util.stream.Collectors.joining("\n"));
      assertThat(frame)
          .contains("event:notification", cancelled.toString(), "BOOKING_CANCELLED")
          .doesNotContain(ALICE.toString(), booking.toString(), id.toString());
    }
  }

  @Test
  @Timeout(30)
  void foreignAndUnknownStreamCursorsRecoverOnlyTheSignedInInbox() throws Exception {
    var foreign = store.accept(cancellation(UUID.randomUUID())).orElseThrow();
    var own = store.accept(cancellation(Fixtures.reconnectUser)).orElseThrow();
    var string = HttpResponse.BodyHandlers.ofString();
    for (var cursor : List.of(foreign, UUID.randomUUID())) {
      var rejected =
          client.send(
              request("/stream")
                  .header("Authorization", "Bearer test-reconnect")
                  .header("Last-Event-ID", cursor.toString())
                  .build(),
              string);
      assertThat(rejected.statusCode()).isEqualTo(410);
      assertThat(rejected.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(rejected.body()).isEmpty();
      var snapshot =
          client.send(request("").header("Authorization", "Bearer test-reconnect").build(), string);
      assertThat(snapshot.statusCode()).isEqualTo(200);
      assertThat(JsonMapper.builder().build().readValue(snapshot.body(), Page.class).items())
          .extracting(Item::notificationId)
          .containsExactly(own);
    }
  }

  private UUID recoverySuggestion(UUID event) {
    return recoverySuggestion(event, Fixtures.recoveryUser);
  }

  private UUID recoverySuggestion(UUID event, UUID recipient) {
    var correlation = UUID.randomUUID();
    Fixtures.current.put(event, correlation);
    return store
        .accept(
            new Intent(
                recipient,
                correlation,
                Kind.EVENT_ROOMS_SUGGESTED,
                null,
                new Event(
                    event,
                    "Seoul private event",
                    "Seoul",
                    "KR",
                    "KR-SEL",
                    java.time.LocalDate.of(2027, 1, 10)),
                List.of(hotel(UUID.randomUUID(), "Riverside", "52", "4.9"))))
        .orElseThrow();
  }

  private UUID cancellation() {
    return saveCancellation(Fixtures.recoveryUser);
  }

  private UUID saveCancellation(UUID recipient) {
    return store
        .accept(
            new Intent(
                recipient,
                UUID.randomUUID(),
                Kind.BOOKING_CANCELLED,
                UUID.randomUUID(),
                null,
                List.of()))
        .orElseThrow();
  }

  private HttpRequest.Builder recoveryRequest(String path) {
    return request(path).header("Authorization", "Bearer test-recovery");
  }

  private Page recoveryPage(String suffix) throws Exception {
    var response =
        client.send(
            recoveryRequest("?limit=1" + suffix).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    return JsonMapper.builder().build().readValue(response.body(), Page.class);
  }

  @Test
  @Timeout(15)
  void manyUnverifiedSuggestionsCannotBlockABookingStream() throws Exception {
    var before = saveCancellation(Fixtures.streamUser);
    for (int i = 0; i < 60; i++) recoverySuggestion(UUID.randomUUID(), Fixtures.streamUser);
    var newer = saveCancellation(Fixtures.streamUser);
    Fixtures.outageChecks.set(0);
    Fixtures.streamUnavailable = true;
    try {
      long start = System.nanoTime();
      var response =
          client.send(
              request("/stream")
                  .header("Authorization", "Bearer test-stream")
                  .header("Last-Event-ID", before.toString())
                  .build(),
              HttpResponse.BodyHandlers.ofLines());
      try (var lines = response.body()) {
        assertThat(response.statusCode()).isEqualTo(200);
        var frame = lines.takeWhile(line -> !line.isBlank()).toList();
        assertThat(frame).contains("id:" + newer);
        assertThat(String.join(" ", frame))
            .contains("BOOKING_CANCELLED")
            .doesNotContain("EVENT_ROOMS_SUGGESTED");
      }
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
      assertThat(Fixtures.outageChecks.get()).isEqualTo(1);
    } finally {
      Fixtures.streamUnavailable = false;
    }
  }

  @Test
  @Timeout(20)
  void slowEligibilityKeepsHttpHistoryWithinTheGatewayBudget() throws Exception {
    var expected = new HashSet<UUID>();
    for (int i = 0; i < 4; i++)
      expected.add(recoverySuggestion(UUID.randomUUID(), Fixtures.slowUser));
    expected.add(saveCancellation(Fixtures.slowUser));
    Fixtures.slow = true;
    try {
      var found = new HashSet<UUID>();
      UUID cursor = null;
      int pages = 0;
      do {
        long start = System.nanoTime();
        var request =
            request("?limit=50" + (cursor == null ? "" : "&cursor=" + cursor))
                .header("Authorization", "Bearer test-slow");
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        var elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(5));
        var page = JsonMapper.builder().build().readValue(response.body(), Page.class);
        page.items().forEach(item -> found.add(item.notificationId()));
        cursor = page.nextCursor();
        assertThat(++pages).isLessThanOrEqualTo(5);
      } while (cursor != null);
      assertThat(found).containsExactlyInAnyOrderElementsOf(expected);
    } finally {
      Fixtures.slow = false;
    }
  }

  @Test
  @Timeout(30)
  void reconnectAfterNewerBookingRecoversOnlyCurrentSuggestion() throws Exception {
    var before = cancellation();
    var current = recoverySuggestion(UUID.randomUUID());
    var removed = UUID.randomUUID();
    var rescheduled = UUID.randomUUID();
    recoverySuggestion(removed);
    recoverySuggestion(rescheduled);
    Fixtures.unavailable = true;
    UUID newer;
    try {
      newer = cancellation();
      var response =
          client.send(
              recoveryRequest("/stream").header("Last-Event-ID", before.toString()).build(),
              HttpResponse.BodyHandlers.ofLines());
      try (var lines = response.body()) {
        assertThat(response.statusCode()).isEqualTo(200);
        var frame = lines.takeWhile(line -> !line.isBlank()).toList();
        assertThat(frame).contains("id:" + newer);
        assertThat(String.join(" ", frame))
            .contains("BOOKING_CANCELLED")
            .doesNotContain("EVENT_ROOMS_SUGGESTED", current.toString(), "Seoul", "Riverside");
      }
      assertThat(recoveryPage("&cursor=" + newer).items())
          .extracting(Item::notificationId)
          .containsExactly(before);
      Fixtures.current.remove(removed);
      Fixtures.current.put(rescheduled, UUID.randomUUID());
    } finally {
      Fixtures.unavailable = false;
    }
    var resumed =
        client.send(
            recoveryRequest("/stream").header("Last-Event-ID", newer.toString()).build(),
            HttpResponse.BodyHandlers.ofLines());
    try (var lines = resumed.body()) {
      assertThat(resumed.statusCode()).isEqualTo(200);
      assertThat(lines.findFirst()).contains(":keepalive");
      // The browser refreshes its authorized snapshot on reconnect, even with no newer hint.
      var ids = new ArrayList<UUID>();
      String cursor = "";
      for (int pageNumber = 0; pageNumber < 3; pageNumber++) {
        var page = recoveryPage(cursor);
        assertThat(page.items()).hasSize(1);
        ids.add(page.items().getFirst().notificationId());
        if (page.nextCursor() == null) break;
        cursor = "&cursor=" + page.nextCursor();
        assertThat(pageNumber).isLessThan(2);
      }
      assertThat(ids).containsExactly(newer, current, before);
    }
  }
}
