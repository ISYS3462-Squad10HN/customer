package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.domain.ShardId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Activation tokens are "{shard}.{32 random bytes, base64url}". The shard prefix routes activation
 * to one shard without scanning the others; the random part carries all the secrecy. Only the
 * SHA-256 hash of the whole token is stored.
 */
public final class ActivationTokens {
  private static final Pattern FORMAT = Pattern.compile("^[AB]\\.[A-Za-z0-9_-]{43}$");
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private final SecureRandom random;

  public ActivationTokens(SecureRandom random) {
    this.random = random;
  }

  public String issue(ShardId shard) {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return shard.name() + "." + ENCODER.encodeToString(bytes);
  }

  /** Returns the shard of a well-formed token, or empty for any malformed value. */
  public static Optional<ShardId> shardOf(String token) {
    if (token == null || !FORMAT.matcher(token).matches()) {
      return Optional.empty();
    }
    return ShardId.parse(token.substring(0, 1));
  }

  public static String hash(String token) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is required by every Java platform", ex);
    }
  }
}
