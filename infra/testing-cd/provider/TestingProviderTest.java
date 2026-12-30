package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.util.ReflectionTestUtils;

/** Which topics the standalone container reads, and with which login. */
class TestingProviderTest {
  private static final String PASSWORD = "fixture-password-0001";
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(NoBroker.class, TestingProvider.class)
          .withPropertyValues(
              "discovery.catalogue.enabled=true",
              "fixture.provider-kafka-password=" + PASSWORD,
              "spring.kafka.properties.sasl.jaas.config=discovery-login");

  @Test
  void answersSearchesAndRoomsWithItsOwnLogin() {
    runner.run(
        context -> {
          assertThat(context).doesNotHaveBean(FixtureBookingLink.class);
          var container =
              context.getBean("fixtureProviderPortal", ConcurrentMessageListenerContainer.class);
          assertThat(container.getContainerProperties().getTopics())
              .containsExactlyInAnyOrder(
                  "rs.cp.pp.room-search.request", "rs.cp.pp.provider-rooms.request");
          assertLogin(container, "pp-fixture");
        });
  }

  @Test
  void bookingsAndEventSuggestionsHaveTheirOwnSwitches() {
    runner
        .withPropertyValues("fixture.bookings=true", "fixture.events=true")
        .run(
            context -> {
              assertThat(context).hasSingleBean(FixtureBookingLink.class);
              assertThat(
                      context
                          .getBean(
                              "fixtureProviderPortal", ConcurrentMessageListenerContainer.class)
                          .getContainerProperties()
                          .getTopics())
                  .contains("rs.cp.pp.event-suggestion.request");
            });
  }

  @Test
  void refusesToStartWithoutItsOwnPassword() {
    runner
        .withPropertyValues("fixture.provider-kafka-password=")
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("its own Kafka password"));
  }

  static void assertLogin(ConcurrentMessageListenerContainer<?, ?> container, String user) {
    var consumers =
        (ConsumerFactory<?, ?>) ReflectionTestUtils.getField(container, "consumerFactory");
    assertThat(consumers.getConfigurationProperties().get("sasl.jaas.config"))
        .asString()
        .contains("\"" + user + "\"", PASSWORD);
  }

  @Configuration(proxyBeanMethods = false)
  static class NoBroker {
    @Bean
    static BeanPostProcessor keepListenersStopped() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessBeforeInitialization(Object bean, String name) {
          if (bean instanceof ConcurrentMessageListenerContainer<?, ?> container)
            container.setAutoStartup(false);
          return bean;
        }
      };
    }
  }
}
