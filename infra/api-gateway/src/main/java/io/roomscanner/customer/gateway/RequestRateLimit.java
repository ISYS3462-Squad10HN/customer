package io.roomscanner.customer.gateway;

import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * The general request limits of BE-U04, on every route: one allowance per signed-in customer,
 * whatever their address, and a lower one per source address for everybody else. A token counts for
 * its customer only if Identity sealed it and it has not expired, so nobody can spend another
 * customer's allowance or invent a new one. The route still decides whether the session is valid.
 */
@Component
class RequestRateLimit implements GlobalFilter, Ordered {
  /** Before the filters of a route, so a refused request costs no Redis lookup and no body. */
  private static final int ORDER = -100;

  private final IdentityAccessTokens tokens;
  private final SourceRateLimit signedIn;
  private final SourceRateLimit anonymous;
  private final Clock clock;

  @Autowired
  RequestRateLimit(
      @Value("${roomscanner.gateway.access-key:}") String accessKey,
      @Value("${roomscanner.gateway.limits.signed-in-per-minute}") int signedInPerMinute,
      @Value("${roomscanner.gateway.limits.anonymous-per-minute}") int anonymousPerMinute,
      @Value("${roomscanner.gateway.trusted-proxies}") int trustedProxies,
      @Value("${roomscanner.gateway.trusted-peers}") List<String> trustedPeers) {
    this(
        accessKey,
        signedInPerMinute,
        anonymousPerMinute,
        trustedProxies,
        trustedPeers,
        Clock.systemUTC(),
        System::nanoTime);
  }

  RequestRateLimit(
      String accessKey,
      int signedInPerMinute,
      int anonymousPerMinute,
      int trustedProxies,
      List<String> trustedPeers,
      Clock clock,
      LongSupplier nanoTime) {
    // Without the key no token can be checked, so everybody counts by address.
    this.tokens =
        accessKey.isBlank()
            ? null
            : new IdentityAccessTokens(Base64.getDecoder().decode(accessKey));
    this.signedIn = new SourceRateLimit(signedInPerMinute, trustedProxies, trustedPeers, nanoTime);
    this.anonymous =
        new SourceRateLimit(anonymousPerMinute, trustedProxies, trustedPeers, nanoTime);
    this.clock = clock;
  }

  @Override
  public int getOrder() {
    return ORDER;
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
    String path = exchange.getRequest().getPath().value();
    // The auth routes have their own lower limit. Stripe signs its webhooks and sends in bursts.
    if (path.startsWith("/api/auth/") || path.startsWith("/api/webhooks/")) {
      return chain.filter(exchange);
    }
    return IdentitySessionGatewayFilterFactory.bearer(exchange.getRequest())
        .filter(token -> tokens != null)
        .flatMap(token -> tokens.open(token, clock.instant()))
        .map(claims -> signedIn.filter(exchange, chain, claims.customerId().toString()))
        .orElseGet(() -> anonymous.filter(exchange, chain));
  }
}
