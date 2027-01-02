package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import io.roomscanner.customer.reviews.application.RatingCalculator;
import io.roomscanner.customer.reviews.domain.RatingCategory;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Local PP aggregate boundary. No review, customer, order or physical-shard DTO is serialized. */
public final class RatingKafkaAdapter {
  public static final String REQUEST_TOPIC = "rs.pp.cp.rating-statistics.request";
  public static final String REPLY_TOPIC = "rs.cp.pp.rating-statistics.reply";
  private final ProviderRatingService ratings;
  private final JsonMapper json =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  public RatingKafkaAdapter(ProviderRatingService ratings) {
    this.ratings = java.util.Objects.requireNonNull(ratings);
  }

  public record Error(String errorCode, String message) {}

  public record Preset(
      String starGroup,
      String optionCode,
      String label,
      long selectionCount,
      BigDecimal percentage) {}

  public record Category(
      String category, BigDecimal averageScore, long ratingCount, List<Preset> presetOptions) {}

  public record Provider(
      String providerId,
      BigDecimal overallRating,
      long overallRatingCount,
      List<Category> subcategories) {}

  public record Reply(String status, List<Provider> providers, Error error) {}

  public Optional<ProducerRecord<String, byte[]>> reply(ConsumerRecord<String, byte[]> record) {
    if (record == null || !REQUEST_TOPIC.equals(record.topic())) return Optional.empty();
    // A reply must copy a valid PP provider key. Do not echo a null or arbitrarily large
    // malformed key into the reply producer, where it could stop the listener on every replay.
    if (!validProviderKey(record.key())) return Optional.empty();
    String correlation;
    try {
      correlation = header(record.headers(), "correlationId");
      if (!correlation.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"))
        return Optional.empty();
      UUID.fromString(correlation);
      String key = header(record.headers(), "idempotencyKey");
      int keyLength = key.codePointCount(0, key.length());
      if (keyLength < 16
          || keyLength > 128
          || !REPLY_TOPIC.equals(header(record.headers(), "replyTo"))) return Optional.empty();
      OffsetDateTime.parse(header(record.headers(), "sentAt"));
    } catch (Exception invalidHeader) {
      return Optional.empty();
    }
    List<String> ids;
    try {
      ids = providers(record);
    } catch (RuntimeException | CharacterCodingException invalid) {
      return response(
          record,
          correlation,
          new Reply(
              "FAILURE",
              List.of(),
              new Error("ERR_INVALID_REQUEST", "Invalid rating statistics request.")));
    }
    Reply result;
    try {
      result =
          new Reply(
              "SUCCESS",
              ratings.statistics(ids).stream().map(RatingKafkaAdapter::provider).toList(),
              null);
    } catch (RuntimeException unavailable) {
      result =
          new Reply(
              "FAILURE",
              List.of(),
              new Error(
                  "ERR_RATING_SHARD_UNAVAILABLE",
                  "Could not read all requested ratings; retry the batch."));
    }
    return response(record, correlation, result);
  }

  private static boolean validProviderKey(String key) {
    return key != null && !key.isBlank() && key.codePointCount(0, key.length()) <= 64;
  }

  private List<String> providers(ConsumerRecord<String, byte[]> record)
      throws CharacterCodingException {
    if (record.value() == null || record.value().length > 65536)
      throw new IllegalArgumentException();
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(record.value()))
            .toString();
    var body = json.readTree(text);
    if (!body.isObject() || !body.path("providerIds").isArray())
      throw new IllegalArgumentException();
    var ids = new ArrayList<String>();
    for (var id : body.path("providerIds")) {
      if (!id.isString()) throw new IllegalArgumentException();
      String providerId = id.asString();
      if (providerId.codePointCount(0, providerId.length()) > 64)
        throw new IllegalArgumentException();
      ids.add(providerId);
    }
    ProviderRatingService.validate(ids);
    if (!ids.getFirst().equals(record.key())) throw new IllegalArgumentException();
    return ids;
  }

  private Optional<ProducerRecord<String, byte[]>> response(
      ConsumerRecord<String, byte[]> record, String correlation, Reply result) {
    var reply =
        new ProducerRecord<String, byte[]>(
            REPLY_TOPIC, record.key(), json.writeValueAsBytes(result));
    reply.headers().add("correlationId", correlation.getBytes(StandardCharsets.UTF_8));
    return Optional.of(reply);
  }

  private static String header(Headers headers, String name) throws Exception {
    var values = headers.headers(name).iterator();
    if (!values.hasNext()) throw new IllegalArgumentException();
    var bytes = values.next().value();
    if (values.hasNext() || bytes == null || bytes.length > 512)
      throw new IllegalArgumentException();
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString();
  }

  private static Provider provider(RatingCalculator.Statistics statistics) {
    var categories = new ArrayList<Category>();
    for (var category : RatingCategory.values()) {
      var value = statistics.subcategories().get(category);
      if (value == null) continue;
      categories.add(
          new Category(
              category.name(),
              value.score().average(),
              value.score().count(),
              value.presets().stream()
                  .map(
                      preset ->
                          new Preset(
                              preset.option().band().code(),
                              preset.option().name(),
                              preset.option().label(),
                              preset.selectionCount(),
                              preset.percentage()))
                  .toList()));
    }
    return new Provider(
        statistics.providerId(),
        statistics.overall().average(),
        statistics.overall().count(),
        List.copyOf(categories));
  }
}
