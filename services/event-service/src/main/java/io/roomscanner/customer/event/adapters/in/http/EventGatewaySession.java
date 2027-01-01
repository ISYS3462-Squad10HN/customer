package io.roomscanner.customer.event.adapters.in.http;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Private Event hop only. Never accept a browser bearer or a container role as gateway identity.
 */
final class EventGatewaySession extends OncePerRequestFilter {
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "roomscanner.event.gateway-session.enabled", havingValue = "true")
  static class Registration {
    @Bean
    FilterRegistrationBean<EventGatewaySession> eventSession(
        @Value("${GATEWAY_EVENT_SECRET}") String secret) {
      var registration =
          new FilterRegistrationBean<>(new EventGatewaySession(secret, Clock.systemUTC()));
      registration.addUrlPatterns("/events/*");
      return registration;
    }
  }

  private static final tools.jackson.databind.json.JsonMapper JSON =
      new tools.jackson.databind.json.JsonMapper();
  private final byte[] key;
  private final Clock clock;

  EventGatewaySession(String secret, Clock clock) {
    if (secret.isBlank()) throw new IllegalStateException("Missing Event gateway credential");
    key = secret.getBytes(StandardCharsets.UTF_8);
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String role = header(request, "X-Customer-Role");
    String customer = header(request, "X-Customer-Id");
    String expires = header(request, "X-Session-Expires-At");
    if (request.getHeader("Authorization") != null
        || request.getHeader("Cookie") != null
        || request.getHeader("X-Notification-Gateway") != null
        || !MessageDigest.isEqual(
            key, header(request, "X-Event-Gateway").getBytes(StandardCharsets.UTF_8))
        || !("CUSTOMER".equals(role) || "ADMIN".equals(role))
        || !canonical(customer)
        || !canonical(header(request, "X-Session-Id"))
        || !canonical(header(request, "X-Token-Id"))
        || !expires.matches("[1-9][0-9]{0,11}")
        || Long.parseLong(expires) <= clock.instant().getEpochSecond()) {
      response.setHeader("Cache-Control", "no-store");
      response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      response.setContentType("application/json");
      JSON.writeValue(
          response.getOutputStream(),
          new EventAdminController.ApiError(
              "UNAUTHENTICATED", "Sign in to continue.", UUID.randomUUID().toString()));
      return;
    }
    chain.doFilter(
        new HttpServletRequestWrapper(request) {
          @Override
          public Principal getUserPrincipal() {
            return () -> customer;
          }

          @Override
          public String getRemoteUser() {
            return customer;
          }

          @Override
          public boolean isUserInRole(String requested) {
            return role.equals(requested);
          }
        },
        response);
  }

  private static String header(HttpServletRequest request, String name) {
    var values = request.getHeaders(name);
    if (!values.hasMoreElements()) return "";
    String value = values.nextElement();
    return values.hasMoreElements() ? "" : value;
  }

  private static boolean canonical(String value) {
    try {
      return UUID.fromString(value).toString().equals(value);
    } catch (IllegalArgumentException malformed) {
      return false;
    }
  }
}
