package io.roomscanner.customer.discovery.fixtures;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Import;

/** Testing-only launcher for the provider listener from PR #375. No HTTP or Discovery server. */
@EnableConfigurationProperties(KafkaProperties.class)
@Import(FixtureProviderPortalConfiguration.class)
public class TestingProvider {
  public static void main(String[] args) {
    new SpringApplicationBuilder(TestingProvider.class)
        .web(WebApplicationType.NONE)
        .properties("discovery.catalogue.enabled=true")
        .run(args);
  }
}
