package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.util.ReflectionTestUtils;

/** One switch decides whether Discovery gets fixture data in process or through Kafka. */
class FixtureProviderPortalWiringTest {
  private static final String PASSWORD = "fixture-password-0001";
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
          .withUserConfiguration(NoBroker.class, FixtureDiscoveryApplication.class);

  @Test
  void answersInProcessByDefault() {
    runner.run(
        context ->
            assertThat(context)
                .hasBean("fixtureCatalogue")
                .hasBean("fixtureProviderRooms")
                .doesNotHaveBean("fixtureProviderPortal"));
  }

  @Test
  void answersThroughKafkaWithItsOwnLoginWhenEnabled() {
    runner
        .withPropertyValues(
            "discovery.catalogue.enabled=true",
            "discovery.catalogue.rooms=true",
            "fixture.provider-kafka-password=" + PASSWORD,
            "spring.kafka.properties.sasl.jaas.config=discovery-login")
        .run(
            context -> {
              assertThat(context)
                  .hasBean("fixtureProviderPortal")
                  .doesNotHaveBean("fixtureCatalogue")
                  .doesNotHaveBean("fixtureProviderRooms");
              var container = context.getBean(ConcurrentMessageListenerContainer.class);
              assertThat(container.getContainerProperties().getTopics())
                  .containsExactlyInAnyOrder(
                      "rs.cp.pp.room-search.request", "rs.cp.pp.provider-rooms.request");
              assertThat(container.getGroupId()).isEqualTo("roomscanner.pp.fixture");
              var consumers =
                  (ConsumerFactory<?, ?>)
                      ReflectionTestUtils.getField(container, "consumerFactory");
              assertThat(consumers.getConfigurationProperties().get("sasl.jaas.config"))
                  .asString()
                  .contains("\"pp-fixture\"", PASSWORD);
            });
  }

  @Test
  void bookingsHaveTheirOwnSwitch() {
    var kafka =
        runner.withPropertyValues(
            "discovery.catalogue.enabled=true", "fixture.provider-kafka-password=" + PASSWORD);
    kafka.run(context -> assertThat(context).doesNotHaveBean(FixtureBookingLink.class));
    kafka
        .withPropertyValues("fixture.bookings=true")
        .run(context -> assertThat(context).hasSingleBean(FixtureBookingLink.class));
    runner
        .withPropertyValues("fixture.bookings=true")
        .run(context -> assertThat(context).doesNotHaveBean(FixtureBookingLink.class));
  }

  @Test
  void partnerBookingsHaveTheirOwnSwitch() {
    var pms =
        runner.withPropertyValues(
            "discovery.catalogue.pms=true", "fixture.pms-kafka-password=" + PASSWORD);
    pms.run(context -> assertThat(context).doesNotHaveBean(FixtureBookingLink.class));
    pms.withPropertyValues("fixture.pms-bookings=true")
        .run(context -> assertThat(context).hasSingleBean(FixtureBookingLink.class));
    runner
        .withPropertyValues("fixture.pms-bookings=true")
        .run(context -> assertThat(context).doesNotHaveBean(FixtureBookingLink.class));
  }

  @Test
  void keepsRoomsInProcessUntilTheirOwnSwitchIsOn() {
    runner
        .withPropertyValues(
            "discovery.catalogue.enabled=true", "fixture.provider-kafka-password=" + PASSWORD)
        .run(context -> assertThat(context).hasBean("fixtureProviderRooms"));
  }

  @Test
  void refusesToStartWithoutItsOwnPassword() {
    runner
        .withPropertyValues("discovery.catalogue.enabled=true")
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("its own Kafka password"));
  }

  @Test
  void thePmsStandInHasItsOwnSwitchAndLogin() {
    runner
        .withPropertyValues(
            "discovery.catalogue.pms=true", "fixture.pms-kafka-password=" + PASSWORD)
        .run(
            context -> {
              assertThat(context)
                  .hasBean("fixtureCatalogue")
                  .doesNotHaveBean("fixtureProviderPortal");
              var container = context.getBean(ConcurrentMessageListenerContainer.class);
              assertThat(container.getContainerProperties().getTopics())
                  .containsExactlyInAnyOrder(
                      "pms.search.cities.request",
                      "pms.search.providers.request",
                      "pms.search.rooms.request");
              assertThat(container.getGroupId()).isEqualTo("roomscanner.pms.fixture");
              var consumers =
                  (ConsumerFactory<?, ?>)
                      ReflectionTestUtils.getField(container, "consumerFactory");
              assertThat(consumers.getConfigurationProperties().get("sasl.jaas.config"))
                  .asString()
                  .contains("\"pms-fixture\"", PASSWORD);
            });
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
