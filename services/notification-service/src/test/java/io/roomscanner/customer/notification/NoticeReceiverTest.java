package io.roomscanner.customer.notification;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.notification.adapters.in.NoticeReceiver;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Item;
import io.roomscanner.customer.notification.application.Delivery.Kind;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;

class NoticeReceiverTest {
  private final UUID customer = UUID.randomUUID();
  private final UUID booking = UUID.randomUUID();
  private final JdbcTemplate db = new JdbcTemplate(migrated());
  private final NotificationStore store =
      new NotificationStore(db, Clock.systemUTC(), (recipient, event, correlation) -> false);
  private final NoticeReceiver receiver = new NoticeReceiver(store);

  static DataSource migrated() {
    var source =
        new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    new ResourceDatabasePopulator(
            new ClassPathResource("db/migration/V1__notification_delivery.sql"),
            new ClassPathResource("db/migration/V2__recipient_order.sql"))
        .execute(source);
    return source;
  }

  private String notice(UUID intent, String kind, String extra) {
    return "{\"version\":1,\"intentId\":\"%s\",\"recipient\":\"%s\",\"kind\":\"%s\"%s}"
        .formatted(intent, customer, kind, extra);
  }

  private String aboutBooking(UUID intent, String kind) {
    return notice(intent, kind, ",\"bookingId\":\"" + booking + "\"");
  }

  private void receive(String message) {
    receiver.receive(message.getBytes(UTF_8));
  }

  private List<Item> inbox(UUID recipient) {
    return store.inbox(recipient, null, 10).items();
  }

  @Test
  void eachNoticeAppearsOnceInItsOwnersInbox() {
    var confirmed = aboutBooking(UUID.randomUUID(), "BOOKING_CONFIRMED");
    receive(confirmed);
    receive(confirmed);
    receive(aboutBooking(UUID.randomUUID(), "BOOKING_CANCELLED"));
    receive(aboutBooking(UUID.randomUUID(), "REFUND_COMPLETED"));
    receive(notice(UUID.randomUUID(), "MEMBERSHIP_EXPIRED", ""));

    assertThat(inbox(customer))
        .extracting(Item::type)
        .containsExactly(
            Kind.MEMBERSHIP_EXPIRED,
            Kind.REFUND_COMPLETED,
            Kind.BOOKING_CANCELLED,
            Kind.BOOKING_CONFIRMED);
    assertThat(inbox(customer).getLast().bookingId()).isEqualTo(booking);
    assertThat(inbox(UUID.randomUUID())).isEmpty();
  }

  @Test
  void aMessageCommerceMayNotSendIsRefused() {
    var id = UUID.randomUUID();
    receive(aboutBooking(id, "BOOKING_CONFIRMED"));
    for (var refused :
        List.of(
            "not json",
            "null",
            notice(UUID.randomUUID(), "BOOKING_CONFIRMED", ""),
            aboutBooking(UUID.randomUUID(), "ACTIVATION"),
            notice(UUID.randomUUID(), "ACTIVATION", ""),
            notice(UUID.randomUUID(), "MEMBERSHIP_EXPIRED", ",\"email\":\"a@example.com\""),
            notice(UUID.randomUUID(), "MEMBERSHIP_EXPIRED", "").replace(":1,", ":2,"),
            aboutBooking(id, "BOOKING_CANCELLED")))
      assertThatThrownBy(() -> receive(refused))
          .as(refused)
          .isInstanceOf(IllegalArgumentException.class);

    assertThat(inbox(customer)).hasSize(1);
  }

  @Test
  void theLinkIsOffByDefaultAndNeedsASecureBroker() {
    var app =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(DeliveryConfiguration.class, NoticeKafkaConfiguration.class)
            .withBean(JdbcTemplate.class, () -> db)
            .withPropertyValues(
                "notification.delivery.enabled=true", "spring.kafka.listener.auto-startup=false");
    app.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).doesNotHaveBean(NoticeReceiver.class);
        });
    var on = app.withPropertyValues("notification.notices.enabled=true");
    on.run(context -> assertThat(context).hasFailed());
    on.withPropertyValues("spring.kafka.properties.security.protocol=SASL_SSL")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(
                      context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers())
                  .singleElement()
                  .satisfies(
                      container -> {
                        assertThat(container.getContainerProperties().getTopics())
                            .containsExactly("roomscanner.cp.commerce.notice");
                        assertThat(container.getGroupId())
                            .isEqualTo("roomscanner.cp.notification.notice");
                        assertThat(
                                ((AbstractMessageListenerContainer<?, ?>) container)
                                    .getCommonErrorHandler())
                            .isInstanceOf(DefaultErrorHandler.class);
                      });
            });
  }

  @Test
  @SuppressWarnings("unchecked")
  void onlyARefusedMessageIsSetAsideAndAnOutageIsRetried() {
    KafkaTemplate<String, byte[]> template = mock(KafkaTemplate.class);
    when(template.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.completedFuture(null));
    var container = mock(MessageListenerContainer.class);
    when(container.isRunning()).thenReturn(true);
    var handler = NoticeKafkaConfiguration.setAsideRefused(template);
    var message = new ConsumerRecord<>("roomscanner.cp.commerce.notice", 0, 0, "key", new byte[0]);
    List<ConsumerRecord<?, ?>> messages = List.of(message);

    assertThatThrownBy(
            () ->
                handler.handleRemaining(
                    new ListenerExecutionFailedException(
                        "failed", new DataAccessResourceFailureException("database down")),
                    messages,
                    mock(Consumer.class),
                    container))
        .hasMessageContaining("not yet recovered");
    verify(template, never()).send(any(ProducerRecord.class));

    handler.handleRemaining(
        new ListenerExecutionFailedException("failed", new IllegalArgumentException("refused")),
        messages,
        mock(Consumer.class),
        container);
    verify(template).send(any(ProducerRecord.class));
  }
}
