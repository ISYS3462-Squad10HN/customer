package io.roomscanner.customer.gateway;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

/** Bound the full JSON document before any upstream request, including chunked bodies. */
@Component
@Order(0)
final class ReviewBodyLimit implements WebFilter {
  private static final int MAX_BYTES = 256 * 1024;
  private static final PathPattern CREATE = PathPatternParser.defaultInstance.parse("/api/reviews");
  private static final PathPattern EDIT =
      PathPatternParser.defaultInstance.parse("/api/reviews/{id}");

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    var request = exchange.getRequest();
    var path = request.getPath().pathWithinApplication();
    if (!(request.getMethod() == HttpMethod.POST && CREATE.matches(path))
        && !(request.getMethod() == HttpMethod.PATCH && EDIT.matches(path))) {
      return chain.filter(exchange);
    }

    return RequestBodyLimit.check(exchange, chain, MAX_BYTES, () -> refuse(exchange));
  }

  private static Mono<Void> refuse(ServerWebExchange exchange) {
    var response = exchange.getResponse();
    response.setStatusCode(HttpStatus.PAYLOAD_TOO_LARGE);
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    response.getHeaders().setCacheControl("no-store");
    String body =
        """
        {"code":"PAYLOAD_TOO_LARGE","message":"This review is too large to send. Shorten it and try again.","traceId":"%s"}
        """
            .formatted(UUID.randomUUID().toString().replace("-", ""));
    return response.writeWith(
        Mono.just(response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
  }
}
