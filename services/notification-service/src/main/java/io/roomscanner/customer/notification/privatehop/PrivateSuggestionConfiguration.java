package io.roomscanner.customer.notification.privatehop;

import io.roomscanner.customer.engagement.tls.MutualTls;
import io.roomscanner.customer.notification.adapters.in.SuggestionReceiver;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.Eligibility;
import io.roomscanner.customer.notification.application.Delivery.EligibilityUnavailable;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Only the authenticated Event workload can submit suggestions to the private listener. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.private-engagement.enabled", havingValue = "true")
class PrivateSuggestionConfiguration {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private static final Duration ELIGIBILITY_TIMEOUT = Duration.ofSeconds(1);
  private static final URI EVENT =
      URI.create("https://event-suggestion-private:8444/v1/eligibility");

  record EligibilityQuery(UUID recipient, UUID eventId, UUID correlationId) {}

  record Decision(Boolean eligible) {}

  record Acceptance(boolean accepted) {}

  @Bean
  MutualTls privateEngagementTls(
      @Value("${ENGAGEMENT_TLS_KEY_STORE}") String keyStore,
      @Value("${ENGAGEMENT_TLS_KEY_PASSWORD}") String keyPassword,
      @Value("${ENGAGEMENT_TLS_TRUST_BUNDLE}") String trustBundle) {
    return MutualTls.load(Path.of(keyStore), keyPassword, Path.of(trustBundle));
  }

  @Bean
  Eligibility privateSuggestionEligibility(MutualTls tls) {
    return (recipient, event, correlation) -> {
      try {
        var result =
            JSON.readValue(
                tls.post(
                    EVENT,
                    "urn:roomscanner:service:event",
                    JSON.writeValueAsBytes(new EligibilityQuery(recipient, event, correlation)),
                    ELIGIBILITY_TIMEOUT),
                Decision.class);
        if (result == null || result.eligible() == null) throw new MutualTls.Unavailable();
        return result.eligible();
      } catch (RuntimeException unavailable) {
        throw new EligibilityUnavailable();
      }
    };
  }

  @Bean(destroyMethod = "close")
  MutualTls.Server privateSuggestionListener(MutualTls tls, NotificationStore store) {
    // This handler is reachable only after MutualTls verifies the Event workload identity.
    var receiver = new SuggestionReceiver(store, () -> true);
    return tls.listen(
        new InetSocketAddress("notification-suggestion-private", 8444),
        "urn:roomscanner:service:event",
        "/v1/suggestions",
        body -> JSON.writeValueAsBytes(new Acceptance(receiver.accept(body))));
  }
}
