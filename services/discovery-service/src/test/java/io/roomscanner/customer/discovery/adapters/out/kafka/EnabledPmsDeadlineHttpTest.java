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
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

  @ParameterizedTest
  @CsvSource({
    "search-browser,400",
    "search-first,503",
    "search-internal,503",
    "provider-detail,503",
    "room-detail,503",
    "room-list-first,503",
    "room-list-internal,503"
  })
  @SuppressWarnings("unchecked")
  void onlyBrowserCursorRefusalIsAClientError(String scenario, int expected) throws Exception {
    var provider = UUID.randomUUID().toString();
    var branch = UUID.randomUUID().toString();
    var room = UUID.randomUUID().toString();
    var topics = new CopyOnWriteArrayList<String>();
    var json = ProviderCatalogue.JSON;
    when(assignment.ready(anyString())).thenReturn(true);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            invocation -> {
              ProducerRecord<String, byte[]> request = invocation.getArgument(0);
              topics.add(request.topic());
              var req = json.readTree(request.value());
              var args = req.path("payload");
              var payload = json.createObjectNode();
              var items = payload.putArray("items");
              boolean refusal = false;
              if (request.topic().equals("pms.search.cities.request")) {
                items
                    .addObject()
                    .put("cityCode", "VN-HAN")
                    .put("countryCode", "VN")
                    .put("name", "Hanoi")
                    .put("squadCode", "SQUAD-9")
                    .put("timeZone", "Asia/Ho_Chi_Minh");
              } else if (request.topic().equals("pms.search.providers.request")) {
                if (scenario.startsWith("search-")) {
                  assertThat(args.has("providerId")).isFalse();
                  refusal = !scenario.equals("search-internal") || args.has("cursor");
                  payload.put("nextCursor", "internal-cursor");
                } else {
                  assertThat(args.path("providerId").asString()).isEqualTo(provider);
                  refusal = scenario.equals("provider-detail");
                  payload.putNull("nextCursor");
                  items
                      .addObject()
                      .put("providerId", provider)
                      .put("squadCode", "SQUAD-9")
                      .put("name", "Hotel")
                      .put("category", "HOTEL")
                      .putArray("branches")
                      .addObject()
                      .put("branchId", branch)
                      .putObject("city")
                      .put("cityCode", "VN-HAN");
                }
              } else {
                assertThat(request.topic()).isEqualTo("pms.search.rooms.request");
                assertThat(args.path("providerId").asString()).isEqualTo(provider);
                assertThat(args.has("roomId")).isEqualTo(scenario.equals("room-detail"));
                refusal = !scenario.equals("room-list-internal") || args.has("cursor");
                payload.put("nextCursor", "internal-cursor");
                var item =
                    items
                        .addObject()
                        .put("roomId", room)
                        .put("squadCode", "SQUAD-9")
                        .put("name", "Room")
                        .put("roomType", "DOUBLE_BED")
                        .put("availableQuantity", 2)
                        .putNull("premiumDiscount");
                item.putArray("amenities");
                item.putArray("imageUrls").add("https://example.org/cover");
                item.putObject("pricePerNight").put("currency", "USD").put("value", "54.80");
                item.putObject("branch")
                    .put("branchId", branch)
                    .putObject("city")
                    .put("cityCode", "VN-HAN");
              }
              var reply =
                  json.createObjectNode()
                      .put("source", "PMS")
                      .put("status", refusal ? "ERROR" : "OK")
                      .put("version", 1)
                      .put("type", req.path("type").asString().replace("Request", "Response"))
                      .put("correlationId", req.path("correlationId").asString())
                      .put("messageId", UUID.randomUUID().toString())
                      .put("squadCode", "SQUAD-10")
                      .put("sentAt", Instant.now().toString());
              if (refusal) {
                reply.putNull("payload");
                reply
                    .putObject("error")
                    .put("code", "INVALID_CURSOR")
                    .put("message", "Refused")
                    .put("retryable", false);
              } else reply.set("payload", payload);
              exchange.receive(
                  new ConsumerRecord<>(
                      req.path("replyTo").asString(),
                      0,
                      0,
                      request.key(),
                      json.writeValueAsBytes(reply)));
              return CompletableFuture.completedFuture(null);
            });
    var path =
        scenario.startsWith("search-")
            ? "/providers/search?city=Hanoi&country=VN&cityCode=VN-HAN"
                + (scenario.equals("search-browser") ? "&cursor=browser-cursor" : "")
            : "/providers/"
                + provider
                + "/rooms"
                + (scenario.equals("room-detail") ? "/" + room : "")
                + "?cityCode=VN-HAN";
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                  .timeout(Duration.ofSeconds(10))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(expected);
      var body = json.readTree(response.body());
      assertThat(body.path("code").asString())
          .isEqualTo(
              expected == 400
                  ? "VALIDATION_FAILED"
                  : scenario.startsWith("search-") ? "SEARCH_UNAVAILABLE" : "SERVICE_UNAVAILABLE");
      if (expected == 400) assertThat(response.body()).contains("ERR_INVALID_CURSOR");
      else assertThat(response.body()).doesNotContain("ERR_INVALID_CURSOR", "54.80");
    }
    String cityTopic = "pms.search.cities.request";
    String providerTopic = "pms.search.providers.request";
    String roomTopic = "pms.search.rooms.request";
    List<String> expectedTopics =
        switch (scenario) {
          case "search-internal" -> List.of(cityTopic, providerTopic, providerTopic);
          case "room-detail", "room-list-first" -> List.of(cityTopic, providerTopic, roomTopic);
          case "room-list-internal" -> List.of(cityTopic, providerTopic, roomTopic, roomTopic);
          default -> List.of(cityTopic, providerTopic);
        };
    assertThat(topics).containsExactlyElementsOf(expectedTopics);
    verify(kafka, times(expectedTopics.size())).send(any(ProducerRecord.class));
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
