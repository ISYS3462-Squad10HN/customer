package io.roomscanner.customer.identity.adapters.out.sso;

import io.roomscanner.customer.identity.application.SsoFailure;
import io.roomscanner.customer.identity.application.SsoPorts.IdentityProvider;
import io.roomscanner.customer.identity.application.SsoPorts.Provider;
import io.roomscanner.customer.identity.application.SsoPorts.ProviderIdentity;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Google OpenID Connect with the authorization code flow, PKCE S256 and a nonce.
 *
 * <p>The ID token comes straight from Google's token endpoint over TLS, authenticated with the
 * client secret, so the TLS server check stands in for the signature check (OpenID Connect Core
 * 1.0, section 3.1.3.7, step 6). Every claim check in that section still applies: issuer, audience,
 * authorized party, expiry, issue time and nonce. The email must be verified by Google.
 */
public final class GoogleIdentityProvider implements IdentityProvider {
  public static final URI AUTHORIZATION_ENDPOINT =
      URI.create("https://accounts.google.com/o/oauth2/v2/auth");
  public static final URI TOKEN_ENDPOINT = URI.create("https://oauth2.googleapis.com/token");
  static final String ISSUER = "https://accounts.google.com";
  private static final Set<String> ISSUERS = Set.of(ISSUER, "accounts.google.com");
  private static final Duration SKEW = Duration.ofMinutes(1);
  private static final int EMAIL_MAX = 254;
  private static final int SUBJECT_MAX = 255;
  private static final int NAME_MAX = 200;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * @param redirectUri the web app's callback page, registered with Google, for example {@code
   *     https://portal.example/sign-in/complete}
   */
  public record Settings(String clientId, String clientSecret, URI redirectUri) {
    public Settings {
      if (clientId == null
          || clientId.isBlank()
          || clientSecret == null
          || clientSecret.isBlank()) {
        throw new IllegalArgumentException("Google SSO needs a client ID and secret");
      }
      Objects.requireNonNull(redirectUri, "Google SSO needs a redirect URI");
      if (!"https".equalsIgnoreCase(redirectUri.getScheme())
          && !"localhost".equals(redirectUri.getHost())) {
        throw new IllegalArgumentException("The Google SSO redirect URI must use https");
      }
    }

    @Override
    public String toString() {
      return "Settings[clientId=" + clientId + ", redirectUri=" + redirectUri + "]";
    }
  }

  private final Settings settings;
  private final HttpClient http;
  private final Clock clock;
  private final URI tokenEndpoint;

  public GoogleIdentityProvider(Settings settings, HttpClient http, Clock clock) {
    this(settings, http, clock, TOKEN_ENDPOINT);
  }

  /**
   * For the stub in this package's tests. No setting reaches this constructor: the TLS connection
   * to Google replaces the signature check, so a deployment must not be able to change the host.
   */
  GoogleIdentityProvider(Settings settings, HttpClient http, Clock clock, URI tokenEndpoint) {
    this.settings = Objects.requireNonNull(settings);
    this.http = Objects.requireNonNull(http);
    this.clock = Objects.requireNonNull(clock);
    this.tokenEndpoint = Objects.requireNonNull(tokenEndpoint);
  }

  @Override
  public Provider provider() {
    return Provider.GOOGLE;
  }

