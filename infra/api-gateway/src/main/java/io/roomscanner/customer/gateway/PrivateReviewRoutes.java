package io.roomscanner.customer.gateway;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.CONNECT_TIMEOUT_ATTR;
import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilter;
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
 * Private Reviews is a separate allowlist, independent of commerce-demo and the public catalogue.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.gateway.private-reviews.enabled", havingValue = "true")
class PrivateReviewRoutes {
  static final String CREDENTIAL = "X-Reviews-Gateway";

  @Bean
  RouteLocator privateReviews(
      RouteLocatorBuilder routes,
      IdentitySessionGatewayFilterFactory identity,
      @Value("${roomscanner.gateway.private-reviews.secret:}") String key) {
    if (key.isBlank() || key.getBytes(StandardCharsets.UTF_8).length < 32) {
      throw new IllegalArgumentException(
          "A dedicated internal Reviews gateway credential is required");
    }
    GatewayFilter authenticate = identity.apply(new Object());
    return routes
        .routes()
        .route(
            "private-review-collection",
            route ->
                toReviews(
                    route.path("/api/reviews").and().method(HttpMethod.GET, HttpMethod.POST),
                    authenticate,
                    key))
        .route(
            "private-review-item",
            route ->
                toReviews(
                    route
                        .path("/api/reviews/{reviewId:[0-9a-fA-F-]+}")
                        .and()
                        .method(HttpMethod.GET, HttpMethod.PATCH, HttpMethod.DELETE),
                    authenticate,
                    key))
        .build();
  }

  private static Buildable<Route> toReviews(
      BooleanSpec route, GatewayFilter authenticate, String key) {
    return route
        .filters(
            filters ->
                filters
                    .removeRequestHeader(IdentitySessionGatewayFilterFactory.CUSTOMER_HEADER)
                    .removeRequestHeader(CREDENTIAL)
                    .removeRequestHeader("X-Commerce-Gateway")
                    .filter(authenticate)
                    .removeRequestHeader("Cookie")
                    .setRequestHeader(CREDENTIAL, key)
                    .setResponseHeader("Cache-Control", "no-store")
                    .filter(
                        (exchange, chain) ->
                            chain
                                .filter(exchange)
                                .onErrorResume(failure -> withoutAnswer(exchange, failure)))
                    .stripPrefix(1))
        .metadata(CONNECT_TIMEOUT_ATTR, 2000)
        .metadata(RESPONSE_TIMEOUT_ATTR, 8000)
        .uri("lb://review-service");
  }

  private static Mono<Void> withoutAnswer(ServerWebExchange exchange, Throwable failure) {
    if (exchange.getResponse().isCommitted()) return Mono.error(failure);
    if (failure instanceof ConnectException || hasStatus(failure, HttpStatus.SERVICE_UNAVAILABLE)) {
      return ApiErrors.answer(
          exchange,
          HttpStatus.SERVICE_UNAVAILABLE,
          "SERVICE_UNAVAILABLE",
          "Reviews are temporarily unavailable.");
    }
    if (failure instanceof IOException || hasStatus(failure, HttpStatus.GATEWAY_TIMEOUT)) {
      return ApiErrors.answer(
          exchange,
          HttpStatus.GATEWAY_TIMEOUT,
          "GATEWAY_TIMEOUT",
          "Reviews did not answer in time. Check My reviews before retrying a write.");
    }
    return Mono.error(failure);
  }

  private static boolean hasStatus(Throwable failure, HttpStatus status) {
    return failure instanceof ResponseStatusException answer
        && answer.getStatusCode().isSameCodeAs(status);
  }
}
