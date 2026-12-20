package io.roomscanner.customer.discovery.adapters.out.pms;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import io.roomscanner.customer.discovery.application.SharedCatalogue.Market;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class CityListContractTest {
  private final JsonMapper json = new JsonMapper();
  private final CityListCodec codec = new CityListCodec();
  private final UUID correlation = UUID.fromString("8d1f4b6a-3e9c-4a7f-b2d5-6c0e9a1f4b83");

  @Test
  void consumesPinnedExampleFromTheOppositeSquad() throws Exception {
    byte[] bytes;
    try (var input = getClass().getResourceAsStream("/pms-cities.json")) {
      assertNotNull(input, "Missing PMS city fixture");
      bytes = new String(input.readAllBytes(), UTF_8).replace("\r\n", "\n").getBytes(UTF_8);
    }
    assertEquals(
        "44046834a31bfa85b1440e07806e73cf775e349c05fb75392422ca9e12c626b8",
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    var example = json.readTree(bytes);
    var expected = (ObjectNode) example.get("request");
    expected.put("squadCode", "SQUAD-10");
    assertEquals(
        expected,
        json.readTree(
            codec.request(
                UUID.fromString("2c7e9a41-5f3b-4d8e-9a6c-1b0f7d3e5a92"),
                correlation,
                Instant.parse("2026-11-28T10:00:00Z"),
                1)));
    var reply = (ObjectNode) example.get("reply");
    reply.put("squadCode", "SQUAD-10");
    assertThrows(
        IllegalArgumentException.class,
        () -> codec.read(json.writeValueAsBytes(reply), correlation));
    for (var item : reply.at("/payload/items")) ((ObjectNode) item).put("squadCode", "SQUAD-9");
    byte[] valid = json.writeValueAsBytes(reply);
    assertEquals(
        List.of(new Market("JP-TYO", "Tokyo", "SQUAD-9"), new Market("KR-SEL", "Seoul", "SQUAD-9")),
        codec.read(valid, correlation));
    assertThrows(IllegalArgumentException.class, () -> codec.read(valid, UUID.randomUUID()));
    for (String key : List.of("cityCode", "name", "timeZone", "countryCode", "squadCode")) {
      var wrong = reply.deepCopy();
      ((ObjectNode) wrong.at("/payload/items/0")).put(key, 12);
      assertThrows(
          IllegalArgumentException.class,
          () -> codec.read(json.writeValueAsBytes(wrong), correlation));
    }
    reply.put("version", "1");
    assertThrows(
        IllegalArgumentException.class,
        () -> codec.read(json.writeValueAsBytes(reply), correlation));
    reply.put("version", 1).put("status", "ERROR").putNull("payload");
    var error =
        reply
            .putObject("error")
            .put("code", "SEARCH_UNAVAILABLE")
            .put("message", "Retry")
            .put("retryable", true);
    assertThrows(
        TimeoutException.class, () -> codec.read(json.writeValueAsBytes(reply), correlation));
    error.put("retryable", "true");
    assertThrows(
        IllegalArgumentException.class,
        () -> codec.read(json.writeValueAsBytes(reply), correlation));
  }
}
