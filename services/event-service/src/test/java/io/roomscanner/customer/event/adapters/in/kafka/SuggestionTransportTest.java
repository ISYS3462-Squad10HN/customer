package io.roomscanner.customer.event.adapters.in.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.event.adapters.out.kafka.EventSuggestionRequestAdapter;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventFavouriteStore;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventStore;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcSuggestionPlanner;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class SuggestionTransportTest {
  @Test
  @SuppressWarnings("unchecked")
  void failedSendKeepsTheCorrelationAndDuplicateRepliesReachTheInboxOnce() {
    var db =
        new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("db/event/V001__regional_event_administration.sql")
            .addScript("db/event/V002__event_favourites.sql")
            .addScript("db/event/V003__suggestion_publication.sql")
            .addScript("db/event/V004__suggestion_exchange.sql")
            .build();
    try {
      var sql = JdbcClient.create(db);
      var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
      var customer = UUID.randomUUID();
      var event = UUID.randomUUID();
      var fav = UUID.randomUUID();
      var now = Instant.now().minusSeconds(5);
      var zone = ZoneId.of("Asia/Seoul");
      var start = now.atZone(zone).toLocalDate().plusDays(2);
      var market = new RegionalEvent.Market("Seoul", "KR", "KR-SEL", zone);
      new JdbcEventStore(sql, tx)
          .insert(
              RegionalEvent.create(
                  event,
                  new RegionalEvent.Details(
                      "Festival", "Seoul", market, start, start.plusDays(2))));
      var store = new JdbcEventFavouriteStore(sql, tx);
      store.save(customer, event, fav, now).orElseThrow();
      new JdbcSuggestionPlanner(sql, tx).planNext(now);
      var favourites =
          new EventFavouriteService(
              store,
              id ->
                  Optional.of(
                      new EventFavouriteService.PremiumPeriod(
                          now.minusSeconds(1), now.plusSeconds(864000))),
              UUID::randomUUID,
              Clock.systemUTC());
      KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
      var requests = new ArrayList<ProducerRecord<String, byte[]>>();
      when(kafka.send(any(ProducerRecord.class)))
          .thenAnswer(
              call -> {
                requests.add(call.getArgument(0));
                return requests.size() == 1
                    ? CompletableFuture.failedFuture(new IllegalStateException("broker detail"))
                    : CompletableFuture.completedFuture(null);
              });
      var transport = new SuggestionTransport(db, favourites, kafka);
      assertThat(SuggestionTransport.suggestionRetry())
          .isInstanceOf(
              org.springframework.kafka.listener.CommonContainerStoppingErrorHandler.class);
      assertThatThrownBy(transport::dispatch)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Suggestion publication unconfirmed");
      assertThat(
              sql.sql("SELECT status FROM regional_event_suggestion_job")
                  .query(String.class)
                  .single())
          .isEqualTo("SCHEDULED");
      sql.sql("UPDATE regional_event_exchange SET retry_at=:now")
          .param("now", now.atOffset(java.time.ZoneOffset.UTC))
          .update();
      transport.dispatch();
      assertThat(requests).hasSize(2);
      var request = requests.getLast();
      assertThat(request.topic()).isEqualTo(EventSuggestionRequestAdapter.REQUEST_TOPIC);
      assertThat(request.key()).isEqualTo(fav.toString());
      assertThat(request.value()).isEqualTo(requests.getFirst().value());
      var correlation = request.headers().lastHeader("correlationId");
      assertThat(correlation.value())
          .isEqualTo(requests.getFirst().headers().lastHeader("correlationId").value());
      var body =
          """
          {"favoriteId":"%s","eventId":"%s","eventCity":"Seoul","eventCountry":"KR","eventCityCode":"KR-SEL","status":"NO_AVAILABLE_PROVIDERS","publishedAt":"%s","topProviders":[]}
          """
              .formatted(fav, event, Instant.now());
      var reply =
          new ConsumerRecord<>(
              ProviderSuggestionExchange.REPLY_TOPIC,
              0,
              1L,
              request.key(),
              body.getBytes(StandardCharsets.UTF_8));
      reply.headers().add(correlation);
      transport.receive(reply);
      transport.receive(reply);
      transport.processReply();
      var deliveries = new ArrayList<String>();
      var worker =
          transport.inboxWorker(bytes -> deliveries.add(new String(bytes, StandardCharsets.UTF_8)));
      worker.forward();
      worker.forward();
      assertThat(deliveries)
          .singleElement()
          .asString()
          .contains(
              customer.toString(),
              "KR-SEL",
              new String(correlation.value(), StandardCharsets.UTF_8));
    } finally {
      db.shutdown();
    }
  }
}
