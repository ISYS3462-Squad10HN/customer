package io.roomscanner.customer.commerce.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.adapters.out.ProviderQuoteAdapter;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import io.roomscanner.customer.commerce.application.OwnerQuotes;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.BackOffExecution;

class ProviderKafkaConfigurationTest {
  private final ApplicationContextRunner app =
      new ApplicationContextRunner()
          .withPropertyValues("spring.profiles.active=commerce,commerce-demo")
          .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
          .withUserConfiguration(ProviderKafkaConfiguration.class, ProviderQuoteAdapter.class)
          .withBean(RoomListing.class, () -> new RoomListing("http://localhost"))
          .withBean(Clock.class, Clock::systemUTC)
          .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
          .withBean(TransactionTemplate.class, () -> mock(TransactionTemplate.class))
          .withBean(OwnerDecisionService.class, () -> mock(OwnerDecisionService.class))
          // Beans only. The real broker check covers the listeners.
          .withPropertyValues("spring.kafka.listener.auto-startup=false");

  private ApplicationContextRunner enabled() {
    return app.withPropertyValues(
        "commerce.provider.kafka.enabled=true",
        "commerce.provider.kafka.quote-reply-group=roomscanner.cp.commerce.quote-1",
        "spring.kafka.properties.security.protocol=SASL_SSL");
  }

  @Test
  void theSimulatedOwnerAnswersUnlessThePartnerLinkIsEnabled() {
    app.run(
        context -> {
          assertThat(context).hasSingleBean(ProviderQuoteAdapter.class);
          assertThat(context).doesNotHaveBean(ProviderBookingDispatcher.class);
        });
  }

  @Test
  void enablingThePartnerLinkReplacesTheSimulatedOwnerAndKeepsTheLocalTemplate() {
    enabled()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(OwnerQuotes.class))
                  .isInstanceOf(ProviderQuoteExchange.class);
              assertThat(context).hasSingleBean(ProviderBookingDispatcher.class);
              assertThat(context).hasSingleBean(KafkaTemplate.class);
              var assignment = context.getBean(ProviderQuoteAssignment.class);
              var replies =
                  context.getBean(
                      "providerQuoteReplies", ConcurrentKafkaListenerContainerFactory.class);
              assertThat(replies.getContainerProperties().getConsumerRebalanceListener())
                  .isSameAs(assignment);
              assertThat(replies.getRecordInterceptor()).isSameAs(assignment);
              assertThat(assignment.ready()).isFalse();
            });
  }

  @Test
  void theLocalRelayListenerLeavesTheQuoteAssignmentAlone() {
    enabled()
        .run(
            context -> {
              assertThat(rebalanceListener(context.getBean("providerQuoteReplies")))
                  .isInstanceOf(ProviderQuoteAssignment.class);
              // Shared, the relay's own assignment would clear it and every quote would fail.
              assertThat(rebalanceListener(context.getBean("kafkaListenerContainerFactory")))
                  .isNull();
            });
  }

  private static Object rebalanceListener(Object factory) {
    return ((ConcurrentKafkaListenerContainerFactory<?, ?>) factory)
        .getContainerProperties()
        .getConsumerRebalanceListener();
  }

  @Test
  void aStalledProviderDispatchDoesNotStarveLocalPaymentRecovery() {
    enabled()
        .run(
            context -> {
              var provider = context.getBean("providerBookingScheduler", TaskScheduler.class);
              var recovery = context.getBean("taskScheduler", TaskScheduler.class);
              assertThat(provider).isNotSameAs(recovery);
              var entered = new CountDownLatch(1);
              var release = new CountDownLatch(1);
              var local = new CountDownLatch(1);
              provider.schedule(
                  () -> {
                    entered.countDown();
                    try {
                      release.await();
                    } catch (InterruptedException interrupted) {
                      Thread.currentThread().interrupt();
                    }
                  },
                  Instant.now());
              try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                recovery.schedule(local::countDown, Instant.now());
                assertThat(local.await(5, TimeUnit.SECONDS)).isTrue();
              } finally {
                release.countDown();
              }
            });
  }

  @Test
  void anInsecureOrIncompleteLinkStopsStartup() {
    Map.of(
            "spring.kafka.properties.security.protocol=PLAINTEXT", "authenticated TLS",
            "spring.kafka.properties.ssl.endpoint.identification.algorithm=", "authenticated TLS",
            "commerce.provider.kafka.quote-reply-group=", "unique to each running instance")
        .forEach(
            (wrong, reason) ->
                enabled()
                    .withPropertyValues(wrong)
                    .run(
                        context ->
                            assertThat(context.getStartupFailure())
                                .rootCause()
                                .hasMessageContaining(reason)));
  }

  @Test
  @SuppressWarnings("unchecked")
  void onlyAnUnusableMessageGoesStraightToItsDeadLetterTopic() {
    KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
    when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
    var message = new ConsumerRecord<>(ProviderMessages.OUTCOME, 1, 7, "order", new byte[] {1, 2});

    assertThat(handled(kafka, message, new IllegalStateException("database down"))).isFalse();
    verify(kafka, never()).send(any(ProducerRecord.class));

    assertThat(handled(kafka, message, new IllegalArgumentException("bad"))).isTrue();
    ArgumentCaptor<ProducerRecord<String, byte[]>> dead =
        ArgumentCaptor.forClass(ProducerRecord.class);
    verify(kafka).send(dead.capture());
    assertThat(dead.getValue().topic()).isEqualTo("rs.pp.cp.booking-outcome.dlq");
    assertThat(dead.getValue().key()).isEqualTo("order");
    assertThat(dead.getValue().value()).containsExactly(1, 2);
  }

  @Test
  void aDatabaseOutageIsRetriedUntilItEndsButOtherFailuresAreNot() {
    var outage = new CannotGetJdbcConnectionException("down");
    assertThat(retriesOf(new ListenerExecutionFailedException("failed", outage))).isEqualTo(100);
    assertThat(retriesOf(new CannotCreateTransactionException("down", outage))).isEqualTo(100);
    assertThat(retriesOf(new IllegalStateException("bug"))).isEqualTo(6);
  }

  /** Counts retries, stopping at 100. Each wait must leave the consumer time to poll. */
  private static int retriesOf(Exception why) {
    var waits = ProviderKafkaConfiguration.retries(why).start();
    for (int retries = 0; retries < 100; retries++) {
      long wait = waits.nextBackOff();
      if (wait == BackOffExecution.STOP) return retries;
      assertThat(wait).isBetween(1L, 10_000L);
    }
    return 100;
  }

  private static boolean handled(
      KafkaTemplate<String, byte[]> kafka, ConsumerRecord<String, byte[]> message, Exception why) {
    return ProviderKafkaConfiguration.deadLetters(kafka)
        .handleOne(
            new ListenerExecutionFailedException("failed", why),
            message,
            mock(Consumer.class),
            mock(MessageListenerContainer.class));
  }
}
