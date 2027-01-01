package io.roomscanner.customer.gateway;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opens access tokens issued by identity-service (#77, #82): compact JWE with {@code alg: dir} and
 * {@code enc: A256GCM}, the protected header bound as GCM additional data. Must stay in step with
 * identity-service {@code JweAccessTokens}; the gateway cannot depend on that service's jar.
 */
final class IdentityAccessTokens {
  static final String ISSUER = "roomscanner-customer-portal";
  private static final String ENCODED_HEADER =
      Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              "{\"alg\":\"dir\",\"enc\":\"A256GCM\",\"typ\":\"JWT\"}"
                  .getBytes(StandardCharsets.UTF_8));
  private static final int IV_BYTES = 12;
  private static final int TAG_BYTES = 16;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  record Claims(
      UUID customerId, String role, UUID tokenId, UUID sessionId, long expiryEpochSecond) {
    boolean isExpiredAt(Instant at) {
      return at.getEpochSecond() >= expiryEpochSecond;
    }
  }

  private final SecretKey key;

  IdentityAccessTokens(byte[] key) {
    if (key.length != 32) {
      throw new IllegalArgumentException("A256GCM needs a 32-byte key");
    }
    this.key = new SecretKeySpec(key.clone(), "AES");
  }

  /** Claims of an intact token from Identity that is unexpired at {@code now}; otherwise empty. */
  Optional<Claims> open(String token, Instant now) {
    String[] parts = token.split("\\.", -1);
    if (parts.length != 5 || !ENCODED_HEADER.equals(parts[0]) || !parts[1].isEmpty()) {
      return Optional.empty();
    }
    try {
      byte[] iv = decode(parts[2]);
      byte[] ciphertext = decode(parts[3]);
      byte[] tag = decode(parts[4]);
      if (iv.length != IV_BYTES || tag.length != TAG_BYTES) {
        return Optional.empty();
      }
      byte[] sealed = Arrays.copyOf(ciphertext, ciphertext.length + TAG_BYTES);
      System.arraycopy(tag, 0, sealed, ciphertext.length, TAG_BYTES);
      Map<?, ?> claims = JSON.readValue(decrypt(iv, sealed), Map.class);
      if (!ISSUER.equals(claims.get("iss")) || !(claims.get("exp") instanceof Number expiry)) {
        return Optional.empty();
      }
      var session =
          new Claims(
              uuid(claims.get("sub")),
              String.valueOf(claims.get("role")),
              uuid(claims.get("jti")),
              uuid(claims.get("sid")),
              expiry.longValue());
      return session.isExpiredAt(now) ? Optional.empty() : Optional.of(session);
    } catch (IllegalArgumentException | GeneralSecurityException | JacksonException rejected) {
      // Covers bad base64, a failed GCM tag (wrong key or altered token) and missing IDs.
      return Optional.empty();
    }
  }

  private byte[] decrypt(byte[] iv, byte[] sealed) throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BYTES * 8, iv));
    cipher.updateAAD(ENCODED_HEADER.getBytes(StandardCharsets.US_ASCII));
    return cipher.doFinal(sealed);
  }

  private static UUID uuid(Object value) {
    if (!(value instanceof String text)) {
      throw new IllegalArgumentException("Missing identifier claim");
    }
    UUID id = UUID.fromString(text);
    // fromString also accepts short or upper-case forms; Identity issues only the canonical one.
    if (!id.toString().equals(text)) {
      throw new IllegalArgumentException("Non-canonical identifier claim");
    }
    return id;
  }

  private static byte[] decode(String text) {
    return Base64.getUrlDecoder().decode(text);
  }
}
