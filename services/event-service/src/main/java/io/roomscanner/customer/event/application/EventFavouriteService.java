package io.roomscanner.customer.event.application;

import io.roomscanner.customer.event.domain.RegionalEvent;
import java.io.Serial;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class EventFavouriteService {
  public enum Failure {
    UNAUTHENTICATED,
    PREMIUM_REQUIRED,
    EVENT_NOT_FOUND
  }

  public static final class Rejected extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    private final Failure reason;

    public Rejected(Failure reason) {
      super(reason.name());
      this.reason = reason;
    }

    public Failure reason() {
      return reason;
    }
  }

  public static final class EntitlementUnavailable extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    public EntitlementUnavailable() {
      super("Premium entitlement could not be verified");
    }
  }

  /** A successful favourite would promise a suggestion without an agreed route. */
  public static final class SuggestionUnavailable extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    public SuggestionUnavailable() {
      super("Event suggestions are unavailable for this market");
    }
  }

  public record PremiumPeriod(Instant startsAt, Instant validUntil) {
    private boolean includes(Instant now) {
      return !now.isBefore(startsAt) && now.isBefore(validUntil);
    }
  }

  public record Favourite(UUID id, RegionalEvent event, Instant favouritedAt, Instant publishedAt) {
    public Favourite(UUID id, RegionalEvent event, Instant favouritedAt) {
      this(id, event, favouritedAt, null);
    }
  }

  public record Page(List<Favourite> items, String nextCursor) {
    public Page {
      items = List.copyOf(items);
    }
  }

  public record SuggestionRecipient(
      UUID customerId, RegionalEvent event, int requestedScheduleVersion) {}

  @FunctionalInterface
  public interface PremiumEntitlements {
    /**
     * Reads the current Premium evidence from Commerce. An empty result confirms the customer has
     * no Premium period.
     *
     * @throws EntitlementUnavailable if Commerce evidence is unavailable or cannot be trusted as
     *     current
     */
    Optional<PremiumPeriod> find(UUID customerId) throws EntitlementUnavailable;
  }

  public interface Store {
    // Atomically check the event and its suggestion route before mutating any favourite.
    // Reject an unsupported market with SuggestionUnavailable. Upsert and record planning
    // work only when activating a favourite; keep its ID and activation time on retries.
    Optional<Favourite> save(UUID customerId, UUID eventId, UUID newFavouriteId, Instant now);

    // Atomically remove the customer's favourite and cancel its current job.
    // Return false for missing/deleted events. Repeating removal on a live event succeeds.
    boolean remove(UUID customerId, UUID eventId);

    // Include only this customer's active favourites for live events. Scope the cursor to the
    // customer.
    Page list(UUID customerId, String cursor, int limit);

    // Match the dispatched correlation ID of the current job for an active favourite.
    // A removed and reactivated favourite must never reuse its old correlation ID.
    Optional<SuggestionRecipient> findCurrentSuggestion(UUID correlationId);
  }

  private final Store store;
  private final PremiumEntitlements entitlements;
  private final Supplier<UUID> ids;
  private final Clock clock;

  public EventFavouriteService(
      Store store, PremiumEntitlements entitlements, Supplier<UUID> ids, Clock clock) {
    this.store = store;
    this.entitlements = entitlements;
    this.ids = ids;
    this.clock = clock;
  }

  // The inbound adapter supplies the authenticated customer ID from the session.
  // For save/list, map EntitlementUnavailable to 503 and PREMIUM_REQUIRED to 403.
  public Favourite save(UUID customerId, UUID eventId) {
    requireCustomer(customerId);
    Instant now = requirePremium(customerId);
    return store
        .save(customerId, eventId, ids.get(), now)
        .orElseThrow(() -> new Rejected(Failure.EVENT_NOT_FOUND));
  }

  public record Notification(String status, Instant notifyAt) {}

  public static void requireSuggestionMarket(RegionalEvent event) {
    if (!event.details().market().supportsLocalSuggestions()) throw new SuggestionUnavailable();
  }

  public Notification notification(Favourite saved) {
    requireSuggestionMarket(saved.event());
    if (saved.publishedAt() != null) return new Notification("REQUESTED", saved.publishedAt());
    Instant now = clock.instant();
    var plan =
        io.roomscanner.customer.event.domain.FavouriteSuggestionSchedule.plan(saved.event(), now);
    if (plan.isEmpty()) return new Notification("EVENT_ENDED", null);
    Instant due = plan.get().dueAt();
    // Once due, there is no reliable send time until publication is acknowledged.
    return new Notification("SCHEDULED", due.isAfter(now) ? due : null);
  }

  public Page list(UUID customerId, String cursor, int limit) {
    requireCustomer(customerId);
    if (limit < 1 || limit > 50) {
      throw new IllegalArgumentException("Page size must be between 1 and 50");
    }
    var access = premiumReadAccess(customerId);
    if (!access.getAsBoolean()) throw new Rejected(Failure.PREMIUM_REQUIRED);
    Page page = store.list(customerId, cursor, limit);
    if (!access.getAsBoolean()) throw new Rejected(Failure.PREMIUM_REQUIRED);
    return page;
  }

  public void remove(UUID customerId, UUID eventId) {
    requireCustomer(customerId);
    if (!store.remove(customerId, eventId)) {
      throw new Rejected(Failure.EVENT_NOT_FOUND);
    }
  }

  /** Notification passes the original immutable intent ID on every acceptance and read. */
  public boolean authorizesSuggestion(UUID customer, UUID event, UUID correlation) {
    requireCustomer(customer);
    var period = entitlements.find(customer);
    if (period.isEmpty()) return false;
    // A removal or reschedule can race Commerce. Check the generation again and
    // use one decision instant for both the entitlement and the event window.
    var current = store.findCurrentSuggestion(correlation);
    Instant decision = clock.instant();
    return period.get().includes(decision)
        && current
            .filter(r -> r.customerId().equals(customer) && r.event().id().equals(event))
            .filter(r -> currentEventAllowsSuggestion(r, decision))
            .isPresent();
  }

  /** Resolve the owner first. An unavailable lookup must propagate so the same job can retry. */
  public Optional<UUID> eligibleSuggestionRecipient(UUID correlationId) {
    return store
        .findCurrentSuggestion(correlationId)
        .filter(r -> currentEventAllowsSuggestion(r, clock.instant()))
        .filter(r -> authorizesSuggestion(r.customerId(), r.event().id(), correlationId))
        .map(SuggestionRecipient::customerId);
  }

  private static boolean currentEventAllowsSuggestion(SuggestionRecipient target, Instant now) {
    RegionalEvent event = target.event();
    if (event.deletedAt() != null
        || event.scheduleVersion() != target.requestedScheduleVersion()
        || !event.details().market().supportsLocalSuggestions()) {
      return false;
    }
    LocalDate localDate = LocalDate.ofInstant(now, event.details().market().timeZone());
    return !localDate.isAfter(event.details().endDate());
  }

  public boolean activePremium(UUID customerId) {
    requireCustomer(customerId);
    return premiumDecision(customerId).isPresent();
  }

  // One Commerce lookup per request. Recheck the same period against the clock after storage I/O.
  BooleanSupplier premiumReadAccess(UUID customerId) {
    requireCustomer(customerId);
    var period = entitlements.find(customerId);
    return () -> period.isPresent() && period.get().includes(clock.instant());
  }

  private Optional<Instant> premiumDecision(UUID customerId) {
    var period = entitlements.find(customerId);
    Instant decision = clock.instant();
    return period.filter(p -> p.includes(decision)).map(p -> decision);
  }

  private Instant requirePremium(UUID customerId) {
    return premiumDecision(customerId).orElseThrow(() -> new Rejected(Failure.PREMIUM_REQUIRED));
  }

  private static void requireCustomer(UUID customerId) {
    if (customerId == null) {
      throw new Rejected(Failure.UNAUTHENTICATED);
    }
  }
}
