package io.roomscanner.customer.commerce.adapters.in;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.application.PremiumMembershipService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Only for the isolated, loopback-only fixture. No account identifier from the browser is trusted.
 */
@RestController
@Profile("commerce-demo")
public class DemoSessionController implements HandlerInterceptor, WebMvcConfigurer {
  private static final String COOKIE = "rs_demo";
  private static final Map<String, UUID> ACCOUNTS =
      Map.of(
          "a", UUID.fromString("019af234-5100-7000-8d00-00000000000a"),
          "b", UUID.fromString("019af234-5100-7000-8d00-00000000000b"));
  private final JdbcTemplate db;
  private final SecureRandom random = new SecureRandom();

  private final PremiumMembershipService memberships;

  public DemoSessionController(JdbcTemplate db, PremiumMembershipService memberships) {
    this.db = db;
    this.memberships = memberships;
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

  private static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String cookie(HttpServletRequest request) {
    if (request.getCookies() != null)
      for (Cookie cookie : request.getCookies())
        if (COOKIE.equals(cookie.getName())) return hash(cookie.getValue());
    return "";
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    response.setHeader("Cache-Control", "no-store");
    String site = request.getHeader("Sec-Fetch-Site");
    if (site != null && !"same-origin".equals(site) && !"none".equals(site))
      throw new CommerceError(403, "FORBIDDEN", "Open the local demo directly.");
    if (request.getRequestURI().equals("/demo/session")) return true;
    UUID user = lookup(request);
    if (user == null) throw new CommerceError(401, "UNAUTHORIZED", "Sign in to the demo again.");
    request.setAttribute("customerId", user);
    return true;
  }

  private UUID lookup(HttpServletRequest request) {
    return db.query(
        "select customer_id from commerce_session where token_hash=? and expires_at>now()",
        rs -> rs.next() ? rs.getObject(1, UUID.class) : null,
        cookie(request));
  }

  public record Session(UUID customerId, String name, String sessionKey, Instant premiumUntil) {}

  public record Login(String account) {}

  private Session session(UUID user, String digest) {
    return user == null
        ? new Session(null, null, null, null)
        : new Session(
            user,
            ACCOUNTS.get("a").equals(user) ? "Avery" : "Blair",
            digest.substring(0, 20),
            memberships.validUntil(user));
  }

  @GetMapping("/demo/session")
  public Session read(HttpServletRequest request) {
    return session(lookup(request), cookie(request));
  }

  @PostMapping(path = "/demo/session", consumes = "application/json")
  @Transactional
  public Session switchSession(
      @RequestBody Login login, HttpServletRequest request, HttpServletResponse response) {
    var key = login.account();
    if (key == null || (!"logout".equals(key) && !ACCOUNTS.containsKey(key)))
      throw new IllegalArgumentException();
    var user = ACCOUNTS.get(key);
    db.update(
        "delete from commerce_session where token_hash=? or expires_at<=now()", cookie(request));
    var token = HexFormat.of().formatHex(random.generateSeed(32));
    if (user != null)
      db.update(
          "insert into commerce_session values(?,?,now()+interval '4 hours')", hash(token), user);
    response.addHeader(
        HttpHeaders.SET_COOKIE,
        ResponseCookie.from(COOKIE, user == null ? "" : token)
            .httpOnly(true)
            .sameSite("Strict")
            .path("/api")
            .maxAge(user == null ? 0 : 14400)
            .build()
            .toString());
    return session(user, hash(token));
  }
}
