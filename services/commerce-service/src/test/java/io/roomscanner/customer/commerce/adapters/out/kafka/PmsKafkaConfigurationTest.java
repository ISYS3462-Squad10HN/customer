package io.roomscanner.customer.commerce.adapters.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.roomscanner.customer.commerce.adapters.in.PartnerBookingController;
import io.roomscanner.customer.commerce.adapters.in.PartnerDemoController;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.application.CommerceStore;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import io.roomscanner.customer.commerce.application.PartnerBookings;
import io.roomscanner.customer.commerce.application.PartnerCheckout;
import io.roomscanner.customer.commerce.application.PartnerFixtureRelay;
import io.roomscanner.customer.commerce.application.PartnerOutcomes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

class PmsKafkaConfigurationTest {
  private final ApplicationContextRunner app =
      new ApplicationContextRunner()
          .withPropertyValues(
              "spring.profiles.active=commerce,commerce-demo",
              "spring.kafka.listener.auto-startup=false")
          .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
          .withUserConfiguration(
              PmsKafkaConfiguration.class,
              PartnerBookings.class,
              PartnerOutcomes.class,
              PartnerBookingController.class,
              PartnerDemoController.class)
          .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
          .withBean(TransactionTemplate.class, () -> mock(TransactionTemplate.class))
          .withBean(CommerceStore.class, () -> mock(CommerceStore.class))
          .withBean(PartnerCheckout.class, () -> mock(PartnerCheckout.class))
          .withBean(PartnerFixtureRelay.class, () -> mock(PartnerFixtureRelay.class));

  private ApplicationContextRunner enabled() {
    return app.withPropertyValues(
        "commerce.pms.kafka.enabled=true",
        "commerce.pms.return-origin=https://portal.example",
        "spring.kafka.properties.security.protocol=SASL_SSL");
  }

  @Test
  void theSimulatedPartnerAnswersUnlessThePmsLinkIsEnabled() {
    app.run(
        context -> {
          assertThat(context).hasSingleBean(PartnerDemoController.class);
          assertThat(context.getBean(PartnerDemoController.class).link().mode())
              .isEqualTo("SIMULATED");
          assertThat(context).doesNotHaveBean(PartnerBookingController.class);
          assertThat(context).doesNotHaveBean(PmsDispatcher.class);
        });
  }

  @Test
  void enablingTheLinkReplacesTheSimulatedPartnerAndKeepsTheLocalTemplate() {
    enabled()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(PartnerBookingController.class);
              assertThat(context.getBean(PartnerBookingController.class).link().mode())
                  .isEqualTo("PMS");
              assertThat(context).hasSingleBean(PmsDispatcher.class);
              assertThat(context).hasSingleBean(PmsReplies.class);
              assertThat(context).hasSingleBean(KafkaTemplate.class);
              assertThat(context).doesNotHaveBean(PartnerDemoController.class);
            });
  }

  @Test
  void theExchangeRunsWithoutTheDemoButItsDemoAddressDoesNot() {
    enabled()
        .withPropertyValues("spring.profiles.active=commerce")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(PmsDispatcher.class);
              assertThat(context).hasSingleBean(PmsReplies.class);
              assertThat(context).hasSingleBean(PartnerBookings.class);
              assertThat(context).doesNotHaveBean(PartnerBookingController.class);
              assertThat(context).doesNotHaveBean(PartnerDemoController.class);
            });
  }

  @Test
  void testingPartnerRoutesRequireTheExplicitTestingProfile() {
    enabled()
        .withPropertyValues("spring.profiles.active=commerce,commerce-testing-partner")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(PartnerBookingController.class);
              assertThat(context.getBean(PartnerBookingController.class).link().mode())
                  .isEqualTo("PMS");
              assertThat(context).doesNotHaveBean(PartnerDemoController.class);
              assertThat(context).doesNotHaveBean(PartnerFixtureRelay.class);
            });
  }

  @Test
  void theCheckoutSwitchReachesPartnerStays() {
    enabled()
        .withPropertyValues("commerce.checkout.enabled=false")
        .run(
            context ->
                assertThat(context.getBean(PartnerBookings.class))
                    .hasFieldOrPropertyWithValue("checkoutEnabled", false));
  }

  /** The PMS sender waits for the broker, so payment recovery needs a worker of its own. */
  @Test
  void theSenderAndPaymentRecoveryUseDifferentWorkers() throws Exception {
    var dispatch = PmsDispatcher.class.getDeclaredMethod("dispatch");
    var worker = dispatch.getAnnotation(Scheduled.class).scheduler();
    assertThat(worker).isNotEmpty();
    enabled()
        .run(
            context ->
                assertThat(context.getBean(worker, TaskScheduler.class))
                    .isNotSameAs(context.getBean("taskScheduler", TaskScheduler.class)));
  }

  @Test
  void everyKafkaLinkCanBeOnTogether() {
    enabled()
        .withUserConfiguration(ProviderKafkaConfiguration.class, CustomerNoticeConfiguration.class)
        .withBean(RoomListing.class, () -> mock(RoomListing.class))
        .withBean(OwnerDecisionService.class, () -> mock(OwnerDecisionService.class))
        .withPropertyValues(
            "commerce.notices.enabled=true",
            "commerce.provider.kafka.enabled=true",
            "commerce.provider.kafka.quote-reply-group=roomscanner.cp.commerce.check")
        .run(context -> assertThat(context).hasNotFailed());
  }

  @ParameterizedTest
  @CsvSource({
    "spring.kafka.properties.security.protocol=PLAINTEXT, authenticated TLS",
    "commerce.pms.return-origin=, return-origin",
    "commerce.pms.return-origin=http://portal.example, return-origin",
    "commerce.pms.return-origin=https://portal.example/trips, return-origin",
    "commerce.pms.paypal-host=paypal.example, paypal-host"
  })
  void anUnsafeSettingStopsStartup(String wrong, String reason) {
    enabled()
        .withPropertyValues(wrong)
        .run(
            context ->
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(reason));
  }

  @Test
  void aLocalReturnAddressMayUseHttp() {
    enabled()
        .withPropertyValues("commerce.pms.return-origin=http://localhost:3000")
        .run(context -> assertThat(context).hasNotFailed());
  }
}
