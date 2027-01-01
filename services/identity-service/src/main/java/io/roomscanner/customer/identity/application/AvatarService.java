package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.AvatarPorts.AvatarConverter;
import io.roomscanner.customer.identity.application.AvatarPorts.AvatarStores;
import io.roomscanner.customer.identity.application.AvatarPorts.Avatars;
import io.roomscanner.customer.identity.application.AvatarPorts.SavedAvatar;
import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import io.roomscanner.customer.identity.application.SessionPorts.AccountLocator;
import io.roomscanner.customer.identity.domain.ShardId;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The customer's picture (CP-PROFILE-M01, #102). It is private: only a link that this service has
 * sealed for that customer opens it, and only for a few minutes. The browser loads it as a plain
 * image, which cannot send the access token, so the link itself is the proof.
 */
public final class AvatarService implements Avatars {
  private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
  // Nothing else that this service seals starts like this, so no other token opens a picture.
  private static final String PURPOSE = "avatar";
  private static final String PATH = "/api/customers/avatars/";
  private static final int TOKEN_MAX = 512;
  // An upload and its pixels take memory, so they are read and converted one after the other. Nginx
  // sends an upload on once it has all of it, so a slow connection does not hold the turn.
  private static final int UPLOADS = 1;
  private static final Duration UPLOAD_WAIT = Duration.ofSeconds(5);

  private final AccountLocator directory;
  private final AvatarStores shards;
  private final AvatarConverter converter;
  private final SecretSealer sealer;
  private final Clock clock;
  private final String portalOrigin;
  private final Duration linkLifetime;
  private final Semaphore uploads = new Semaphore(UPLOADS, true);

  /**
   * @param portalOrigin the portal's own origin, which serves the links, or null when it is not
   *     configured. Then there are no pictures.
   */
  public AvatarService(
      AccountLocator directory,
      AvatarStores shards,
      AvatarConverter converter,
      SecretSealer sealer,
      Clock clock,
      String portalOrigin,
      Duration linkLifetime) {
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.converter = Objects.requireNonNull(converter);
    this.sealer = Objects.requireNonNull(sealer);
    this.clock = Objects.requireNonNull(clock);
    this.portalOrigin = portalOrigin;
    this.linkLifetime = Objects.requireNonNull(linkLifetime);
  }

  @Override
  public SavedAvatar save(UUID customerId, InputStream upload) throws IOException {
    if (portalOrigin == null) {
      throw unavailable(null);
    }
    byte[] image = convertInTurn(upload);
    boolean saved =
        inShardOf(
                customerId,
                shard -> shards.shard(shard).save(customerId, image, clock.instant()),
                done -> !done)
            .orElse(false);
    if (!saved) {
      throw new SessionFailure(SessionFailure.Kind.UNAUTHENTICATED, null);
    }
    return new SavedAvatar(newLink(customerId), image.length);
  }

  private byte[] convertInTurn(InputStream upload) throws IOException {
    try {
      if (!uploads.tryAcquire(UPLOAD_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw unavailable(null);
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw unavailable(ex);
    }
    try {
      byte[] bytes = upload.readNBytes(AvatarPorts.MAX_UPLOAD_BYTES + 1);
      if (bytes.length > AvatarPorts.MAX_UPLOAD_BYTES) {
        throw new AvatarRefused(AvatarRefused.Kind.TOO_LARGE, null);
      }
      return converter.convert(bytes);
    } finally {
      uploads.release();
    }
  }

  @Override
  public Optional<String> link(UUID customerId) {
    if (portalOrigin == null) {
      return Optional.empty();
    }
    return inShardOf(customerId, shard -> shards.shard(shard).exists(customerId), found -> !found)
        .filter(found -> found)
        .map(found -> newLink(customerId));
  }

  @Override
  public Optional<byte[]> open(String token) {
    return customerOf(token)
        .flatMap(
            customerId ->
                inShardOf(
                    customerId, shard -> shards.shard(shard).find(customerId), Optional::isEmpty))
        .flatMap(image -> image);
  }

  /** Asks the shard that has the account, also while it moves (#97). Empty without an account. */
  private <T> Optional<T> inShardOf(
      UUID customerId, Function<ShardId, T> ask, Predicate<T> missed) {
    Supplier<Optional<ShardId>> route = () -> directory.shardOf(customerId);
    try {
      return route.get().map(first -> MovingAccounts.follow(first, route, ask, missed));
    } catch (RuntimeException ex) {
      throw unavailable(ex);
    }
  }

  private String newLink(UUID customerId) {
    long expires = clock.instant().plus(linkLifetime).getEpochSecond();
    byte[] sealed = sealer.seal(PURPOSE + " " + customerId + " " + expires);
    return portalOrigin + PATH + URL.encodeToString(sealed);
  }

  private Optional<UUID> customerOf(String token) {
    if (token == null || token.isEmpty() || token.length() > TOKEN_MAX) {
      return Optional.empty();
    }
    try {
      String[] parts = sealer.open(URL_DECODER.decode(token)).split(" ", -1);
      return parts.length == 3
              && parts[0].equals(PURPOSE)
              && clock.instant().isBefore(Instant.ofEpochSecond(Long.parseLong(parts[2])))
          ? Optional.of(UUID.fromString(parts[1]))
          : Optional.empty();
    } catch (RuntimeException ex) {
      // Changed, cut off, or sealed with another key.
      return Optional.empty();
    }
  }

  private static ProfileFailure unavailable(Throwable cause) {
    return new ProfileFailure(ProfileFailure.Kind.UNAVAILABLE, cause);
  }
}
