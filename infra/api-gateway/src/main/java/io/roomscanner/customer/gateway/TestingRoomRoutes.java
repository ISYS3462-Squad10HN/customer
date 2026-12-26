package io.roomscanner.customer.gateway;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.testing.rooms", havingValue = "true")
class TestingRoomRoutes {
  @Bean
  RouteLocator testingProviderRooms(RouteLocatorBuilder routes) {
    return routes
        .routes()
        .route(
            "testing-provider-rooms",
            route ->
                route
                    .path(
                        "/api/providers/{providerId}/rooms",
                        "/api/providers/{providerId}/rooms/{roomId}")
                    .and()
                    .method(HttpMethod.GET)
                    .filters(
                        filters ->
                            filters
                                .stripPrefix(1)
                                .removeRequestHeader(
                                    IdentitySessionGatewayFilterFactory.CUSTOMER_HEADER)
                                .removeRequestHeader("X-Commerce-Gateway")
                                .removeRequestHeader("Authorization")
                                .removeRequestHeader("Cookie"))
                    .uri("lb://discovery-service"))
        .build();
  }
}
