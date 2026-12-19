package io.roomscanner.customer.identity.adapters.out.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Compact JWE with dir + A256GCM (RFC 7516, RFC 7518). Synthetic keys and identities only. */
class JweAccessTokensTest {
  static final Instant NOW = Instant.parse("2026-12-18T03:00:00Z");
  static final UUID ID = UUID.fromString("0194e07e-8a21-7bd0-8c15-1e33cb4d0021");
  static final UUID SESSION = UUID.fromString("0194e07e-8a21-7bd0-8c15-1e33cb4d0099");
  static final SessionIdentity IDENTITY = new SessionIdentity(ID, "CUSTOMER", "a@example.com");

  static final Instant END = NOW.plus(Duration.ofDays(7));

  final byte[] key = key(1);
  final JweAccessTokens tokens =
      new JweAccessTokens(key, Duration.ofMinutes(15), new SecureRandom());

  static byte[] key(int fill) {
    byte[] key = new byte[32];
    Arrays.fill(key, (byte) fill);
    return key;
  }

  @Test
  void issuesAFivePartCompactJweWhoseClaimsAreEncrypted() {
    var issued = tokens.issue(IDENTITY, SESSION, NOW, END);
    String[] parts = issued.value().split("\\.", -1);

    assertThat(issued.lifetime()).isEqualTo(Duration.ofMinutes(15));
    assertThat(parts).hasSize(5);
    assertThat(new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8))
        .isEqualTo("{\"alg\":\"dir\",\"enc\":\"A256GCM\",\"typ\":\"JWT\"}");
    assertThat(parts[1]).as("no encrypted key with dir").isEmpty();
    assertThat(Base64.getUrlDecoder().decode(parts[2])).hasSize(12);
    assertThat(Base64.getUrlDecoder().decode(parts[4])).hasSize(16);
    assertThat(issued.value()).doesNotContain("a@example.com").doesNotContain(ID.toString());
    assertThat(issued.toString()).doesNotContain(issued.value());
  }

  @Test
  void aTokenNeverOutlivesItsSession() {
    var end = NOW.plusSeconds(60);
    // A fraction of a second must not make the reported lifetime differ from exp.
    var issued = tokens.issue(IDENTITY, SESSION, NOW.plusMillis(400), end);

    assertThat(issued.lifetime()).isEqualTo(Duration.ofSeconds(60));
    assertThat(tokens.open(issued.value(), end.minusMillis(1)).orElseThrow())
        .containsEntry("exp", Math.toIntExact(end.getEpochSecond()));
    assertThat(tokens.open(issued.value(), end)).isEmpty();
    assertThatThrownBy(() -> tokens.issue(IDENTITY, SESSION, end, end))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void opensItsOwnTokenWithTheIdentityRoleAndExpiry() {
    var claims = tokens.open(tokens.issue(IDENTITY, SESSION, NOW, END).value(), NOW).orElseThrow();

    assertThat(claims)
        .containsEntry("iss", JweAccessTokens.ISSUER)
        .containsEntry("sub", ID.toString())
        .containsEntry("role", "CUSTOMER")
        .containsEntry("email", "a@example.com")
        .containsEntry("amr", "pwd");
    assertThat(((Number) claims.get("iat")).longValue()).isEqualTo(NOW.getEpochSecond());
    assertThat(((Number) claims.get("exp")).longValue())
        .isEqualTo(NOW.plusSeconds(900).getEpochSecond());
    assertThat(claims.get("jti"))
        .isNotEqualTo(
            tokens
                .open(tokens.issue(IDENTITY, SESSION, NOW, END).value(), NOW)
                .orElseThrow()
                .get("jti"));
  }

  @Test
  void readsTheIdsThatSignOutRevokes() {
    String token = tokens.issue(IDENTITY, SESSION, NOW, END).value();
    var claims = tokens.read(token, NOW).orElseThrow();

    assertThat(claims.customerId()).isEqualTo(ID);
    assertThat(claims.sessionId()).isEqualTo(SESSION);
    assertThat(claims.tokenId().toString())
        .isEqualTo(tokens.open(token, NOW).orElseThrow().get("jti"));
    assertThat(tokens.read(token, NOW.plusSeconds(900))).isEmpty();
  }

  @Test
  void refusesExpiredTamperedForeignAndMalformedTokens() {
    String token = tokens.issue(IDENTITY, SESSION, NOW, END).value();
    String[] parts = token.split("\\.", -1);

    assertThat(tokens.open(token, NOW.plusSeconds(899))).isPresent();
    assertThat(tokens.open(token, NOW.plusSeconds(900))).isEmpty();

    byte[] ciphertext = Base64.getUrlDecoder().decode(parts[3]);
    ciphertext[0] ^= 1;
    String flipped =
        String.join(
            ".",
            parts[0],
            parts[1],
            parts[2],
            Base64.getUrlEncoder().withoutPadding().encodeToString(ciphertext),
            parts[4]);
    assertThat(tokens.open(flipped, NOW)).isEmpty();

    String otherHeader =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                "{\"alg\":\"dir\",\"enc\":\"A256GCM\"}".getBytes(StandardCharsets.UTF_8));
    assertThat(tokens.open(token.replace(parts[0], otherHeader), NOW)).isEmpty();

    var foreign = new JweAccessTokens(key(2), Duration.ofMinutes(15), new SecureRandom());
    assertThat(foreign.open(token, NOW)).isEmpty();

    assertThat(tokens.open(null, NOW)).isEmpty();
    assertThat(tokens.open("a.b.c", NOW)).isEmpty();
    assertThat(tokens.open(parts[0] + ".x." + parts[2] + "." + parts[3] + "." + parts[4], NOW))
        .isEmpty();
    assertThat(tokens.open(parts[0] + "..!!." + parts[3] + "." + parts[4], NOW)).isEmpty();
    assertThat(tokens.open(parts[0] + "..AAAA." + parts[3] + "." + parts[4], NOW)).isEmpty();
  }

  @Test
  void rejectsWeakSettings() {
    assertThatThrownBy(
            () -> new JweAccessTokens(new byte[16], Duration.ofMinutes(1), new SecureRandom()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new JweAccessTokens(key(1), Duration.ZERO, new SecureRandom()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
