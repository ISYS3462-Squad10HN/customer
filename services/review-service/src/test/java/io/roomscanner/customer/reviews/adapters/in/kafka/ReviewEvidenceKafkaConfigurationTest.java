package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;

class ReviewEvidenceKafkaConfigurationTest {
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(ReviewEvidenceKafkaConfiguration.class);

  @Test
  void staysOffByDefaultAndRefusesMissingStorageOrReplayEvidence() {
    runner.run(context -> assertFalse(context.containsBean("reviewEvidenceConsumer")));
    runner
        .withBean(KafkaProperties.class, ReviewEvidenceKafkaConfigurationTest::secure)
        .withPropertyValues(
            "reviews.eligibility.kafka.enabled=true",
            "reviews.eligibility.kafka.resend-started-at=" + Instant.now().minusSeconds(10),
            "reviews.eligibility.kafka.resend-start-offsets=0:0,1:1,2:2",
            "reviews.eligibility.kafka.resend-end-offsets=0:3,1:4,2:5")
        .run(context -> assertNotNull(context.getStartupFailure()));
    runner
        .withBean(KafkaProperties.class, ReviewEvidenceKafkaConfigurationTest::secure)
        .withBean(ReviewShardRepository.class, () -> mock(ReviewShardRepository.class))
        .withPropertyValues("reviews.eligibility.kafka.enabled=true")
        .run(context -> assertNotNull(context.getStartupFailure()));
  }

  @Test
  void localComposeEnvironmentNamesBindTheDefaultOffReplayProperties() {
    var config =
        new ApplicationContextRunner()
            .withInitializer(
                context -> {
                  context
                      .getEnvironment()
                      .getPropertySources()
                      .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                  new ConfigDataApplicationContextInitializer().initialize(context);
                });
    String prefix = "reviews.eligibility.kafka.";
    config.run(
        context -> {
          var properties = context.getEnvironment();
          assertEquals("false", properties.getProperty(prefix + "enabled"));
          assertEquals("", properties.getProperty(prefix + "resend-started-at"));
          assertEquals("", properties.getProperty(prefix + "resend-start-offsets"));
          assertEquals("", properties.getProperty(prefix + "resend-end-offsets"));
        });
    config
        .withPropertyValues(
            "REVIEWS_ELIGIBILITY_KAFKA_ENABLED=true",
            "REVIEWS_ELIGIBILITY_KAFKA_RESEND_STARTED_AT=2026-12-31T00:00:00Z",
            "REVIEWS_ELIGIBILITY_KAFKA_RESEND_START_OFFSETS=0:3,1:4,2:5",
            "REVIEWS_ELIGIBILITY_KAFKA_RESEND_END_OFFSETS=0:6,1:7,2:8")
        .run(
            context -> {
              var properties = context.getEnvironment();
              assertEquals("true", properties.getProperty(prefix + "enabled"));
              assertEquals(
                  "2026-12-31T00:00:00Z", properties.getProperty(prefix + "resend-started-at"));
              assertEquals("0:3,1:4,2:5", properties.getProperty(prefix + "resend-start-offsets"));
              assertEquals("0:6,1:7,2:8", properties.getProperty(prefix + "resend-end-offsets"));
            });
  }

  @Test
  void refusesAnUntrustedClientAndNeverUsesAnInheritedGroupOffset() {
    var plain = new KafkaProperties();
    assertThrows(
        IllegalStateException.class,
        () -> ReviewEvidenceKafkaConfiguration.consumerProperties(plain));
    var insecure = secure();
    insecure.getProperties().put("ssl.endpoint.identification.algorithm", "");
    assertThrows(
        IllegalStateException.class,
        () -> ReviewEvidenceKafkaConfiguration.consumerProperties(insecure));
    var secure = secure();
    secure.getConsumer().setGroupId("other");
    secure.getProperties().put("group.instance.id", "other-instance");
    var config = ReviewEvidenceKafkaConfiguration.consumerProperties(secure);
    assertEquals("SASL_SSL", config.get("security.protocol"));
    assertEquals("read_committed", config.get("isolation.level"));
    assertEquals("none", config.get("auto.offset.reset"));
    assertEquals(false, config.get("enable.auto.commit"));
    assertEquals(false, config.get("allow.auto.create.topics"));
    assertFalse(config.containsKey("group.id"));
    assertFalse(config.containsKey("group.instance.id"));
  }

  @Test
  void constructsAnUnavailableWorkerFromACompleteRecentReceipt() {
    var consumer =
        new ReviewEvidenceKafkaConfiguration()
            .reviewEvidenceConsumer(
                mock(ReviewShardRepository.class),
                secure(),
                Instant.now().minusSeconds(10).toString(),
                "0:0,1:1,2:2",
                "0:3,1:4,2:5");
    assertFalse(consumer.isRunning());
    assertFalse(consumer.available());
  }

  private static KafkaProperties secure() {
    var properties = new KafkaProperties();
    properties.getProperties().put("security.protocol", "SASL_SSL");
    return properties;
  }
}
