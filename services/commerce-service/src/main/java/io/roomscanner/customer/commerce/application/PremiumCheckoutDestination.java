package io.roomscanner.customer.commerce.application;

import io.roomscanner.customer.commerce.CommerceError;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** The approved HTTPS portal origin is deployment input, never a browser-supplied host. */
@Component
@Profile("commerce")
public final class PremiumCheckoutDestination {
  private final String origin;
  private final boolean demo;

  @Autowired
  public PremiumCheckoutDestination(
      @Value("${commerce.premium.checkout-origin:}") String origin, Environment environment) {
    this(origin, environment.matchesProfiles("commerce-demo"));
  }

  public PremiumCheckoutDestination(String origin, boolean demo) {
    this.demo = demo;
    this.origin = origin == null || origin.isBlank() ? null : validate(origin);
  }

  private static String validate(String value) {
    try {
      var uri = URI.create(value);
      int port = uri.getPort();
      var host = uri.getHost();
      if ("https".equals(uri.getScheme())
          && host != null
          && host.equals(host.toLowerCase(java.util.Locale.ROOT))
          && port != 0
          && port != 443
          && port <= 65535
          && value.equals("https://" + host + (port == -1 ? "" : ":" + port))) {
        return value;
      }
    } catch (IllegalArgumentException invalid) {
      // Do not include the configured value in an error.
    }
    throw new IllegalArgumentException("Premium checkout requires a canonical HTTPS portal origin");
  }

  /**
   * The normal portal remains off by default; the isolated demo never advertises this capability.
   */
  public String normalOrigin() {
    return demo ? null : origin;
  }

  public void requireAvailable() {
    if (!demo && origin == null) {
      throw new CommerceError(
          503, "SERVICE_UNAVAILABLE", "Premium checkout is not available here.");
    }
  }

  public String checkoutUrl(UUID payment) {
    requireAvailable();
    return (demo ? "" : origin) + "/account/premium?paymentId=" + payment;
  }
}
