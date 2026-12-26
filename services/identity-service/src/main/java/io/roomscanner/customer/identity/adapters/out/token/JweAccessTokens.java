package io.roomscanner.customer.identity.adapters.out.token;

import io.roomscanner.customer.identity.application.SessionPorts.AccessClaims;
import io.roomscanner.customer.identity.application.SignInPorts.AccessTokens;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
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
 * Access tokens as compact JWE (RFC 7516) with direct AES-256-GCM encryption: {@code alg: dir},
 * {@code enc: A256GCM} (RFC 7518 sections 4.5 and 5.3). The claims are encrypted, so the browser
 * cannot read the identity inside (CP-LOGIN-M01). The protected header is the GCM additional data,
 * so it cannot be altered. Each token has a random 96-bit IV, a random {@code jti} and the {@code
 * sid} of its session; sign-out revokes both (#82).
 */
public final class JweAccessTokens implements AccessTokens {
  public static final String ISSUER = "roomscanner-customer-portal";
  private static final String HEADER = "{\"alg\":\"dir\",\"enc\":\"A256GCM\",\"typ\":\"JWT\"}";
  private static final String ENCODED_HEADER = encode(HEADER.getBytes(StandardCharsets.UTF_8));
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final SecretKey key;
  private final Duration lifetime;
  private final SecureRandom random;

  public JweAccessTokens(byte[] key, Duration lifetime, SecureRandom random) {
    if (key.length != 32) {
      throw new IllegalArgumentException("A256GCM needs a 32-byte key");
    }
    if (lifetime.isNegative() || lifetime.isZero()) {
      throw new IllegalArgumentException("Access tokens must have a positive lifetime");
    }
    this.key = new SecretKeySpec(key.clone(), "AES");
    this.lifetime = lifetime;
    this.random = random;
  }

  @Override
  public IssuedToken issue(
      SessionIdentity identity, UUID sessionId, Instant now, Instant sessionEnd) {
    // Whole seconds, as in the claims, so the reported lifetime always matches exp.
    long issuedAt = now.getEpochSecond();
    long expiresAt = Math.min(issuedAt + lifetime.toSeconds(), sessionEnd.getEpochSecond());
    if (expiresAt <= issuedAt) {
      throw new IllegalArgumentException("The session has already ended");
    }
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", ISSUER);
    claims.put("sub", identity.customerId().toString());
    claims.put("role", identity.role());
    claims.put("email", identity.email());
    var provider = identity.provider();
    // Provider-derived identity for an SSO session (#20); the claims stay encrypted.
    claims.put("amr", provider == null ? "pwd" : "sso");
    if (provider != null) {
      Map<String, Object> idp = new LinkedHashMap<>();
      idp.put("iss", provider.issuer());
      idp.put("sub", provider.subject());
      idp.put("email", provider.email());
      idp.put("name", provider.name());
      claims.put("idp", idp);
    }
    claims.put("iat", issuedAt);
    claims.put("exp", expiresAt);
    claims.put("jti", UUID.randomUUID().toString());
    claims.put("sid", sessionId.toString());
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    byte[] sealed = crypt(Cipher.ENCRYPT_MODE, iv, JSON.writeValueAsBytes(claims));
    int split = sealed.length - TAG_BITS / 8;
    String token =
        ENCODED_HEADER
            + ".."
            + encode(iv)
            + "."
            + encode(Arrays.copyOfRange(sealed, 0, split))
            + "."
            + encode(Arrays.copyOfRange(sealed, split, sealed.length));
    return new IssuedToken(token, Duration.ofSeconds(expiresAt - issuedAt));
  }

  /**
   * Decrypts a token issued with this key and returns its claims if it is intact and unexpired at
   * {@code now}. Revocation is checked separately (#82).
   */
  public Optional<Map<String, Object>> open(String token, Instant now) {
    String[] parts = token == null ? new String[0] : token.split("\\.", -1);
    if (parts.length != 5 || !ENCODED_HEADER.equals(parts[0]) || !parts[1].isEmpty()) {
      return Optional.empty();
    }
    try {
      byte[] iv = decode(parts[2]);
      byte[] ciphertext = decode(parts[3]);
      byte[] tag = decode(parts[4]);
      if (iv.length != IV_BYTES || tag.length != TAG_BITS / 8) {
        return Optional.empty();
      }
      byte[] sealed = Arrays.copyOf(ciphertext, ciphertext.length + tag.length);
      System.arraycopy(tag, 0, sealed, ciphertext.length, tag.length);
      @SuppressWarnings("unchecked")
      Map<String, Object> claims =
          JSON.readValue(crypt(Cipher.DECRYPT_MODE, iv, sealed), Map.class);
      Object exp = claims.get("exp");
      if (!ISSUER.equals(claims.get("iss"))
          || !(exp instanceof Number expiry)
          || now.getEpochSecond() >= expiry.longValue()) {
        return Optional.empty();
      }
      return Optional.of(claims);
    } catch (IllegalArgumentException | IllegalStateException | JacksonException ex) {
      return Optional.empty();
    }
  }

  @Override
  public Optional<AccessClaims> read(String token, Instant now) {
    return open(token, now)
        .flatMap(
            claims -> {
              try {
                return Optional.of(
                    new AccessClaims(id(claims, "jti"), id(claims, "sid"), id(claims, "sub")));
              } catch (IllegalArgumentException incomplete) {
                return Optional.empty();
              }
            });
  }

  private static UUID id(Map<String, Object> claims, String name) {
    return UUID.fromString(String.valueOf(claims.get(name)));
  }

  private byte[] crypt(int mode, byte[] iv, byte[] input) {
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
      cipher.updateAAD(ENCODED_HEADER.getBytes(StandardCharsets.US_ASCII));
      return cipher.doFinal(input);
    } catch (GeneralSecurityException ex) {
      // Includes a failed authentication tag on decryption.
      throw new IllegalStateException("JWE encryption failed", ex);
    }
  }

  private static String encode(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static byte[] decode(String text) {
    return Base64.getUrlDecoder().decode(text);
  }
}
