package io.roomscanner.customer.event.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FavouriteSuggestionScheduleTest {
  private static final UUID EVENT = UUID.randomUUID();
  private static final RegionalEvent.Market VIET_TRI =
      new RegionalEvent.Market("Viet Tri", "VN", "VN-VTT", ZoneId.of("Asia/Ho_Chi_Minh"));
  private static final RegionalEvent.Market SEOUL =
      new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
  private static final LocalDate START = LocalDate.parse("2027-04-12");
  private static final LocalDate END = LocalDate.parse("2027-04-18");
  private static final Instant EARLY = Instant.parse("2026-12-12T03:00:00Z");
  private static final Instant CUTOFF = Instant.parse("2027-02-10T17:00:00Z");

  private final RegionalEvent event =
      RegionalEvent.create(EVENT, details(VIET_TRI, START, END, "Festival"));

  @Test
  void canvasEarlyFavouriteWaitsUntilFebruaryEleventhInTheEventZone() {
    FavouriteSuggestionSchedule plan = plan(event, EARLY);

    assertEquals(CUTOFF, plan.dueAt());
    assertEquals(
        LocalDate.parse("2027-02-11"), LocalDate.ofInstant(plan.dueAt(), VIET_TRI.timeZone()));
    assertFalse(plan.canDispatch(event, CUTOFF.minusNanos(1), true, true));
    assertTrue(plan.canDispatch(event, CUTOFF, true, true));
  }

  @Test
  void seoulRehearsalChecksEligibilityOnBothSidesOfMidnightAndDuringTheEvent() {
    RegionalEvent seoul = RegionalEvent.create(EVENT, details(SEOUL, START, END, "Festival"));
    Instant cutoff = Instant.parse("2027-02-10T15:00:00Z");
    Instant before = cutoff.minusMillis(1);
    Instant after = cutoff.plusMillis(1);
    Instant ongoing = Instant.parse("2027-04-14T03:00:00Z");
    FavouriteSuggestionSchedule scheduled = plan(seoul, before);

    assertEquals(cutoff, scheduled.dueAt());
    assertFalse(scheduled.canDispatch(seoul, before, true, true));
    assertTrue(scheduled.canDispatch(seoul, cutoff, true, true));
    assertFalse(scheduled.canDispatch(seoul, cutoff, false, true));
    assertFalse(scheduled.canDispatch(seoul, cutoff, true, false));
    assertEquals(after, plan(seoul, after).dueAt());
    assertEquals(ongoing, plan(seoul, ongoing).dueAt());
    assertTrue(plan(seoul, ongoing).canDispatch(seoul, ongoing, true, true));
  }

  @Test
  void cutoffAndFebruaryFifteenthFavouritesAreImmediatelyDue() {
    Instant februaryFifteenth = Instant.parse("2027-02-15T02:00:00Z");

    assertEquals(CUTOFF, plan(event, CUTOFF).dueAt());
    assertEquals(februaryFifteenth, plan(event, februaryFifteenth).dueAt());
  }

  @Test
  void letsAnOngoingEventRunThroughItsLastLocalDay() {
    Instant beforeEnd = Instant.parse("2027-04-18T16:59:59Z");
    Instant afterEnd = Instant.parse("2027-04-18T17:00:00Z");
    FavouriteSuggestionSchedule plan = plan(event, beforeEnd);

    assertEquals(beforeEnd, plan.dueAt());
    assertTrue(plan.canDispatch(event, beforeEnd, true, true));
    assertFalse(plan.canDispatch(event, afterEnd, true, true));
    assertTrue(plan.refresh(event, afterEnd).isEmpty());
    assertTrue(FavouriteSuggestionSchedule.plan(event, afterEnd).isEmpty());
  }

  @Test
  void subtractsCalendarMonthsBeforeTheExtraDayAtMonthEnd() {
    LocalDate start = LocalDate.parse("2027-08-31");
    RegionalEvent monthEnd = RegionalEvent.create(EVENT, details(SEOUL, start, start, "Festival"));

    assertEquals(Instant.parse("2027-06-28T15:00:00Z"), plan(monthEnd, EARLY).dueAt());
  }

  @Test
  void changesTheCutoffInstantAndInvalidatesTheOldPlanWhenTheMarketChanges() {
    FavouriteSuggestionSchedule old = plan(event, EARLY);
    RegionalEvent moved = event.update(details(SEOUL, START, END, "Festival"));
    FavouriteSuggestionSchedule refreshed = old.refresh(moved, EARLY).orElseThrow();

    assertEquals(Instant.parse("2027-02-10T15:00:00Z"), refreshed.dueAt());
    assertEquals(moved.scheduleVersion(), refreshed.scheduleVersion());
    assertFalse(old.canDispatch(moved, CUTOFF, true, true));
    assertTrue(refreshed.canDispatch(moved, refreshed.dueAt(), true, true));
    assertSame(refreshed, refreshed.refresh(event, EARLY).orElseThrow());
  }

  @Test
  void movesPendingWorkToTheNewDateWithoutRevivingTheOldSchedule() {
    FavouriteSuggestionSchedule old = plan(event, EARLY);
    RegionalEvent moved = event.update(details(VIET_TRI, START.plusDays(3), END, "Festival"));
    FavouriteSuggestionSchedule refreshed = old.refresh(moved, CUTOFF).orElseThrow();

    assertEquals(Instant.parse("2027-02-13T17:00:00Z"), refreshed.dueAt());
    assertFalse(old.canDispatch(moved, CUTOFF, true, true));
    assertFalse(refreshed.canDispatch(moved, CUTOFF, true, true));
  }

  @Test
  void keepsTheSamePlanForCosmeticEditsAndRepeatedRefreshes() {
    FavouriteSuggestionSchedule original = plan(event, EARLY);
    RegionalEvent renamed = event.update(details(VIET_TRI, START, END, "Updated title"));

    assertSame(original, original.refresh(renamed, CUTOFF.plusSeconds(10)).orElseThrow());
    assertSame(original, original.refresh(renamed, CUTOFF.plusSeconds(20)).orElseThrow());
    assertTrue(original.canDispatch(renamed, CUTOFF, true, true));
  }

  @Test
  void deletionUnfavouritingAndExpiryPreventDispatch() {
    FavouriteSuggestionSchedule original = plan(event, EARLY);
    RegionalEvent deleted = event.remove(CUTOFF.minusSeconds(1));

    assertTrue(original.refresh(deleted, CUTOFF).isEmpty());
    assertTrue(FavouriteSuggestionSchedule.plan(deleted, CUTOFF).isEmpty());
    assertFalse(original.canDispatch(deleted, CUTOFF, true, true));
    assertFalse(original.canDispatch(event, CUTOFF, false, true));
    assertFalse(original.canDispatch(event, CUTOFF, true, false));
    RegionalEvent differentEvent = RegionalEvent.create(UUID.randomUUID(), event.details());
    assertFalse(original.canDispatch(differentEvent, CUTOFF, true, true));
    assertThrows(IllegalArgumentException.class, () -> original.refresh(differentEvent, CUTOFF));
  }

  private static FavouriteSuggestionSchedule plan(RegionalEvent event, Instant now) {
    return FavouriteSuggestionSchedule.plan(event, now).orElseThrow();
  }

  private static RegionalEvent.Details details(
      RegionalEvent.Market market, LocalDate start, LocalDate end, String name) {
    return new RegionalEvent.Details(name, "", market, start, end);
  }
}
