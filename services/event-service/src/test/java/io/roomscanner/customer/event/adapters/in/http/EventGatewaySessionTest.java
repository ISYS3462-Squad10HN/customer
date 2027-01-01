package io.roomscanner.customer.event.adapters.in.http;

import static org.assertj.core.api.Assertions.*;

import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.*;

class EventGatewaySessionTest {
  @Test
  void registrationIsOptInAndOnlyAppliesToEventPaths() {
    var runner =
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
            .withUserConfiguration(EventGatewaySession.Registration.class);
    runner.run(ctx -> assertThat(ctx.containsBean("eventSession")).isFalse());
    runner
        .withPropertyValues(
            "roomscanner.event.gateway-session.enabled=true", "GATEWAY_EVENT_SECRET=fixture")
        .run(
            ctx -> {
              var registration =
                  ctx.getBean(
                      "eventSession",
                      org.springframework.boot.web.servlet.FilterRegistrationBean.class);
              assertThat(registration.getUrlPatterns()).containsExactly("/events/*");
            });
  }

  private static final UUID USER = UUID.randomUUID();
  private static final UUID SID = UUID.randomUUID();
  private static final UUID TOKEN = UUID.randomUUID();
  private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(100), ZoneOffset.UTC);
  private final MockHttpServletRequest request = new MockHttpServletRequest();

  @BeforeEach
  void headers() {
    request.addHeader("X-Customer-Id", USER.toString());
    request.addHeader("X-Customer-Role", "CUSTOMER");
    request.addHeader("X-Session-Id", SID.toString());
    request.addHeader("X-Token-Id", TOKEN.toString());
    request.addHeader("X-Session-Expires-At", "101");
    request.addHeader("X-Event-Gateway", "fixture");
  }

  private void replace(String name, String value) {
    request.removeHeader(name);
    request.addHeader(name, value);
  }

  private final EventGatewaySession filter = new EventGatewaySession("fixture", CLOCK);
  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final MockFilterChain chain = new MockFilterChain();

  @Test
  void bindsVerifiedPrincipalAndIgnoresContainerRoles() throws Exception {
    request.addUserRole("ADMIN");
    filter.doFilter(request, response, chain);
    var forwarded = (HttpServletRequest) chain.getRequest();
    assertThat(forwarded.getUserPrincipal().getName()).isEqualTo(USER.toString());
    assertThat(forwarded.isUserInRole("ADMIN")).isFalse();
    assertThat(forwarded.isUserInRole("CUSTOMER")).isTrue();
  }

  @Test
  void forwardsVerifiedAdminRole() throws Exception {
    replace("X-Customer-Role", "ADMIN");
    filter.doFilter(request, response, chain);
    assertThat(((HttpServletRequest) chain.getRequest()).isUserInRole("ADMIN")).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "X-Session-Expires-At,100",
    "X-Session-Expires-At,invalid",
    "X-Event-Gateway,wrong",
    "X-Customer-Role,OTHER",
    "X-Customer-Id,1-2-3-4-5",
    "X-Token-Id,invalid",
    "Authorization,Bearer",
    "Cookie,refresh=fixture",
    "X-Notification-Gateway,fixture"
  })
  void rejectsInvalidHop(String name, String value) throws Exception {
    replace(name, value);
    refused();
  }

  @Test
  void rejectsDuplicateRole() throws Exception {
    request.addHeader("X-Customer-Role", "ADMIN");
    refused();
  }

  @Test
  void rejectsMissingCredential() throws Exception {
    request.removeHeader("X-Event-Gateway");
    refused();
  }

  private void refused() throws Exception {
    filter.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(chain.getRequest()).isNull();
  }
}
