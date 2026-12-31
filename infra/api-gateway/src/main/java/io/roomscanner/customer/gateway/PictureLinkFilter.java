package io.roomscanner.customer.gateway;

import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerResponse;

/**
 * Keeps the links of profile pictures out of the log. Whoever has a link can open the picture for
 * five minutes, and Spring logs the path of a request that fails. So such a failure ends here.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
final class PictureLinkFilter implements WebFilter {
  private static final Logger LOG = Logger.getLogger(PictureLinkFilter.class.getName());
  private static final PathPattern LINK =
      PathPatternParser.defaultInstance.parse("/api/customers/avatars/{*link}");

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    return LINK.matches(exchange.getRequest().getPath().pathWithinApplication())
        ? chain.filter(exchange).onErrorResume(failure -> end(exchange, failure))
        : chain.filter(exchange);
  }

  private static Mono<Void> end(ServerWebExchange exchange, Throwable failure) {
    // Spring answers a path or method without a route, and logs nothing about it.
    if (failure instanceof ErrorResponse answer && answer.getStatusCode().is4xxClientError()) {
      return Mono.error(failure);
    }
    // Only the type: Reactor adds the path to the stack trace.
    LOG.log(Level.WARNING, "A profile picture was not delivered: {0}", failure.getClass());
    var response = exchange.getResponse();
    if (!response.isCommitted()) {
      response.setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
      return response.setComplete();
    }
    // Part of the picture is out. Closing tells the browser that the rest is missing.
    HttpServerResponse connection = ServerHttpResponseDecorator.getNativeResponse(response);
    connection.withConnection(open -> open.channel().close());
    return Mono.empty();
  }
}
