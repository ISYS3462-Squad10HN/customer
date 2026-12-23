package io.roomscanner.customer.commerce;

import io.roomscanner.customer.commerce.application.OwnerQuotes;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@Profile("commerce")
@EnableScheduling
class CommerceConfiguration {
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  /** Without a provider to ask there is no price, so no booking can start. */
  @Bean
  @Profile("!commerce-demo")
  @ConditionalOnProperty(
      name = "commerce.provider.kafka.enabled",
      havingValue = "false",
      matchIfMissing = true)
  OwnerQuotes closedQuotes() {
    return ask -> {
      throw new CommerceError(
          503, "SERVICE_UNAVAILABLE", "The owner could not verify this price. Try again.");
    };
  }
}
