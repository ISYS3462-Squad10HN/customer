package io.roomscanner.customer.event.adapters.privatehop;

import io.roomscanner.customer.engagement.tls.MutualTls;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.SuggestionInbox;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Optional private Event/Inbox transport. No browser route exposes these operations. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.event.private-engagement.enabled", havingValue = "true")
class PrivateSuggestionConfiguration {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private static final URI INBOX =
      URI.create("https://notification-suggestion-private:8444/v1/suggestions");

  record Acceptance(Boolean accepted) {}

  record Eligibility(UUID recipient, UUID eventId, UUID correlationId) {}

  record Decision(boolean eligible) {}

  @Bean
  MutualTls privateEngagementTls(
      @Value("${ENGAGEMENT_TLS_KEY_STORE}") String keyStore,
      @Value("${ENGAGEMENT_TLS_KEY_PASSWORD}") String keyPassword,
      @Value("${ENGAGEMENT_TLS_TRUST_BUNDLE}") String trustBundle) {
    return MutualTls.load(Path.of(keyStore), keyPassword, Path.of(trustBundle));
  }

  @Bean
  SuggestionInbox privateSuggestionInbox(MutualTls tls) {
    return body -> {
      var result =
          JSON.readValue(
              tls.post(INBOX, "urn:roomscanner:service:notification", body), Acceptance.class);
      if (result == null || result.accepted() == null) throw new MutualTls.Unavailable();
      return result.accepted();
    };
  }

  @Bean(destroyMethod = "close")
  MutualTls.Server privateEligibilityListener(MutualTls tls, EventFavouriteService favourites) {
    return tls.listen(
        new InetSocketAddress("event-suggestion-private", 8444),
        "urn:roomscanner:service:notification",
        "/v1/eligibility",
        body -> eligibility(favourites, body));
  }

  static byte[] eligibility(EventFavouriteService favourites, byte[] body) {
    Eligibility query = JSON.readValue(body, Eligibility.class);
    if (query == null
        || query.recipient() == null
        || query.eventId() == null
        || query.correlationId() == null)
      throw new IllegalArgumentException("Invalid eligibility query");
    return JSON.writeValueAsBytes(
        new Decision(
            favourites.authorizesSuggestion(
                query.recipient(), query.eventId(), query.correlationId())));
  }
}
