package io.roomscanner.customer.reviews.adapters.in.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import io.roomscanner.customer.reviews.application.RatingCalculator.*;
import io.roomscanner.customer.reviews.domain.FeedbackOption;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ProviderContractTest {
  private final JsonMapper json = new JsonMapper();

  @Test
  void matchesPinnedProviderBatchAndFailure() throws Exception {
    byte[] bytes;
    try (var input = getClass().getResourceAsStream("/provider-ratings.json")) {
      assertNotNull(input, "Missing Provider contract fixture");
      bytes = new String(input.readAllBytes(), UTF_8).replace("\r\n", "\n").getBytes(UTF_8);
    }
    assertEquals(
        "c17f336d807a01deaad9d7768fc26a9eacaf162367edcaea79f0e5cad9dd1e57",
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    var examples = json.readTree(bytes);
    var request = examples.get("twoProvidersDifferentShards");
    var payload = request.get("payload");
    var ids =
        List.of("0194e08c-8a21-7bd0-8c15-1e33cb4d1011", "0194e08c-8a21-7bd0-8c15-1e33cb4d1022");
    var record =
        new ConsumerRecord<String, byte[]>(
            "rs.pp.cp.rating-statistics.request",
            0,
            0,
            ids.getFirst(),
            json.writeValueAsBytes(payload));
    request
        .get("headers")
        .properties()
        .forEach(
            entry ->
                record.headers().add(entry.getKey(), entry.getValue().asString().getBytes(UTF_8)));
    var service = mock(ProviderRatingService.class);
    var adapter = new RatingKafkaAdapter(service);
    var food = new Preset(FeedbackOption.SERVICE_FOOD_DELICIOUS, 21, 35, new BigDecimal("60.0"));
    var convenience = new Preset(FeedbackOption.SERVICE_CONVENIENT, 28, 35, new BigDecimal("80.0"));
    var scores =
        Map.of(
            RatingCategory.SERVICE,
                new Subcategory(new Score(40, new BigDecimal("4.8")), List.of(food, convenience)),
            RatingCategory.FRIENDLINESS,
                new Subcategory(new Score(39, new BigDecimal("4.9")), List.of()),
            RatingCategory.ROOM, new Subcategory(new Score(41, new BigDecimal("4.6")), List.of()));
    when(service.statistics(ids))
        .thenReturn(
            List.of(
                new Statistics(ids.getFirst(), new Score(42, new BigDecimal("4.7")), scores),
                new Statistics(ids.getLast(), new Score(0, null), Map.of())))
        .thenThrow(new IllegalStateException());
    for (String name : List.of("calculated", "requiredShardUnavailable")) {
      var reply = adapter.reply(record).orElseThrow();
      assertEquals(request.at("/headers/replyTo").asString(), reply.topic());
      assertEquals(record.key(), reply.key());
      assertEquals(
          examples.get(name).at("/headers/correlationId").asString(),
          new String(reply.headers().lastHeader("correlationId").value(), UTF_8));
      assertEquals(examples.get(name).get("payload"), json.readTree(reply.value()));
    }
    var broken =
        new ConsumerRecord<String, byte[]>(
            record.topic(),
            0,
            0,
            record.key(),
            json.writeValueAsBytes(Map.of("providerIds", record.key())));
    record.headers().forEach(broken.headers()::add);
    assertEquals(
        "ERR_INVALID_REQUEST",
        json.readTree(adapter.reply(broken).orElseThrow().value())
            .at("/error/errorCode")
            .asString());
    verify(service, times(2)).statistics(ids);
    verifyNoMoreInteractions(service);
  }
}
