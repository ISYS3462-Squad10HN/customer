package io.roomscanner.customer.identity.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * SSO settings (#20). Supply the client values from the deployment environment; without a Google
 * client ID the provider stays unconfigured and its operations answer 503.
 *
 * @param google the Google OAuth client registered for this portal
 */
@ConfigurationProperties("roomscanner.identity.sso")
public record IdentitySsoProperties(Google google) {
  public IdentitySsoProperties {
    google = google == null ? new Google(null, null, null, null, null) : google;
  }

  /**
   * @param redirectUri the web app's callback page, for example {@code
   *     https://portal.example/sign-in/complete}; it must be registered with Google
   * @param authorizationEndpoint optional override, for a local provider stub only
   * @param tokenEndpoint optional override, for a local provider stub only
   */
  public record Google(
      String clientId,
      String clientSecret,
      URI redirectUri,
      URI authorizationEndpoint,
      URI tokenEndpoint) {
    public boolean configured() {
      return clientId != null && !clientId.isBlank();
    }

    @Override
    public String toString() {
      return "Google[clientId=" + clientId + ", redirectUri=" + redirectUri + "]";
    }
  }
}
