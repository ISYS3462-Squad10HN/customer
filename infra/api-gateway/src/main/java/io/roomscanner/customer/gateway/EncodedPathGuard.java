package io.roomscanner.customer.gateway;

import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Refuses paths a service would read differently from the gateway. Routes match the raw path, but a
 * service decodes {@code %2e%2e}, {@code %2f} and {@code %5c} and drops {@code ;} parameters, so
 * {@code /api/bookings/%2e%2e/webhooks/payments/stripe} could reach a route the match never named.
 * No public path needs these, so they are refused before any route is chosen.
 */
@Component
@Order(-1)
final class EncodedPathGuard implements WebFilter {
  private static final Pattern AMBIGUOUS =
      Pattern.compile("%2e|%2f|%5c|;|\\\\|(^|/)\\.\\.?(/|$)");

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    String path = exchange.getRequest().getURI().getRawPath();
    if (path != null && AMBIGUOUS.matcher(path.toLowerCase(Locale.ROOT)).find()) {
      exchange.getResponse().setStatusCode(HttpStatus.BAD_REQUEST);
      return exchange.getResponse().setComplete();
    }
    return chain.filter(exchange);
  }
}
