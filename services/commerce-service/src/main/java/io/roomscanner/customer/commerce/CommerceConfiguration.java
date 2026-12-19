package io.roomscanner.customer.commerce;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@Profile("commerce-demo")
@EnableScheduling
class CommerceConfiguration {
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
