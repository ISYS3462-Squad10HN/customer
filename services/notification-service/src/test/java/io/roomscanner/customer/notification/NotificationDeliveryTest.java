package io.roomscanner.customer.notification;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.notification.adapters.in.NotificationController;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.server.ResponseStatusException;

class NotificationDeliveryTest {
  final UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(), booking = UUID.randomUUID();
  final AtomicBoolean eligible = new AtomicBoolean(true);
  final Clock clock = Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC);
  JdbcTemplate db;
  NotificationStore store;
  final Event event =
      new Event(UUID.randomUUID(), "Festival", "Seoul", "KR", "KR-SEL", LocalDate.of(2027, 1, 2));
  final Provider hotel =
      new Provider(
          UUID.randomUUID(),
          "Example",
          "Seoul Hotel",
          "HOTEL",
          null,
          new BigDecimal("19.99"),
          new BigDecimal("4.5"));

  @BeforeEach
  void setUp() {
    var source =
        new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    new ResourceDatabasePopulator(
            new ClassPathResource("db/migration/V1__notification_delivery.sql"),
            new ClassPathResource("db/migration/V2__recipient_order.sql"))
        .execute(source);
    db = new JdbcTemplate(source);
    store =
        new NotificationStore(
            db, clock, (user, id, correlation) -> eligible.get() && id.equals(event.eventId()));
  }

  Intent booking(Kind kind) {
    return new Intent(alice, UUID.randomUUID(), kind, booking, null, List.of());
  }

  Intent suggestion() {
    return new Intent(
        alice, UUID.randomUUID(), Kind.EVENT_ROOMS_SUGGESTED, null, event, List.of(hotel));
  }

  @Test
  void timedRelayReceivesLessThanTheLeaseAndAcceptedMailIsNotReclaimed() {
    var confirmed = booking(Kind.BOOKING_CONFIRMED);
    store.accept(confirmed);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    io.roomscanner.customer.notification.application.Delivery.TimedRelay relay =
        (u, id, kind, b, budget) -> {
          assertThat(budget).isPositive().isLessThanOrEqualTo(java.time.Duration.ofSeconds(90));
          calls.incrementAndGet();
          return MailResult.ACCEPTED;
        };
    store.deliverDue(relay);
    var later =
        new NotificationStore(
            db,
            java.time.Clock.offset(clock, java.time.Duration.ofSeconds(121)),
            (u, e, c) -> false);
    later.deliverDue(relay);
    assertThat(calls.get()).isEqualTo(1);
    assertThat(db.queryForObject("SELECT mail_state FROM notification_delivery", String.class))
        .isEqualTo("ACCEPTED");
  }

  @Test
  void emailOnlyActivationAndSingleConfirmedMailAcrossRestart() {
    var activation = new Intent(alice, UUID.randomUUID(), Kind.ACTIVATION, null, null, List.of());
    var confirmed = booking(Kind.BOOKING_CONFIRMED);
    store.accept(activation);
    var id = store.accept(confirmed).orElseThrow();
    var relay = mock(Relay.class);
    when(relay.send(any(), any(), any(), any())).thenReturn(MailResult.ACCEPTED);
    store.deliverDue(relay);
    var restart = new NotificationStore(db, clock, (u, e, correlation) -> false);
    assertThat(restart.accept(confirmed)).contains(id);
    restart.deliverDue(relay);
    verify(relay).send(alice, activation.intentId(), Kind.ACTIVATION, null);
    verify(relay).send(alice, confirmed.intentId(), Kind.BOOKING_CONFIRMED, booking);
    verifyNoMoreInteractions(relay);
    assertThat(store.inbox(alice, null, 10).items())
        .extracting(Item::notificationId)
        .containsExactly(id);
    assertThatThrownBy(
            () ->
                store.accept(
                    new Intent(
                        alice,
                        confirmed.intentId(),
                        Kind.BOOKING_CANCELLED,
                        booking,
                        null,
                        List.of())))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aConfirmationThatArrivesAfterTheCancellationIsNotShownOrMailed() {
    var early = booking(Kind.BOOKING_CONFIRMED);
    var shown = store.accept(early).orElseThrow();
    store.accept(booking(Kind.BOOKING_CANCELLED));

    assertThat(store.accept(booking(Kind.BOOKING_CONFIRMED))).isEmpty();

    assertThat(store.accept(early)).contains(shown);
    assertThat(store.inbox(alice, null, 10).items())
        .extracting(Item::type)
        .containsExactly(Kind.BOOKING_CANCELLED, Kind.BOOKING_CONFIRMED);
    var otherStay =
        new Intent(
            alice, UUID.randomUUID(), Kind.BOOKING_CONFIRMED, UUID.randomUUID(), null, List.of());
    assertThat(store.accept(otherStay)).isPresent();
  }

  private Intent confirmationOf(UUID customer, UUID otherBooking) {
    return new Intent(
        customer, UUID.randomUUID(), Kind.BOOKING_CONFIRMED, otherBooking, null, List.of());
  }

  @Test
  void aCancellationStopsTheQueuedConfirmationEmailOfThatBookingOnly() {
    var confirmed = booking(Kind.BOOKING_CONFIRMED);
    var cancelled = booking(Kind.BOOKING_CANCELLED);
    var otherStay = confirmationOf(alice, UUID.randomUUID());
    var otherCustomer = confirmationOf(bob, booking);
    List.of(confirmed, otherStay, otherCustomer).forEach(store::accept);
    store.accept(cancelled);
    store.accept(cancelled);
    store.accept(confirmed);

    List<UUID> mailed = new ArrayList<>();
    Relay relay =
        (user, intent, kind, stay) -> {
          mailed.add(intent);
          return MailResult.ACCEPTED;
        };
    store.deliverDue(relay);
    store.deliverDue(relay);

    assertThat(mailed).containsExactlyInAnyOrder(otherStay.intentId(), otherCustomer.intentId());
    assertThat(store.inbox(alice, null, 10).items())
        .extracting(Item::type)
        .containsExactly(Kind.BOOKING_CANCELLED, Kind.BOOKING_CONFIRMED, Kind.BOOKING_CONFIRMED);
  }

  @Test
  void aCancellationBetweenPickingUpTheEmailAndSendingItStopsIt() {
    store.accept(booking(Kind.BOOKING_CONFIRMED));
    var cancelledAfterPickup =
        new JdbcTemplate(db.getDataSource()) {
          @Override
          public int update(PreparedStatementCreator claim, KeyHolder keys) {
            int claimed = super.update(claim, keys);
            store.accept(booking(Kind.BOOKING_CANCELLED));
            return claimed;
          }
        };
    var relay = mock(Relay.class);

    new NotificationStore(cancelledAfterPickup, clock, (user, id, correlation) -> false)
        .deliverDue(relay);

    verifyNoInteractions(relay);
  }

  @Test
  void aCancellationDuringAFailedSendStopsTheRetry() {
    store.accept(booking(Kind.BOOKING_CONFIRMED));
    AtomicInteger sends = new AtomicInteger();
    store.deliverDue(
        (user, intent, kind, stay) -> {
          sends.incrementAndGet();
          store.accept(booking(Kind.BOOKING_CANCELLED));
          return MailResult.RETRY;
        });

    new NotificationStore(
            db, Clock.offset(clock, Duration.ofHours(1)), (user, id, correlation) -> false)
        .deliverDue(
            (user, intent, kind, stay) -> {
              sends.incrementAndGet();
              return MailResult.ACCEPTED;
            });

    assertThat(sends.get()).isEqualTo(1);
  }

  @Test
  void resumeOnlyOwnedRowsAndKeepOrdering() {
    var first = store.accept(booking(Kind.BOOKING_CANCELLED)).orElseThrow();
    var second = store.accept(booking(Kind.REFUND_COMPLETED)).orElseThrow();
    assertThat(store.markRead(bob, first)).isFalse();
    assertThat(store.markRead(alice, first)).isTrue();
    var page = store.inbox(alice, null, 1);
    assertThat(page.nextCursor()).isEqualTo(second);
    assertThat(store.inbox(alice, second, 1).items().getFirst().read()).isTrue();
    assertThatThrownBy(() -> store.inbox(bob, second, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> store.inbox(alice, null, 51))
        .isInstanceOf(IllegalArgumentException.class);
    List<Hint> hints = new ArrayList<>();
    var cursor = store.push(alice, store.position(alice, first), hints::add);
    store.push(alice, cursor, hints::add);
    store.push(bob, 0, hints::add);
    assertThat(hints).containsExactly(new Hint(second, Kind.REFUND_COMPLETED));
    store.deliverDue(
        (u, i, t, b) -> {
          throw new AssertionError("Unexpected email");
        });
  }

  @Test
  void recheckEventBeforeStoreListAndPush() {
    var intent = suggestion();
    var id = store.accept(intent).orElseThrow();
    assertThat(store.accept(intent)).contains(id);
    assertThat(store.inbox(alice, null, 10).items().getFirst().topProviders())
        .containsExactly(hotel);
    eligible.set(false);
    assertThat(store.accept(suggestion())).isEmpty();
    assertThat(store.inbox(alice, null, 10).items()).isEmpty();
    store.push(
        alice,
        0,
        h -> {
          throw new AssertionError("Leaked hint");
        });
    assertThatThrownBy(
            () ->
                new Intent(
                    alice,
                    UUID.randomUUID(),
                    Kind.EVENT_ROOMS_SUGGESTED,
                    null,
                    event,
                    List.of(hotel, hotel)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new Provider(
                    UUID.randomUUID(),
                    "Example",
                    "Hotel",
                    "HOTEL",
                    null,
                    new BigDecimal("58.001"),
                    null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void eligibilityOutageDefersSuggestionsWithoutBlockingCancellations() {
    store.accept(suggestion());
    var cancelled = store.accept(booking(Kind.BOOKING_CANCELLED)).orElseThrow();
    var outage =
        new NotificationStore(
            db,
            clock,
            (u, e, correlation) -> {
              throw new EligibilityUnavailable();
            });
    assertThatThrownBy(() -> outage.accept(suggestion()))
        .isInstanceOf(EligibilityUnavailable.class);
    assertThat(outage.inbox(alice, null, 10).items())
        .extracting(Item::notificationId)
        .containsExactly(cancelled);
    var hints = new ArrayList<Hint>();
    outage.push(alice, 0, hints::add);
    assertThat(hints).containsExactly(new Hint(cancelled, Kind.BOOKING_CANCELLED));
    hints.clear();
    store.push(alice, 0, hints::add);
    assertThat(hints).hasSize(2);
    assertThat(hints.getLast()).isEqualTo(new Hint(cancelled, Kind.BOOKING_CANCELLED));
    assertThat(store.inbox(alice, null, 10).items()).hasSize(2);
    var owner = new AtomicReference<>(alice);
    var reader = new NotificationController(() -> () -> owner.getAndSet(bob), store);
    assertThatThrownBy(() -> reader.list(null, 10)).isInstanceOf(ResponseStatusException.class);
  }

  @Test
  void manySuggestionsDoNotCauseRepeatedUnavailableChecks() {
    for (int i = 0; i < 75; i++) store.accept(suggestion());
    var cancelled = store.accept(booking(Kind.BOOKING_CANCELLED)).orElseThrow();
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var outage =
        new NotificationStore(
            db,
            clock,
            (u, e, correlation) -> {
              calls.incrementAndGet();
              throw new EligibilityUnavailable();
            });
    assertThat(outage.inbox(alice, null, 50).items())
        .extracting(Item::notificationId)
        .containsExactly(cancelled);
    assertThat(calls).hasValue(1);
    calls.set(0);
    var hints = new ArrayList<Hint>();
    outage.push(alice, 0, hints::add);
    assertThat(hints).containsExactly(new Hint(cancelled, Kind.BOOKING_CANCELLED));
    assertThat(calls).hasValue(1);
  }

  @Test
  void slowEligibilityCannotConsumeTheWholeHistoryDeadline() {
    var suggestions = new HashSet<UUID>();
    for (int i = 0; i < 4; i++) suggestions.add(store.accept(suggestion()).orElseThrow());
    var cancelled = store.accept(booking(Kind.BOOKING_CANCELLED)).orElseThrow();
    var checks = new AtomicInteger();
    var slow =
        new NotificationStore(
            db,
            clock,
            (u, e, correlation) -> {
              checks.incrementAndGet();
              try {
                Thread.sleep(800);
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new EligibilityUnavailable();
              }
              return true;
            });
    var found = new HashSet<UUID>();
    UUID cursor = null;
    int pages = 0;
    do {
      var page = slow.inbox(alice, cursor, 50);
      page.items().forEach(item -> found.add(item.notificationId()));
      cursor = page.nextCursor();
      assertThat(++pages).isLessThanOrEqualTo(5);
    } while (cursor != null);
    assertThat(found).containsAll(suggestions).contains(cancelled);
    assertThat(checks.get()).isEqualTo(4);
  }

  @Test
  void slowDeniedSuggestionsDoNotStarveOlderAuthorizedHistory() {
    var valid = suggestion();
    var expected = store.accept(valid).orElseThrow();
    for (int i = 0; i < 4; i++) store.accept(suggestion());
    var slow =
        new NotificationStore(
            db,
            clock,
            (u, e, correlation) -> {
              try {
                Thread.sleep(800);
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new EligibilityUnavailable();
              }
              return correlation.equals(valid.intentId());
            });
    var first = slow.inbox(alice, null, 50);
    assertThat(first.items()).isEmpty();
    assertThat(first.nextCursor()).isNotNull();
    assertThatThrownBy(() -> slow.inbox(bob, first.nextCursor(), 50))
        .isInstanceOf(IllegalArgumentException.class);
    var second = slow.inbox(alice, first.nextCursor(), 50);
    assertThat(second.items()).extracting(Item::notificationId).containsExactly(expected);
    assertThat(second.nextCursor()).isNull();
  }

  @Test
  void boundedRetriesSurviveRestarts() {
    store.accept(
        new Intent(alice, UUID.randomUUID(), Kind.MEMBERSHIP_EXPIRED, null, null, List.of(), true));
    AtomicInteger sends = new AtomicInteger();
    Relay offline =
        (u, k, t, b) -> {
          sends.incrementAndGet();
          throw new IllegalStateException();
        };
    for (int second : new int[] {0, 1, 29, 30, 89, 90, 500}) {
      new NotificationStore(
              db, Clock.offset(clock, Duration.ofSeconds(second)), (u, e, correlation) -> false)
          .deliverDue(offline);
    }
    assertThat(sends.get()).isEqualTo(3);
    assertThat(db.queryForObject("SELECT mail_state FROM notification_delivery", String.class))
        .isEqualTo("FAILED");
  }

  @Test
  void rejectConflictingReplayAndRespectMailLease() {
    var intent = booking(Kind.BOOKING_CONFIRMED);
    store.accept(intent);
    var conflict =
        new Intent(alice, intent.intentId(), Kind.BOOKING_CANCELLED, booking, null, List.of());
    assertThatThrownBy(() -> store.accept(conflict)).hasMessage("Conflicting replay");
    var other = mock(Relay.class);
    store.deliverDue(
        (u, i, t, b) -> {
          store.deliverDue(other);
          return MailResult.ACCEPTED;
        });
    verifyNoInteractions(other);
  }

  @Test
  void streamRequiresTheSameSessionAfterCursorLookup() {
    var id = store.accept(booking(Kind.BOOKING_CONFIRMED)).orElseThrow();
    for (UUID cursor : Arrays.asList(null, id, UUID.randomUUID())) {
      for (UUID replacement : Arrays.asList(null, bob)) {
        var user = new AtomicReference<>(alice);
        var controller = new NotificationController(() -> () -> user.getAndSet(replacement), store);
        assertThatThrownBy(() -> controller.stream(cursor))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("401");
      }
    }
  }

  @Test
  void streamReplaysOnlyOwnedHintsAndClosesWhenSessionChanges() throws Exception {
    var user = new AtomicReference<>(alice);
    var reader = new NotificationController(() -> user::get, store);
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(reader).build();
    var previous = store.accept(booking(Kind.BOOKING_CONFIRMED)).orElseThrow();
    var cancelled = store.accept(booking(Kind.BOOKING_CANCELLED)).orElseThrow();
    var other =
        store
            .accept(
                new Intent(bob, UUID.randomUUID(), Kind.MEMBERSHIP_EXPIRED, null, null, List.of()))
            .orElseThrow();
    var result =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/notifications/stream")
                    .header("Last-Event-ID", previous.toString()))
            .andReturn();
    try {
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(5))
          .untilAsserted(
              () ->
                  assertThat(result.getResponse().getContentAsString())
                      .contains("event:notification", "id:" + cancelled, "BOOKING_CANCELLED")
                      .doesNotContain(
                          previous.toString(),
                          other.toString(),
                          booking.toString(),
                          alice.toString(),
                          "recipient",
                          "title"));
    } finally {
      user.set(bob);
    }
    assertThat(result.getAsyncResult(5000)).isNull();
    assertThat(result.getResponse().getContentAsString()).doesNotContain(other.toString());
    assertThat(
            mvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                            "/notifications")
                        .param("limit", "51"))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(400);
  }

  @Test
  void expiryAlwaysReachesInboxButMailRequiresAnExplicitPreference() {
    var key = UUID.randomUUID();
    store.accept(new Intent(alice, key, Kind.MEMBERSHIP_EXPIRED, null, null, List.of()));
    store.accept(new Intent(alice, key, Kind.MEMBERSHIP_EXPIRED, null, null, List.of(), false));
    var relay = mock(Relay.class);
    store.deliverDue(relay);
    verifyNoInteractions(relay);
    assertThat(store.inbox(alice, null, 10).items()).hasSize(1);
    assertThatThrownBy(
            () -> new Intent(alice, key, Kind.BOOKING_CANCELLED, booking, null, List.of(), true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void verifiedCustomerRequiredForListAndStream() {
    var config = new DeliveryConfiguration();
    assertThat(config.notificationStore(db, (u, e, correlation) -> false)).isNotNull();
    var controller = new NotificationController(() -> () -> null, store);
    assertThatThrownBy(() -> controller.list(null, 10)).isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(() -> controller.stream(null)).isInstanceOf(ResponseStatusException.class);
    var user = new AtomicReference<>(alice);
    var reader = new NotificationController(() -> user::get, store);
    var id = store.accept(booking(Kind.BOOKING_CONFIRMED)).orElseThrow();
    assertThat(reader.list(null, 10).getBody().items()).hasSize(1);
    assertThat(reader.stream(null).getHeaders().getCacheControl()).contains("no-store");
    user.set(bob);
    assertThat(store.latest(bob)).isZero();
    assertThat(store.latest(alice)).isEqualTo(store.position(alice, id));
    var gone = reader.stream(id);
    assertThat(gone.getStatusCode().value()).isEqualTo(410);
    assertThat(gone.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(gone.getBody()).isNull();
    assertThatThrownBy(() -> reader.list(null, 51)).isInstanceOf(IllegalArgumentException.class);
    config.mailWorker(store, (u, i, k, b) -> MailResult.FAILED).send();
    assertThat(db.queryForObject("SELECT mail_state FROM notification_delivery", String.class))
        .isEqualTo("FAILED");
  }
}
