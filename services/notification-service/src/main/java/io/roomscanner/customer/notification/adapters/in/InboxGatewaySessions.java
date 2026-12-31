package io.roomscanner.customer.notification.adapters.in;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Capture the verified hop on the servlet thread. Only immutable claims cross into the SSE worker.
 */
final class InboxGatewaySessions implements NotificationController.Sessions {
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "notification.gateway-session.enabled", havingValue = "true")
  static class Registration {
    @Bean
    InboxGatewaySessions inboxSessions(
        HttpServletRequest request,
        ReactiveStringRedisTemplate redis,
        @Value("${GATEWAY_NOTIFICATION_SECRET}") String secret,
        @Value("${spring.data.redis.username:}") String reader,
        @Value("${spring.data.redis.password:}") String password,
        @Value("${spring.data.redis.url:}") String url) {
      if (reader.isBlank()
          || "default".equals(reader.strip())
          || password.isBlank()
          || !url.isBlank())
        throw new IllegalStateException("Dedicated revocation reader required");
      return new InboxGatewaySessions(
          request,
          secret,
          Clock.systemUTC(),
          keys ->
              Mono.defer(() -> redis.countExistingKeys(keys))
                  .subscribeOn(Schedulers.boundedElastic())
                  .block(Duration.ofSeconds(2)));
    }
  }

  interface Revocations {
    Long count(List<String> keys);
  }

  private final HttpServletRequest request;
  private final byte[] key;
  private final Clock clock;
  private final Revocations revocations;

  InboxGatewaySessions(
      HttpServletRequest request, String secret, Clock clock, Revocations revocations) {
    if (secret.isBlank())
      throw new IllegalStateException("Missing Notification gateway credential");
    this.request = request;
    key = secret.getBytes(StandardCharsets.UTF_8);
    this.clock = clock;
    this.revocations = revocations;
  }

  @Override
  public Supplier<UUID> current() {
    if (request.getHeader("Authorization") != null
        || request.getHeader("Cookie") != null
        || request.getHeader("X-Event-Gateway") != null
        || !MessageDigest.isEqual(
            key, header("X-Notification-Gateway").getBytes(StandardCharsets.UTF_8))
        || !"CUSTOMER".equals(header("X-Customer-Role"))) throw unauthorized();
    UUID customer = id("X-Customer-Id");
    var keys =
        List.of("identity:revoked:" + id("X-Session-Id"), "identity:revoked:" + id("X-Token-Id"));
    String raw = header("X-Session-Expires-At");
    if (!raw.matches("[1-9][0-9]{0,11}")) throw unauthorized();
    long expiry = Long.parseLong(raw);
    return () -> verifiedCustomer(customer, keys, expiry);
  }

  private UUID verifiedCustomer(UUID customer, List<String> keys, long expiry) {
    if (clock.instant().getEpochSecond() >= expiry) return null;
    Long count;
    try {
      count = revocations.count(keys);
    } catch (RuntimeException unavailable) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
    if (count == null || count < 0)
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    return count == 0 && clock.instant().getEpochSecond() < expiry ? customer : null;
  }

  private String header(String name) {
    var values = request.getHeaders(name);
    if (!values.hasMoreElements()) throw unauthorized();
    String value = values.nextElement();
    if (values.hasMoreElements()) throw unauthorized();
    return value;
  }

  private UUID id(String name) {
    String value = header(name);
    try {
      UUID parsed = UUID.fromString(value);
      if (parsed.toString().equals(value)) return parsed;
    } catch (IllegalArgumentException malformed) {
      /* Reject without echoing claims. */
    }
    throw unauthorized();
  }

  private static ResponseStatusException unauthorized() {
    return new ResponseStatusException(HttpStatus.UNAUTHORIZED);
  }
}
