package io.roomscanner.customer.event.application;

import static io.roomscanner.customer.event.application.EventAdministration.Actor.ADMIN;
import static io.roomscanner.customer.event.application.EventAdministration.Actor.ANONYMOUS;
import static io.roomscanner.customer.event.application.EventAdministration.Actor.CUSTOMER;
import static io.roomscanner.customer.event.application.EventAdministration.ScheduleChange.CANCEL;
import static io.roomscanner.customer.event.application.EventAdministration.ScheduleChange.KEEP;
import static io.roomscanner.customer.event.application.EventAdministration.ScheduleChange.SUPERSEDE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.roomscanner.customer.event.application.EventAdministration.Create;
import io.roomscanner.customer.event.application.EventAdministration.Edit;
import io.roomscanner.customer.event.application.EventAdministration.EventStore;
import io.roomscanner.customer.event.application.EventAdministration.Failure;
import io.roomscanner.customer.event.application.EventAdministration.Rejected;
import io.roomscanner.customer.event.application.EventAdministration.ScheduleChange;
import io.roomscanner.customer.event.domain.RegionalEvent;
import io.roomscanner.customer.event.domain.RegionalEvent.Details;
import io.roomscanner.customer.event.domain.RegionalEvent.Market;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class EventAdministrationTest {
    private static final UUID ID = UUID.fromString("0195ae2d-1234-7000-a000-000000000501");
    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final LocalDate START = LocalDate.of(2027, 4, 12);
    private static final LocalDate END = START.plusDays(5);
    private static final Market SEOUL = new Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
    private static final Market TOKYO = new Market("Tokyo", "JP", "JP-TYO", ZoneId.of("Asia/Tokyo"));
    private static final Market BUSAN = new Market("Busan", "KR", "KR-BUS", ZoneId.of("Asia/Seoul"));

    private final MemoryStore store = new MemoryStore();
    private final EventAdministration administration = new EventAdministration(
            store, EventAdministrationTest::findMarket, () -> ID, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void adminCreatesAnEventForACanonicalMarketIncludingASingleDay() {
        RegionalEvent event = administration.create(ADMIN, create(null, "Asia/Seoul", START, START));

        assertEquals(ID, event.id());
        assertEquals(SEOUL, event.details().market());
        assertEquals(START, event.details().endDate());
        assertEquals(1, event.revision());
        assertEquals(1, event.scheduleVersion());
        assertEquals(Optional.of(event), store.find(ID));
    }

    @Test
    void rejectsUnauthenticatedAndNonAdminWrites() {
        Create request = create("KR-SEL", "Asia/Seoul", START, END);
        assertEquals(Failure.UNAUTHENTICATED, assertThrows(Rejected.class,
                () -> administration.create(ANONYMOUS, request)).reason());
        assertEquals(Failure.FORBIDDEN, assertThrows(Rejected.class,
                () -> administration.update(CUSTOMER, ID, description("Edit"))).reason());
        assertEquals(Failure.UNAUTHENTICATED, assertThrows(Rejected.class,
                () -> administration.remove(null, ID)).reason());
        assertTrue(store.find(ID).isEmpty());
    }

    @Test
    void rejectsInvalidMarketTimeZoneAndDatesWithoutWriting() {
        assertThrows(IllegalArgumentException.class, () -> administration.create(ADMIN,
                create("JP-TYO", "Asia/Tokyo", START, END)));
        assertThrows(IllegalArgumentException.class, () -> administration.create(ADMIN,
                create("KR-SEL", "Asia/Tokyo", START, END)));
        assertThrows(IllegalArgumentException.class, () -> administration.create(ADMIN,
                create("KR-SEL", "Asia/Seoul", END, START)));
        assertThrows(IllegalArgumentException.class, () -> administration.create(ADMIN,
                create("KR-SEL", null, START, END)));
        assertThrows(IllegalArgumentException.class, () -> administration.create(ADMIN,
                new Create("Festival", "About", " ", "KR", null, "Asia/Seoul", START, END)));
        assertTrue(store.find(ID).isEmpty());
    }

    @Test
    void validatesTheNameDescriptionAndBothDates() {
        assertThrows(IllegalArgumentException.class, () -> new Details(null, "About", SEOUL, START, END));
        assertThrows(IllegalArgumentException.class, () -> new Details(" ", "About", SEOUL, START, END));
        assertThrows(IllegalArgumentException.class,
                () -> new Details("x".repeat(201), "About", SEOUL, START, END));
        assertThrows(IllegalArgumentException.class, () -> new Details("Festival", null, SEOUL, START, END));
        assertThrows(IllegalArgumentException.class,
                () -> new Details("Festival", "x".repeat(4001), SEOUL, START, END));
        assertThrows(IllegalArgumentException.class, () -> new Details("Festival", "About", SEOUL, null, END));
        assertThrows(IllegalArgumentException.class, () -> new Details("Festival", "About", SEOUL, START, null));
        assertDoesNotThrow(() -> new Details("Festival", "", SEOUL, START, END));
    }

    @Test
    void descriptionOnlyEditPreservesTheCurrentSuggestion() {
        administration.create(ADMIN, create("KR-SEL", "Asia/Seoul", START, END));

        RegionalEvent result = administration.update(ADMIN, ID, description("Lantern parade"));

        assertEquals("Lantern parade", result.details().description());
        assertEquals("Festival", result.details().name());
        assertEquals(2, result.revision());
        assertEquals(1, result.scheduleVersion());
        assertEquals(KEEP, store.jobChange);
    }

    @Test
    void dateAndLocationChangesSupersedePendingSuggestions() {
        administration.create(ADMIN, create("KR-SEL", "Asia/Seoul", START, END));
        RegionalEvent movedDate = administration.update(ADMIN, ID,
                new Edit(null, null, null, null, null, null, START.plusDays(1), null));
        assertEquals(2, movedDate.scheduleVersion());
        assertEquals(SUPERSEDE, store.jobChange);

        RegionalEvent otherCity = administration.update(ADMIN, ID,
                new Edit(null, null, "Busan", null, null, null, null, null));
        assertEquals(BUSAN, otherCity.details().market());
        assertEquals(3, otherCity.scheduleVersion());

        RegionalEvent otherMarket = administration.update(ADMIN, ID,
                new Edit(null, null, null, null, "JP-TYO", null, null, null));
        assertEquals(TOKYO, otherMarket.details().market());
        assertEquals(4, otherMarket.scheduleVersion());
        assertEquals(SUPERSEDE, store.jobChange);
    }

    @Test
    void editValidationPreservesThePreviousRevision() {
        RegionalEvent original = administration.create(ADMIN, create(null, "Asia/Seoul", START, END));

        assertThrows(IllegalArgumentException.class, () -> administration.update(ADMIN, ID, description(null)));
        assertThrows(IllegalArgumentException.class, () -> administration.update(ADMIN, ID,
                new Edit(null, null, null, null, null, "Asia/Tokyo", null, null)));
        assertEquals(Optional.of(original), store.find(ID));
    }

    @Test
    void aCatalogueTimeZoneCorrectionSupersedesPendingSuggestions() {
        administration.create(ADMIN, create(null, "Asia/Seoul", START, END));
        Market correctedMarket = new Market("Seoul", "KR", "KR-SEL", ZoneId.of("Etc/GMT-9"));
        EventAdministration corrected = new EventAdministration(
                store, (city, country, cityCode) -> Optional.of(correctedMarket), () -> ID,
                Clock.fixed(NOW, ZoneOffset.UTC));

        RegionalEvent result = corrected.update(ADMIN, ID,
                new Edit(null, null, null, null, null, "Etc/GMT-9", null, null));
        assertEquals(correctedMarket, result.details().market());
        assertEquals(2, result.scheduleVersion());
        assertEquals(SUPERSEDE, store.jobChange);
    }

    @Test
    void deleteInvalidatesJobsAndAConcurrentEditCannotResurrectTheEvent() {
        administration.create(ADMIN, create(null, "Asia/Seoul", START, END));
        store.deleteBeforeNextReplace = true;
        assertEquals(Failure.CONCURRENT_EDIT, assertThrows(Rejected.class,
                () -> administration.update(ADMIN, ID, description("Too late"))).reason());
        RegionalEvent removed = store.find(ID).orElseThrow();
        assertEquals(NOW, removed.deletedAt());
        assertEquals(2, removed.scheduleVersion());
        assertEquals(CANCEL, store.jobChange);

        assertEquals(Failure.NOT_FOUND, assertThrows(Rejected.class,
                () -> administration.remove(ADMIN, ID)).reason());
    }

    @Test
    void adminRemovalLeavesATombstoneAndCancelsPendingSuggestions() {
        administration.create(ADMIN, create(null, "Asia/Seoul", START, END));
        administration.remove(ADMIN, ID);

        RegionalEvent removed = store.find(ID).orElseThrow();
        assertEquals(NOW, removed.deletedAt());
        assertEquals(2, removed.revision());
        assertEquals(2, removed.scheduleVersion());
        assertEquals(CANCEL, store.jobChange);
    }

    private static Create create(String cityCode, String timeZone, LocalDate start, LocalDate end) {
        return new Create("Festival", "Original details", "Seoul", "KR", cityCode, timeZone, start, end);
    }

    private static Edit description(String text) {
        return new Edit(null, text, null, null, null, null, null, null);
    }

    private static Optional<Market> findMarket(String city, String country, String cityCode) {
        return Stream.of(SEOUL, TOKYO, BUSAN)
                .filter(market -> city == null || market.city().equals(city))
                .filter(market -> country == null || market.country().equals(country))
                .filter(market -> cityCode == null || market.cityCode().equals(cityCode))
                .findFirst();
    }

    private static final class MemoryStore implements EventStore {
        private RegionalEvent event;
        private ScheduleChange jobChange;
        private boolean deleteBeforeNextReplace;

        @Override
        public Optional<RegionalEvent> find(UUID id) {
            return Optional.ofNullable(event).filter(saved -> saved.id().equals(id));
        }

        @Override
        public void insert(RegionalEvent event) {
            this.event = event;
        }

        @Override
        public boolean replace(RegionalEvent event, int revision, ScheduleChange change) {
            if (deleteBeforeNextReplace) {
                this.event = this.event.remove(NOW);
                jobChange = CANCEL;
                deleteBeforeNextReplace = false;
            }
            if (this.event.revision() != revision) {
                return false;
            }
            this.event = event;
            jobChange = change;
            return true;
        }
    }
}
