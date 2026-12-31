package io.roomscanner.customer.discovery.fixtures;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** When the stand-in sends its reply. Testers pick a case by search text or by hotel. */
enum FixtureDelivery {
  NORMAL("", List.of(), Duration.ZERO),
  NO_ANSWER("test no answer", List.of("Mori Retreat", "Sori Retreat", "Sen Retreat")),
  // Longer than one search attempt, so CP asks again and then succeeds.
  SLOW("test slow answer", List.of(), Duration.ofSeconds(3)),
  // Longer than CP waits for a search or a room list, so it must ignore this reply.
  LATE(
      "test late answer",
      List.of("Aoi Residence", "Bom Residence", "Tre Residence"),
      Duration.ofSeconds(10)),
  REPEATED(
      "test repeated answer",
      List.of("Kumo House", "Dalsoop House", "May House"),
      Duration.ZERO,
      Duration.ZERO);

  private final String searchText;
  private final List<String> hotels;
  private final List<Duration> sendAfter;

  FixtureDelivery(String searchText, List<String> hotels, Duration... sendAfter) {
    this.searchText = searchText;
    this.hotels = hotels;
    this.sendAfter = List.of(sendAfter);
  }

  static FixtureDelivery forSearch(String text) {
    var typed = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
    return Stream.of(values())
        .filter(delivery -> delivery.searchText.equals(typed))
        .findFirst()
        .orElse(NORMAL);
  }

  /** An event keeps its own name, so the phrase may stand anywhere in it. */
  static FixtureDelivery forEvent(String name) {
    var text = name == null ? "" : name.toLowerCase(Locale.ROOT);
    return Stream.of(values())
        .filter(delivery -> delivery != NORMAL && text.contains(delivery.searchText))
        .findFirst()
        .orElse(NORMAL);
  }

  static FixtureDelivery forHotel(String name) {
    return Stream.of(values())
        .filter(delivery -> delivery.hotels.stream().anyMatch(name::endsWith))
        .findFirst()
        .orElse(NORMAL);
  }

  /** One entry for each copy of the reply, counted from the request. */
  List<Duration> sendAfter() {
    return sendAfter;
  }
}
