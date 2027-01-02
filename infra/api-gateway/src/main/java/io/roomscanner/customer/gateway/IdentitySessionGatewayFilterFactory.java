package io.roomscanner.customer.gateway;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Route filter {@code IdentitySession}: admits a request only with a valid Identity access token
 * whose session and token are not revoked (CP-LOGIN-M03/M04), then forwards the verified customer
 * as {@code X-Customer-Id}. Any client-supplied copy of that header is replaced, and the bearer
 * token is not passed on. Expiry is checked again before forwarding because a revocation lookup may
 * complete after the token expires. Fails closed with 503 when the store cannot be read.
 */
@Component
public class IdentitySessionGatewayFilterFactory extends AbstractGatewayFilterFactory<Object> {
  static final String CUSTOMER_HEADER = "X-Customer-Id";

  private final CustomerSessions sessions;

  @Autowired
  IdentitySessionGatewayFilterFactory(CustomerSessions sessions) {
    super(Object.class);
    this.sessions = sessions;
  }

  IdentitySessionGatewayFilterFactory(
      String accessKey, ReactiveStringRedisTemplate revocations, Clock clock) {
    this(new CustomerSessions(accessKey, revocations, clock));
  }

  void closeLookups() {
    sessions.closeLookups();
  }

  @Override
  public GatewayFilter apply(Object config) {
    if (!sessions.hasKey()) {
      throw new IllegalStateException(
          "IdentitySession needs roomscanner.gateway.access-key (ROOMSCANNER_IDENTITY_ACCESS_KEY)");
    }
    return verifiedSession(Access.CUSTOMER, null, null);
  }

  enum Access {
    CUSTOMER,
    ADMIN,
    CUSTOMER_OR_ADMIN
  }

  /** Sends verified claims to one private service without forwarding browser credentials. */
  GatewayFilter verifiedPrivate(Access access, String header, String secret) {
    if (!List.of("X-Event-Gateway", "X-Notification-Gateway").contains(header))
      throw new IllegalArgumentException("Unknown private engagement hop");
    return verifiedSession(access, header, secret);
  }

  GatewayFilter membershipSession() {
    return verifiedSession(Access.CUSTOMER, null, null);
  }

  private GatewayFilter verifiedSession(Access access, String hopHeader, String secret) {
    return (exchange, chain) -> {
      if (!sessions.hasKey() && CustomerSessions.bearer(exchange.getRequest()).isPresent()) {
        return reject(
            exchange,
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_UNAVAILABLE",
            "Sign-in cannot be checked yet.");
      }
      var claims = sessions.open(exchange.getRequest());
      if (claims.isEmpty()) {
        return reject(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in again.");
      }
      var session = claims.get();
      boolean permitted =
          switch (access) {
            case ADMIN -> "ADMIN".equals(session.role());
            case CUSTOMER -> sessions.isCustomer(session);
            case CUSTOMER_OR_ADMIN ->
                sessions.isCustomer(session) || "ADMIN".equals(session.role());
          };
      if (!permitted) {
        return reject(
            exchange,
            HttpStatus.FORBIDDEN,
            "FORBIDDEN",
            access == Access.ADMIN
                ? "This operation requires an administrator account."
                : "This operation requires a customer account.");
      }
      return sessions
          .isRevoked(session)
          .flatMap(
              revoked ->
                  revoked.isEmpty()
                      ? reject(
                          exchange,
                          HttpStatus.SERVICE_UNAVAILABLE,
                          "SERVICE_UNAVAILABLE",
                          "Sign-in can't be checked right now. Try again shortly.")
                      : revoked.get() || sessions.isExpired(session)
                          ? reject(
                              exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in again.")
                          : forwardVerified(exchange, chain, session, hopHeader, secret));
    };
  }

  private Mono<Void> forwardVerified(
      ServerWebExchange exchange,
      org.springframework.cloud.gateway.filter.GatewayFilterChain chain,
      IdentityAccessTokens.Claims session,
      String hopHeader,
      String secret) {
    if (hopHeader == null) return chain.filter(asCustomer(exchange, session.customerId()));
    if (secret == null || secret.isBlank())
      return reject(
          exchange,
          HttpStatus.SERVICE_UNAVAILABLE,
          "SERVICE_UNAVAILABLE",
          "The service is temporarily unavailable.");
    var privateExchange =
        exchange
            .mutate()
            .request(
                request ->
                    request.headers(
                        headers -> {
                          BrowserIdentityHeaders.remove(headers);
                          headers.remove(HttpHeaders.AUTHORIZATION);
                          headers.remove(HttpHeaders.COOKIE);
                          headers.set(CUSTOMER_HEADER, session.customerId().toString());
                          headers.set("X-Customer-Role", session.role());
                          headers.set("X-Session-Id", session.sessionId().toString());
                          headers.set("X-Token-Id", session.tokenId().toString());
                          headers.set(
                              "X-Session-Expires-At", Long.toString(session.expiryEpochSecond()));
                          headers.set(hopHeader, secret);
                        }))
            .build();
    return chain.filter(privateExchange);
  }

  private static ServerWebExchange asCustomer(ServerWebExchange exchange, UUID customerId) {
    return exchange
        .mutate()
        .request(
            request ->
                request.headers(
                    headers -> {
                      headers.remove(HttpHeaders.AUTHORIZATION);
                      headers.set(CUSTOMER_HEADER, customerId.toString());
                    }))
        .build();
  }

  private static Mono<Void> reject(
      ServerWebExchange exchange, HttpStatus status, String code, String message) {
    ServerHttpResponse response = exchange.getResponse();
    response.setStatusCode(status);
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    response.getHeaders().setCacheControl("no-store");
    if (status == HttpStatus.UNAUTHORIZED) {
      response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    }
    // Fixed strings only, so no JSON escaping is needed.
    byte[] body =
        ("{\"code\":\"%s\",\"message\":\"%s\",\"traceId\":\"%s\"}"
                .formatted(code, message, UUID.randomUUID()))
            .getBytes(StandardCharsets.UTF_8);
    return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
  }
}
