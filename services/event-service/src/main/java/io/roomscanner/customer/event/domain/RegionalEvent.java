package io.roomscanner.customer.event.domain;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public record RegionalEvent(
    UUID id, Details details, int revision, int scheduleVersion, Instant deletedAt) {
  public record Market(String city, String country, String cityCode, ZoneId timeZone) {
    public static final Market SEOUL = new Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
    public static final Market TOKYO = new Market("Tokyo", "JP", "JP-TYO", ZoneId.of("Asia/Tokyo"));

    private static final Map<String, Market> LOCAL =
        loadLocal(Market.class.getResourceAsStream("/local-event-city-directory.tsv"));

    public static Map<String, Market> localMarkets() {
      return LOCAL;
    }

    static Map<String, Market> loadLocal(InputStream input) {
      if (input == null)
        throw new IllegalStateException("Missing pinned local Event market directory");
      var markets = new HashMap<String, Market>();
      try (var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
        for (String row; (row = lines.readLine()) != null; ) {
          var fields = row.split("\t", -1);
          if (fields.length != 2
              || !fields[0].matches("(JP|KR)-[A-Z]{3}")
              || fields[1].isBlank()
              || !fields[1].equals(fields[1].strip())
              || fields[1].codePointCount(0, fields[1].length()) > 100)
            throw new IllegalStateException("Invalid local Event market");
          var code = fields[0];
          var zone = code.startsWith("JP-") ? TOKYO.timeZone() : SEOUL.timeZone();
          if (markets.put(code, new Market(fields[1], code.substring(0, 2), code, zone)) != null)
            throw new IllegalStateException("Duplicate local Event market");
        }
      } catch (IOException error) {
        throw new UncheckedIOException(error);
      }
      if (markets.isEmpty())
        throw new IllegalStateException("Empty pinned local Event market directory");
      return Map.copyOf(markets);
    }

    /** Registration of a shared city does not establish a dated suggestion route. */
    public boolean supportsLocalSuggestions() {
      return cityCode != null && equals(LOCAL.get(cityCode));
    }
  }

  public record Details(
      String name, String description, Market market, LocalDate startDate, LocalDate endDate) {
    public Details {
      if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > 200) {
        throw new IllegalArgumentException("An event needs a name of up to 200 characters");
      }
      if (description == null || description.codePointCount(0, description.length()) > 4000) {
        throw new IllegalArgumentException("An event needs a description of up to 4000 characters");
      }
      if (startDate == null || endDate == null || endDate.isBefore(startDate)) {
        throw new IllegalArgumentException("An event must end on or after its start date");
      }
    }

    private boolean sameSchedule(Details other) {
      return market.cityCode().equals(other.market.cityCode())
          && market.timeZone().equals(other.market.timeZone())
          && startDate.equals(other.startDate)
          && endDate.equals(other.endDate);
    }
  }

  public static RegionalEvent create(UUID id, Details details) {
    return new RegionalEvent(id, details, 1, 1, null);
  }

  public RegionalEvent update(Details next) {
    int version = details.sameSchedule(next) ? scheduleVersion : scheduleVersion + 1;
    return new RegionalEvent(id, next, revision + 1, version, deletedAt);
  }

  public RegionalEvent remove(Instant when) {
    return new RegionalEvent(id, details, revision + 1, scheduleVersion + 1, when);
  }
}
