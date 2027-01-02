package io.roomscanner.customer.gateway;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.CONNECT_TIMEOUT_ATTR;
import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;

import io.roomscanner.customer.gateway.IdentitySessionGatewayFilterFactory.Access;
import java.io.IOException;
import java.net.ConnectException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.RequestSizeGatewayFilterFactory;
import org.springframework.cloud.gateway.filter.factory.RequestSizeGatewayFilterFactory.RequestSizeConfig;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.BooleanSpec;
import org.springframework.cloud.gateway.route.builder.Buildable;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Customer Event and Notification transport only. Owning services enforce their own policies. */
@Configuration(proxyBeanMethods = false)
class EngagementRoutes {
  private static final String EVENT_ID =
      "{eventId:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}}";

  @Bean
  RouteLocator engagementOperations(
      RouteLocatorBuilder routes,
      IdentitySessionGatewayFilterFactory sessions,
      @Value("${GATEWAY_EVENT_SECRET:}") String eventSecret,
      @Value("${GATEWAY_NOTIFICATION_SECRET:}") String inboxSecret) {
    // A shared credential disables only these hops, leaving unrelated gateway routes available.
    boolean shared = !eventSecret.isBlank() && eventSecret.equals(inboxSecret);
    var event =
        sessions.verifiedPrivate(
            Access.CUSTOMER_OR_ADMIN, "X-Event-Gateway", shared ? "" : eventSecret);
    var admin =
        sessions.verifiedPrivate(Access.ADMIN, "X-Event-Gateway", shared ? "" : eventSecret);
    var customerEvent =
        sessions.verifiedPrivate(Access.CUSTOMER, "X-Event-Gateway", shared ? "" : eventSecret);
    var inbox =
        sessions.verifiedPrivate(
            Access.CUSTOMER, "X-Notification-Gateway", shared ? "" : inboxSecret);
    return routes
        .routes()
        .route(
            "event-catalogue",
            r ->
                forward(
                    r.path("/api/events", "/api/events/" + EVENT_ID).and().method(HttpMethod.GET),
                    event,
                    "event-service",
                    5000))
        .route(
            "event-admin-create",
            r ->
                forward(
                    r.path("/api/events").and().method(HttpMethod.POST),
                    admin,
                    "event-service",
                    5000))
        .route(
            "event-admin-change",
            r ->
                forward(
                    r.path("/api/events/" + EVENT_ID)
                        .and()
                        .method(HttpMethod.PATCH, HttpMethod.DELETE),
                    admin,
                    "event-service",
                    5000))
        .route(
            "event-favourites",
            r ->
                forward(
                    r.path("/api/events/favorites").and().method(HttpMethod.GET),
                    customerEvent,
                    "event-service",
                    5000))
        .route(
            "event-favourite-write",
            r ->
                forward(
                    r.path("/api/events/" + EVENT_ID + "/favorite")
                        .and()
                        .method(HttpMethod.PUT, HttpMethod.DELETE),
                    customerEvent,
                    "event-service",
                    5000))
        .route(
            "notification-inbox",
            r ->
                forward(
                    r.path("/api/notifications").and().method(HttpMethod.GET),
                    inbox,
                    "notification-service",
                    5000))
        .route(
            "notification-stream",
            r ->
                forward(
                    r.path("/api/notifications/stream").and().method(HttpMethod.GET),
                    inbox,
                    "notification-service",
                    65000))
        .build();
  }

