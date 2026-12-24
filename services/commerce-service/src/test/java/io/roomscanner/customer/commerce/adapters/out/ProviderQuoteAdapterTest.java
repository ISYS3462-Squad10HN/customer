package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.OwnerQuotes.Ask;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProviderQuoteAdapterTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T00:00:00Z"), ZoneOffset.UTC);
  private final UUID provider = UUID.randomUUID();
  private final UUID room = UUID.randomUUID();
  private HttpServer server;
  private ProviderQuoteAdapter adapter;
  private int status = 200;
  private final CountDownLatch received = new CountDownLatch(1);
  private volatile CountDownLatch release;
  private String body;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/providers/" + provider + "/rooms",
        exchange -> {
          try (exchange) {
            if (release != null) {
              received.countDown();
              try {
                release.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
              }
            }
            byte[] response = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
          }
        });
    body =
        """
      {"providerId":"%s","providerName":"Demo hotel","rooms":[
      {"roomId":"%s","roomName":"Twin room","stockBasis":"STAY_AVAILABILITY",
      "pricePerNight":45.50,"availableQuantity":2,"images":[]}]}
      """
            .formatted(provider, room);
    server.start();
    adapter =
        new ProviderQuoteAdapter(
            new RoomListing("http://127.0.0.1:" + server.getAddress().getPort()), CLOCK);
  }

  @AfterEach
  void close() {
    server.stop(0);
  }

  private OwnerPrice price(String city, boolean premium, boolean repriced) {
    var until = premium ? CLOCK.instant().plusSeconds(7200) : null;
    return adapter
        .quote(new Ask(UUID.randomUUID(), stay(city), until, repriced, null))
        .terms()
        .price();
  }

  private Stay stay(String city) {
    return new Stay(
        provider,
        room,
        city,
        LocalDate.parse("2027-01-12"),
        LocalDate.parse("2027-01-15"),
        2,
        2,
        1);
  }

  @Test
  void computesFinalPriceOnceAtTheCurrencyScale() {
    var usd = price("JP-TYO", true, false);
    assertThat(usd.currency().getCurrencyCode()).isEqualTo("USD");
    assertThat(usd.amountMinor()).isEqualTo(24570);
    assertThat(usd.discountAmountMinor()).isEqualTo(2730);
    assertThat(price("JP-TYO", false, true).amountMinor()).isEqualTo(28800);
    var won = price("KR-SEL", false, true);
    assertThat(won.currency().getCurrencyCode()).isEqualTo("KRW");
    assertThat(won.amountMinor()).isEqualTo(402200);
    assertThat(won.discountAmountMinor()).isZero();
  }

  @Test
  void interruptedOwnerLookupStopsAndPreservesCancellation() {
    Thread.currentThread().interrupt();
    try {
      expectFailure(503);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void rejectsUnknownMalformedMismatchedAndUnconfirmedRooms() {
    String valid = body;
    for (String bad :
        new String[] {
          "bad",
          "null",
          "{}",
          valid.replace(room.toString(), provider.toString()),
          valid.replace("STAY_AVAILABILITY", "CATALOGUE"),
          valid.replace("45.50", "-1"),
          valid.replace("45.50", "0.001")
        }) {
      body = bad;
      expectFailure(503);
    }
    body = valid.replace("Quantity\":2", "Quantity\":1");
    expectFailure(422);
    status = 404;
    expectFailure(404);
    status = 503;
    expectFailure(503);
  }

  @Test
  void anOwnerThatAnswersTooSlowlyIsUnavailableNotGuessed() {
    release = new CountDownLatch(1);
    try {
      expectFailure(503);
      assertThat(received.getCount()).isZero();
    } finally {
      release.countDown();
    }
  }

  private void expectFailure(int expected) {
    assertThatThrownBy(() -> price("JP-TYO", false, false))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.status()).isEqualTo(expected));
  }
}
