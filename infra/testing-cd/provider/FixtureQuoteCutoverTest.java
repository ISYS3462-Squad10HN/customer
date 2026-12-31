package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Synthetic old request/receipt data drives the first upgrade, crash, restart and rollback checks.
 */
class FixtureQuoteCutoverTest extends FixtureBookingScenario {
  private static final String QUOTES = "rs.cp.pp.booking-quote.request";
  private static final TopicPartition P0 = new TopicPartition(QUOTES, 0);
  private static final TopicPartition P1 = new TopicPartition(QUOTES, 1);
  private static final String PREFIX = "v1:" + QUOTES + ":";

  private static ConsumerRecord<String, byte[]> marker(byte[] value) {
    return new ConsumerRecord<>(FixtureBookings.CLOSURES, 0, 0, FixtureQuoteCutover.KEY, value);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "v2",
        "v1:wrong-topic:0,0",
        PREFIX + "-1,0",
        PREFIX + "0,",
        PREFIX + "0,9223372036854775808",
        PREFIX + "0,6",
        PREFIX + "1"
      })
  void invalidTombstonedOrOutOfRangeMarkerStopsRecovery(String value) {
    var history = List.of(marker(value == null ? null : value.getBytes(UTF_8)));
    assertThatThrownBy(() -> FixtureQuoteCutover.read(history, Map.of(P0, 4L, P1, 5L)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void migrationRecordsAllPartitionBoundariesOnceAndNeverRecalculatesThem() {
    var first = FixtureQuoteCutover.read(List.of(), Map.of(P0, 4L, P1, 5L));
    assertThat(first.firstUsd()).containsExactly(4L, 5L);
    assertThat(first.recorded()).isFalse();
    var kept = marker(first.marker().value());
    var grew = Map.of(P0, 43L, P1, 52L);
    var second = FixtureQuoteCutover.read(List.of(kept, kept), grew);
    assertThat(second.firstUsd()).isEqualTo(first.firstUsd());
    assertThat(second.recorded()).isTrue();
    var conflict = marker((PREFIX + "7,5").getBytes(UTF_8));
    assertThatThrownBy(() -> FixtureQuoteCutover.read(List.of(kept, conflict), grew))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> FixtureQuoteCutover.read(List.of(kept), Map.of(P0, 0L, P1, 0L)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aNewConsumerCannotReplaceAnUncertainMarkerWithLaterEndOffsets() {
    var session = new FixtureQuoteCutover.Session();
    var first = session.select(List.of(), Map.of(P0, 4L, P1, 0L), true);
    var grew = Map.of(P0, 8L, P1, 3L);
    var retry = session.select(List.of(), grew, true);
    assertThat(retry.firstUsd()).isEqualTo(first.firstUsd());
    assertThat(retry.marker().value()).containsExactly(first.marker().value());
    var recovered = session.select(List.of(marker(first.marker().value())), grew, true);
    assertThat(recovered.recorded()).isTrue();
    assertThatThrownBy(() -> session.select(List.of(), grew, true))
        .isInstanceOf(IllegalStateException.class);
    assertThat(recovered.firstUsd()).isEqualTo(first.firstUsd());
    assertThatThrownBy(
            () -> session.select(List.of(marker((PREFIX + "8,3").getBytes(UTF_8))), grew, true))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void ordinarySignedBridgeKeepsLegacyTermsAndNeverCreatesAMarker() {
    var seoul = room("KR-SEL", "Haebit Villa");
    var saved = new ArrayList<ProducerRecord<String, byte[]>>();
    bookings = new FixtureBookings(new FixtureQuoteCutover.Session(), false);
    bookings.restore(List.of(), Map.of(P0, 0L), saved::add);
    var old = ask("booking-quote", "{" + stay(seoul) + "}");
    assertThat(old.path("currency").asString()).isEqualTo("KRW");
    assertThat(old.path("amountMinor").asLong()).isEqualTo(seoul.price() * 1400L * 2);
    assertThat(saved).isEmpty();
  }

  @Test
  void firstLiveRequestUsesItsOwnPartitionBoundary() {
    var seoul = room("KR-SEL", "Haneul Suites");
    var original = request("booking-quote", "{" + stay(seoul) + "}");
    var firstLive =
        new ConsumerRecord<>(
            original.topic(),
            1,
            5,
            original.timestamp(),
            original.timestampType(),
            0,
            0,
            original.key(),
            original.value(),
            original.headers(),
            java.util.Optional.empty());
    bookings.restore(List.of(), Map.of(P0, 11L, P1, 5L), ignored -> {});
    var quote = json(bookings.answer(firstLive));
    assertThat(quote.path("currency").asString()).isEqualTo("USD");
    assertThat(quote.path("amountMinor").asLong()).isEqualTo(seoul.price() * 100L * 2);
  }

  @Test
  void failedCutoverAfterDurableMarkerRollsBackToAReaderWithOldAndNewRefundsIntact() {
    var seoul = room("KR-SEL", "Haebit Villa");
    long won = seoul.price() * 1400L * 2;
    var oldId = FixtureBooking.stableId("quote", order, 0);
    var old =
        new JsonMapper()
            .createObjectNode()
            .put("quoteId", oldId)
            .put("currency", "KRW")
            .put("amountMinor", won);
    request("booking-quote", "{" + stay(seoul) + "}");
    request("booking-create", create(seoul, old, payment(old)));
    var saved = new ArrayList<ProducerRecord<String, byte[]>>();
    assertThatThrownBy(
            () ->
                bookings.restore(
                    List.copyOf(history),
                    Map.of(P0, 1L),
                    record -> {
                      saved.add(record);
                      throw new IllegalStateException(
                          "synthetic apply failure after marker append");
                    }))
        .hasMessageContaining("synthetic apply failure");
    assertThat(saved).hasSize(1);
    history.add(marker(saved.getFirst().value()));
    // Discard the failed writer. The previous compatible signed image initializes nothing itself.
    bookings = new FixtureBookings(new FixtureQuoteCutover.Session(), false);
    bookings.restore(List.copyOf(history), Map.of(P0, 1L), saved::add);
    var oldRetry = ask("booking-quote", "{" + stay(seoul) + "}");
    assertThat(oldRetry.path("quoteId").asString()).isEqualTo(oldId);
    assertThat(oldRetry.path("currency").asString()).isEqualTo("KRW");
    assertThat(oldRetry.path("amountMinor").asLong()).isEqualTo(won);

    var fresh = new FixtureBookingScenario();
    fresh.bookings = bookings;
    fresh.history.addAll(history);
    var usd = fresh.ask("booking-quote", "{" + fresh.stay(seoul) + "}");
    assertThat(usd.path("currency").asString()).isEqualTo("USD");
    assertThat(usd.path("amountMinor").asLong()).isEqualTo(seoul.price() * 100L * 2);
    fresh.ask("booking-create", fresh.create(seoul, usd, payment(usd)));

    var restored = new FixtureBookings(new FixtureQuoteCutover.Session(), false);
    var end = Map.of(P0, (long) fresh.history.size());
    restored.restore(fresh.history.reversed(), end, saved::add);
    assertThat(saved).as("the original marker is not overwritten").hasSize(1);
    bookings = restored;
    fresh.bookings = restored;
    later(LONG_AFTER);
    fresh.later(LONG_AFTER);
    for (var scenario : List.of(this, fresh)) {
      var accepted = scenario == this ? old : usd;
      var state = scenario.status();
      assertThat(state.path("reservation").path("bookingStatus").asString())
          .isEqualTo("CANCELLED_BY_PROVIDER");
      var refund = state.path("paymentDecision");
      assertThat(refund.path("action").asString()).isEqualTo("REFUND");
      assertThat(refund.get("currency")).isEqualTo(accepted.get("currency"));
      assertThat(refund.path("amountMinor").asLong())
          .isEqualTo(accepted.path("amountMinor").asLong());
    }

    // A lost marker or an unmatched rollback snapshot must not invent a price-mismatch refund.
    var lost =
        fresh.history.stream().filter(record -> !FixtureQuoteCutover.isMarker(record)).toList();
    assertThatThrownBy(() -> new FixtureBookings().restore(lost, end, saved::add))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Retained capture");
    var wrong = new ArrayList<>(lost);
    wrong.add(marker((PREFIX + "0").getBytes(UTF_8)));
    assertThatThrownBy(() -> new FixtureBookings().restore(wrong, end, saved::add))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Retained capture");
    assertThat(saved).hasSize(1);
  }
}
