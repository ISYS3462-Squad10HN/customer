package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.domain.ShardId;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Ports for the customer's picture (CP-PROFILE-M01, #102). */
public final class AvatarPorts {
  /** The contract's display size in pixels, for width and height. */
  public static final int SIZE = 256;

  /** The contract's limit for a converted picture. */
  public static final int MAX_IMAGE_BYTES = 51_200;

  /** The contract's limit for an upload. */
  public static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;

  private AvatarPorts() {}

  /** A saved picture: a short-lived link to it, and its size. */
  public record SavedAvatar(String url, int bytes) {
    @Override
    public String toString() {
      return "SavedAvatar[hidden]";
    }
  }

  /** Inbound port, implemented by {@link AvatarService}. */
  public interface Avatars {
    /**
     * Converts the upload and replaces the customer's picture. A failure keeps the old one.
     *
     * @throws AvatarRefused TOO_LARGE (413) or UNREADABLE (400)
     * @throws SessionFailure UNAUTHENTICATED (401) when the account no longer exists
     * @throws ProfileFailure UNAVAILABLE (503)
     * @throws IOException when the upload breaks off
     */
    SavedAvatar save(UUID customerId, InputStream upload) throws IOException;

    /**
     * A new short-lived link, or empty when the customer has no picture.
     *
     * @throws ProfileFailure UNAVAILABLE (503)
     */
    Optional<String> link(UUID customerId);

    /**
     * The picture behind a link, or empty when the link is forged or expired.
     *
     * @throws ProfileFailure UNAVAILABLE (503)
     */
    Optional<byte[]> open(String token);
  }

  /** Pictures in one account shard. Each method is a single local transaction. */
  public interface AvatarStore {
    /**
     * @return false when this shard does not have the account
     * @throws AccountMoving when the account is moving to the other shard
     */
    boolean save(UUID customerId, byte[] image, Instant now);

    boolean exists(UUID customerId);

    Optional<byte[]> find(UUID customerId);
  }

  @FunctionalInterface
  public interface AvatarStores {
    AvatarStore shard(ShardId id);
  }

  /** Turns an upload into the picture that is stored. */
  @FunctionalInterface
  public interface AvatarConverter {
    /**
     * @return a WebP of {@link #SIZE} by {@link #SIZE} pixels and at most {@link #MAX_IMAGE_BYTES}
     * @throws AvatarRefused UNREADABLE when it is no JPEG or PNG, is broken, or has too many pixels
     */
    byte[] convert(byte[] upload);
  }
}
