package io.roomscanner.customer.identity.adapters.in.http;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Keeps the synthetic account's registration and mail requests operator-only. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.identity.sandbox-only", havingValue = "true")
public class SandboxRegistrationGuard implements HandlerInterceptor, WebMvcConfigurer {
  private final byte[] key;

  public SandboxRegistrationGuard(@Value("${roomscanner.identity.sandbox-key:}") String key) {
    if (!key.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid sandbox key");
    this.key = key.getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(this)
        .addPathPatterns(
            "/auth/registrations", "/auth/activations/resend", "/auth/password-resets");
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    var headers = request.getHeaders("X-RoomScanner-Sandbox");
    String supplied = headers.hasMoreElements() ? headers.nextElement() : "";
    if (headers.hasMoreElements()
        || !MessageDigest.isEqual(key, supplied.getBytes(StandardCharsets.UTF_8))) {
      response.setStatus(HttpServletResponse.SC_NOT_FOUND);
      return false;
    }
    return true;
  }
}
