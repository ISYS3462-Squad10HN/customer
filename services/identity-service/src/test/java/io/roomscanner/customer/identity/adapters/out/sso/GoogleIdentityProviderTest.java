package io.roomscanner.customer.identity.adapters.out.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.roomscanner.customer.identity.application.SsoFailure;
import io.roomscanner.customer.identity.application.SsoPorts.ProviderIdentity;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/** The Google adapter against a local token endpoint stub. No request leaves this machine. */
class GoogleIdentityProviderTest {
  static final Instant NOW = Instant.parse("2026-12-22T03:00:00Z");
  static final String CLIENT = "synthetic-client.apps.example";
  static final JsonMapper JSON = JsonMapper.builder().build();

  HttpServer server;
  int status;
  String body;
  Map<String, String> received;
  GoogleIdentityProvider google;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/token",
        exchange -> {
          received =
              Arrays.stream(
                      new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                          .split("&"))
                  .map(pair -> pair.split("=", 2))
                  .collect(
                      Collectors.toMap(
                          pair -> pair[0],
                          pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    google =
        new GoogleIdentityProvider(
            new GoogleIdentityProvider.Settings(
                CLIENT, "synthetic-secret", URI.create("https://portal.example/sign-in/complete")),
            HttpClient.newHttpClient(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            URI.create("http://localhost:" + server.getAddress().getPort() + "/token"));
    answer(claims -> {});
  }

  @AfterEach
  void tearDown() {
    server.stop(0);
  }

  /** A token response whose ID token has valid claims, changed by {@code edit}. */
  void answer(Consumer<Map<String, Object>> edit) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", "https://accounts.google.com");
    claims.put("aud", CLIENT);
    claims.put("azp", CLIENT);
    claims.put("sub", "1098765432101");
    claims.put("email", "minh.nguyen@example.com");
    claims.put("email_verified", true);
    claims.put("name", "Minh Nguyen");
    claims.put("nonce", "synthetic-nonce");
    claims.put("iat", NOW.getEpochSecond() - 5);
    claims.put("exp", NOW.getEpochSecond() + 3600);
    edit.accept(claims);
    String payload =
        Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(claims));
    status = 200;
    body = "{\"id_token\":\"eyJhbGciOiJSUzI1NiJ9." + payload + ".c2ln\",\"token_type\":\"Bearer\"}";
  }

  @Test
  void theConsentUrlAsksForOpenIdWithStateNonceAndS256() {
    URI url = google.authorizationUrl("synthetic-state", "synthetic-nonce", "synthetic-challenge");

    assertThat(url.getHost()).isEqualTo("accounts.google.com");
    assertThat(url.getRawQuery())
        .contains("client_id=" + CLIENT)
        .contains("redirect_uri=https%3A%2F%2Fportal.example%2Fsign-in%2Fcomplete")
        .contains("response_type=code")
        .contains("scope=openid+email+profile")
        .contains("state=synthetic-state")
        .contains("nonce=synthetic-nonce")
        .contains("code_challenge=synthetic-challenge")
        .contains("code_challenge_method=S256");
  }

  @Test
  void aValidCodeGivesTheVerifiedIdentity() {
    var identity = google.exchange("synthetic-code", "synthetic-verifier", "synthetic-nonce");

    assertThat(identity.issuer()).isEqualTo("https://accounts.google.com");
    assertThat(identity.subject()).isEqualTo("1098765432101");
    assertThat(identity.email()).isEqualTo("minh.nguyen@example.com");
    assertThat(identity.name()).isEqualTo("Minh Nguyen");
    assertThat(received)
        .containsEntry("grant_type", "authorization_code")
        .containsEntry("code", "synthetic-code")
        .containsEntry("code_verifier", "synthetic-verifier")
        .containsEntry("client_id", CLIENT)
        .containsEntry("redirect_uri", "https://portal.example/sign-in/complete");
  }

  @Test
  void everyClaimCheckRefusesAnIdentityThatFailsIt() {
    Map<String, Consumer<Map<String, Object>>> bad = new LinkedHashMap<>();
    bad.put("issuer", c -> c.put("iss", "https://evil.example"));
    bad.put("audience", c -> c.put("aud", "another-client"));
    bad.put("no audience", c -> c.remove("aud"));
    bad.put("audience that is not text", c -> c.put("aud", 7));
    // Every token below still has an azp that names this client.
    bad.put("empty audience list", c -> c.put("aud", List.of()));
    bad.put("untrusted extra audience", c -> c.put("aud", List.of(CLIENT, "another-client")));
    bad.put("untrusted first audience", c -> c.put("aud", List.of("another-client", CLIENT)));
    bad.put("extra audience that is not text", c -> c.put("aud", List.of(CLIENT, 7)));
    bad.put("extra audience that is null", c -> c.put("aud", Arrays.asList(CLIENT, null)));
    bad.put(
        "untrusted extra audience without azp",
        c -> {
          c.put("aud", List.of(CLIENT, "another-client"));
          c.remove("azp");
        });
    bad.put("authorized party", c -> c.put("azp", "another-client"));
    bad.put("authorized party that is not text", c -> c.put("azp", 7));
    bad.put(
        "authorized party for a list with only this client",
        c -> {
          c.put("aud", List.of(CLIENT));
          c.put("azp", "another-client");
        });
    bad.put("expired", c -> c.put("exp", NOW.getEpochSecond() - 120));
    bad.put("issued in the future", c -> c.put("iat", NOW.getEpochSecond() + 600));
    bad.put("nonce", c -> c.put("nonce", "replayed-nonce"));
    bad.put("no nonce", c -> c.remove("nonce"));
    bad.put("no subject", c -> c.remove("sub"));
    bad.put("unverified email", c -> c.put("email_verified", false));
    bad.put("no email", c -> c.remove("email"));
    bad.forEach(
        (name, edit) -> {
          answer(edit);
          assertThatThrownBy(
                  () -> google.exchange("synthetic-code", "synthetic-verifier", "synthetic-nonce"),
                  name)
              .isInstanceOfSatisfying(
                  SsoFailure.class,
                  ex -> assertThat(ex.kind()).as(name).isEqualTo(SsoFailure.Kind.DENIED));
        });
  }

  @Test
  void anAudienceListThatHoldsOnlyThisClientIsAccepted() {
    answer(claims -> claims.put("aud", List.of(CLIENT)));
    assertThat(exchange().subject()).isEqualTo("1098765432101");

    // azp is optional when there is one audience.
    answer(
        claims -> {
          claims.put("aud", List.of(CLIENT));
          claims.remove("azp");
        });
    assertThat(exchange().subject()).isEqualTo("1098765432101");

    answer(claims -> claims.remove("azp"));
    assertThat(exchange().subject()).isEqualTo("1098765432101");
  }

  @Test
  void aRefusedCodeIsDeniedAndAProviderFaultIsUnavailable() {
    status = 400;
    body = "{\"error\":\"invalid_grant\"}";
    assertKind(SsoFailure.Kind.DENIED);

    status = 503;
    body = "{}";
    assertKind(SsoFailure.Kind.UNAVAILABLE);

    status = 200;
    body = "not json";
    assertKind(SsoFailure.Kind.UNAVAILABLE);

    status = 200;
    body = "{\"id_token\":\"only.two\"}";
    assertKind(SsoFailure.Kind.DENIED);

    server.stop(0);
    assertKind(SsoFailure.Kind.UNAVAILABLE);
  }

  @Test
  void settingsRefuseMissingClientValuesAndAPlainHttpRedirect() {
    var redirect = URI.create("https://portal.example/sign-in/complete");
    assertThatThrownBy(() -> new GoogleIdentityProvider.Settings(null, "s", redirect))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GoogleIdentityProvider.Settings(CLIENT, " ", redirect))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new GoogleIdentityProvider.Settings(
                    CLIENT, "s", URI.create("http://portal.example/cb")))
        .isInstanceOf(IllegalArgumentException.class);
    var settings = new GoogleIdentityProvider.Settings(CLIENT, "synthetic-secret", redirect);
    assertThat(settings.toString()).doesNotContain("synthetic-secret");
  }

  /**
   * The TLS check on Google's host replaces the signature check, so the host cannot be a setting.
   */
  @Test
  void theDeployedAdapterSendsTheCodeOnlyToGoogle() throws Exception {
    HttpClient http = mock();
    when(http.send(any(), any())).thenThrow(new IOException("not sent"));
    var deployed =
        new GoogleIdentityProvider(
            new GoogleIdentityProvider.Settings(
                CLIENT, "synthetic-secret", URI.create("https://portal.example/sign-in/complete")),
            http,
            Clock.fixed(NOW, ZoneOffset.UTC));

    assertThatThrownBy(() -> deployed.exchange("synthetic-code", "v", "synthetic-nonce"))
        .isInstanceOfSatisfying(
            SsoFailure.class, ex -> assertThat(ex.kind()).isEqualTo(SsoFailure.Kind.UNAVAILABLE));
    var request = ArgumentCaptor.forClass(HttpRequest.class);
    verify(http).send(request.capture(), any());
    assertThat(request.getValue().uri())
        .isEqualTo(URI.create("https://oauth2.googleapis.com/token"));
  }

  ProviderIdentity exchange() {
    return google.exchange("synthetic-code", "synthetic-verifier", "synthetic-nonce");
  }

  void assertKind(SsoFailure.Kind kind) {
    assertThatThrownBy(() -> google.exchange("synthetic-code", "v", "synthetic-nonce"))
        .isInstanceOfSatisfying(SsoFailure.class, ex -> assertThat(ex.kind()).isEqualTo(kind));
  }
}
