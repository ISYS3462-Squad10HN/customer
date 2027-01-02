package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;

import io.roomscanner.customer.reviews.domain.BookingEligibilityEvidence.ReservationStatus;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class ReviewEvidenceRecordTest {
  static final String ORDER = "019af234-5100-7000-8d00-000000000001";
  static final String OWNER = "019af234-5100-7000-8d00-000000000002";
  static final String PROVIDER = "10b585c2-146d-4be1-aefb-bffe77ba0749";
  static final String CONFIRMED =
      """
      {"version":1,"orderId":"%s","customerId":"%s","providerId":"%s",
      "appliedRevision":3,"reservationStatus":"CONFIRMED",
      "eligibleFrom":"2027-01-12","propertyTimeZone":"Asia/Tokyo"}
      """
          .formatted(ORDER, OWNER, PROVIDER)
          .strip();

  @Test
  void consumesTheCommerceSnapshotAndDoesNotInferMissingDateOrZone() {
    var evidence = ReviewEvidenceRecord.parse(record(0, 2, CONFIRMED));
    assertEquals(ORDER, evidence.orderId().toString());
    assertEquals(OWNER, evidence.customerId().toString());
    assertEquals(PROVIDER, evidence.providerId());
    assertEquals(3, evidence.appliedRevision());
    assertEquals(ReservationStatus.CONFIRMED, evidence.reservationStatus());
    assertEquals(LocalDate.of(2027, 1, 12), evidence.eligibleFrom());
    assertEquals(ZoneId.of("Asia/Tokyo"), evidence.propertyTimeZone());
    var seoul =
        ReviewEvidenceRecord.parse(record(1, 1, CONFIRMED.replace("Asia/Tokyo", "Asia/Seoul")));
    assertEquals(ZoneId.of("Asia/Seoul"), seoul.propertyTimeZone());

    var missing =
        ReviewEvidenceRecord.parse(
            record(1, 1, CONFIRMED.substring(0, CONFIRMED.indexOf(",\n\"eligibleFrom\"")) + "}"));
    assertNull(missing.eligibleFrom());
    assertNull(missing.propertyTimeZone());
    var malformed =
        ReviewEvidenceRecord.parse(
            record(
                1, 1, CONFIRMED.replace("2027-01-12", "2027-02-30").replace("Asia/Tokyo", "UTC")));
    assertNull(malformed.eligibleFrom());
    assertNull(malformed.propertyTimeZone());
    assertEquals(
        ReservationStatus.CANCELLED_BY_PROVIDER,
        ReviewEvidenceRecord.parse(
                record(
                    0,
                    3,
                    CONFIRMED
                        .replace("CONFIRMED", "CANCELLED_BY_PROVIDER")
                        .replace("2027-01-12", "unknown")))
            .reservationStatus());
  }

  @Test
  void rejectsForeignAndMalformedRecordsWithoutLeakingIdentifiers() {
    for (String invalid :
        new String[] {
          "{}",
          "null",
          CONFIRMED + "{}",
          CONFIRMED.replace("\"version\":1", "\"version\":2"),
          CONFIRMED.replace("\"version\":1", "\"version\":1,\"version\":1"),
          CONFIRMED.replace("\"version\":1", "\"version\":1.0"),
          CONFIRMED.replace("\"appliedRevision\":3", "\"appliedRevision\":-1"),
          CONFIRMED.replace("\"appliedRevision\":3", "\"appliedRevision\":9223372036854775808"),
          CONFIRMED.replace("\"appliedRevision\":3", "\"appliedRevision\":\"3\""),
          CONFIRMED.replace("\"appliedRevision\":3", "\"appliedRevision\":3,\"payment\":\"PAID\""),
          CONFIRMED.replace("CONFIRMED", "UNKNOWN"),
          CONFIRMED.replace(PROVIDER, "non-canonical"),
          CONFIRMED.replace(OWNER, "00000000-0000-0000-0000-000000000000"),
          " ".repeat(4097)
        }) {
      var failure =
          assertThrows(
              IllegalArgumentException.class,
              () -> ReviewEvidenceRecord.parse(record(0, 0, invalid)));
      assertEquals("Invalid Commerce review evidence", failure.getMessage());
      assertNull(failure.getCause());
    }
    for (var record :
        java.util.List.of(
            new ConsumerRecord<>(
                ReviewEvidenceRecord.TOPIC,
                0,
                0,
                OWNER,
                CONFIRMED.getBytes(StandardCharsets.UTF_8)),
            new ConsumerRecord<>(
                "foreign-topic", 0, 0, ORDER, CONFIRMED.getBytes(StandardCharsets.UTF_8)),
            new ConsumerRecord<String, byte[]>(ReviewEvidenceRecord.TOPIC, 0, 0, ORDER, null),
            new ConsumerRecord<>(
                ReviewEvidenceRecord.TOPIC, 0, 0, ORDER, new byte[] {(byte) 0xc3}))) {
      assertThrows(IllegalArgumentException.class, () -> ReviewEvidenceRecord.parse(record));
    }
  }

  static ConsumerRecord<String, byte[]> record(int partition, long offset, String body) {
    return new ConsumerRecord<>(
        ReviewEvidenceRecord.TOPIC,
        partition,
        offset,
        ORDER,
        body.getBytes(StandardCharsets.UTF_8));
  }
}
