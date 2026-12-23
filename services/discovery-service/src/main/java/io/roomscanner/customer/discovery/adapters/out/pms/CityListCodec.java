package io.roomscanner.customer.discovery.adapters.out.pms;

import io.roomscanner.customer.discovery.application.SharedCatalogue;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PMS-API-01 proposal. No listener or network access. */
public final class CityListCodec {
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .build();

  public byte[] request(UUID message, UUID correlation, Instant sent, int attempt) {
    require(attempt > 0);
    return json.writeValueAsBytes(
        Map.of(
            "messageId",
            message.toString(),
            "correlationId",
            correlation.toString(),
            "type",
            "CityListRequest",
            "version",
            1,
            "source",
            "CP",
            "squadCode",
            SharedCatalogue.REQUESTER,
            "replyTo",
            "pms.search.cities.response",
            "attempt",
            attempt,
            "sentAt",
            sent.toString(),
            "payload",
            Map.of()));
  }

  public List<SharedCatalogue.Market> read(byte[] bytes, UUID correlation)
      throws java.util.concurrent.TimeoutException {
    var reply = json.readTree(bytes);
    require(reply != null && reply.isObject());
    require("CityListResponse".equals(text(reply, "type")) && "PMS".equals(text(reply, "source")));
    require(SharedCatalogue.REQUESTER.equals(text(reply, "squadCode")));
    require(correlation.toString().equals(text(reply, "correlationId")));
    require(reply.path("version").isInt() && reply.get("version").asInt() == 1);
    String id = text(reply, "messageId");
    require(UUID.fromString(id).toString().equalsIgnoreCase(id));
    Instant.parse(text(reply, "sentAt"));
    var status = text(reply, "status");
    if ("ERROR".equals(status)) {
      var error = reply.path("error");
      require(reply.path("payload").isNull() && "SEARCH_UNAVAILABLE".equals(text(error, "code")));
      require(error.path("retryable").isBoolean() && error.get("retryable").asBoolean());
      text(error, "message");
      throw new java.util.concurrent.TimeoutException("PMS city search unavailable");
    }
    var items = reply.at("/payload/items");
    require("OK".equals(status) && !reply.has("error") && items.isArray());
    var result = new ArrayList<SharedCatalogue.Market>();
    for (var item : items) {
      var owner = text(item, "squadCode");
      require(owner.matches("SQUAD-[0-9]+") && !SharedCatalogue.REQUESTER.equals(owner));
      var code = text(item, "cityCode");
      require(
          code.matches("[A-Z]{2}-[A-Z]{3}")
              && code.substring(0, 2).equals(text(item, "countryCode")));
      ZoneId.of(text(item, "timeZone"));
      result.add(new SharedCatalogue.Market(code, text(item, "name"), owner));
    }
    return List.copyOf(result);
  }

  private static String text(JsonNode node, String key) {
    var value = node.path(key);
    require(value.isString() && !value.asString().isBlank());
    return value.asString();
  }

  private static void require(boolean accepted) {
    if (!accepted) throw new IllegalArgumentException("Invalid PMS city message");
  }
}
