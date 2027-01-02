package io.roomscanner.customer.gateway;

import io.netty.handler.ipfilter.IpFilterRuleType;
import io.netty.handler.ipfilter.IpSubnetFilterRule;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.LongSupplier;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Accepts at most {@code limit} requests from one source address, or for another key that the
 * caller chooses, in any 60 seconds (BE-U04). Beyond that the answer is 429 with {@code
 * Retry-After}; refused requests do not extend the wait. The counters live in this process, so a
 * restart clears them and each further gateway replica allows the same number again.
 */
final class SourceRateLimit implements GatewayFilter {
  /** When full, refuse new sources until a whole window expires. */
  static final int MAX_SOURCES = 10_000;

  private static final long WINDOW = Duration.ofMinutes(1).toNanos();
  private static final long SECOND = Duration.ofSeconds(1).toNanos();
  private static final int IPV6_NETWORK_BYTES = 8;

  private final int limit;
  private final int trustedProxies;
  private final List<IpSubnetFilterRule> trustedPeers;
  private final LongSupplier nanoTime;
  // Ordered by last acceptance, not last access. A refusal must never postpone expiry.
  private final LinkedHashMap<String, ArrayDeque<Long>> accepted = new LinkedHashMap<>();

  /**
   * @param trustedProxies the most forwarded addresses to go back through
   * @param trustedPeers the proxies' own addresses, or networks that hold nothing else. Only they
   *     are believed about a client, so an empty list believes nobody.
   */
  SourceRateLimit(int limit, int trustedProxies, List<String> trustedPeers, LongSupplier nanoTime) {
    if (limit < 1 || trustedProxies < 1) {
      throw new IllegalArgumentException("The request limit and trusted proxies start at 1");
    }
    this.limit = limit;
    this.trustedProxies = trustedProxies;
    this.trustedPeers = trustedPeers.stream().map(SourceRateLimit::trusted).toList();
    this.nanoTime = nanoTime;
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
    return filter(exchange, chain, source(exchange.getRequest()));
  }

  /** Counts the request for this key instead of its source address. */
  Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain, String key) {
    long seconds = secondsToWait(key);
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
   * The customer's address as the last known proxy saw it. Every proxy appends its peer to {@code
   * X-Forwarded-For}, so this starts at the connection and goes left, but only past a trusted
   * proxy. An entry that is no address, or a chain that ends early, leaves the request with the
   * proxy that sent it, so a browser cannot pick a new key for each request.
   */
  private String source(ServerHttpRequest request) {
    var peer = request.getRemoteAddress();
    if (peer == null || peer.getAddress() == null) {
      return "unknown";
    }
    var hops = new ArrayList<String>();
    for (String line : request.getHeaders().getOrEmpty("X-Forwarded-For")) {
      hops.addAll(List.of(line.split(",", -1)));
    }
    InetAddress source = peer.getAddress();
    int last = Math.max(0, hops.size() - trustedProxies);
    for (int i = hops.size() - 1; i >= last && isTrusted(source); i--) {
      var before = address(hops.get(i).strip());
      if (before == null) {
        break;
      }
      source = before;
    }
    return network(source);
  }

  private static IpSubnetFilterRule trusted(String setting) {
    String[] parts = setting.strip().split("/", 2);
    var address = address(parts[0]);
    if (address == null) {
      // Never looked up as a name: whoever answers for the name would be believed.
      throw new IllegalArgumentException("A trusted proxy is an IP address or network: " + setting);
    }
    int bits = parts.length == 1 ? address.getAddress().length * 8 : Integer.parseInt(parts[1]);
    if (bits < 1) {
      throw new IllegalArgumentException("A trusted proxy cannot be everyone: " + setting);
    }
    return new IpSubnetFilterRule(address, bits, IpFilterRuleType.ACCEPT);
  }

  private boolean isTrusted(InetAddress address) {
    var socket = new InetSocketAddress(address, 0);
    return trustedPeers.stream().anyMatch(network -> network.matches(socket));
  }

  private static InetAddress address(String text) {
    if (text.isEmpty()) {
      return null; // ofLiteral fails with an index error on an empty text.
    }
    try {
      return InetAddress.ofLiteral(text);
    } catch (IllegalArgumentException notAnAddress) {
      return null;
    }
  }

  /** One IPv6 customer usually holds a whole /64. */
  private static String network(InetAddress address) {
    byte[] bytes = address.getAddress();
    return HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, IPV6_NETWORK_BYTES));
  }
}
