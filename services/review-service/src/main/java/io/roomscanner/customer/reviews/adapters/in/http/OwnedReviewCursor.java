package io.roomscanner.customer.reviews.adapters.in.http;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Versioned, customer-bound keyset cursor. Its contents are not a routing or ownership hint. */
final class OwnedReviewCursor {
  private static final int PAYLOAD = 1 + Long.BYTES + Integer.BYTES + 2 * Long.BYTES;
  private static final int SIGNATURE = 32;
  private final SecretKeySpec key;

  OwnedReviewCursor(String secret) {
    if (secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
      throw new IllegalArgumentException("A dedicated Reviews cursor key is required");
    }
    key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }

  String encode(UUID customer, Cursor cursor) {
    if (cursor == null) return null;
    byte[] payload =
        ByteBuffer.allocate(PAYLOAD)
            .put((byte) 1)
            .putLong(cursor.createdAt().getEpochSecond())
            .putInt(cursor.createdAt().getNano())
            .putLong(cursor.reviewId().getMostSignificantBits())
            .putLong(cursor.reviewId().getLeastSignificantBits())
            .array();
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(
            ByteBuffer.allocate(PAYLOAD + SIGNATURE)
                .put(payload)
                .put(sign(customer, payload))
                .array());
  }

  Cursor decode(UUID customer, String encoded) {
    if (encoded == null) return null;
    if (!encoded.matches("[A-Za-z0-9_-]{82}")) throw new IllegalArgumentException("Invalid cursor");
    byte[] bytes = Base64.getUrlDecoder().decode(encoded);
    if (bytes.length != PAYLOAD + SIGNATURE
        || !Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(encoded)) {
      throw new IllegalArgumentException("Invalid cursor");
    }
    byte[] payload = Arrays.copyOf(bytes, PAYLOAD);
    if (payload[0] != 1
        || !MessageDigest.isEqual(
            sign(customer, payload), Arrays.copyOfRange(bytes, PAYLOAD, bytes.length))) {
      throw new IllegalArgumentException("Invalid cursor");
    }
    var buffer = ByteBuffer.wrap(payload);
    buffer.get(); // version already checked
    try {
      return new Cursor(
          Instant.ofEpochSecond(buffer.getLong(), buffer.getInt()),
          new UUID(buffer.getLong(), buffer.getLong()));
    } catch (DateTimeException invalid) {
      throw new IllegalArgumentException("Invalid cursor", invalid);
    }
  }

  private byte[] sign(UUID customer, byte[] payload) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(key);
      mac.update(
          ByteBuffer.allocate(2 * Long.BYTES)
              .putLong(customer.getMostSignificantBits())
              .putLong(customer.getLeastSignificantBits())
              .array());
      return mac.doFinal(payload);
    } catch (GeneralSecurityException unavailable) {
      throw new IllegalStateException("Reviews cursor signing unavailable", unavailable);
    }
  }
}
