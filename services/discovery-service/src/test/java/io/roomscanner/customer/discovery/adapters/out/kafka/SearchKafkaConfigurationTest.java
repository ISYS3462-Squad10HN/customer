package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.discovery.application.SearchProviders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;

class SearchKafkaConfigurationTest {
  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
          .withUserConfiguration(SearchKafkaConfiguration.class)
          .withInitializer(
              ctx ->
                  ctx.getBeanFactory()
                      .addBeanPostProcessor(
                          new BeanPostProcessor() {
                            @Override
                            public Object postProcessBeforeInitialization(
                                Object bean, String name) {
                              if (bean
                                  instanceof ConcurrentKafkaListenerContainerFactory<?, ?> factory)
                                factory.setAutoStartup(false);
                              return bean;
                            }
                          }));

  @Test
  void defaultDoesNotStartPartnerTraffic() {
    context.run(SearchKafkaConfigurationTest::assertNoPartnerTraffic);
    context
        .withPropertyValues(
            "fixture.provider.mode=offline",
            "fixture.bookings=true",
            "fixture.events=true",
            "fixture.payouts=true",
            "fixture.pms-bookings=true",
            "discovery.catalogue.testing-markets=true")
        .run(SearchKafkaConfigurationTest::assertNoPartnerTraffic);
  }

  private static void assertNoPartnerTraffic(
      org.springframework.boot.test.context.assertj.AssertableApplicationContext ctx) {
    assertThat(ctx)
        .hasNotFailed()
        .doesNotHaveBean(ProviderCatalogue.class)
        .doesNotHaveBean(ProviderRooms.class)
        .doesNotHaveBean(PmsGateway.class)
        .doesNotHaveBean(SearchProviders.FullText.class)
        .doesNotHaveBean(SearchExchange.class)
        .doesNotHaveBean("discoveryReplyTopics");
  }

  @ParameterizedTest
  @ValueSource(strings = {"enabled", "rooms", "pms", "full-text"})
  void eachPartnerSwitchWiresOnlyItsAdapterAndReplyTopics(String flag) {
    String[] replies =
        switch (flag) {
          case "enabled", "full-text" -> new String[] {SearchExchange.REPLY};
          case "rooms" -> new String[] {SearchExchange.ROOM_REPLY};
          case "pms" ->
              new String[] {
                "pms.search.cities.response",
                "pms.search.providers.response",
                "pms.search.rooms.response"
              };
          default -> throw new IllegalArgumentException(flag);
        };
    context
        .withPropertyValues(
            "discovery.catalogue." + flag + "=true",
            "discovery.catalogue.reply-group=roomscanner.cp.discovery.test",
            "spring.kafka.properties[security.protocol]=SASL_SSL")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed().hasSingleBean(SearchExchange.class);
              assertThat(ctx.getBeanNamesForType(ProviderCatalogue.class))
                  .hasSize(flag.equals("enabled") ? 1 : 0);
              assertThat(ctx.getBeanNamesForType(ProviderRooms.class))
                  .hasSize(flag.equals("rooms") ? 1 : 0);
              assertThat(ctx.getBeanNamesForType(PmsGateway.class))
                  .hasSize(flag.equals("pms") ? 1 : 0);
              assertThat(ctx.getBeanNamesForType(SearchProviders.FullText.class))
                  .hasSize(flag.equals("full-text") ? 1 : 0);
              assertThat((String[]) ctx.getBean("discoveryReplyTopics"))
                  .containsExactlyInAnyOrder(replies);
            });
  }

  @Test
  void enabledSearchBootsAlongsideKafkaAutoConfiguration() {
    context
        .withPropertyValues(
            "discovery.catalogue.enabled=true",
            "discovery.catalogue.reply-group=roomscanner.cp.discovery.test",
            "spring.kafka.properties[security.protocol]=SASL_SSL")
        .run(
            ctx ->
                assertThat(ctx)
                    .hasSingleBean(ProviderCatalogue.class)
                    .hasSingleBean(SearchExchange.class));
  }

  @Test
  void enabledSearchDoesNotSilentlyShareAReplyGroup() {
    context
        .withPropertyValues(
            "discovery.catalogue.enabled=true",
            "discovery.catalogue.reply-group=",
            "spring.kafka.properties[security.protocol]=SASL_SSL")
        .run(
            ctx -> {
              assertThat(ctx).hasFailed();
              assertThat(ctx.getStartupFailure())
                  .hasRootCauseMessage(
                      "Enabled partner search requires an explicit per-replica reply group");
            });
  }

  @Test
  void refusesPlaintextBroker() {
    context
        .withPropertyValues(
            "discovery.catalogue.enabled=true",
            "discovery.catalogue.reply-group=roomscanner.cp.discovery.test",
            "spring.kafka.properties[security.protocol]=PLAINTEXT")
        .run(ctx -> assertThat(ctx).hasFailed());
  }

  @Test
  void eachTransportIsOptIn() {
    context
        .withPropertyValues(
            "discovery.catalogue.rooms=true",
            "discovery.catalogue.pms=true",
            "discovery.catalogue.full-text=true",
            "discovery.catalogue.reply-group=dedicated",
            "spring.kafka.properties[security.protocol]=SASL_SSL")
        .run(
            ctx -> {
              assertThat(ctx)
                  .doesNotHaveBean(ProviderCatalogue.class)
                  .hasSingleBean(ProviderRooms.class)
                  .hasSingleBean(
                      io.roomscanner.customer.discovery.application.SearchProviders.FullText.class);
              assertThat(ctx.getBean(PmsGateway.class)).isNotSameAs(ctx.getBean(PmsGateway.class));
              assertThat((String[]) ctx.getBean("discoveryReplyTopics")).hasSize(5);
            });
  }
}
