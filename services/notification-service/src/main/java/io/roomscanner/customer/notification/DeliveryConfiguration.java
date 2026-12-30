package io.roomscanner.customer.notification;

import io.roomscanner.customer.notification.adapters.in.SuggestionReceiver;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Eligibility;
import io.roomscanner.customer.notification.application.Delivery.EligibilityUnavailable;
import io.roomscanner.customer.notification.application.Delivery.Relay;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.delivery.enabled", havingValue = "true")
@EnableScheduling
class DeliveryConfiguration {
  @Bean
  @ConditionalOnProperty(name = "notification.suggestions.enabled", havingValue = "true")
  SuggestionReceiver suggestionReceiver(
      NotificationStore store, SuggestionReceiver.EventSource source) {
    return new SuggestionReceiver(store, source);
  }

  @Bean
  NotificationStore notificationStore(JdbcTemplate jdbc, @Nullable Eligibility eligibility) {
    // Do not start a consumer or a worker against an unmigrated database.
    jdbc.execute("SELECT recipient FROM notification_recipient_lock WHERE false");
    jdbc.execute(
        "SELECT"
            + " seq,notification_id,recipient,intent_id,kind,payload,created_at,in_inbox,is_read,mail_state,attempts,retry_at"
            + " FROM notification_delivery WHERE false");
    // Only event suggestions need this check. Without one they stay unavailable.
    Eligibility checked =
        eligibility != null
            ? eligibility
            : (recipient, event, correlation) -> {
              throw new EligibilityUnavailable();
            };
    return new NotificationStore(jdbc, Clock.systemUTC(), checked);
  }

  @Bean
  @ConditionalOnProperty(name = "notification.mail.enabled", havingValue = "true")
  MailWorker mailWorker(NotificationStore store, Relay relay) {
    return new MailWorker(store, relay);
  }

  record MailWorker(NotificationStore store, Relay relay) {
    @Scheduled(fixedDelay = 10000)
    public void send() {
      store.deliverDue(relay);
    }
  }
}