  /** The Testing fixture uses the PMS controller without enabling the simulated partner. */
  @Bean
  @Profile("testing-partner")
  RouteLocator testingPartnerOperations(
      RouteLocatorBuilder routes,
      IdentitySessionGatewayFilterFactory sessions,
      @Value("${GATEWAY_COMMERCE_SECRET:}") String commerceSecret) {
    var root = "/api/demo/partner";
    var id = "{orderId:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}}";
    var order = root + "/" + id;
    GatewayFilter credential =
        (exchange, chain) ->
            commerceSecret.isBlank()
                ? unavailable(exchange)
                : chain.filter(
                    exchange
                        .mutate()
                        .request(
                            request ->
                                request.headers(
                                    headers -> headers.set("X-Commerce-Gateway", commerceSecret)))
                        .build());
    // RequestSize checks Content-Length. Require it for chunked request safety.
    GatewayFilter lengthRequired =
        (exchange, chain) -> {
          if (exchange.getRequest().getHeaders().getContentLength() >= 0)
            return chain.filter(exchange);
          exchange.getResponse().setStatusCode(HttpStatus.LENGTH_REQUIRED);
          exchange.getResponse().getHeaders().setCacheControl("no-store");
          return exchange.getResponse().setComplete();
        };
    var sizeLimit =
        new RequestSizeGatewayFilterFactory()
            .apply(new RequestSizeConfig().setMaxSize(DataSize.ofKilobytes(64)));
    return routes
        .routes()
        .route(
            "testing-pms-read",
            r ->
                forward(
                    r.path(root, root + "/link", order).and().method(HttpMethod.GET),
                    sessions.membershipSession(),
                    "commerce-service",
                    15000,
                    credential))
        .route(
            "testing-pms-write",
            r ->
                forward(
                    r.path(
                            root,
                            order + "/quote",
                            order + "/payment",
                            order + "/payment-return",
                            order + "/cancellation")
                        .and()
                        .method(HttpMethod.POST),
                    sessions.membershipSession(),
                    "commerce-service",
                    15000,
                    credential,
                    lengthRequired,
                    sizeLimit))
        .build();
  }

  // The two Commerce profiles already supply this operation with their private hop credential.
  // Do not enable the wider booking/payment route set on the default Testing profile.
  @Bean
  @Profile("!commerce & !commerce-demo")
  RouteLocator membershipOperation(
      RouteLocatorBuilder routes,
      IdentitySessionGatewayFilterFactory sessions,
      @Value("${GATEWAY_COMMERCE_SECRET:}") String commerceSecret) {
    return routes
        .routes()
        .route(
            "customer-membership",
            r ->
                forward(
                    r.path("/api/memberships/me").and().method(HttpMethod.GET),
                    sessions.membershipSession(),
                    "commerce-service",
                    5000,
                    (exchange, chain) ->
                        commerceSecret.isBlank()
                            ? unavailable(exchange)
                            : chain.filter(
                                exchange
                                    .mutate()
                                    .request(
                                        request ->
                                            request.headers(
                                                headers ->
                                                    headers.set(
                                                        "X-Commerce-Gateway", commerceSecret)))
                                    .build())))
        .build();
  }

  private static Buildable<Route> forward(
      BooleanSpec route,
      GatewayFilter session,
      String service,
      int timeout,
      GatewayFilter... extra) {
    return route
        .filters(
            f ->
                f.removeRequestHeader("X-Customer-Id")
                    .removeRequestHeader("X-Commerce-Gateway")
                    .removeRequestHeader("X-Customer-Role")
                    .removeRequestHeader("Cookie")
                    .filter(session)
                    .filters(extra)
                    .filter(
                        (exchange, chain) ->
                            chain
                                .filter(exchange)
                                .onErrorResume(
                                    failure ->
                                        exchange.getResponse().isCommitted()
                                            ? Mono.error(failure)
                                            : isUnavailable(failure)
                                                ? unavailable(exchange)
                                                : Mono.error(failure)))
                    .stripPrefix(1)
                    .setResponseHeader("Cache-Control", "no-store"))
        .metadata(CONNECT_TIMEOUT_ATTR, 2000)
        .metadata(RESPONSE_TIMEOUT_ATTR, timeout)
        .uri("lb://" + service);
  }

  private static boolean isUnavailable(Throwable failure) {
    return failure instanceof ConnectException
        || failure instanceof IOException
        || (failure instanceof ResponseStatusException status
            && (status.getStatusCode().equals(HttpStatus.SERVICE_UNAVAILABLE)
                || status.getStatusCode().equals(HttpStatus.GATEWAY_TIMEOUT)));
  }

  private static Mono<Void> unavailable(ServerWebExchange exchange) {
    return ApiErrors.answer(
        exchange,
        HttpStatus.SERVICE_UNAVAILABLE,
        "SERVICE_UNAVAILABLE",
        "The service is temporarily unavailable.");
  }
}
