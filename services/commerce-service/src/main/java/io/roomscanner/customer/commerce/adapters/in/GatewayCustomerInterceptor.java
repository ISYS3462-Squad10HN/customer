package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Takes the customer only from {@code X-Customer-Id}, which the API gateway sets after verifying
 * the Identity access token and its revocation (IdentitySession filter). The gateway replaces any
 * copy sent by the browser and supplies a separate credential for the private Commerce hop.
 *
 * <p>This is Commerce's only browser-facing 401, and it is raised before any handler runs. The web
 * client relies on that to retry a refused write once after refreshing the token.
 */
@Component
@Profile("commerce-demo")
public class GatewayCustomerInterceptor implements HandlerInterceptor, WebMvcConfigurer {
  static final String CUSTOMER_HEADER = "X-Customer-Id";
  private final byte[] gatewayKey;

  GatewayCustomerInterceptor(@Value("${GATEWAY_COMMERCE_SECRET}") String key) {
    if (key.isBlank()) throw new IllegalArgumentException("Missing internal gateway credential");
    gatewayKey = key.getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(this)
        .addPathPatterns(
            "/demo/**",
            "/booking-quotes",
            "/bookings",
            "/bookings/**",
            "/payments/**",
            "/memberships/**");
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    response.setHeader("Cache-Control", "no-store");
    String credential = singleHeader(request, "X-Commerce-Gateway");
    if (!MessageDigest.isEqual(gatewayKey, credential.getBytes(StandardCharsets.UTF_8)))
      throw new CommerceError(401, "UNAUTHORIZED", "Sign in again.");
    String site = request.getHeader("Sec-Fetch-Site");
    if (site != null && !"same-origin".equals(site) && !"none".equals(site))
      throw new CommerceError(403, "FORBIDDEN", "Open RoomScanner directly.");
    request.setAttribute("customerId", customer(request));
    return true;
  }

  private static String singleHeader(HttpServletRequest request, String name) {
    var values = request.getHeaders(name);
    String value = values.hasMoreElements() ? values.nextElement() : null;
    if (value == null || values.hasMoreElements())
      throw new CommerceError(401, "UNAUTHORIZED", "Sign in again.");
    return value;
  }

  private static UUID customer(HttpServletRequest request) {
    String value = singleHeader(request, CUSTOMER_HEADER);
    try {
      UUID id = UUID.fromString(value);
      // fromString also accepts short and upper-case spellings; the gateway sends only canonical.
      if (id.toString().equals(value)) return id;
    } catch (IllegalArgumentException malformed) {
      // Falls through to the refusal below.
    }
    throw new CommerceError(401, "UNAUTHORIZED", "Sign in again.");
  }
}
