package io.roomscanner.customer.event.adapters.in.kafka;

import io.roomscanner.customer.event.adapters.out.kafka.EventSuggestionRequestAdapter;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcSuggestionJobs;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange;
import io.roomscanner.customer.event.application.SuggestionInbox;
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
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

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
    replies = new EventSuggestionReplyAdapter(jobs::buffer);
  }

  @Bean
  @ConditionalOnProperty(name = "roomscanner.event.exchange.inbox-enabled", havingValue = "true")
  InboxWorker inboxWorker(SuggestionInbox inbox) {
    return new InboxWorker(jobs, inbox);
  }

  record InboxWorker(JdbcSuggestionJobs jobs, SuggestionInbox inbox) {
    @Scheduled(fixedDelayString = "${roomscanner.event.exchange.delay-ms:1000}")
    public void forward() {
      jobs.deliverNext(inbox);
    }
  }

  // On persistence failure stop without committing the failed record. Resume after DB recovery.
  @Bean
  static org.springframework.kafka.listener.CommonContainerStoppingErrorHandler suggestionRetry() {
    return new org.springframework.kafka.listener.CommonContainerStoppingErrorHandler();
  }

  @Scheduled(fixedDelayString = "${roomscanner.event.exchange.delay-ms:1000}")
  void processReply() {
    jobs.processReply();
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
