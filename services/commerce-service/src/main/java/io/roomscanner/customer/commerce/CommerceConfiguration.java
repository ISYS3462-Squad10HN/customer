package io.roomscanner.customer.commerce;

import io.roomscanner.customer.commerce.application.OwnerQuotes;
import java.time.Clock;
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

  /**
   * Without a provider to ask there is no price, so no booking can start and no card is charged.
   */
  @Bean
  @Profile("!commerce-demo")
  OwnerQuotes closedQuotes() {
    return (stay, premium, repriced) -> {
      throw new CommerceError(
          503, "SERVICE_UNAVAILABLE", "The owner could not verify this price. Try again.");
    };
  }
}