  @Override
  public URI authorizationUrl(String state, String nonce, String codeChallenge) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("client_id", settings.clientId());
    query.put("redirect_uri", settings.redirectUri().toString());
    query.put("response_type", "code");
    query.put("scope", "openid email profile");
    query.put("state", state);
    query.put("nonce", nonce);
    query.put("code_challenge", codeChallenge);
    query.put("code_challenge_method", "S256");
    query.put("prompt", "select_account");
    return URI.create(AUTHORIZATION_ENDPOINT + "?" + form(query));
  }

  @Override
  public ProviderIdentity exchange(String code, String codeVerifier, String nonce) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("grant_type", "authorization_code");
    body.put("code", code);
    body.put("code_verifier", codeVerifier);
    body.put("redirect_uri", settings.redirectUri().toString());
    body.put("client_id", settings.clientId());
    body.put("client_secret", settings.clientSecret());
    HttpResponse<String> response;
    try {
      response =
          http.send(
              HttpRequest.newBuilder(tokenEndpoint)
                  .timeout(Duration.ofSeconds(5))
                  .header("Content-Type", "application/x-www-form-urlencoded")
                  .header("Accept", "application/json")
                  .POST(HttpRequest.BodyPublishers.ofString(form(body)))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
    } catch (IOException ex) {
      throw new SsoFailure(SsoFailure.Kind.UNAVAILABLE, ex);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new SsoFailure(SsoFailure.Kind.UNAVAILABLE, ex);
    }
    // RFC 6749 section 5.2: a refused, used or expired code is 400 invalid_grant.
    if (response.statusCode() == 400 || response.statusCode() == 401) {
      throw denied();
    }
    if (response.statusCode() != 200) {
      throw new SsoFailure(SsoFailure.Kind.UNAVAILABLE);
    }
    JsonNode token = json(response.body()).orElseThrow(GoogleIdentityProvider::unavailable);
    JsonNode idToken = token.get("id_token");
    if (idToken == null || !idToken.isTextual()) {
      throw denied();
    }
    return verify(claims(idToken.stringValue()), nonce);
  }

  private ProviderIdentity verify(JsonNode claims, String nonce) {
    long now = clock.instant().getEpochSecond();
    String issuer = text(claims, "iss");
    String subject = text(claims, "sub");
    String email = text(claims, "email");
    String name = text(claims, "name");
    JsonNode verified = claims.get("email_verified");
    boolean emailVerified =
        verified != null
            && (verified.isBoolean()
                ? verified.booleanValue()
                : verified.isTextual() && "true".equals(verified.stringValue()));
    if (issuer == null
        || !ISSUERS.contains(issuer)
        || !audienceIsUs(claims)
        || !number(claims, "exp", now - SKEW.toSeconds(), Long.MAX_VALUE)
        || !number(claims, "iat", Long.MIN_VALUE, now + SKEW.toSeconds())
        || nonce == null
        || !nonce.equals(text(claims, "nonce"))
        || subject == null
        || subject.isBlank()
        || subject.length() > SUBJECT_MAX
        || email == null
        || email.length() > EMAIL_MAX
        || email.indexOf('@') < 1
        || !emailVerified) {
      throw denied();
    }
    if (name != null && (name.isBlank() || name.length() > NAME_MAX)) {
      name = null;
    }
    return new ProviderIdentity(ISSUER, subject, email, name);
  }

  /**
   * OpenID Connect Core 3.1.3.7, steps 3 to 5. This client trusts no other audience, so aud may be
   * its ID or a list that holds nothing else. An azp must be this client too.
   */
  private boolean audienceIsUs(JsonNode claims) {
    JsonNode azp = claims.get("azp");
    JsonNode aud = claims.get("aud");
    if (aud == null || (azp != null && !isThisClient(azp))) {
      return false;
    }
    if (!aud.isArray()) {
      return isThisClient(aud);
    }
    for (JsonNode entry : aud) {
      if (!isThisClient(entry)) {
        return false;
      }
    }
    return !aud.isEmpty();
  }

  private boolean isThisClient(JsonNode value) {
    return value.isTextual() && settings.clientId().equals(value.stringValue());
  }

  /** True when the claim is a whole number strictly between the two bounds. */
  private static boolean number(
      JsonNode claims, String name, long exclusiveMin, long exclusiveMax) {
    JsonNode value = claims.get(name);
    if (value == null || !value.canConvertToLong() || !value.isIntegralNumber()) {
      return false;
    }
    long seconds = value.asLong();
    return seconds > exclusiveMin && seconds < exclusiveMax;
  }

  private static JsonNode claims(String idToken) {
    String[] parts = idToken.split("\\.", -1);
    if (parts.length != 3) {
      throw denied();
    }
    try {
      return json(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8))
          .orElseThrow(GoogleIdentityProvider::denied);
    } catch (IllegalArgumentException ex) {
      throw denied();
    }
  }

  private static Optional<JsonNode> json(String text) {
    try {
      JsonNode value = JSON.readTree(text);
      return value != null && value.isObject() ? Optional.of(value) : Optional.empty();
    } catch (JacksonException ex) {
      return Optional.empty();
    }
  }

  private static String text(JsonNode claims, String name) {
    JsonNode value = claims.get(name);
    return value != null && value.isTextual() ? value.stringValue() : null;
  }

  private static String form(Map<String, String> values) {
    return values.entrySet().stream()
        .map(
            entry ->
                URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  private static SsoFailure denied() {
    return new SsoFailure(SsoFailure.Kind.DENIED);
  }

  private static SsoFailure unavailable() {
    return new SsoFailure(SsoFailure.Kind.UNAVAILABLE);
  }
}
