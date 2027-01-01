package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.StripeException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StripeAccountLookupTest {
  @Test
  void recoversFromTransientFailuresWithBoundedDelays() {
    var calls = new AtomicInteger();
    var delays = new ArrayList<Long>();
    var account =
        StripeAccountLookup.lookup(
            () -> {
              int call = calls.incrementAndGet();
              if (call == 1) throw new ApiConnectionException("connection");
              if (call == 2) throw failure(429);
              if (call == 3) throw failure(503);
              return "acct_test";
            },
            delays::add);
    assertThat(account).isEqualTo("acct_test");
    assertThat(calls).hasValue(4);
    assertThat(delays).containsExactly(1000L, 2000L, 4000L);
  }

  @Test
  void givesUpAfterTheLastTransientFailure() {
    var calls = new AtomicInteger();
    var delays = new ArrayList<Long>();
    assertThatThrownBy(
            () ->
                StripeAccountLookup.lookup(
                    () -> {
                      calls.incrementAndGet();
                      throw new ApiConnectionException("connection");
                    },
                    delays::add))
        .isInstanceOf(IllegalStateException.class)
        .hasCauseInstanceOf(ApiConnectionException.class);
    assertThat(calls).hasValue(4);
    assertThat(delays).containsExactly(1000L, 2000L, 4000L);
  }

  @Test
  void permanentFailureIsNotRetried() {
    var calls = new AtomicInteger();
    var delays = new ArrayList<Long>();
    assertThatThrownBy(
            () ->
                StripeAccountLookup.lookup(
                    () -> {
                      calls.incrementAndGet();
                      throw failure(401);
                    },
                    delays::add))
        .isInstanceOf(IllegalStateException.class);
    assertThat(calls).hasValue(1);
    assertThat(delays).isEmpty();
  }

  @Test
  void interruptionStopsTheLookupAndPreservesTheInterrupt() {
    try {
      assertThatThrownBy(
              () ->
                  StripeAccountLookup.lookup(
                      () -> {
                        throw new ApiConnectionException("connection");
                      },
                      millis -> {
                        throw new InterruptedException();
                      }))
          .isInstanceOf(IllegalStateException.class)
          .hasCauseInstanceOf(InterruptedException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void adapterRecoversFromARealHttpServiceFailure() throws Exception {
    var calls = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/account",
        exchange -> {
          try (exchange) {
            int status = calls.incrementAndGet() == 1 ? 503 : 200;
            String body =
                status == 503
                    ? "{\"error\":{\"type\":\"api_error\",\"message\":\"temporary\"}}"
                    : "{\"id\":\"acct_test\",\"object\":\"account\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
    server.start();
    try {
      var stripe =
          StripeClient.builder()
              .setApiKey("sk_test_local")
              .setApiBase("http://127.0.0.1:" + server.getAddress().getPort())
              .setMaxNetworkRetries(2)
              .build();
      var adapter = new StripePaymentAdapter(stripe, payment -> Optional.empty());
      assertThat(adapter.account()).isEqualTo("acct_test");
      assertThat(calls).hasValue(2);
    } finally {
      server.stop(0);
    }
  }

  private static StripeException failure(int status) {
    var failure = mock(StripeException.class);
    when(failure.getStatusCode()).thenReturn(status);
    return failure;
  }
}
