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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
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
  @MockitoBean ReplyAssignment assignment;

  @org.junit.jupiter.api.BeforeEach
  void assigned() {
    when(assignment.ready(SearchExchange.REPLY)).thenReturn(true);
  }

  @MockitoBean(name = "searchTemplate")
  KafkaTemplate<String, byte[]> kafka;

  @Test
  @SuppressWarnings("unchecked")
  void saturatedKafkaSearchRejectsPromptlyWithoutBlockingPmsOrFullText() throws Exception {
    var entered = new CountDownLatch(4);
    var release = new CountDownLatch(1);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> request = call.getArgument(0);
              entered.countDown();
              if (!release.await(6, TimeUnit.SECONDS))
                throw new IllegalStateException("fixture was not released");
              var body =
                  """
                  {"matchMode":"EXACT","status":"SUCCESS","items":[],"nextCursor":null,"hasMore":false}
                  """;
              var record =
                  new ConsumerRecord<String, byte[]>(
                      SearchExchange.REPLY, 0, 0, null, body.getBytes(UTF_8));
              record.headers().add("correlationId", request.key().getBytes(UTF_8));
              exchange.receive(record);
              return CompletableFuture.completedFuture(null);
            });
    var tokyo = "city=Tokyo&country=JP&cityCode=JP-TYO";
    var hanoi = "city=Hanoi&country=VN&cityCode=VN-HAN";
    try (var client = HttpClient.newHttpClient()) {
      var pmsBaseline = search(client, hanoi).get(3, TimeUnit.SECONDS);
      var textBaseline =
          search(client, tokyo + "&matchMode=FULL_TEXT_V1&q=Tokyo").get(3, TimeUnit.SECONDS);
      var active = IntStream.range(0, 4).mapToObj(i -> search(client, tokyo)).toList();
      try {
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var extra = search(client, "city=Seoul&country=KR&cityCode=KR-SEL");
        var pms = search(client, hanoi);
        var text = search(client, tokyo + "&matchMode=FULL_TEXT_V1&q=Tokyo");
        var refused = extra.get(2, TimeUnit.SECONDS);
        assertThat(refused.statusCode()).isEqualTo(503);
        assertThat(refused.headers().firstValue("cache-control")).contains("no-store");
        assertThat(refused.body())
            .contains("SEARCH_UNAVAILABLE", "traceId")
            .doesNotContain("NOT_CONNECTED");
        var pmsResponse = pms.get(2, TimeUnit.SECONDS);
        assertThat(pmsResponse.statusCode()).isEqualTo(pmsBaseline.statusCode());
        assertThat(pmsResponse.body()).contains("NOT_CONNECTED");
        var textResponse = text.get(2, TimeUnit.SECONDS);
        assertThat(textResponse.statusCode()).isEqualTo(textBaseline.statusCode());
        assertThat(textResponse.body())
            .contains("SEARCH_UNAVAILABLE")
            .doesNotContain("NOT_CONNECTED");
        assertThat(active).noneMatch(CompletableFuture::isDone);
      } finally {
        release.countDown();
      }
      for (var request : active)
        assertThat(request.get(6, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    }
  }

  private CompletableFuture<HttpResponse<String>> search(HttpClient client, String query) {
    return client.sendAsync(
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/providers/search?" + query))
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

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
