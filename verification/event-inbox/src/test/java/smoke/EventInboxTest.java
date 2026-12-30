package smoke;

import static io.roomscanner.customer.event.adapters.out.kafka.EventSuggestionRequestAdapter.REQUEST_TOPIC;
import static io.roomscanner.customer.event.application.ProviderSuggestionExchange.REPLY_TOPIC;
import static org.assertj.core.api.Assertions.*;

import io.roomscanner.customer.event.EventServiceApplication;
import io.roomscanner.customer.event.adapters.out.postgres.*;
import io.roomscanner.customer.event.application.*;
import io.roomscanner.customer.event.domain.*;
import io.roomscanner.customer.notification.adapters.in.SuggestionReceiver;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Hint;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.transaction.support.TransactionTemplate;

class EventInboxTest {
  static final UUID user = UUID.randomUUID();
  static final AtomicReference<byte[]> delivered = new AtomicReference<>();
  static final String schema = "fixture_" + UUID.randomUUID().toString().replace("-", "");
  static final String group = "fixture-replies";
  static NotificationStore store;
  static JdbcTemplate pg;

  static DriverManagerDataSource local(String suffix) {
    String url = System.getenv("NOTIFICATION_TEST_JDBC_URL");
    if (url == null
        || !url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]{1,5}/notification_test"))
      throw new IllegalArgumentException("Use disposable loopback notification_test only");
    return new DriverManagerDataSource(
        url + suffix,
        System.getenv("NOTIFICATION_TEST_JDBC_USER"),
        System.getenv("NOTIFICATION_TEST_JDBC_PASSWORD"));
  }

  @Bean
  DataSource eventDb() {
    return local("?currentSchema=" + schema + "_event");
  }

  @Bean
  SuggestionInbox bridge(EventFavouriteService authority) {
    var db = local("?currentSchema=" + schema + "_inbox");
    pg = new JdbcTemplate(db);
    new ResourceDatabasePopulator(
            new ClassPathResource("db/migration/V1__notification_delivery.sql"),
            new ClassPathResource("db/migration/V2__recipient_order.sql"))
        .execute(db);
    store = new NotificationStore(pg, Clock.systemUTC(), authority::authorizesSuggestion);
    var receiver = new SuggestionReceiver(store, () -> true);
    return bytes -> {
      delivered.set(bytes);
      return receiver.accept(bytes);
    };
  }

  @Bean
  EventFavouriteService favourites(DataSource db) {
    return new EventFavouriteService(
        new JdbcEventFavouriteStore(
            JdbcClient.create(db), new TransactionTemplate(new DataSourceTransactionManager(db))),
        id ->
            Optional.of(
                new EventFavouriteService.PremiumPeriod(
                    Instant.now().minusSeconds(100), Instant.now().plusSeconds(10000))),
        UUID::randomUUID,
        Clock.systemUTC());
  }

  @Test
  void disabledByDefault() throws Exception {
    new ApplicationContextRunner()
        .withUserConfiguration(
            Class.forName("io.roomscanner.customer.event.adapters.in.kafka.SuggestionTransport"),
            Class.forName("io.roomscanner.customer.notification.DeliveryConfiguration"))
        .run(
            ctx -> {
              assertThat(ctx).doesNotHaveBean("suggestionRetry");
              assertThat(ctx).doesNotHaveBean(SuggestionReceiver.class);
            });
  }

  private enum Original {
    COMPLETED,
    RETRIED,
    UNANSWERED
  }

  @Test
  void replayAndRevoke() throws Exception {
    exercise(Original.COMPLETED);
  }

  @Test
  void delayedReplyAfterRetry() throws Exception {
    exercise(Original.RETRIED);
  }

  @Test
  void firstReplyAfterReplacement() throws Exception {
    exercise(Original.UNANSWERED);
  }

  private void exercise(Original original) throws Exception {
    delivered.set(null);
    var admin = new JdbcTemplate(local(""));
    var b = new EmbeddedKafkaKraftBroker(1, 1, REQUEST_TOPIC, REPLY_TOPIC);
    b.brokerProperty("auto.create.topics.enable", "false");
    try {
      admin.execute("CREATE SCHEMA " + schema + "_event");
      admin.execute("CREATE SCHEMA " + schema + "_inbox");
      b.afterPropertiesSet();
      runExchange(b, original);
    } finally {
      try {
        b.destroy();
      } finally {
        admin.execute("DROP SCHEMA IF EXISTS " + schema + "_event CASCADE");
        admin.execute("DROP SCHEMA IF EXISTS " + schema + "_inbox CASCADE");
      }
    }
  }

