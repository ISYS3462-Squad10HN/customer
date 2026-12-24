package io.roomscanner.customer.event.adapters.in.kafka;

import io.roomscanner.customer.event.adapters.out.kafka.EventSuggestionRequestAdapter;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcSuggestionJobs;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import java.time.Clock;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "roomscanner.event.exchange.enabled", havingValue = "true")
class SuggestionTransport {
  private final JdbcSuggestionJobs jobs;
  private final KafkaTemplate<String, byte[]> kafka;
  private final EventSuggestionRequestAdapter requests = new EventSuggestionRequestAdapter();
  private final EventSuggestionReplyAdapter replies;

  SuggestionTransport(
      DataSource db, EventFavouriteService favourites, KafkaTemplate<String, byte[]> kafka) {
    this.kafka = kafka;
    jobs =
        new JdbcSuggestionJobs(
            JdbcClient.create(db),
            new TransactionTemplate(new DataSourceTransactionManager(db)),
            favourites,
            Clock.systemUTC());
    replies = new EventSuggestionReplyAdapter(new ProviderSuggestionExchange(jobs, favourites));
  }

  // Invalid and stale records return normally. A transient failure must not advance the offset.
  @Bean
  static DefaultErrorHandler suggestionRetry() {
    return new DefaultErrorHandler(new FixedBackOff(5000, FixedBackOff.UNLIMITED_ATTEMPTS));
  }

  @KafkaListener(
      id = "event-suggestion-replies",
      idIsGroup = false,
      groupId = "${spring.kafka.consumer.group-id:roomscanner.cp.event.suggestions}",
      topics = ProviderSuggestionExchange.REPLY_TOPIC)
  void receive(ConsumerRecord<String, byte[]> record) {
    replies.accept(record);
  }

  @Scheduled(fixedDelayString = "${roomscanner.event.exchange.delay-ms:1000}")
  void dispatch() {
    jobs.dispatchNext(
        request -> {
          try {
            kafka.send(requests.outbound(request)).get(10, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Suggestion publication interrupted");
          } catch (TimeoutException | ExecutionException uncertain) {
            throw new IllegalStateException("Suggestion publication unconfirmed");
          }
        });
  }
}
