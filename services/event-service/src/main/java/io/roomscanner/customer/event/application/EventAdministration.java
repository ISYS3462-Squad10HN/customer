package io.roomscanner.customer.event.application;

import io.roomscanner.customer.event.domain.RegionalEvent;
import io.roomscanner.customer.event.domain.RegionalEvent.Details;
import io.roomscanner.customer.event.domain.RegionalEvent.Market;
import java.io.Serial;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public final class EventAdministration {
    public enum Actor { ANONYMOUS, CUSTOMER, ADMIN }

    public enum ScheduleChange { KEEP, SUPERSEDE, CANCEL }

    public enum Failure { UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONCURRENT_EDIT }

    public static final class Rejected extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        private final Failure reason;

        public Rejected(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() {
            return reason;
        }
    }

    // The trusted inbound adapter supplies the actor. Null in Edit means an omitted field.
    public record Create(
            String name, String description, String city, String country, String cityCode, String timeZone,
            LocalDate startDate, LocalDate endDate
    ) {}

    public record Edit(
            String name, String description, String city, String country, String cityCode, String timeZone,
            LocalDate startDate, LocalDate endDate
    ) {
        private boolean changesLocation() {
            return city != null || country != null || cityCode != null;
        }

        private boolean isEmpty() {
            return name == null && description == null && !changesLocation()
                    && timeZone == null && startDate == null && endDate == null;
        }
    }

    @FunctionalInterface
    public interface MarketDirectory {
        // Return one canonical market matching the supplied selectors. An ambiguous or missing match is empty.
        Optional<Market> resolve(String city, String country, String cityCode);
    }

    public interface EventStore {
        Optional<RegionalEvent> find(UUID id);

        void insert(RegionalEvent event);

        // Replace the row and apply the pending-job change atomically if the expected revision still owns the row.
        boolean replace(RegionalEvent event, int expectedRevision, ScheduleChange scheduleChange);
    }

    private final EventStore store;
    private final MarketDirectory markets;
    private final Supplier<UUID> ids;
    private final Clock clock;

    public EventAdministration(EventStore store, MarketDirectory markets, Supplier<UUID> ids, Clock clock) {
        this.store = store;
        this.markets = markets;
        this.ids = ids;
        this.clock = clock;
    }

    public RegionalEvent create(Actor actor, Create request) {
        requireAdmin(actor);
        if (request.city() == null || request.country() == null || request.timeZone() == null) {
            throw new IllegalArgumentException("City, country and time zone are required");
        }
        Market market = resolveMarket(request.city(), request.country(), request.cityCode());
        checkTimeZone(market, request.timeZone());
        Details details = new Details(
                request.name(), request.description(), market, request.startDate(), request.endDate());
        RegionalEvent event = RegionalEvent.create(ids.get(), details);
        store.insert(event);
        return event;
    }

    public RegionalEvent update(Actor actor, UUID id, Edit request) {
        requireAdmin(actor);
        if (request.isEmpty()) {
            throw new IllegalArgumentException("An event edit needs at least one field");
        }
        RegionalEvent current = activeEvent(id);
        Details old = current.details();
        Market market = old.market();
        if (request.changesLocation()) {
            String city = request.cityCode() == null ? orCurrent(request.city(), market.city()) : request.city();
            String country = request.cityCode() == null
                    ? orCurrent(request.country(), market.country()) : request.country();
            market = resolveMarket(city, country, request.cityCode());
        } else if (request.timeZone() != null) {
            market = resolveMarket(market.city(), market.country(), market.cityCode());
        }
        checkTimeZone(market, request.timeZone());
        Details next = new Details(
                orCurrent(request.name(), old.name()), orCurrent(request.description(), old.description()), market,
                orCurrent(request.startDate(), old.startDate()), orCurrent(request.endDate(), old.endDate()));
        RegionalEvent updated = current.update(next);
        ScheduleChange jobs = updated.scheduleVersion() == current.scheduleVersion()
                ? ScheduleChange.KEEP : ScheduleChange.SUPERSEDE;
        replace(current, updated, jobs);
        return updated;
    }

    public void remove(Actor actor, UUID id) {
        requireAdmin(actor);
        RegionalEvent current = activeEvent(id);
        replace(current, current.remove(clock.instant()), ScheduleChange.CANCEL);
    }

    private Market resolveMarket(String city, String country, String cityCode) {
        if (city != null && (city.isBlank() || city.codePointCount(0, city.length()) > 100)) {
            throw new IllegalArgumentException("City must contain 1 to 100 characters");
        }
        return markets.resolve(city, country, cityCode)
                .orElseThrow(() -> new IllegalArgumentException("Event location must identify one catalogue market"));
    }

    private static void checkTimeZone(Market market, String requested) {
        if (requested != null && !market.timeZone().getId().equals(requested)) {
            throw new IllegalArgumentException("Time zone must match the selected catalogue market");
        }
    }

    private RegionalEvent activeEvent(UUID id) {
        return store.find(id).filter(event -> event.deletedAt() == null)
                .orElseThrow(() -> new Rejected(Failure.NOT_FOUND));
    }

    private void replace(RegionalEvent previous, RegionalEvent next, ScheduleChange change) {
        if (!store.replace(next, previous.revision(), change)) {
            throw new Rejected(Failure.CONCURRENT_EDIT);
        }
    }

    private static void requireAdmin(Actor actor) {
        if (actor == null || actor == Actor.ANONYMOUS) {
            throw new Rejected(Failure.UNAUTHENTICATED);
        }
        if (actor != Actor.ADMIN) {
            throw new Rejected(Failure.FORBIDDEN);
        }
    }

    private static <T> T orCurrent(T supplied, T current) {
        return supplied == null ? current : supplied;
    }
}
