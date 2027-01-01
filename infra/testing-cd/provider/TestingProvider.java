package io.roomscanner.customer.discovery.fixtures;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

/** Testing-only launcher for the synthetic Provider Portal and PMS. No HTTP or Discovery server. */
@EnableConfigurationProperties(KafkaProperties.class)
@Import({FixtureProviderPortalConfiguration.class, FixturePmsConfiguration.class})
public class TestingProvider {
  @Bean
  static BeanFactoryPostProcessor providerModeGuard(Environment env) {
    return ignored -> {
      var mode = env.getProperty("fixture.provider.mode", "offline");
      if (!"offline".equals(mode) && !"paired".equals(mode)) {
        throw new IllegalStateException("Invalid PP fixture mode");
      }
      if ("paired".equals(mode)) {
        for (String flag :
            new String[] {
              "fixture.bookings",
              "fixture.events",
              "fixture.payouts",
              "fixture.pp-usd-quote-cutover"
            }) {
          if (!"false".equalsIgnoreCase(env.getProperty(flag, "false"))) {
            throw new IllegalStateException("Paired PP mode cannot enable a PP fixture feature");
          }
        }
      }
    };
  }

  public static void main(String[] args) {
    new SpringApplicationBuilder(TestingProvider.class)
        .web(WebApplicationType.NONE)
        .properties("discovery.catalogue.enabled=true")
        .run(args);
  }
}
