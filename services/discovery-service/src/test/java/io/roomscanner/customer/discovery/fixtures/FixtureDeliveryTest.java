package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/** Testers choose when the stand-in's reply arrives. */
class FixtureDeliveryTest {
  private static final String SEARCH = "rs.cp.pp.room-search.request";
  private static final String ROOMS = "rs.cp.pp.provider-rooms.request";
  // How long SearchExchange waits: four tries for a search, one for a room list.
  private static final Duration SEARCH_TRY = Duration.ofSeconds(2);
  private static final Duration SEARCH_WAIT = Duration.ofMillis(8_700);
  private static final Duration ROOMS_WAIT = Duration.ofMillis(1_700);
  private final FixtureProviderPortal portal =
      new FixtureProviderPortal(FixtureDiscoveryApplication.syntheticCatalogue("", ""));

  @Test
  void anOrdinaryRequestGetsOneReplyAtOnce() {
    assertThat(search("")).containsExactly(Duration.ZERO);
    assertThat(search("Bay Hotel")).containsExactly(Duration.ZERO);
    assertThat(rooms("JP-TYO", "Tokyo Bay Hotel")).containsExactly(Duration.ZERO);
  }

  @Test
  void theSearchBoxChoosesWhenTheReplyArrives() {
    assertThat(search("test no answer")).isEmpty();
    assertThat(search("test repeated answer")).containsExactly(Duration.ZERO, Duration.ZERO);
    assertThat(search(" Test Slow Answer "))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isBetween(SEARCH_TRY, SEARCH_WAIT));
    assertThat(search("test late answer"))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(SEARCH_WAIT));
  }

  @ParameterizedTest
  @CsvSource({"JP-TYO,Tokyo,Mori,Aoi,Kumo", "KR-SEL,Seoul,Sori,Bom,Dalsoop"})
  void theHotelChoosesWhenItsRoomsArrive(
      String market, String city, String silent, String late, String repeated) {
    assertThat(rooms(market, city + " " + silent + " Retreat")).isEmpty();
    assertThat(rooms(market, city + " " + late + " Residence"))
        .singleElement()
        .satisfies(delay -> assertThat(delay).isGreaterThan(ROOMS_WAIT));
    assertThat(rooms(market, city + " " + repeated + " House"))
        .containsExactly(Duration.ZERO, Duration.ZERO);
  }

  @Test
  void aTestPhraseStillReturnsTheCitysHotels() {
    var reply =
        portal.answer(request(SEARCH, "rs.pp.cp.room-search.reply", tokyo("test slow answer")));
    var page = new JsonMapper().readTree(reply.value());
    assertThat(page.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(page.path("items")).hasSize(5);
  }

  @Test
  void anUnreadableRequestIsRejectedAtOnce() {
    assertThat(portal.sendAfter(request(SEARCH, "", "{"))).containsExactly(Duration.ZERO);
    assertThat(portal.sendAfter(request(ROOMS, "", "{}"))).containsExactly(Duration.ZERO);
    assertThat(portal.sendAfter(request("other", "", "{}"))).containsExactly(Duration.ZERO);
  }

  private List<Duration> search(String name) {
    return portal.sendAfter(request(SEARCH, "", tokyo(name)));
  }

  private List<Duration> rooms(String market, String hotel) {
    var id =
        FixtureDiscoveryApplication.providers(FixtureMarkets.get(market), null, null).stream()
            .filter(provider -> provider.name().equals(hotel))
            .findFirst()
            .orElseThrow()
            .id();
    return portal.sendAfter(
        request(ROOMS, "", "{\"providerId\":\"" + id + "\",\"cityCode\":\"" + market + "\"}"));
  }

  private static String tokyo(String name) {
    return """
    {"matchMode":"EXACT","city":"Tokyo","country":"JP","cityCode":"JP-TYO","limit":5,"q":"%s"}"""
        .formatted(name);
  }

  private static ConsumerRecord<String, byte[]> request(String topic, String replyTo, String body) {
    var id = UUID.randomUUID().toString();
    var record = new ConsumerRecord<String, byte[]>(topic, 0, 0, id, body.getBytes(UTF_8));
    record.headers().add("correlationId", id.getBytes(UTF_8));
    record.headers().add("replyTo", replyTo.getBytes(UTF_8));
    return record;
  }
}
