package io.roomscanner.customer.gateway;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.function.LongSupplier;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Accepts at most {@code limit} requests from one source address in any 60 seconds (BE-U04). Beyond
 * that the answer is 429 with {@code Retry-After}; refused requests do not extend the wait. The
 * counters live in this process, so a restart clears them and each further gateway replica allows
 * the same number again.
 */
final class SourceRateLimit implements GatewayFilter {
  /** When full, refuse new sources until a whole window expires. */
  static final int MAX_SOURCES = 10_000;

  private static final long WINDOW = Duration.ofMinutes(1).toNanos();
  private static final long SECOND = Duration.ofSeconds(1).toNanos();
  private static final int IPV6_NETWORK_BYTES = 8;

  private final int limit;
  private final int trustedProxies;
  private final LongSupplier nanoTime;
  // Ordered by last acceptance, not last access. A refusal must never postpone expiry.
  private final LinkedHashMap<String, ArrayDeque<Long>> accepted = new LinkedHashMap<>();

  SourceRateLimit(int limit, int trustedProxies, LongSupplier nanoTime) {
    if (limit < 1 || trustedProxies < 1) {
      throw new IllegalArgumentException("The request limit and trusted proxies start at 1");
    }
    this.limit = limit;
    this.trustedProxies = trustedProxies;
    this.nanoTime = nanoTime;
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
    long seconds = secondsToWait(source(exchange.getRequest()));
    if (seconds == 0) {
      return chain.filter(exchange);
    }
    exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
    return ApiErrors.answer(
        exchange,
        HttpStatus.TOO_MANY_REQUESTS,
        "RATE_LIMITED",
        "Too many requests. Wait a moment, then try again.");
  }

  /** Counts the request and returns 0, or returns the seconds until this source may try again. */
  private synchronized long secondsToWait(String source) {
    long now = nanoTime.getAsLong();
    var times = accepted.get(source);
    if (times == null) {
      if (accepted.size() == MAX_SOURCES) {
        // The oldest source is reusable only when even its newest acceptance has expired.
        long age = now - accepted.firstEntry().getValue().getLast();
        if (age < WINDOW) {
          return Math.ceilDiv(WINDOW - age, SECOND);
        }
        accepted.pollFirstEntry();
      }
      times = new ArrayDeque<>();
    }
    while (!times.isEmpty() && now - times.getFirst() >= WINDOW) {
      times.removeFirst();
    }
    if (times.size() < limit) {
      times.addLast(now);
      accepted.putLast(source, times);
      return 0;
    }
    return Math.ceilDiv(WINDOW - (now - times.getFirst()), SECOND);
  }

  /**
   * The customer's address as the ingress saw it. Every proxy appends its peer to {@code
   * X-Forwarded-For}, so the entry is counted from the right. Anything further left was sent by the
   * browser, which could otherwise pick a new key for each request.
   */
  private String source(ServerHttpRequest request) {
    var hops = new ArrayList<String>();
    for (String line : request.getHeaders().getOrEmpty("X-Forwarded-For")) {
      for (String hop : line.split(",")) {
        hops.add(hop.strip());
      }
    }
    if (!hops.isEmpty()) {
      return network(hops.get(Math.max(0, hops.size() - trustedProxies)));
    }
    var peer = request.getRemoteAddress();
    return network(
        peer == null || peer.getAddress() == null ? "" : peer.getAddress().getHostAddress());
  }

  /** One IPv6 customer usually holds a whole /64. Anything that is no address shares one key. */
  private static String network(String address) {
    if (address.isEmpty()) {
      return "unknown"; // ofLiteral fails with an index error on an empty text.
    }
    try {
      byte[] bytes = InetAddress.ofLiteral(address).getAddress();
      return HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, IPV6_NETWORK_BYTES));
    } catch (IllegalArgumentException notAnAddress) {
      return "unknown";
    }
  }
}
