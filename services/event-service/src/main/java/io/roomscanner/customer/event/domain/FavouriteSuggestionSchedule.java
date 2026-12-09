package io.roomscanner.customer.event.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

/** Timing policy for a single pending favourite suggestion (CP-EVENT-U03). */
public record FavouriteSuggestionSchedule(UUID eventId, int scheduleVersion, Instant dueAt) {
    public static Optional<FavouriteSuggestionSchedule> plan(RegionalEvent event, Instant now) {
        if (closedForSuggestions(event, now)) {
            return Optional.empty();
        }
        return Optional.of(calculate(event, now));
    }

    /**
     * Refresh a pending plan after reading the current event. A repository can keep the same
     * plan and job identity when the event's schedule version has not changed.
     */
    public Optional<FavouriteSuggestionSchedule> refresh(RegionalEvent event, Instant now) {
        if (!eventId.equals(event.id())) {
            throw new IllegalArgumentException("A suggestion schedule belongs to one event");
        }
        if (event.scheduleVersion() < scheduleVersion) {
            return Optional.of(this);
        }
        if (closedForSuggestions(event, now)) {
            return Optional.empty();
        }
        return Optional.of(event.scheduleVersion() == scheduleVersion ? this : calculate(event, now));
    }

    /** The dispatcher supplies current favourite and entitlement state from the job's owner. */
    public boolean canDispatch(
            RegionalEvent event, Instant now, boolean favouriteActive, boolean premiumActive
    ) {
        return favouriteActive && premiumActive && eventId.equals(event.id())
                && scheduleVersion == event.scheduleVersion() && !now.isBefore(dueAt)
                && !closedForSuggestions(event, now);
    }

    private static FavouriteSuggestionSchedule calculate(RegionalEvent event, Instant now) {
        RegionalEvent.Details details = event.details();
        ZoneId zone = details.market().timeZone();
        LocalDate cutoffDate = details.startDate().minusMonths(2).minusDays(1);
        Instant cutoff = cutoffDate.atStartOfDay(zone).toInstant();
        Instant due = now.isBefore(cutoff) ? cutoff : now;
        return new FavouriteSuggestionSchedule(event.id(), event.scheduleVersion(), due);
    }

    private static boolean closedForSuggestions(RegionalEvent event, Instant now) {
        RegionalEvent.Details details = event.details();
        return event.deletedAt() != null
                || LocalDate.ofInstant(now, details.market().timeZone()).isAfter(details.endDate());
    }
}
