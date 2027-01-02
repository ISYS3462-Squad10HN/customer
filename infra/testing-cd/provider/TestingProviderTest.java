package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.LifecycleProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.util.ReflectionTestUtils;

/** Which topics the standalone container reads, and with which login. */
class TestingProviderTest {
  private static final String PASSWORD = "fixture-password-0001";
  private final List<Map<?, ?>> bookingProducerConfigs = new ArrayList<>();
  private MockedConstruction<?> bookingProducers;
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          // The raw booking worker is a SmartLifecycle, not a Spring Kafka container.
          .withInitializer(
              ctx ->
                  ctx.getBeanFactory()
                      .registerSingleton("lifecycleProcessor", mock(LifecycleProcessor.class)))
          .withUserConfiguration(TestingProvider.class)
          .withPropertyValues(
              "discovery.catalogue.enabled=true",
              "fixture.provider-kafka-password=" + PASSWORD,
              "spring.kafka.properties.sasl.jaas.config=discovery-login");

  @BeforeEach
  void keepBookingProducersOffline() {
    // Booking wiring constructs its producer eagerly, even if its worker never starts.
    bookingProducers =
        mockConstruction(
            KafkaProducer.class,
            (producer, call) ->
                bookingProducerConfigs.add((Map<?, ?>) call.arguments().getFirst()));
  }

  @AfterEach
  void releaseBookingProducers() {
    bookingProducers.close();
  }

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
  void explicitOfflineModeRetainsProviderFixture() {
    runner
        .withPropertyValues("fixture.provider.mode=offline")
        .run(context -> assertThat(context).hasBean("fixtureProviderPortal"));
  }

