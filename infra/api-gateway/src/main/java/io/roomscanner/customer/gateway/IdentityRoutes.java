package io.roomscanner.customer.gateway;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.CONNECT_TIMEOUT_ATTR;
import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.BooleanSpec;
import org.springframework.cloud.gateway.route.builder.Buildable;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * The contract's {@code /auth} operations (#18, #19, #20, #82) and the customer's own profile
 * (#102), the same in every profile. Identity checks the credentials, link, cookie or access token
 * of each one, so none needs a session here. The {@code /auth} operations share one request limit
 * per source address. Identity answers 404 for an operation it has not enabled.
 */
@Configuration(proxyBeanMethods = false)
class IdentityRoutes {
  private static final Logger log = LoggerFactory.getLogger(IdentityRoutes.class);
  private static final int MAX_BYTES = 16 * 1024;
  private static final int MAX_AVATAR_BYTES = 5 * 1024 * 1024;

  @Bean
  RouteLocator identityOperations(
      RouteLocatorBuilder routes,
      @Value("${roomscanner.gateway.auth.requests-per-minute}") int requestsPerMinute,
      @Value("${roomscanner.gateway.trusted-proxies}") int trustedProxies,
      @Value("${roomscanner.gateway.trusted-peers}") List<String> trustedPeers,
      @Value("${roomscanner.gateway.auth.response-timeout}") Duration responseTimeout) {
    var limit =
        new SourceRateLimit(requestsPerMinute, trustedProxies, trustedPeers, System::nanoTime);
    if (trustedPeers.isEmpty()) {
      log.warn(
          "GATEWAY_TRUSTED_PEERS is empty, so X-Forwarded-For is ignored. All customers behind one"
              + " proxy share {} auth requests a minute.",
          requestsPerMinute);
    }
    int timeout = Math.toIntExact(responseTimeout.toMillis());
    return routes
        .routes()
        .route(
            "identity-auth",
            route ->
                toIdentity(
                    route
                        .path(
                            "/api/auth/registrations",
                            "/api/auth/activations",
                            "/api/auth/activations/resend",
                            "/api/auth/sessions",
                            "/api/auth/tokens/refresh",
                            "/api/auth/password-resets",
                            "/api/auth/password-resets/confirm",
                            "/api/auth/sso/registrations")
                        .and()
                        .method(HttpMethod.POST),
                    timeout,
                    limit))
        .route(
            "identity-sign-out",
            route ->
                toIdentity(
                    route.path("/api/auth/sessions/current").and().method(HttpMethod.DELETE),
                    timeout,
                    limit))
        .route(
            "identity-sso",
            route ->
                toIdentity(
                    route
                        .path(
                            "/api/auth/sso/{provider}/authorization",
                            "/api/auth/sso/{provider}/callback")
                        .and()
                        .method(HttpMethod.GET),
                    timeout,
                    limit))
        .route(
            "identity-profile",
            route ->
                toIdentity(
                    route.path("/api/customers/me").and().method(HttpMethod.GET, HttpMethod.PATCH),
                    timeout))
        .route(
            "identity-avatar",
            route ->
                toIdentity(
                    route.path("/api/customers/me/avatar").and().method(HttpMethod.PUT),
                    IdentityRoutes::limitUpload,
                    timeout))
        // An image element loads it without the access token. Identity checks the sealed link.
        .route(
            "identity-avatar-image",
            route ->
                toIdentity(
                    route.path("/api/customers/avatars/{link}").and().method(HttpMethod.GET),
                    timeout))
        .build();
  }

  private static Buildable<Route> toIdentity(
      BooleanSpec route, int timeout, GatewayFilter... limits) {
    return toIdentity(route, IdentityRoutes::limitBody, timeout, limits);
  }

  private static Buildable<Route> toIdentity(
      BooleanSpec route, GatewayFilter bodyLimit, int timeout, GatewayFilter... limits) {
    return route
        .filters(
            filters ->
                filters
                    .filters(limits)
                    .filter(bodyLimit)
                    .filter(
                        (exchange, chain) ->
                            chain
                                .filter(exchange)
                                .onErrorResume(failure -> withoutAnswer(exchange, failure)))
                    // Only the gateway may set these, on routes that require a session.
                    .removeRequestHeader(IdentitySessionGatewayFilterFactory.CUSTOMER_HEADER)
                    .removeRequestHeader("X-Commerce-Gateway")
                    .stripPrefix(1))
        .metadata(CONNECT_TIMEOUT_ATTR, 2000)
        .metadata(RESPONSE_TIMEOUT_ATTR, timeout)
        .uri("lb://identity-service");
  }

  private static Mono<Void> limitBody(ServerWebExchange exchange, GatewayFilterChain chain) {
    var request = exchange.getRequest();
    if (request.getMethod() == HttpMethod.GET) {
      // Preserve the declared-length guard on reads without buffering them.
      return request.getHeaders().getContentLength() > MAX_BYTES
          ? tooLarge(exchange)
          : chain.filter(exchange);
    }
    return RequestBodyLimit.check(exchange, chain::filter, MAX_BYTES, () -> tooLarge(exchange));
  }

  /** A picture goes on as it arrives, because only Identity needs all of it, and it counts too. */
  private static Mono<Void> limitUpload(ServerWebExchange exchange, GatewayFilterChain chain) {
    return exchange.getRequest().getHeaders().getContentLength() > MAX_AVATAR_BYTES
        ? ApiErrors.answer(
            exchange,
            HttpStatus.PAYLOAD_TOO_LARGE,
            "PAYLOAD_TOO_LARGE",
            "Images must be 5 MB or smaller")
        : chain.filter(exchange);
  }

  private static Mono<Void> tooLarge(ServerWebExchange exchange) {
    return ApiErrors.answer(
        exchange,
        HttpStatus.PAYLOAD_TOO_LARGE,
        "PAYLOAD_TOO_LARGE",
        "The request body exceeds 16 KiB.");
  }

  /**
   * 503 when the request never reached Identity, so nothing happened. 504 when it was sent but no
   * answer came back: a registration may still have been saved, and the web app says so.
   */
  private static Mono<Void> withoutAnswer(ServerWebExchange exchange, Throwable failure) {
    if (exchange.getResponse().isCommitted()) {
      return Mono.error(failure);
    }
    if (failure instanceof ConnectException || hasStatus(failure, HttpStatus.SERVICE_UNAVAILABLE)) {
      return ApiErrors.answer(
          exchange,
          HttpStatus.SERVICE_UNAVAILABLE,
          "SERVICE_UNAVAILABLE",
          "Accounts are unavailable right now. Try again shortly.");
    }
    if (failure instanceof IOException || hasStatus(failure, HttpStatus.GATEWAY_TIMEOUT)) {
      return ApiErrors.answer(
          exchange,
          HttpStatus.GATEWAY_TIMEOUT,
          "GATEWAY_TIMEOUT",
          "Accounts did not answer in time. The request may still have gone through.");
    }
    return Mono.error(failure);
  }

  private static boolean hasStatus(Throwable failure, HttpStatus status) {
    return failure instanceof ResponseStatusException answer
        && answer.getStatusCode().isSameCodeAs(status);
  }
}
