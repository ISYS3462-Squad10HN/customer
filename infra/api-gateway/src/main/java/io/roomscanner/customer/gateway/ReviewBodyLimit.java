package io.roomscanner.customer.gateway;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Flux;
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

    // Only identity encoding is supported. Never count a compressed envelope as decoded JSON.
    var headers = request.getHeaders();
    if (headers.getOrEmpty(HttpHeaders.CONTENT_ENCODING).stream()
        .anyMatch(value -> !"identity".equalsIgnoreCase(value.trim()))) {
      exchange.getResponse().setStatusCode(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
      return exchange.getResponse().setComplete();
    }
    if (headers.getContentLength() > MAX_BYTES) return refuse(exchange);

    var factory = exchange.getResponse().bufferFactory();
    return DataBufferUtils.join(request.getBody(), MAX_BYTES)
        .map(ReviewBodyLimit::copy)
        .defaultIfEmpty(new byte[0])
        // Handle only the inbound limit. A downstream failure might follow a write.
        .onErrorResume(DataBufferLimitException.class, ex -> refuse(exchange).then(Mono.empty()))
        .flatMap(
            bytes -> {
              var replay =
                  new ServerHttpRequestDecorator(request) {
                    @Override
                    public Flux<DataBuffer> getBody() {
                      return Flux.defer(() -> Flux.just(factory.wrap(bytes)));
                    }
                  };
              return chain.filter(exchange.mutate().request(replay).build());
            });
  }

  private static byte[] copy(DataBuffer buffer) {
    try {
      byte[] bytes = new byte[buffer.readableByteCount()];
      buffer.read(bytes);
      return bytes;
    } finally {
      DataBufferUtils.release(buffer);
    }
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
