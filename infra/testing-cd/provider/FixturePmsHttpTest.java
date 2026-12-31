package io.roomscanner.customer.discovery.fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a customer gets for a partner city. Requests pass through the public API, Discovery's PMS
 * adapter and the stand-in. Only the broker between them is replaced.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      FixtureDiscoveryApplication.NO_DATABASE,
      "discovery.catalogue.pms=true",
      "discovery.catalogue.reply-group=roomscanner.cp.discovery.pms-test",
      "fixture.pms-kafka-password=fixture-password-0002",
      "spring.kafka.properties[security.protocol]=SASL_SSL"
    })
@Import({FixturePmsConfiguration.class, TestingProviderTest.NoBroker.class})
class FixturePmsHttpTest {
  private static final Set<String> REPLIES =
      Set.of(
          "pms.search.cities.response",
          "pms.search.providers.response",
          "pms.search.rooms.response");
  private final HttpClient client = HttpClient.newHttpClient();
  @LocalServerPort int port;
  @Autowired FixturePms pms;
  @Autowired ApplicationContext context;

  @MockitoBean(name = "searchTemplate")
  KafkaTemplate<String, byte[]> kafka;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void carryMessagesWithoutABroker() {
    ReflectionTestUtils.setField(context.getBean("replyAssignment"), "ready", REPLIES);
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              var request = received(call.getArgument(0));
              var reply = pms.answer(request);
              for (var delay : pms.sendAfter(request))
                if (delay.isZero())
                  ReflectionTestUtils.invokeMethod(
                      context.getBean("searchExchange"), "receive", received(reply));
              return CompletableFuture.completedFuture(null);
            });
  }

  @Test
  void hanoiHotelsOpenTheirRooms() throws Exception {
    var hotel = get(search("Lake"), 200).at("/items/0");
    assertThat(hotel.path("providerName").asString()).isEqualTo("Hanoi Lake Hotel");
    var path = "/providers/" + hotel.path("providerId").asString() + "/rooms";
    var room = get(path + "?cityCode=VN-HAN", 200).at("/rooms/0");
    var detail = get(path + "/" + room.path("roomId").asString() + "?cityCode=VN-HAN", 200);
    assertThat(detail.path("roomName")).isEqualTo(room.path("roomName"));
    assertThat(detail.path("stockBasis").asString()).isEqualTo("CATALOGUE");
  }

  @Test
  void aSearchCanFindNothingFailOrMeetAnUnknownCity() throws Exception {
    assertThat(get(search("no such hotel"), 200).path("items")).isEmpty();
    assertUnavailable(search("test unavailable"));
    assertUnavailable(search("test no answer"));
    assertUnavailable(search("test late answer"));
    assertThat(get("/providers/search?city=Hue&country=VN&cityCode=VN-HUI", 200).path("items"))
        .isNotEmpty();
    get("/providers/search?city=Unknown&country=VN&cityCode=VN-XXX", 400);
    get(search("Lake") + "&cursor=old", 400);
  }

  @Test
  void roomsCanBeGoneOrUnavailable() throws Exception {
    get(rooms("Withdrawn Inn"), 404);
    assertUnavailable(rooms("Offline Inn"));
    assertUnavailable(rooms("Sen Retreat"));
    get(rooms("May House"), 200);
  }

  private void assertUnavailable(String path) throws Exception {
    var body = get(path, 503);
    assertThat(body.path("code").asString()).isNotBlank();
    assertThat(body.has("items") || body.has("rooms")).isFalse();
  }

  private String rooms(String hotel) throws Exception {
    var id = get(search(hotel), 200).at("/items/0/providerId").asString();
    return "/providers/" + id + "/rooms?cityCode=VN-HAN";
  }

  private static String search(String name) {
    return "/providers/search?city=Hanoi&country=VN&cityCode=VN-HAN&q="
        + URLEncoder.encode(name, StandardCharsets.UTF_8);
  }

  private JsonNode get(String path, int status) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10))
            .build();
    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(status);
    return new JsonMapper().readTree(response.body());
  }

  private static ConsumerRecord<String, byte[]> received(ProducerRecord<String, byte[]> sent) {
    return new ConsumerRecord<>(sent.topic(), 0, 0, sent.key(), sent.value());
  }
}
