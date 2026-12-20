package io.roomscanner.customer.identity.config;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Registration stores. Supply every value from the deployment environment; none has a default that
 * could reach a real database.
 *
 * @param sealingKey base64 of 32 random bytes for AES-256-GCM (passport and outbox token)
 * @param session sign-in and session settings (#77, #82)
 */
@ConfigurationProperties("roomscanner.identity")
public record IdentityRegistrationProperties(
    Database directory,
    Map<String, Database> shards,
    String sealingKey,
    Duration activationTtl,
    Duration staleReservation,
    Duration mailRetryInterval,
    Session session) {

  public IdentityRegistrationProperties {
    session = session == null ? new Session(null, null, null, null) : session;
    shards = shards == null ? Map.of() : Map.copyOf(shards);
    activationTtl = activationTtl == null ? Duration.ofHours(24) : activationTtl;
    staleReservation = staleReservation == null ? Duration.ofMinutes(10) : staleReservation;
    mailRetryInterval = mailRetryInterval == null ? Duration.ofMinutes(1) : mailRetryInterval;
  }

  /**
   * @param accessKey base64 of 32 random bytes for the JWE access token (A256GCM, dir)
   * @param accessTtl access token lifetime; the contract example uses 15 minutes
   * @param routeCacheTtl how long an identifier-to-shard entry stays in Redis
   * @param refreshTtl how long a session lasts after sign-in, however often it is refreshed
   */
  public record Session(
      String accessKey, Duration accessTtl, Duration routeCacheTtl, Duration refreshTtl) {
    public Session {
      accessTtl = accessTtl == null ? Duration.ofMinutes(15) : accessTtl;
      routeCacheTtl = routeCacheTtl == null ? Duration.ofHours(24) : routeCacheTtl;
      refreshTtl = refreshTtl == null ? Duration.ofDays(7) : refreshTtl;
    }

    @Override
    public String toString() {
      return "Session[accessTtl=%s, routeCacheTtl=%s, refreshTtl=%s]"
          .formatted(accessTtl, routeCacheTtl, refreshTtl);
    }
  }

  public record Database(String url, String username, String password) {
    @Override
    public String toString() {
      return "Database[url=" + url + "]";
    }
  }

  @Override
  public String toString() {
    return "IdentityRegistrationProperties[directory=" + directory + ", shards=" + shards + "]";
  }
}
