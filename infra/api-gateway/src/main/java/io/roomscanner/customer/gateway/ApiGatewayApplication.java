package io.roomscanner.customer.gateway;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.CONNECT_TIMEOUT_ATTR;
import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;

import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Scope;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClient;

@SpringBootApplication
public class ApiGatewayApplication {
  public static void main(String[] args) {
    SpringApplication.run(ApiGatewayApplication.class, args);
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