  @SuppressWarnings("unchecked")
  private void runExchange(EmbeddedKafkaKraftBroker b, Original original) throws Exception {
    try (var ctx =
            new SpringApplicationBuilder(EventServiceApplication.class, EventInboxTest.class)
                .web(WebApplicationType.NONE)
                .run(
                    "--spring.kafka.bootstrap-servers=" + b.getBrokersAsString(),
                    "--roomscanner.event.exchange.enabled=true",
                    "--roomscanner.event.exchange.inbox-enabled=true",
                    "--roomscanner.event.exchange.delay-ms=250",
                    "--spring.kafka.consumer.group-id=" + group,
                    "--spring.sql.init.mode=always",
                    "--spring.sql.init.schema-locations=classpath:db/event/V001__regional_event_administration.sql,classpath:db/event/V002__event_favourites.sql,classpath:db/event/V003__suggestion_publication.sql,classpath:db/event/V004__suggestion_exchange.sql");
        var offsets = Admin.create(Map.of("bootstrap.servers", b.getBrokersAsString()));
        var consumer =
            new KafkaConsumer<String, byte[]>(
                Map.of(
                    "bootstrap.servers",
                    b.getBrokersAsString(),
                    "group.id",
                    "ppfixture",
                    "auto.offset.reset",
                    "earliest"),
                new StringDeserializer(),
                new ByteArrayDeserializer())) {
      var db = ctx.getBean(DataSource.class);
      var sql = JdbcClient.create(db);
      var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
      var event = UUID.randomUUID();
      var fav = UUID.randomUUID();
      var zone = ZoneId.of("Asia/Seoul");
      var date = LocalDate.now(zone).plusDays(2);
      new JdbcEventStore(sql, tx)
          .insert(
              RegionalEvent.create(
                  event,
                  new RegionalEvent.Details(
                      "Festival",
                      "Seoul",
                      new RegionalEvent.Market("Seoul", "KR", "KR-SEL", zone),
                      date,
                      date.plusDays(2))));
      new JdbcEventFavouriteStore(sql, tx).save(user, event, fav, Instant.now()).orElseThrow();
      new JdbcSuggestionPlanner(sql, tx).planNext(Instant.now());
      consumer.subscribe(List.of(REQUEST_TOPIC));
      var req = awaitRequest(consumer, "initial favourite", Duration.ofSeconds(20));
      if (!req.key().equals(fav.toString())) throw new AssertionError();
      var body =
          """
          {"favoriteId":"%s","eventId":"%s","eventCity":"Seoul","eventCountry":"KR","eventCityCode":"KR-SEL","status":"SUCCESS","publishedAt":"%s","topProviders":[{"providerId":"01a1f640-bc00-7816-b49d-46440c8b3ace","accommodationProviderName":"Seoul Group","name":"Riverside","type":"HOTEL","pricePerNight":52,"overallRating":4.9,"availableRooms":6.0}]}
          """
              .formatted(fav, event, Instant.now());
      KafkaTemplate<String, byte[]> template = ctx.getBean(KafkaTemplate.class);
      var partition = new TopicPartition(REPLY_TOPIC, 0);
      var authority = ctx.getBean(EventFavouriteService.class);
      var restarted = new NotificationStore(pg, Clock.systemUTC(), authority::authorizesSuggestion);
      var receiver = new SuggestionReceiver(restarted, () -> true);
      var favourites = new JdbcEventFavouriteStore(sql, tx);
      var other = UUID.randomUUID();
      UUID previous = null;
      final byte[] bytes;
      var oldId = correlation(req);
      awaitSent(sql, fav, oldId);
      if (original == Original.RETRIED) {
        // Advance only the disposable job's deadline. The normal dispatcher must send the retry.
        assertThat(
                sql.sql(
                        "UPDATE regional_event_exchange SET retry_at=CURRENT_TIMESTAMP"
                            + " WHERE correlation_id=? AND received_body IS NULL"
                            + " AND completed_at IS NULL")
                    .param(oldId)
                    .update())
            .isOne();
        var retry = awaitRequest(consumer, "delayed reply retry", Duration.ofSeconds(15));
        assertThat(retry.offset()).isGreaterThan(req.offset());
        assertThat(retry.key()).isEqualTo(req.key());
        assertThat(correlation(retry)).isEqualTo(oldId);
        assertThat(retry.value()).isEqualTo(req.value());
        assertThat(delivered.get()).isNull();
        assertInvisible(restarted, user);
      }
      if (original != Original.UNANSWERED) {
        replay(template, req, body);

        org.awaitility.Awaitility.await()
            .atMost(Duration.ofSeconds(40))
            .untilAsserted(
                () -> {
                  assertThat(
                          sql.sql(
                                  "SELECT count(*) FROM regional_event_exchange WHERE"
                                      + " delivery_state='ACCEPTED'")
                              .query(Integer.class)
                              .single())
                      .isOne();
                  var checkpoint =
                      offsets
                          .listConsumerGroupOffsets(group)
                          .partitionsToOffsetAndMetadata()
                          .get(5, TimeUnit.SECONDS);
                  assertThat(checkpoint).containsKey(partition);
                  assertThat(checkpoint.get(partition).offset()).isEqualTo(2L);
                });
        bytes = delivered.get();
        assertThatThrownBy(() -> new SuggestionReceiver(store, () -> false).accept(bytes))
            .isInstanceOf(SecurityException.class);
        assertThat(receiver.accept(bytes)).isTrue();
        assertThat(
                pg.queryForObject(
                    "SELECT count(*) FROM notification_delivery WHERE in_inbox AND mail_state='NONE'",
                    Integer.class))
            .isOne();
        assertThat(restarted.inbox(UUID.randomUUID(), null, 10).items()).isEmpty();
        sql.sql("UPDATE regional_event SET description='Edited'").update();
        var items = restarted.inbox(user, null, 10).items();
        assertThat(items).hasSize(1);
        assertThat(items.getFirst().event().cityCode()).isEqualTo("KR-SEL");
        assertThat(items.getFirst().topProviders().getFirst().name()).isEqualTo("Riverside");
        previous = items.getFirst().notificationId();
        if (original == Original.RETRIED) {
          var hints = new ArrayList<Hint>();
          long cursor = restarted.push(user, 0, hints::add);
          restarted.push(user, cursor, hints::add);
          assertThat(hints).containsExactly(new Hint(previous, items.getFirst().type()));
          assertInvisible(restarted, other);
          assertThat(pg.queryForList("SELECT mail_state FROM notification_delivery", String.class))
              .containsExactly("NONE");
          return;
        }
        verifyExpiryDuringLookup(favourites, bytes);
      } else {
        bytes = null;
        assertThat(
                sql.sql(
                        "SELECT count(*) FROM regional_event_exchange WHERE correlation_id = ?"
                            + " AND received_body IS NULL AND completed_at IS NULL")
                    .param(oldId)
                    .query(Integer.class)
                    .single())
            .isOne();
      }
      favourites.remove(user, event);
      favourites.save(user, event, UUID.randomUUID(), Instant.now());
      new JdbcSuggestionPlanner(sql, tx).planNext(Instant.now());
      var next = awaitRequest(consumer, "replacement favourite", Duration.ofSeconds(15));
      assertThat(next.key()).isEqualTo(req.key());
      assertThat(correlation(next)).isNotEqualTo(oldId);
      awaitSent(sql, fav, correlation(next));
      if (original == Original.COMPLETED) {
        assertThat(receiver.accept(bytes)).isFalse();
        assertThat(restarted.inbox(user, null, 10).items()).isEmpty();
        restarted.push(
            user,
            0,
            hint -> {
              throw new AssertionError("Old suggestion visible after re-favourite");
            });
      }

      long lateOffset = original == Original.COMPLETED ? 4L : 2L;
      replay(template, req, body);
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(40))
          .untilAsserted(
              () -> {
                var positions =
                    offsets
                        .listConsumerGroupOffsets(group)
                        .partitionsToOffsetAndMetadata()
                        .get(5, TimeUnit.SECONDS);
                assertThat(positions).containsKey(partition);
                assertThat(positions.get(partition).offset()).isEqualTo(lateOffset);
              });
      if (original == Original.UNANSWERED) {
        assertBufferedWithoutIntent(sql, oldId);
        assertThat(delivered.get()).isNull();
        assertThat(pg.queryForObject("SELECT count(*) FROM notification_delivery", Integer.class))
            .isZero();
      }
      assertInvisible(restarted, user);
      assertInvisible(restarted, other);
      var empty =
          """
          {"favoriteId":"%s","eventId":"%s","eventCity":"Seoul","eventCountry":"KR","eventCityCode":"KR-SEL","status":"NO_AVAILABLE_PROVIDERS","publishedAt":"%s","topProviders":[]}
          """
              .formatted(next.key(), event, Instant.now());
      replay(template, next, empty);
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(40))
          .untilAsserted(
              () -> {
                var checkpoint =
                    offsets
                        .listConsumerGroupOffsets(group)
                        .partitionsToOffsetAndMetadata()
                        .get(5, TimeUnit.SECONDS);
                assertThat(checkpoint.get(partition).offset()).isEqualTo(lateOffset + 2);
                assertThat(restarted.inbox(user, null, 10).items()).hasSize(1);
              });
      var item = restarted.inbox(user, null, 10).items().getFirst();
      assertThat(item.notificationId()).isNotNull().isNotEqualTo(previous);
      assertThat(item.event().eventId()).isEqualTo(event);
      assertThat(item.event().cityCode()).isEqualTo("KR-SEL");
      assertThat(item.event().startDate()).isEqualTo(date);
      assertThat(item.topProviders()).isEmpty();
      var hints = new ArrayList<Hint>();
      long cursor = restarted.push(user, 0, hints::add);
      restarted.push(user, cursor, hints::add);
      assertThat(hints).containsExactly(new Hint(item.notificationId(), item.type()));
      assertInvisible(restarted, other);
      if (original == Original.UNANSWERED) assertBufferedWithoutIntent(sql, oldId);
      assertThat(pg.queryForList("SELECT mail_state FROM notification_delivery", String.class))
          .hasSize(original == Original.COMPLETED ? 2 : 1)
          .containsOnly("NONE");
    }
  }

  private static ConsumerRecord<String, byte[]> awaitRequest(
      Consumer<String, byte[]> consumer, String phase, Duration timeout) {
    long start = System.nanoTime();
    long remaining = timeout.toNanos();
    int emptyPolls = 0;
    while (remaining > 0) {
      var records =
          consumer.poll(Duration.ofNanos(Math.min(remaining, TimeUnit.SECONDS.toNanos(1))));
      if (!records.isEmpty()) {
        assertThat(records.count()).as("request count for %s", phase).isOne();
        return records.iterator().next();
      }
      emptyPolls++;
      remaining = timeout.toNanos() - (System.nanoTime() - start);
    }
    throw new AssertionError(
        "No Kafka request for %s on %s within %s (%d empty polls, assignment %s)"
            .formatted(phase, REQUEST_TOPIC, timeout, emptyPolls, consumer.assignment()));
  }

  private static UUID correlation(ConsumerRecord<String, byte[]> record) {
    return UUID.fromString(
        new String(
            record.headers().lastHeader("correlationId").value(),
            java.nio.charset.StandardCharsets.UTF_8));
  }

  private static void awaitSent(JdbcClient sql, UUID favourite, UUID id) {
    org.awaitility.Awaitility.await()
        .untilAsserted(
            () ->
                assertThat(
                        sql.sql(
                                "SELECT favourite_id FROM regional_event_suggestion_job"
                                    + " WHERE correlation_id = ? AND status = 'SENT' AND published_at IS NOT NULL")
                            .param(id)
                            .query(UUID.class)
                            .optional())
                    .contains(favourite));
  }

  private static void assertBufferedWithoutIntent(JdbcClient sql, UUID id) {
    assertThat(
            sql.sql(
                    "SELECT count(*) FROM regional_event_exchange WHERE correlation_id = ?"
                        + " AND received_body IS NOT NULL AND delivery_state IS NULL"
                        + " AND recipient_id IS NULL AND delivery_body IS NULL")
                .param(id)
                .query(Integer.class)
                .single())
        .isOne();
  }

  private static void assertInvisible(NotificationStore inbox, UUID recipient) {
    assertThat(inbox.inbox(recipient, null, 10).items()).isEmpty();
    var hints = new ArrayList<Hint>();
    inbox.push(recipient, 0, hints::add);
    assertThat(hints).isEmpty();
  }

  private void replay(
      KafkaTemplate<String, byte[]> template, ConsumerRecord<String, byte[]> request, String body)
      throws Exception {
    for (int i = 0; i < 2; i++) {
      var reply =
          new ProducerRecord<String, byte[]>(
              REPLY_TOPIC, request.key(), body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      reply.headers().add(request.headers().lastHeader("correlationId"));
      template.send(reply).get(10, TimeUnit.SECONDS);
    }
  }

  private void verifyExpiryDuringLookup(JdbcEventFavouriteStore favourites, byte[] bytes) {
    var expiry = Instant.now().plusSeconds(1);
    for (long offset : new long[] {-1, 0, 1}) {
      var start = expiry.minusMillis(2);
      var now = new AtomicReference<>(start);
      Clock clock = org.mockito.Mockito.mock(Clock.class);
      org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> now.get());
      var authority =
          new EventFavouriteService(
              favourites,
              customer -> {
                assertThat(now.get()).isEqualTo(start);
                now.set(expiry.plusMillis(offset));
                return Optional.of(
                    new EventFavouriteService.PremiumPeriod(start.minusSeconds(60), expiry));
              },
              UUID::randomUUID,
              clock);
      var notifications =
          new NotificationStore(pg, Clock.systemUTC(), authority::authorizesSuggestion);
      boolean active = offset < 0;
      assertThat(new SuggestionReceiver(notifications, () -> true).accept(bytes)).isEqualTo(active);
      now.set(start);
      assertThat(notifications.inbox(user, null, 10).items()).hasSize(active ? 1 : 0);
      now.set(start);
      var hints = new ArrayList<Object>();
      notifications.push(user, 0, hints::add);
      assertThat(hints).hasSize(active ? 1 : 0);
    }
  }
}
