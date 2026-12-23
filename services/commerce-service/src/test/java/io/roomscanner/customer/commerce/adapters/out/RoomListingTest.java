package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RoomListingTest {
  @Test
  void aStalledBodyCannotConsumeTheWholeQuoteBudget() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var executor = Executors.newVirtualThreadPerTaskExecutor();
    var release = new CountDownLatch(1);
    server.setExecutor(executor);
    server.createContext(
        "/",
        exchange -> {
          try {
            // Complete the headers and start, then stall the rest of the response body.
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            release.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          } finally {
            exchange.close();
          }
        });
    server.start();
    try {
      var listing = new RoomListing("http://127.0.0.1:" + server.getAddress().getPort());
      var stay =
          new Stay(
              UUID.randomUUID(),
              UUID.randomUUID(),
              "KR-SEL",
              LocalDate.parse("2027-01-15"),
              LocalDate.parse("2027-01-18"),
              1,
              2,
              0);
      assertTimeoutPreemptively(
          Duration.ofSeconds(5),
          () ->
              assertThatThrownBy(() -> listing.find(stay))
                  .isInstanceOfSatisfying(
                      CommerceError.class,
                      error ->
                          org.assertj.core.api.Assertions.assertThat(error.status())
                              .isEqualTo(503)));
    } finally {
      release.countDown();
      server.stop(0);
      executor.close();
    }
  }
}
