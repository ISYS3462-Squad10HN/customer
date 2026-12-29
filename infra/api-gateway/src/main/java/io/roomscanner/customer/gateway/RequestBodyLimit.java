package io.roomscanner.customer.gateway;

import java.util.function.Supplier;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Read a bounded write in full before dispatch, including when its length is unknown. */
final class RequestBodyLimit {
  private RequestBodyLimit() {}

  static Mono<Void> check(
      ServerWebExchange exchange,
      WebFilterChain chain,
      int maxBytes,
      Supplier<Mono<Void>> tooLarge) {
    var request = exchange.getRequest();
    // Never count a compressed envelope as decoded JSON.
    var headers = request.getHeaders();
    if (headers.getOrEmpty(HttpHeaders.CONTENT_ENCODING).stream()
        .anyMatch(value -> !"identity".equalsIgnoreCase(value.trim()))) {
      return ApiErrors.answer(
          exchange,
          HttpStatus.UNSUPPORTED_MEDIA_TYPE,
          "UNSUPPORTED_MEDIA_TYPE",
          "Send the request body without compression.");
    }
    if (headers.getContentLength() > maxBytes) return tooLarge.get();

    var factory = exchange.getResponse().bufferFactory();
    return DataBufferUtils.join(request.getBody(), maxBytes)
        .map(RequestBodyLimit::copy)
        .defaultIfEmpty(new byte[0])
        // Handle only the inbound limit. A downstream failure might follow a write.
        .onErrorResume(DataBufferLimitException.class, ex -> tooLarge.get().then(Mono.empty()))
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
}
