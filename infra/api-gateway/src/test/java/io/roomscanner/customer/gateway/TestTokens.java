package io.roomscanner.customer.gateway;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/** Issues access tokens the way identity-service JweAccessTokens does: alg dir, enc A256GCM. */
final class TestTokens {
  private TestTokens() {}

  static Map<String, Object> customer(UUID customer, Instant now) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", "roomscanner-customer-portal");
    claims.put("sub", customer.toString());
    claims.put("role", "CUSTOMER");
    claims.put("email", "avery@example.test");
    claims.put("amr", "pwd");
    claims.put("iat", now.getEpochSecond() - 60);
    claims.put("exp", now.getEpochSecond() + 840);
    claims.put("jti", UUID.randomUUID().toString());
    claims.put("sid", UUID.randomUUID().toString());
    return claims;
  }

  /** The protected header is the additional authenticated data, as in Identity. */
  static String seal(Map<String, Object> claims, byte[] key) {
    try {
      var encoder = Base64.getUrlEncoder().withoutPadding();
      String header =
          encoder.encodeToString(
              "{\"alg\":\"dir\",\"enc\":\"A256GCM\",\"typ\":\"JWT\"}"
                  .getBytes(StandardCharsets.UTF_8));
      byte[] iv = new byte[12];
      iv[0] = 7;
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
      cipher.updateAAD(header.getBytes(StandardCharsets.US_ASCII));
      byte[] sealed = cipher.doFinal(JsonMapper.builder().build().writeValueAsBytes(claims));
      int split = sealed.length - 16;
      return header
          + ".."
          + encoder.encodeToString(iv)
          + "."
          + encoder.encodeToString(Arrays.copyOfRange(sealed, 0, split))
          + "."
          + encoder.encodeToString(Arrays.copyOfRange(sealed, split, sealed.length));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
