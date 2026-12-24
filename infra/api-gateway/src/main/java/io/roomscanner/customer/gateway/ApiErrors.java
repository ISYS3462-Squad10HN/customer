package io.roomscanner.customer.gateway;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Writes the contract's {@code ApiError} for a failure the gateway reports itself. */
final class ApiErrors {
  private ApiErrors() {}

  /** Pass fixed strings only: code and message are not escaped. */
  static Mono<Void> answer(
      ServerWebExchange exchange, HttpStatus status, String code, String message) {
    var response = exchange.getResponse();
    response.setStatusCode(status);
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    response.getHeaders().setCacheControl("no-store");
    byte[] body =
        "{\"code\":\"%s\",\"message\":\"%s\",\"traceId\":\"%s\"}"
            .formatted(code, message, UUID.randomUUID())
            .getBytes(StandardCharsets.UTF_8);
    return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
  }
}
