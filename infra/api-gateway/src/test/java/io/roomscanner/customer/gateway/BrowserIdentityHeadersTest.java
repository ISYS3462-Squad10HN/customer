package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class BrowserIdentityHeadersTest {
  @Test
  void stripsPrivateHeadersBeforeAnyRouteWithoutChangingBrowserCredentials() {
    var names =
        List.of(
            "X-Customer-Id",
            "X-Customer-Role",
            "X-Session-Id",
            "X-Token-Id",
            "X-Session-Expires-At",
            "X-Commerce-Gateway",
            "X-Reviews-Gateway",
            "X-Event-Gateway",
            "X-Notification-Gateway");
    var request =
        MockServerHttpRequest.get("/api/other")
            .header(HttpHeaders.AUTHORIZATION, "Bearer synthetic")
            .header(HttpHeaders.COOKIE, "refresh=synthetic");
    names.forEach(name -> request.header(name, "forged"));
    var forwarded = new AtomicReference<ServerHttpRequest>();
    new BrowserIdentityHeaders()
        .filter(
            MockServerWebExchange.from(request),
            exchange -> {
              forwarded.set(exchange.getRequest());
              return Mono.empty();
            })
        .block();
    names.forEach(name -> assertThat(forwarded.get().getHeaders().containsHeader(name)).isFalse());
    assertThat(forwarded.get().getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
        .isEqualTo("Bearer synthetic");
    assertThat(forwarded.get().getHeaders().getFirst(HttpHeaders.COOKIE))
        .isEqualTo("refresh=synthetic");
  }
}