  @Test
  void pairedModeCreatesNoProviderFixtureAndLeavesPmsIndependent() {
    var paired =
        runner.withPropertyValues(
            "fixture.provider.mode=paired", "fixture.provider-kafka-password=");
    paired.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertNoProviderFixture(context);
          assertThat(context).doesNotHaveBean(FixturePms.class);
        });
    paired
        .withPropertyValues(
            "discovery.catalogue.pms=true", "fixture.pms-kafka-password=" + PASSWORD)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertNoProviderFixture(context);
              var pms =
                  context.getBean("fixturePmsListener", ConcurrentMessageListenerContainer.class);
              assertThat(pms.getContainerProperties().getTopics())
                  .containsExactlyInAnyOrder(
                      "pms.search.cities.request",
                      "pms.search.providers.request",
                      "pms.search.rooms.request");
              assertLogin(pms, "pms-fixture");
            });
  }

  @Test
  void pairedModeWiresOnlyPmsBookingsWithThePmsLogin() {
    var paired =
        runner.withPropertyValues(
            "fixture.provider.mode=paired",
            "fixture.provider-kafka-password=",
            "fixture.pms-bookings=true");
    paired.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).doesNotHaveBean(FixtureBookingLink.class);
          assertThat(bookingProducerConfigs).isEmpty();
        });
    paired
        .withPropertyValues(
            "discovery.catalogue.pms=true", "fixture.pms-kafka-password=" + PASSWORD)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertNoProviderFixture(context);
              assertThat(context.getBeansOfType(FixtureBookingLink.class))
                  .containsOnlyKeys("fixturePmsBookings");
              var link = context.getBean("fixturePmsBookings", FixtureBookingLink.class);
              assertThat(link.isRunning()).isFalse();
              var partners = (Supplier<?>) ReflectionTestUtils.getField(link, "partners");
              assertThat(partners.get())
                  .isInstanceOfSatisfying(
                      FixtureBookingPartner.class,
                      pms ->
                          assertThat(pms.requestTopics())
                              .containsExactlyInAnyOrder(
                                  "pms.booking.quote.request",
                                  "pms.booking.create.request",
                                  "pms.booking.cancel.request"));
              assertThat(bookingProducerConfigs)
                  .singleElement()
                  .satisfies(
                      config -> {
                        assertThat(config.get("client.id")).isEqualTo("pms-fixture");
                        assertThat(config.get("sasl.jaas.config"))
                            .asString()
                            .contains("\"pms-fixture\"", PASSWORD);
                      });
            });
  }

  @Test
  void pmsRatingsRequireTheExplicitTestingSwitch() {
    runner
        .withPropertyValues(
            "discovery.catalogue.pms=true", "fixture.pms-kafka-password=" + PASSWORD)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(FixturePmsRatings.class);
            });
    runner
        .withPropertyValues(
            "discovery.catalogue.pms=true",
            "fixture.pms-kafka-password=" + PASSWORD,
            "fixture.pms-ratings=true")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var listener =
                  context.getBean(
                      "fixturePmsRatingsListener", ConcurrentMessageListenerContainer.class);
              assertThat(listener.getContainerProperties().getTopics())
                  .containsExactlyInAnyOrder(
                      "pms.rating.partner-summaries.request", "pms.rating.partner-reviews.request");
              assertLogin(listener, "pms-fixture");
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "fixture.bookings",
        "fixture.events",
        "fixture.payouts",
        "fixture.pp-usd-quote-cutover"
      })
  void pairedModeRefusesConflictingProviderFeature(String flag) {
    runner
        .withPropertyValues("fixture.provider.mode=paired", flag + "=true")
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .hasMessageContaining("Paired PP mode cannot enable a PP fixture feature"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "unknown", "PAIRED", "off"})
  void invalidModeFailsBeforeListenersStart(String mode) {
    runner
        .withPropertyValues("fixture.provider.mode=" + mode)
        .run(
            context ->
                assertThat(context).getFailure().hasMessageContaining("Invalid PP fixture mode"));
  }

  private static void assertNoProviderFixture(
      org.springframework.context.ApplicationContext context) {
    assertThat(context.containsBean("fixtureProviderPortal")).isFalse();
    assertThat(context.containsBean("fixtureBookings")).isFalse();
    assertThat(context.containsBean("fixturePayoutReplies")).isFalse();
    assertThat(context.getBeansOfType(FixturePayoutPage.class)).isEmpty();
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
  void thePmsHasItsOwnSwitchesAndLogin() {
    runner.run(context -> assertThat(context).doesNotHaveBean(FixturePms.class));
    var pms =
        runner.withPropertyValues(
            "discovery.catalogue.pms=true", "fixture.pms-kafka-password=" + PASSWORD);
    pms.run(
        context -> {
          assertThat(context).doesNotHaveBean(FixtureBookingLink.class);
          var container =
              context.getBean("fixturePmsListener", ConcurrentMessageListenerContainer.class);
          assertThat(container.getContainerProperties().getTopics())
              .containsExactlyInAnyOrder(
                  "pms.search.cities.request",
                  "pms.search.providers.request",
                  "pms.search.rooms.request");
          assertThat(container.getGroupId()).isEqualTo("roomscanner.pms.fixture");
          assertLogin(container, "pms-fixture");
        });
    pms.withPropertyValues("fixture.bookings=true", "fixture.pms-bookings=true")
        .run(context -> assertThat(context).getBeans(FixtureBookingLink.class).hasSize(2));
    runner
        .withPropertyValues("discovery.catalogue.pms=true")
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("pms-fixture needs its own Kafka password"));
  }

  @Test
  void payoutAccountsHaveTheirOwnSwitchAndServeNothingByDefault() {
    runner.run(context -> assertThat(context).doesNotHaveBean(FixturePayoutPage.class));
    runner
        .withPropertyValues("fixture.payouts=true", "fixture.payout-port=0")
        .run(
            context -> {
              assertThat(context).hasSingleBean(FixturePayoutPage.class);
              var container =
                  context.getBean("fixturePayoutReplies", ConcurrentMessageListenerContainer.class);
              assertThat(container.getContainerProperties().getTopics())
                  .containsExactly("rs.cp.pp.payout-account.reply");
              assertLogin(container, "pp-fixture");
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
          if (bean instanceof ConcurrentKafkaListenerContainerFactory<?, ?> factory)
            factory.setAutoStartup(false);
          if (bean instanceof ConcurrentMessageListenerContainer<?, ?> container)
            container.setAutoStartup(false);
          return bean;
        }
      };
    }
  }
}
