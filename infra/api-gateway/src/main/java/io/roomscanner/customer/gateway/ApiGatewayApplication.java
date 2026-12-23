package io.roomscanner.customer.gateway;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.CONNECT_TIMEOUT_ATTR;
import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.BooleanSpec;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Scope;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@SpringBootApplication
public class ApiGatewayApplication {
  public static void main(String[] args) {
    SpringApplication.run(ApiGatewayApplication.class, args);
  }

  @Bean
  RouteLocator providerSearch(
      RouteLocatorBuilder routes,
      @Value("${discovery.catalogue.enabled:false}") boolean kafkaExactEnabled) {
    var builder = routes.routes();
    if (kafkaExactEnabled) {
      builder.route(
          "provider-search-local-exact",
          route ->
              discoveryEndpoint(
                  route
                      .path("/api/providers/search")
                      .and()
                      .method(HttpMethod.GET)
                      .and()
                      .predicate(
                          exchange -> {
                            var query = exchange.getRequest().getQueryParams();
                            var countries = query.get("country");
                            return !query.containsKey("matchMode")
                                && (List.of("JP").equals(countries)
                                    || List.of("KR").equals(countries));
                          }),
                  9500));
    }
    return builder
        .route(
            "provider-search",
            route ->
                discoveryEndpoint(
                    route.path("/api/providers/search").and().method(HttpMethod.GET), 5000))
        .route(
            "provider-rooms",
            route ->
                discoveryEndpoint(
                    route
                        .path(
                            "/api/providers/{providerId}/rooms",
                            "/api/providers/{providerId}/rooms/{roomId}")
                        .and()
                        .method(HttpMethod.GET),
                    kafkaExactEnabled ? 9500 : 5000))
        .build();
  }

  private static org.springframework.cloud.gateway.route.builder.Buildable<Route> discoveryEndpoint(
      BooleanSpec route, int responseTimeoutMs) {
    return route
        .filters(
            filters ->
                filters
                    .stripPrefix(1)
                    .removeRequestHeader("Authorization")
                    .removeRequestHeader("Cookie")
                    .filter(
                        (exchange, chain) ->
                            chain
                                .filter(exchange)
                                .onErrorResume(
                                    failure ->
                                        failure instanceof NotFoundException
                                            || (failure instanceof ResponseStatusException status
                                                && status
                                                    .getStatusCode()
                                                    .equals(HttpStatus.GATEWAY_TIMEOUT)),
                                    failure -> searchUnavailable(exchange))))
        .metadata(CONNECT_TIMEOUT_ATTR, 2000)
        .metadata(RESPONSE_TIMEOUT_ATTR, responseTimeoutMs)
        .uri("lb://discovery-service");
  }

  private static Mono<Void> searchUnavailable(ServerWebExchange exchange) {
    var response = exchange.getResponse();
    response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    response.getHeaders().setCacheControl("no-store");
    var body =
        """
      {"code":"SEARCH_UNAVAILABLE","message":"Could not load rooms right now. Try again.","traceId":"%s"}
      """
            .formatted(UUID.randomUUID())
            .getBytes(StandardCharsets.UTF_8);
    return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
  }

  @Bean
  RouteLocator publicReviewRoutes(RouteLocatorBuilder routes) {
    return routes
        .routes()
        .route(
            "public-review-feedback-options",
            route ->
                route
                    .path("/api/reviews/feedback-options")
                    .and()
                    .method(HttpMethod.GET)
                    .filters(
                        filters ->
                            filters
                                .setPath("/reviews/feedback-options")
                                .removeRequestHeader("Authorization")
                                .removeRequestHeader("Cookie"))
                    .metadata(CONNECT_TIMEOUT_ATTR, 2000)
                    .metadata(RESPONSE_TIMEOUT_ATTR, 5000)
                    .uri("lb://review-service"))
        .build();
  }

  // The reactive LoadBalancer health-check supplier requires a WebClient.Builder bean.
  @Bean
  @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
  @ConditionalOnMissingBean(WebClient.Builder.class)
  WebClient.Builder loadBalancerReadinessWebClientBuilder() {
    return WebClient.builder();
  }
}
