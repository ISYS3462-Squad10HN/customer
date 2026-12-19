package io.roomscanner.customer.event.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.Favourite;
import io.roomscanner.customer.event.application.EventFavouriteService.Page;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumPeriod;
import io.roomscanner.customer.event.application.EventFavouriteService.SuggestionRecipient;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Provider;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.ProviderCategory;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.ReplyPayload;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Request;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.RequestPayload;
import io.roomscanner.customer.event.application.ProviderSuggestionExchange.Status;
import io.roomscanner.customer.event.domain.RegionalEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProviderSuggestionExchangeTest {
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID CORRELATION = UUID.fromString("0194e08c-8a21-7bd0-8c15-1e33cb4d0009");
  private static final UUID FAVOURITE = UUID.fromString("0194e08c-8a21-7bd0-8c15-1e33cb4d0010");
  private static final UUID EVENT = UUID.fromString("d2f438bd-b0ed-4a8f-bec0-2ac6e27d0003");
  private static final Instant SENT = Instant.parse("2027-02-10T15:00:00Z");
  private static final LocalDate START = LocalDate.parse("2027-04-12");
  private static final LocalDate END = LocalDate.parse("2027-04-18");
  private static final RegionalEvent.Market MARKET =
      new RegionalEvent.Market("Seoul", "KR", "KR-SEL", ZoneId.of("Asia/Seoul"));
  private static final Provider PROVIDER =
      new Provider(
          "prv-11223344-5566-7788-99aa-bbccddeeff00",
          "Seoul Hospitality Group",
          "Riverside Seoul Hotel",
          ProviderCategory.HOTEL,
          null,
          new BigDecimal("52.00"),
          null,
          null);

  private final Fixture fixtures = new Fixture();
  private final EventFavouriteService favourites =
      new EventFavouriteService(
          fixtures,
          id -> {
            if (fixtures.entitlementUnavailable) {
              throw new EntitlementUnavailable();
            }
            return Optional.of(new PremiumPeriod(SENT.minusSeconds(1), fixtures.validUntil));
          },
          UUID::randomUUID,
          Clock.fixed(SENT, ZoneOffset.UTC));
  private final ProviderSuggestionExchange exchange =
      new ProviderSuggestionExchange(fixtures, favourites);

  @Test
  void buildsTheRequestPayloadAndReusesItsIdentityOnRetry() {
    Request request = fixtures.request;
    assertEquals(CORRELATION, request.correlationId());
    assertEquals(
        new RequestPayload(
            FAVOURITE.toString(),
            EVENT.toString(),
            "Seoul Spring Festival",
            "Seoul",
            "KR",
            "KR-SEL",
            START,
            END),
        request.payload());
    assertEquals("rs.pp.cp.event-suggestion.reply", request.replyTo());
    assertEquals(SENT, request.sentAt());
    assertEquals(
        request, ProviderSuggestionExchange.request(CORRELATION, FAVOURITE, fixtures.event, SENT));
    Request newJob =
        ProviderSuggestionExchange.request(UUID.randomUUID(), FAVOURITE, fixtures.event, SENT);
    assertFalse(request.idempotencyKey().equals(newJob.idempotencyKey()));
  }

  @Test
  void acceptsOneProviderWithoutInventingOptionalFieldsAndIgnoresDuplicateReply() {
    ReplyPayload reply = reply(Status.SUCCESS, List.of(PROVIDER));
    assertTrue(exchange.accept(CORRELATION, reply));
    assertEquals(List.of(PROVIDER), fixtures.saved.topProviders());
    assertNull(fixtures.saved.topProviders().getFirst().overallRating());
    assertNull(fixtures.saved.topProviders().getFirst().logoUrl());
    assertFalse(exchange.accept(CORRELATION, reply));
    assertEquals(1, fixtures.completions);
  }

  @Test
  void retriesTheSameReplyAfterAnEntitlementOutageAndCompletesOnlyOnce() {
    ReplyPayload reply = reply(Status.SUCCESS, List.of(PROVIDER));
    fixtures.entitlementUnavailable = true;

    assertThrows(EntitlementUnavailable.class, () -> exchange.accept(CORRELATION, reply));
    assertTrue(fixtures.awaitingReply(CORRELATION).isPresent());
    assertNull(fixtures.saved);
    assertEquals(0, fixtures.completions);

    fixtures.entitlementUnavailable = false;
    assertTrue(exchange.accept(CORRELATION, reply));
    assertEquals(reply, fixtures.saved);
    assertFalse(exchange.accept(CORRELATION, reply));
    assertEquals(1, fixtures.completions);
  }

  @Test
  void rechecksTheFavouriteWhenRetryingAfterAnOutage() {
    ReplyPayload reply = reply(Status.SUCCESS, List.of(PROVIDER));
    fixtures.entitlementUnavailable = true;
    assertThrows(EntitlementUnavailable.class, () -> exchange.accept(CORRELATION, reply));

    fixtures.favourited = false;
    fixtures.entitlementUnavailable = false;
    assertFalse(exchange.accept(CORRELATION, reply));
    assertNull(fixtures.saved);
    assertEquals(0, fixtures.completions);
  }

  @Test
  void preservesAnExplicitNoProviderResult() {
    ReplyPayload reply = reply(Status.NO_AVAILABLE_PROVIDERS, List.of());
    assertTrue(exchange.accept(CORRELATION, reply));
    assertEquals(Status.NO_AVAILABLE_PROVIDERS, fixtures.saved.status());
    assertTrue(fixtures.saved.topProviders().isEmpty());
  }

  @Test
  void rejectsWrongCorrelationFavouriteEventAndMarket() {
    ReplyPayload matching = reply(Status.SUCCESS, List.of(PROVIDER));
    assertFalse(exchange.accept(UUID.randomUUID(), matching));
    assertFalse(
        exchange.accept(
            CORRELATION,
            new ReplyPayload(
                UUID.randomUUID().toString(),
                EVENT.toString(),
                "Seoul",
                "KR",
                "KR-SEL",
                Status.SUCCESS,
                SENT,
                List.of(PROVIDER))));
    assertFalse(
        exchange.accept(
            CORRELATION,
            new ReplyPayload(
                FAVOURITE.toString(),
                UUID.randomUUID().toString(),
                "Seoul",
                "KR",
                "KR-SEL",
                Status.SUCCESS,
                SENT,
                List.of(PROVIDER))));
    assertFalse(
        exchange.accept(
            CORRELATION,
            new ReplyPayload(
                FAVOURITE.toString(),
                EVENT.toString(),
                "Busan",
                "KR",
                "KR-BUS",
                Status.SUCCESS,
                SENT,
                List.of(PROVIDER))));
    assertNull(fixtures.saved);
    assertTrue(exchange.accept(CORRELATION, matching));
  }

  @Test
  void rejectsMalformedProviderDataAndStatusPayloads() {
    assertThrows(
        IllegalArgumentException.class,
        () -> reply(Status.SUCCESS, List.of(PROVIDER, PROVIDER, PROVIDER)));
    assertThrows(
        IllegalArgumentException.class,
        () -> reply(Status.NO_AVAILABLE_PROVIDERS, List.of(PROVIDER)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Provider(
                "prv-1",
                "Group",
                "Hotel",
                ProviderCategory.HOTEL,
                null,
                new BigDecimal("12.345"),
                null,
                1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Provider(
                "prv-1",
                "Group",
                "Hotel",
                ProviderCategory.HOTEL,
                null,
                BigDecimal.TEN,
                BigDecimal.ZERO,
                1));
  }

  @Test
  void dropsRepliesWhenTheJobTimedOutFavouriteWasRemovedOrPremiumExpired() {
    ReplyPayload reply = reply(Status.SUCCESS, List.of(PROVIDER));
    fixtures.awaiting = false;
    assertFalse(exchange.accept(CORRELATION, reply));

    fixtures.awaiting = true;
    fixtures.favourited = false;
    assertFalse(exchange.accept(CORRELATION, reply));

    fixtures.favourited = true;
    fixtures.validUntil = SENT;
    assertFalse(exchange.accept(CORRELATION, reply));
    assertEquals(0, fixtures.completions);
  }

  @Test
  void keepsRepliesAfterTitleEditsAndDropsThemAfterScheduleChanges() {
    ReplyPayload reply = reply(Status.SUCCESS, List.of(PROVIDER));
    fixtures.event = fixtures.event.update(details("New title", START.plusDays(1)));
    assertFalse(exchange.accept(CORRELATION, reply));

    fixtures.event =
        RegionalEvent.create(EVENT, details("Seoul Spring Festival", START))
            .update(details("New title", START));
    assertTrue(exchange.accept(CORRELATION, reply));
  }

  private static ReplyPayload reply(Status status, List<Provider> providers) {
    return new ReplyPayload(
        FAVOURITE.toString(),
        EVENT.toString(),
        "Seoul",
        "KR",
        "KR-SEL",
        status,
        SENT.plusSeconds(1),
        providers);
  }

  private static RegionalEvent.Details details(String title, LocalDate start) {
    return new RegionalEvent.Details(title, "", MARKET, start, END);
  }

  private static final class Fixture
      implements ProviderSuggestionExchange.Jobs, EventFavouriteService.Store {
    private RegionalEvent event =
        RegionalEvent.create(EVENT, details("Seoul Spring Festival", START));
    private final Request request =
        ProviderSuggestionExchange.request(CORRELATION, FAVOURITE, event, SENT);
    private Instant validUntil = SENT.plusSeconds(30);
    private boolean awaiting = true;
    private boolean favourited = true;
    private boolean entitlementUnavailable;
    private ReplyPayload saved;
    private int completions;

    @Override
    public Optional<RequestPayload> awaitingReply(UUID correlationId) {
      return awaiting && CORRELATION.equals(correlationId)
          ? Optional.of(request.payload())
          : Optional.empty();
    }

    @Override
    public boolean completeIfCurrent(UUID correlationId, UUID customerId, ReplyPayload reply) {
      if (awaitingReply(correlationId).isEmpty() || !CUSTOMER.equals(customerId)) {
        return false;
      }
      awaiting = false;
      saved = reply;
      completions++;
      return true;
    }

    @Override
    public Optional<SuggestionRecipient> findCurrentSuggestion(UUID correlationId) {
      return favourited && CORRELATION.equals(correlationId)
          ? Optional.of(new SuggestionRecipient(CUSTOMER, event, 1))
          : Optional.empty();
    }

    @Override
    public Optional<Favourite> save(
        UUID customerId, UUID eventId, UUID newFavouriteId, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean remove(UUID customerId, UUID eventId) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Page list(UUID customerId, String cursor, int limit) {
      throw new UnsupportedOperationException();
    }
  }
}
