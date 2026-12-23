package io.roomscanner.customer.discovery.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      FixtureDiscoveryApplication.NO_DATABASE,
      "discovery.catalogue.enabled=true",
      "discovery.catalogue.reply-group=roomscanner.cp.discovery.retry-test",
      "spring.kafka.properties[security.protocol]=SASL_SSL"
    })
@Import(PartnerSearchRetryHttpTest.NoBroker.class)
class PartnerSearchRetryHttpTest {
  @TestConfiguration(proxyBeanMethods = false)
  static class NoBroker {
    @Bean
    static BeanPostProcessor stopRealListener() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessBeforeInitialization(Object bean, String name) {
          if (bean instanceof ConcurrentKafkaListenerContainerFactory<?, ?> factory) {
            factory.setAutoStartup(false);
          }
          return bean;
        }
      };
    }
  }

  @LocalServerPort int port;
  @Autowired SearchExchange exchange;

  @MockitoBean(name = "searchTemplate")
  KafkaTemplate<String, byte[]> kafka;

  @Test
  @SuppressWarnings("unchecked")
  void lostRepliesRetryAndReturnSuccessfulHttpPageRatherThanPremature503() throws Exception {
    var sends = new AtomicInteger();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> request = call.getArgument(0);
              if (sends.incrementAndGet() == 3) {
                var body =
                    """
            {"matchMode":"EXACT","status":"SUCCESS","items":[],"nextCursor":null,"hasMore":false}
            """;
                var record =
                    new ConsumerRecord<String, byte[]>(
                        SearchExchange.REPLY, 0, 0, null, body.getBytes(UTF_8));
                record.headers().add("correlationId", request.key().getBytes(UTF_8));
                exchange.receive(record);
              }
              // Broker acknowledges all sends, but the first two replies never arrive.
              return CompletableFuture.completedFuture(null);
            });
    var request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://127.0.0.1:"
                        + port
                        + "/providers/search?city=Tokyo&country=JP&cityCode=JP-TYO"))
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"items\":[]", "\"hasMore\":false");
    assertThat(sends.get()).isEqualTo(3);
  }
}
