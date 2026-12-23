package io.roomscanner.customer.discovery.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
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
    context.run(ctx -> assertThat(ctx).doesNotHaveBean(ProviderCatalogue.class));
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
