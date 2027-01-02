package io.roomscanner.customer.event.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

public record RegionalEvent(
    UUID id, Details details, int revision, int scheduleVersion, Instant deletedAt) {
  public record Market(String city, String country, String cityCode, ZoneId timeZone) {
    public static final Market SEOUL = new Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
    public static final Market TOKYO = new Market("Tokyo", "JP", "JP-TYO", ZoneId.of("Asia/Tokyo"));

    /** Registration of a shared city does not establish a dated suggestion route. */
    public boolean supportsLocalSuggestions() {
      return SEOUL.equals(this) || TOKYO.equals(this);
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
