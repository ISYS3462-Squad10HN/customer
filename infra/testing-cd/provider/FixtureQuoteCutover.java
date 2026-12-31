package io.roomscanner.customer.discovery.fixtures;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;

/**
 * Immutable first USD offset per quote partition, stored with the fixture's private recovery log.
 */
record FixtureQuoteCutover(List<Long> firstUsd, boolean recorded) {
  // Not a valid CP order ID. No hotel, customer, payment or credentials in this record.
  static final String KEY = "@fixture/pp-quote-currency";
  private static final String QUOTES = "rs.cp.pp.booking-quote.request";
  private static final String VERSION = "v1:" + QUOTES + ":";

  /** One candidate per responder lifetime, even when an acknowledgement or consumer is lost. */
  static final class Session {
    private List<Long> selected;
    private boolean witnessed;

    void observed() {
      witnessed = true;
    }

    FixtureQuoteCutover select(
        List<ConsumerRecord<String, byte[]>> history,
        Map<TopicPartition, Long> ends,
        boolean mayInitialize) {
      var snapshot = read(history, ends);
      if (witnessed && !snapshot.recorded()) throw invalid();
      if (selected == null && !mayInitialize && !snapshot.recorded()) return snapshot;
      if (selected == null) selected = snapshot.firstUsd();
      else if (snapshot.recorded() && !snapshot.firstUsd().equals(selected)) throw invalid();
      else if (!snapshot.recorded()) {
        // The second fetch may see fresh quote requests but not the earlier marker yet.
        if (selected.size() != snapshot.firstUsd().size()) throw invalid();
        for (int i = 0; i < selected.size(); i++) {
          if (selected.get(i) > snapshot.firstUsd().get(i)) throw invalid();
        }
      }
      witnessed |= snapshot.recorded();
      return new FixtureQuoteCutover(selected, snapshot.recorded());
    }
  }

  static FixtureQuoteCutover read(
      List<ConsumerRecord<String, byte[]>> history, Map<TopicPartition, Long> ends) {
    var partitions = ends.keySet().stream().filter(p -> p.topic().equals(QUOTES)).toList();
    var cutoff = new ArrayList<Long>();
    for (int i = 0; i < partitions.size(); i++) {
      Long end = ends.get(new TopicPartition(QUOTES, i));
      if (end == null || end < 0) throw invalid();
      cutoff.add(end);
    }
    if (cutoff.isEmpty()) throw invalid();
    List<Long> recorded = null;
    for (var record : history) {
      if (!isMarker(record)) continue;
      if (record.value() == null) throw invalid();
      String value = new String(record.value(), UTF_8);
      if (!value.startsWith(VERSION)) throw invalid();
      var values = value.substring(VERSION.length()).split(",", -1);
      if (values.length != cutoff.size()) throw invalid();
      var offsets = new ArrayList<Long>();
      for (int i = 0; i < values.length; i++) {
        if (!values[i].matches("0|[1-9][0-9]{0,18}")) throw invalid();
        long offset;
        try {
          offset = Long.parseLong(values[i]);
        } catch (NumberFormatException outsideLong) {
          throw invalid();
        }
        if (offset > cutoff.get(i)) throw invalid();
        offsets.add(offset);
      }
      if (recorded != null && !recorded.equals(offsets)) throw invalid();
      recorded = offsets;
    }
    return new FixtureQuoteCutover(
        List.copyOf(recorded == null ? cutoff : recorded), recorded != null);
  }

  static boolean isMarker(ConsumerRecord<String, byte[]> record) {
    return FixtureBookings.CLOSURES.equals(record.topic()) && KEY.equals(record.key());
  }

  ProducerRecord<String, byte[]> marker() {
    String offsets = String.join(",", firstUsd.stream().map(Object::toString).toList());
    return new ProducerRecord<>(FixtureBookings.CLOSURES, KEY, (VERSION + offsets).getBytes(UTF_8));
  }

  private static IllegalStateException invalid() {
    return new IllegalStateException(
        "Invalid fixture quote currency boundary; check the matched recovery log");
  }
}
