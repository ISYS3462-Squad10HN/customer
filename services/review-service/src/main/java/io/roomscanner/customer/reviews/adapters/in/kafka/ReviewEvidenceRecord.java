package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence;
import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Only the committed, broker-authorized Commerce v1 record may reach the projection. */
final class ReviewEvidenceRecord {
  static final String TOPIC = "roomscanner.cp.commerce.booking";
  private static final int MAX_BYTES = 4096;
  private static final Set<String> FIELDS =
      Set.of(
          "version",
          "orderId",
          "customerId",
          "providerId",
          "appliedRevision",
          "reservationStatus",
          "eligibleFrom",
          "propertyTimeZone");
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private ReviewEvidenceRecord() {}

  static BookingEligibilityEvidence parse(ConsumerRecord<String, byte[]> record) {
    try {
      return decode(record);
    } catch (CharacterCodingException | RuntimeException invalid) {
      // Never include the payload, ids, or a parser/driver exception in diagnostic output.
      throw new IllegalArgumentException("Invalid Commerce review evidence");
    }
  }

  private static BookingEligibilityEvidence decode(ConsumerRecord<String, byte[]> record)
      throws CharacterCodingException {
    if (!TOPIC.equals(record.topic())
        || record.value() == null
        || record.value().length > MAX_BYTES) {
      throw new IllegalArgumentException();
    }
    var body =
        JSON.readTree(
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(record.value()))
                .toString());
    if (body == null
        || !body.isObject()
        || !FIELDS.containsAll(body.propertyNames())
        || integer(body.path("version")) != 1) {
      throw new IllegalArgumentException();
    }
    UUID order = uuid(body.path("orderId"));
    if (!order.toString().equals(record.key())) throw new IllegalArgumentException();
    var status = ReservationStatus.valueOf(text(body.path("reservationStatus")));
    if (status == ReservationStatus.UNKNOWN) throw new IllegalArgumentException();
    return new BookingEligibilityEvidence(
        order,
        uuid(body.path("customerId")),
        uuid(body.path("providerId")).toString(),
        integer(body.path("appliedRevision")),
        status,
        date(body.path("eligibleFrom")),
        zone(body.path("propertyTimeZone")));
  }

  private static long integer(JsonNode node) {
    if (!node.isIntegralNumber() || !node.canConvertToLong()) throw new IllegalArgumentException();
    return node.asLong();
  }

  private static String text(JsonNode node) {
    if (!node.isString()) throw new IllegalArgumentException();
    return node.asString();
  }

  private static UUID uuid(JsonNode node) {
    String spelling = text(node);
    UUID id = UUID.fromString(spelling);
    if (!id.toString().equals(spelling) || id.equals(new UUID(0, 0))) {
      throw new IllegalArgumentException();
    }
    return id;
  }

  private static LocalDate date(JsonNode node) {
    if (!node.isString()) return null;
    try {
      String spelling = node.asString();
      LocalDate value = LocalDate.parse(spelling);
      return spelling.length() == 10 && value.getYear() >= 1 && value.toString().equals(spelling)
          ? value
          : null;
    } catch (DateTimeParseException malformed) {
      return null;
    }
  }

  private static ZoneId zone(JsonNode node) {
    if (!node.isString()) return null;
    return switch (node.asString()) {
      case "Asia/Tokyo" -> ZoneId.of("Asia/Tokyo");
      case "Asia/Seoul" -> ZoneId.of("Asia/Seoul");
      default -> null;
    };
  }
}
