package io.roomscanner.customer.event.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.Failure;
import io.roomscanner.customer.event.application.EventFavouriteService.Favourite;
import io.roomscanner.customer.event.application.EventFavouriteService.Page;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import io.roomscanner.customer.event.application.EventFavouriteService.Rejected;
import io.roomscanner.customer.event.application.EventFavouriteService.SuggestionRecipient;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class EventFavouriteServiceTest {
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID OTHER_CUSTOMER = UUID.randomUUID();
  private static final UUID EVENT = UUID.randomUUID();
  private static final UUID OTHER_EVENT = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2027-04-10T12:00:00Z");
  private static final Instant EXPIRY = Instant.parse("2027-04-13T12:00:00Z");
  private static final RegionalEvent.Market MARKET =
      new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
  private static final LocalDate START = LocalDate.parse("2027-04-11");
  private static final LocalDate END = LocalDate.parse("2027-04-12");

  private final FixtureStore store = new FixtureStore();
  private final Map<UUID, PremiumPeriod> entitlements =
      new HashMap<>(Map.of(CUSTOMER, new PremiumPeriod(NOW, EXPIRY)));
  private boolean entitlementUnavailable;
  private int entitlementLookups;
  private final EventFavouriteService service = at(NOW);

  EventFavouriteServiceTest() {
    store.events.put(EVENT, RegionalEvent.create(EVENT, details("Spring festival", START)));
    store.events.put(OTHER_EVENT, RegionalEvent.create(OTHER_EVENT, details("Food market", START)));
  }

  @Test
  void retainedSharedEventCannotReportScheduledOrRequestedOrAuthorizeAnOldReply() {
    Favourite original = service.save(CUSTOMER, EVENT);
    UUID correlation = store.dispatchSuggestion(CUSTOMER, EVENT);
    var market = new RegionalEvent.Market("Hanoi", "VN", "VN-HAN", ZoneId.of("Asia/Ho_Chi_Minh"));
    // Deliberately preserve the generation to prove the market guard is required on its own.
    var shared =
        RegionalEvent.create(EVENT, new RegionalEvent.Details("Festival", "", market, START, END));
    store.events.put(EVENT, shared);
    assertThrows(
        EventFavouriteService.SuggestionUnavailable.class, () -> service.save(CUSTOMER, EVENT));
    assertEquals(1, store.planningRequests);
    assertThrows(
        EventFavouriteService.SuggestionUnavailable.class,
        () -> service.notification(new Favourite(original.id(), shared, NOW)));
    assertThrows(
        EventFavouriteService.SuggestionUnavailable.class,
        () -> service.notification(new Favourite(original.id(), shared, NOW, NOW)));
    assertTrue(service.eligibleSuggestionRecipient(correlation).isEmpty());
    assertFalse(service.authorizesSuggestion(CUSTOMER, EVENT, correlation));
    assertEquals(original.id(), service.list(CUSTOMER, null, 10).items().getFirst().id());
    service.remove(CUSTOMER, EVENT);
    assertTrue(service.list(CUSTOMER, null, 10).items().isEmpty());
  }

  @Test
  void requiresAnAuthenticatedCustomerForAllFavouriteOperations() {
    rejects(Failure.UNAUTHENTICATED, () -> service.save(null, EVENT));
    rejects(Failure.UNAUTHENTICATED, () -> service.list(null, null, 10));
    rejects(Failure.UNAUTHENTICATED, () -> service.remove(null, EVENT));
  }

  @Test
  void requiresActivePremiumForSavingAndReadingFavourites() {
    rejects(Failure.PREMIUM_REQUIRED, () -> service.save(OTHER_CUSTOMER, EVENT));
    rejects(Failure.PREMIUM_REQUIRED, () -> service.list(OTHER_CUSTOMER, null, 10));
    rejects(Failure.PREMIUM_REQUIRED, () -> at(NOW.minusNanos(1)).save(CUSTOMER, EVENT));
    service.save(CUSTOMER, EVENT);
    assertEquals(1, at(EXPIRY.minusNanos(1)).list(CUSTOMER, null, 10).items().size());
    rejects(Failure.PREMIUM_REQUIRED, () -> at(EXPIRY).save(CUSTOMER, EVENT));
    rejects(Failure.PREMIUM_REQUIRED, () -> at(EXPIRY).list(CUSTOMER, null, 10));
  }

  @Test
  void unavailablePremiumEvidencePreventsSavingAndListingWithoutCallingStorage() {
    entitlementUnavailable = true;

    assertThrows(EntitlementUnavailable.class, () -> service.save(CUSTOMER, EVENT));
    assertThrows(EntitlementUnavailable.class, () -> service.list(CUSTOMER, null, 10));
    assertEquals(0, store.saveCalls);
    assertEquals(0, store.listCalls);
  }

  @Test
  void rejectsInvalidPageSizesBeforeCheckingEntitlement() {
    entitlementUnavailable = true;

    assertThrows(IllegalArgumentException.class, () -> service.list(CUSTOMER, null, 0));
    assertThrows(IllegalArgumentException.class, () -> service.list(CUSTOMER, null, 51));
    assertEquals(0, entitlementLookups);
    assertEquals(0, store.listCalls);
  }

  @Test
  void unavailablePremiumEvidenceDefersAReplyUntilTheSameCorrelationCanBeRetried() {
    service.save(CUSTOMER, EVENT);
    UUID correlation = store.dispatchSuggestion(CUSTOMER, EVENT);
    entitlementUnavailable = true;

    assertThrows(
        EntitlementUnavailable.class, () -> service.eligibleSuggestionRecipient(correlation));
    assertTrue(store.findCurrentSuggestion(correlation).isPresent());

    entitlementUnavailable = false;
    assertEquals(Optional.of(CUSTOMER), service.eligibleSuggestionRecipient(correlation));
    entitlements.remove(CUSTOMER);
    assertTrue(service.eligibleSuggestionRecipient(correlation).isEmpty());
  }

  @Test
  void removalCancelsThePendingJobWithoutLookingUpPremiumDuringAnOutage() {
    service.save(CUSTOMER, EVENT);
    UUID correlation = store.dispatchSuggestion(CUSTOMER, EVENT);
    int lookupsBeforeOutage = entitlementLookups;
    entitlementUnavailable = true;

    service.remove(CUSTOMER, EVENT);
    assertTrue(service.eligibleSuggestionRecipient(correlation).isEmpty());
    assertEquals(lookupsBeforeOutage, entitlementLookups);

    entitlementUnavailable = false;
    assertTrue(service.list(CUSTOMER, null, 10).items().isEmpty());
  }

  @Test
  void repeatedSaveKeepsTheOriginalFavouriteAndCreatesOnePlanningRequest() {
    Favourite first = service.save(CUSTOMER, EVENT);
    Favourite repeated = at(NOW.plusSeconds(15)).save(CUSTOMER, EVENT);

    assertEquals(first, repeated);
    assertEquals(NOW, repeated.favouritedAt());
    assertEquals(1, store.planningRequests);
  }

  @Test
  void listsSeparateEventsInTheSameCityAndScopesThePageToItsCustomer() {
    service.save(CUSTOMER, EVENT);
    service.save(CUSTOMER, OTHER_EVENT);
    entitlements.put(OTHER_CUSTOMER, entitlements.get(CUSTOMER));
    service.save(OTHER_CUSTOMER, EVENT);

    Page first = service.list(CUSTOMER, null, 1);
    Page second = service.list(CUSTOMER, first.nextCursor(), 1);
    List<UUID> ids =
        List.of(first.items().getFirst().event().id(), second.items().getFirst().event().id());
    assertEquals(List.of(EVENT, OTHER_EVENT).stream().sorted().toList(), ids);
    assertNull(second.nextCursor());
    assertEquals(1, service.list(OTHER_CUSTOMER, null, 10).items().size());
    assertThrows(
        IllegalArgumentException.class, () -> service.list(OTHER_CUSTOMER, first.nextCursor(), 10));
    assertThrows(IllegalArgumentException.class, () -> service.list(CUSTOMER, null, 51));
  }

  @Test
  void removalAfterExpiryCancelsTheOldJobAndAllowsAConfirmedNewFavouriteLater() {
    Instant membershipEnd = NOW.plusSeconds(60);
    entitlements.put(CUSTOMER, new PremiumPeriod(NOW, membershipEnd));
    Favourite original = service.save(CUSTOMER, EVENT);
    UUID oldCorrelation = store.dispatchSuggestion(CUSTOMER, EVENT);
    assertEquals(Optional.of(CUSTOMER), service.eligibleSuggestionRecipient(oldCorrelation));

    EventFavouriteService afterExpiry = at(membershipEnd);
    afterExpiry.remove(CUSTOMER, EVENT);
    afterExpiry.remove(CUSTOMER, EVENT);
    entitlements.put(CUSTOMER, new PremiumPeriod(membershipEnd, EXPIRY));
    assertTrue(afterExpiry.list(CUSTOMER, null, 10).items().isEmpty());

    Favourite renewed = afterExpiry.save(CUSTOMER, EVENT);
    UUID newCorrelation = store.dispatchSuggestion(CUSTOMER, EVENT);
    assertEquals(original.id(), renewed.id());
    assertEquals(2, store.planningRequests);
    assertTrue(afterExpiry.eligibleSuggestionRecipient(oldCorrelation).isEmpty());
    assertEquals(Optional.of(CUSTOMER), afterExpiry.eligibleSuggestionRecipient(newCorrelation));
  }

  @Test
  void deletedEventsDisappearFromFavouritesAndSuppressInFlightReplies() {
    service.save(CUSTOMER, EVENT);
    UUID correlation = store.dispatchSuggestion(CUSTOMER, EVENT);
    store.events.computeIfPresent(EVENT, (id, event) -> event.remove(NOW));

    assertTrue(service.list(CUSTOMER, null, 10).items().isEmpty());
    assertTrue(service.eligibleSuggestionRecipient(correlation).isEmpty());
    rejects(Failure.EVENT_NOT_FOUND, () -> service.save(CUSTOMER, EVENT));
    rejects(Failure.EVENT_NOT_FOUND, () -> service.remove(CUSTOMER, EVENT));
  }

  @Test
  void rejectsUnknownOrSupersededSuggestionsAndPreservesCosmeticEdits() {
    service.save(CUSTOMER, EVENT);
    UUID correlation = store.dispatchSuggestion(CUSTOMER, EVENT);
    assertTrue(service.eligibleSuggestionRecipient(UUID.randomUUID()).isEmpty());

    store.events.computeIfPresent(EVENT, (id, event) -> event.update(details("New title", START)));
    assertEquals(Optional.of(CUSTOMER), service.eligibleSuggestionRecipient(correlation));

    store.events.computeIfPresent(
        EVENT, (id, event) -> event.update(details("New title", START.plusDays(1))));
    assertTrue(service.eligibleSuggestionRecipient(correlation).isEmpty());
  }

  @Test
  void suppressesSuggestionsAtMembershipExpiryAndAfterTheEventsLocalEndDate() {
    service.save(CUSTOMER, EVENT);
    UUID correlation = store.dispatchSuggestion(CUSTOMER, EVENT);
    Instant marketMidnight = Instant.parse("2027-04-12T15:00:00Z");
    assertEquals(
        Optional.of(CUSTOMER),
        at(marketMidnight.minusNanos(1)).eligibleSuggestionRecipient(correlation));
    assertTrue(at(marketMidnight).eligibleSuggestionRecipient(correlation).isEmpty());

    Instant membershipEnd = NOW.plusSeconds(60);
    entitlements.put(CUSTOMER, new PremiumPeriod(NOW, membershipEnd));
    assertEquals(
        Optional.of(CUSTOMER),
        at(membershipEnd.minusNanos(1)).eligibleSuggestionRecipient(correlation));
    assertTrue(at(membershipEnd).eligibleSuggestionRecipient(correlation).isEmpty());
  }

  private EventFavouriteService at(Instant instant) {
    return new EventFavouriteService(
        store,
        id -> {
          entitlementLookups++;
          if (entitlementUnavailable) throw new EntitlementUnavailable();
          return Optional.ofNullable(entitlements.get(id));
        },
        UUID::randomUUID,
        Clock.fixed(instant, ZoneOffset.UTC));
  }

  private static RegionalEvent.Details details(String name, LocalDate start) {
    return new RegionalEvent.Details(name, "", MARKET, start, END);
  }

  private static void rejects(Failure expected, Executable action) {
    assertEquals(expected, assertThrows(Rejected.class, action).reason());
  }

  private static final class FixtureStore implements EventFavouriteService.Store {
    private record Key(UUID customerId, UUID eventId) {}

    private record Selection(UUID favouriteId, Instant activatedAt, boolean active) {}

    private record Job(UUID correlation, int scheduleVersion) {}

    private final Map<UUID, RegionalEvent> events = new HashMap<>();
    private final Map<Key, Selection> selections = new HashMap<>();
    private final Map<Key, Job> jobs = new HashMap<>();
    private int planningRequests;
    private int saveCalls;
    private int listCalls;

    @Override
    public Optional<Favourite> save(
        UUID customerId, UUID eventId, UUID newFavouriteId, Instant now) {
      saveCalls++;
      RegionalEvent event = events.get(eventId);
      if (event == null || event.deletedAt() != null) return Optional.empty();
      EventFavouriteService.requireSuggestionMarket(event);

      Key key = new Key(customerId, eventId);
      Selection saved = selections.get(key);
      if (saved == null || !saved.active()) {
        saved = new Selection(saved == null ? newFavouriteId : saved.favouriteId(), now, true);
        selections.put(key, saved);
        planningRequests++;
      }
      return Optional.of(new Favourite(saved.favouriteId(), event, saved.activatedAt()));
    }

    @Override
    public boolean remove(UUID customerId, UUID eventId) {
      RegionalEvent event = events.get(eventId);
      if (event == null || event.deletedAt() != null) return false;

      Key key = new Key(customerId, eventId);
      selections.computeIfPresent(
          key, (k, saved) -> new Selection(saved.favouriteId(), saved.activatedAt(), false));
      jobs.remove(key);
      return true;
    }

    @Override
    public Page list(UUID customerId, String cursor, int limit) {
      listCalls++;
      String prefix = customerId + "/";
      if (cursor != null && !cursor.startsWith(prefix))
        throw new IllegalArgumentException("Invalid cursor");

      UUID after = cursor == null ? null : UUID.fromString(cursor.substring(prefix.length()));
      List<Favourite> rows =
          selections.entrySet().stream()
              .filter(
                  entry ->
                      entry.getKey().customerId().equals(customerId) && entry.getValue().active())
              .map(
                  entry ->
                      new Favourite(
                          entry.getValue().favouriteId(),
                          events.get(entry.getKey().eventId()),
                          entry.getValue().activatedAt()))
              .filter(favourite -> favourite.event().deletedAt() == null)
              .filter(favourite -> after == null || favourite.event().id().compareTo(after) > 0)
              .sorted(Comparator.comparing(favourite -> favourite.event().id()))
              .limit(limit + 1L)
              .toList();
      String next = rows.size() > limit ? prefix + rows.get(limit - 1).event().id() : null;
      return new Page(rows.subList(0, Math.min(limit, rows.size())), next);
    }

    @Override
    public Optional<SuggestionRecipient> findCurrentSuggestion(UUID correlationId) {
      return jobs.entrySet().stream()
          .filter(entry -> entry.getValue().correlation().equals(correlationId))
          .map(
              entry ->
                  new SuggestionRecipient(
                      entry.getKey().customerId(),
                      events.get(entry.getKey().eventId()),
                      entry.getValue().scheduleVersion()))
          .findFirst();
    }

    private UUID dispatchSuggestion(UUID customerId, UUID eventId) {
      Job job = new Job(UUID.randomUUID(), events.get(eventId).scheduleVersion());
      jobs.put(new Key(customerId, eventId), job);
      return job.correlation();
    }
  }
}
