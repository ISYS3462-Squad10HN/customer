package io.roomscanner.customer.gateway;

import java.util.List;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Browser-supplied claims and private hop credentials are never trusted. */
@Component
final class BrowserIdentityHeaders implements GlobalFilter, Ordered {
  private static final List<String> PRIVATE =
      List.of(
          "X-Customer-Id",
          "X-Customer-Role",
          "X-Session-Id",
          "X-Token-Id",
          "X-Session-Expires-At",
          "X-Commerce-Gateway",
          PrivateReviewRoutes.CREDENTIAL,
          "X-Event-Gateway",
          "X-Notification-Gateway");

  static void remove(HttpHeaders headers) {
    PRIVATE.forEach(headers::remove);
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
    return chain.filter(
        exchange
            .mutate()
            .request(request -> request.headers(BrowserIdentityHeaders::remove))
            .build());
  }

  @Override
  public int getOrder() {
    return Ordered.HIGHEST_PRECEDENCE;
  }
}
