package io.roomscanner.customer.gateway;

import java.time.Clock;
import java.util.List;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * The general request limits of BE-U04, on every route: one allowance per signed-in customer,
 * whatever their address, and a lower one per source address for everybody else. A customer counts
 * as signed in only with a session that the protected routes would accept too. A revoked, expired
 * or foreign token, another role and a session that cannot be checked count by address, so they
 * cannot spend a customer's allowance. This filter never admits a session: that stays with the
 * route.
 */
@Component
class RequestRateLimit implements GlobalFilter, Ordered {
  /** Before the filters of a route, so a refused request is not read or forwarded. */
  private static final int ORDER = -100;

  private final CustomerSessions sessions;
  private final SourceRateLimit signedIn;
  private final SourceRateLimit anonymous;

  @Autowired
  RequestRateLimit(
      @Value("${roomscanner.gateway.access-key:}") String accessKey,
      @Value("${roomscanner.gateway.limits.signed-in-per-minute}") int signedInPerMinute,
      @Value("${roomscanner.gateway.limits.anonymous-per-minute}") int anonymousPerMinute,
      @Value("${roomscanner.gateway.trusted-proxies}") int trustedProxies,
      @Value("${roomscanner.gateway.trusted-peers}") List<String> trustedPeers,
      ReactiveStringRedisTemplate revocations) {
    this(
        new CustomerSessions(accessKey, revocations, Clock.systemUTC()),
        signedInPerMinute,
        anonymousPerMinute,
        trustedProxies,
        trustedPeers,
        System::nanoTime);
  }

  RequestRateLimit(
      CustomerSessions sessions,
      int signedInPerMinute,
      int anonymousPerMinute,
      int trustedProxies,
      List<String> trustedPeers,
      LongSupplier nanoTime) {
    this.sessions = sessions;
    this.signedIn = new SourceRateLimit(signedInPerMinute, trustedProxies, trustedPeers, nanoTime);
    this.anonymous =
        new SourceRateLimit(anonymousPerMinute, trustedProxies, trustedPeers, nanoTime);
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
    return sessions
        .verifiedCustomer(exchange.getRequest())
        .flatMap(
            customer ->
                customer.isPresent()
                    ? signedIn.filter(exchange, chain, customer.get().toString())
                    : anonymous.filter(exchange, chain));
  }
}
