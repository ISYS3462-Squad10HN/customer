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
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Search must never offer a hotel whose rooms are refused. Requests pass through the public API,
 * Discovery's Kafka adapter and the stand-in. Only the broker between them is replaced.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      FixtureDiscoveryApplication.NO_DATABASE,
      "discovery.catalogue.enabled=true",
      "discovery.catalogue.rooms=true",
      "discovery.catalogue.reply-group=roomscanner.cp.discovery.scope-test",
      "fixture.provider-kafka-password=fixture-password-0001",
      "spring.kafka.properties[security.protocol]=SASL_SSL"
    })
@Import({FixtureDiscoveryApplication.class, FixtureRoomScopeHttpTest.NoBroker.class})
class FixtureRoomScopeHttpTest {
  private static final Set<String> REPLIES =
      Set.of("rs.pp.cp.room-search.reply", "rs.pp.cp.provider-rooms.reply");
  private final HttpClient client = HttpClient.newHttpClient();
  @LocalServerPort int port;
  @Autowired FixtureProviderPortal portal;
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
              var reply = portal.answer(received(call.getArgument(0)));
              if (reply != null)
                ReflectionTestUtils.invokeMethod(
                    context.getBean("searchExchange"), "receive", received(reply));
              return CompletableFuture.completedFuture(null);
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"JP-TYO", "KR-SEL"})
  void everyHotelFoundInASupportedCityOpensItsRoomsWithTheSameIds(String city) throws Exception {
    assertEveryHotelOpens(city);
  }

  @ParameterizedTest
  @ValueSource(strings = {"JP-SPK", "KR-PUS"})
  void anotherCityIsRefusedInsteadOfOfferingHotelsWithoutRooms(String city) throws Exception {
    var refused = get(search(city), 400);
    assertThat(refused.path("code").asString()).isEqualTo("VALIDATION_FAILED");
    assertThat(refused.toString()).contains("cityCode", "ERR_INVALID_LOCATION");
    assertThat(refused.has("items")).isFalse();
    get("/providers/" + FixtureDiscoveryApplication.SPLIT_ID + "/rooms?cityCode=" + city, 400);
  }

  @Test
  void customersSeeTheOfferOnlyOnceTheyChooseDates() throws Exception {
    var hostel = FixtureBookingScenario.room("JP-TYO", "Nami Hostel").providerId();
    var rooms = "/providers/" + hostel + "/rooms?cityCode=JP-TYO";
    var arrival = LocalDate.now().plusDays(30);
    var dated =
        get(rooms + "&checkInDate=" + arrival + "&checkOutDate=" + arrival.plusDays(2), 200);
    assertThat(dated.at("/rooms/0/discountPolicy").isNull()).as("bunk room").isTrue();
    assertThat(dated.at("/rooms/1/discountPolicy/packageName").asString())
        .isEqualTo("Premium Stay 10% Off");
    assertThat(get(rooms, 200).at("/rooms/1/discountPolicy").isNull()).as("no dates").isTrue();
  }

  @Nested
  @TestPropertySource(properties = "discovery.catalogue.rooms=false")
  class WithRoomsOff {
    @Test
    void sapporoStillFindsHotelsAndOpensTheirRooms() throws Exception {
      assertEveryHotelOpens("JP-SPK");
    }
  }

  private void assertEveryHotelOpens(String city) throws Exception {
    var hotels = get(search(city), 200).path("items");
    assertThat(hotels.isEmpty()).isFalse();
    for (var hotel : hotels) {
      var id = hotel.path("providerId").asString();
      var rooms = get("/providers/" + id + "/rooms?cityCode=" + city, 200);
      assertThat(rooms.path("providerId").asString()).isEqualTo(id);
      assertThat(rooms.path("rooms").isEmpty()).isFalse();
      var room = rooms.path("rooms").get(0).path("roomId").asString();
      var detail = get("/providers/" + id + "/rooms/" + room + "?cityCode=" + city, 200);
      assertThat(detail.path("roomId").asString()).isEqualTo(room);
    }
  }

  private static String search(String code) {
    var market = FixtureMarkets.get(code);
    return "/providers/search?city="
        + URLEncoder.encode(market.city(), StandardCharsets.UTF_8)
        + "&country="
        + code.substring(0, 2)
        + "&cityCode="
        + code;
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
    var record = new ConsumerRecord<>(sent.topic(), 0, 0, sent.key(), sent.value());
    sent.headers().forEach(record.headers()::add);
    return record;
  }

  @TestConfiguration(proxyBeanMethods = false)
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
