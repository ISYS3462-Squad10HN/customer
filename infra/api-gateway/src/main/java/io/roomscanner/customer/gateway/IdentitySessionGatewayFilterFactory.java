package io.roomscanner.customer.gateway;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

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
  private static final String CUSTOMER_ROLE = "CUSTOMER";
  private static final Pattern BEARER =
      Pattern.compile("^Bearer ([A-Za-z0-9_.-]+)$", Pattern.CASE_INSENSITIVE);
  private static final Logger log =
      LoggerFactory.getLogger(IdentitySessionGatewayFilterFactory.class);

  private final IdentityAccessTokens tokens;
  private final ReactiveStringRedisTemplate revocations;
  private final Clock clock;
  private final Scheduler redisLookups;

  @Autowired
  public IdentitySessionGatewayFilterFactory(
      @Value("${roomscanner.gateway.access-key:${ROOMSCANNER_IDENTITY_ACCESS_KEY:}}")
          String accessKey,
      ReactiveStringRedisTemplate revocations) {
    this(accessKey, revocations, Clock.systemUTC());
  }

  IdentitySessionGatewayFilterFactory(
      String accessKey, ReactiveStringRedisTemplate revocations, Clock clock) {
    super(Object.class);
    this.tokens =
        accessKey.isBlank()
            ? null
            : new IdentityAccessTokens(Base64.getDecoder().decode(accessKey));
    this.revocations = revocations;
    this.clock = clock;
    // Inbox streams reconnect together on restart. Bound the backlog without rejecting a
    // healthy reconnect burst. The deadline below still includes time waiting in this queue.
    this.redisLookups = Schedulers.newBoundedElastic(4, 1_000, "session-redis", 60, true);
  }

  @PreDestroy
  void closeLookups() {
    redisLookups.dispose();
  }

  @Override
  public GatewayFilter apply(Object config) {
    if (tokens == null) {
      throw new IllegalStateException(
          "IdentitySession needs roomscanner.gateway.access-key (ROOMSCANNER_IDENTITY_ACCESS_KEY)");
    }
    return verifiedSession(false, null, null);
  }

  /** Sends verified claims to one private service without forwarding browser credentials. */
  GatewayFilter verifiedPrivate(boolean allowAdmin, String header, String secret) {
    if (!List.of("X-Event-Gateway", "X-Notification-Gateway").contains(header))
      throw new IllegalArgumentException("Unknown private engagement hop");
    return verifiedSession(allowAdmin, header, secret);
  }

  GatewayFilter membershipSession() {
    return verifiedSession(false, null, null);
  }

  private GatewayFilter verifiedSession(boolean allowAdmin, String hopHeader, String secret) {
    return (exchange, chain) -> {
      var credential = bearer(exchange.getRequest());
      if (credential.isPresent() && tokens == null) {
        return reject(
            exchange,
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_UNAVAILABLE",
            "Sign-in cannot be checked yet.");
      }
      var claims = credential.flatMap(token -> tokens.open(token, clock.instant()));
      if (claims.isEmpty()) {
        return reject(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in again.");
      }
      var session = claims.get();
      if (!CUSTOMER_ROLE.equals(session.role())
          && !(allowAdmin && "ADMIN".equals(session.role()))) {
        return reject(
            exchange,
            HttpStatus.FORBIDDEN,
            "FORBIDDEN",
            "This operation requires a customer account.");
      }
      return isRevoked(session)
          .flatMap(
              revoked ->
                  revoked.isEmpty()
                      ? reject(
                          exchange,
                          HttpStatus.SERVICE_UNAVAILABLE,
                          "SERVICE_UNAVAILABLE",
                          "Sign-in can't be checked right now. Try again shortly.")
                      : revoked.get() || session.isExpiredAt(clock.instant())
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

  /** Present when the store answered; empty when it could not be read. */
  private Mono<Optional<Boolean>> isRevoked(IdentityAccessTokens.Claims session) {
    // Lettuce may wait for the initial connection during subscription. Keep both connection
    // acquisition and subscription off the gateway event loop, and include queue time in the limit.
    var keys = List.of(revokedKey(session.sessionId()), revokedKey(session.tokenId()));
    return Mono.defer(() -> revocations.countExistingKeys(keys))
        .subscribeOn(redisLookups)
        .timeout(Duration.ofSeconds(2))
        .map(found -> Optional.of(found > 0))
        .defaultIfEmpty(Optional.empty())
        .onErrorResume(
            unreachable -> {
              log.warn(
                  "Identity revocation store unavailable: {}",
                  unreachable.getClass().getSimpleName());
              return Mono.just(Optional.empty());
            });
  }

  private static String revokedKey(UUID id) {
    return "identity:revoked:" + id;
  }

  private static Optional<String> bearer(ServerHttpRequest request) {
    List<String> values = request.getHeaders().get(HttpHeaders.AUTHORIZATION);
    if (values == null || values.size() != 1) {
      return Optional.empty();
    }
    var match = BEARER.matcher(values.getFirst());
    return match.matches() ? Optional.of(match.group(1)) : Optional.empty();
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
