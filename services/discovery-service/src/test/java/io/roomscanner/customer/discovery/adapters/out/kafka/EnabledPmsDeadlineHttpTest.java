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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      FixtureDiscoveryApplication.NO_DATABASE,
      "discovery.catalogue.enabled=true",
      "discovery.catalogue.pms=true",
      "spring.task.execution.pool.core-size=1",
      "spring.task.execution.pool.max-size=1",
      "discovery.catalogue.reply-group=roomscanner.cp.discovery.retry-test",
      "spring.kafka.properties[security.protocol]=SASL_SSL"
    })
@Import(PartnerSearchRetryHttpTest.NoBroker.class)
class EnabledPmsDeadlineHttpTest {
  @LocalServerPort int port;
  @Autowired SearchExchange exchange;
  @MockitoBean ReplyAssignment assignment;

  @MockitoBean(name = "searchTemplate")
  KafkaTemplate<String, byte[]> kafka;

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
  void slowProviderSendCannotRestartCityBudgetOrLeakTheOnlyFreePermit() throws Exception {
    when(assignment.ready(anyString())).thenReturn(true);
    var exactBusy = new CountDownLatch(4);
    var release = new CountDownLatch(1);
    var sends = new AtomicInteger();
    var slots =
        (java.util.concurrent.Semaphore)
            org.springframework.test.util.ReflectionTestUtils.getField(exchange, "catalogue");
    int held = slots.availablePermits() - 1;
    assertThat(slots.tryAcquire(held)).isTrue();
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> request = call.getArgument(0);
              if (request.topic().equals(SearchExchange.REQUEST)) {
                exactBusy.countDown();
                if (!release.await(7, TimeUnit.SECONDS))
                  throw new IllegalStateException("exact workers still held");
                var reply =
                    new ConsumerRecord<String, byte[]>(
                        SearchExchange.REPLY,
                        0,
                        0,
                        null,
                        "{\"matchMode\":\"EXACT\",\"status\":\"SUCCESS\",\"items\":[],\"nextCursor\":null,\"hasMore\":false}"
                            .getBytes(UTF_8));
                reply.headers().add("correlationId", request.key().getBytes(UTF_8));
                exchange.receive(reply);
                return CompletableFuture.completedFuture(null);
              }
              int leg = sends.incrementAndGet();
              boolean city = leg % 2 == 1;
              assertThat(request.topic())
                  .isEqualTo(city ? "pms.search.cities.request" : "pms.search.providers.request");
              assertThat(request.key()).isEqualTo(city ? "SQUAD-10" : "VN-HAN");
              var json = ProviderCatalogue.JSON;
              var req = json.readTree(request.value());
              var payload = json.createObjectNode();
              var items = payload.putArray("items");
              if (city)
                items
                    .addObject()
                    .put("cityCode", "VN-HAN")
                    .put("countryCode", "VN")
                    .put("name", "Hanoi")
                    .put("squadCode", "SQUAD-9")
                    .put("timeZone", "Asia/Ho_Chi_Minh");
              else payload.putNull("nextCursor");
              var reply =
                  json.createObjectNode()
                      .put("source", "PMS")
                      .put("status", "OK")
                      .put("version", 1)
                      .put("type", req.path("type").asString().replace("Request", "Response"))
                      .put("correlationId", req.path("correlationId").asString())
                      .put("messageId", java.util.UUID.randomUUID().toString())
                      .put("squadCode", "SQUAD-10");
              // First city reply consumes most of the shared 1850 ms. The cold send
              // stays below max.block.ms but returns a completed reply too late.
              if (leg == 3) Thread.sleep(1400);
              if (leg == 4) Thread.sleep(475);
              reply.put("sentAt", java.time.Instant.now().toString()).set("payload", payload);
              exchange.receive(
                  new ConsumerRecord<>(
                      req.path("replyTo").asString(),
                      0,
                      0,
                      request.key(),
                      json.writeValueAsBytes(reply)));
              return CompletableFuture.completedFuture(null);
            });
    var hanoi = "city=Hanoi&country=VN&cityCode=VN-HAN";
    var tokyo = "city=Tokyo&country=JP&cityCode=JP-TYO";
    try (var client = HttpClient.newHttpClient()) {
      try {
        // Warm up HTTP, JSON and the application worker outside the measured lookup.
        assertThat(search(client, hanoi).get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        var active = IntStream.range(0, 4).mapToObj(i -> search(client, tokyo)).toList();
        assertThat(exactBusy.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(search(client, tokyo).get(2, TimeUnit.SECONDS).statusCode()).isEqualTo(503);
        var failed = search(client, hanoi).get(2, TimeUnit.SECONDS);
        assertThat(failed.statusCode()).isEqualTo(503);
        assertThat(failed.body())
            .contains("SEARCH_UNAVAILABLE", "traceId")
            .doesNotContain("NOT_CONNECTED");
        assertThat(failed.headers().firstValue("cache-control")).contains("no-store");
        assertThat(sends.get()).isEqualTo(4);
        assertThat(slots.availablePermits()).isOne();
        var healthy = search(client, hanoi).get(2, TimeUnit.SECONDS);
        assertThat(healthy.statusCode()).isEqualTo(200);
        assertThat(healthy.body()).contains("\"items\":[]");
        assertThat(sends.get()).isEqualTo(6);
        assertThat(slots.availablePermits()).isOne();
        assertThat(active).noneMatch(CompletableFuture::isDone);
        release.countDown();
        for (var request : active)
          assertThat(request.get(6, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
      } finally {
        release.countDown();
      }
    } finally {
      slots.release(held);
    }
  }
}
