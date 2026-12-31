package io.roomscanner.customer.identity.adapters.in.http;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.application.SsoFailure;
import io.roomscanner.customer.identity.application.SsoPorts.SsoFlow;
import io.roomscanner.customer.identity.application.SsoService;
import io.roomscanner.customer.identity.application.SsoService.Registration;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The SSO wire contract (#20). The service is replaced by scripted answers. */
class SsoControllerTest {
  static final UUID ID = UUID.fromString("0194e07e-8a21-7bd0-8c15-1e33cb4d0021");
  static final String EMAIL_TAKEN =
      "This email already has an account. Sign in using your existing method.";
  static final String STATE_COOKIE =
      "rs_sso=sealed-state; Path=/api/auth/sso; Max-Age=600; Expires=[^;]+; Secure; HttpOnly;"
          + " SameSite=Lax";
  static final String CLEARED_STATE = "rs_sso=; Path=/api/auth/sso; Max-Age=0;.*";
  static final String REFRESH_COOKIE = "rs_refresh=synthetic-refresh; Path=/api/auth;.*";

  MockMvc mvc;
  List<String> calls;
  Supplier<SsoService.Completion> completion;
  RuntimeException failure;
  List<Registration> registrations;

  static SignedIn session() {
    return new SignedIn(
        new IssuedToken("synthetic.jwe", Duration.ofMinutes(15)),
        new IssuedToken("synthetic-refresh", Duration.ofDays(7)),
        new SessionIdentity(ID, "CUSTOMER", "minh.nguyen@example.com"));
  }

  @BeforeEach
  void setUp() {
    calls = new ArrayList<>();
    registrations = new ArrayList<>();
    completion = () -> new SsoService.Authenticated(session());
    SsoFlow flow =
        new SsoFlow() {
          @Override
          public SsoService.Started start(String provider, String returnTo) {
            calls.add("start " + provider + " " + returnTo);
            fail();
            return new SsoService.Started(
                URI.create("https://accounts.google.com/o/oauth2/v2/auth?state=s"), "sealed-state");
          }

          @Override
          public SsoService.Completion complete(
              String provider, String code, String state, String stateCookie) {
            calls.add("complete " + provider + " " + code + " " + state + " " + stateCookie);
            fail();
            return completion.get();
          }

          @Override
          public SignedIn register(Registration registration) {
            registrations.add(registration);
            fail();
            return session();
          }

          private void fail() {
            if (failure != null) {
              throw failure;
            }
          }
        };
    mvc = MockMvcBuilders.standaloneSetup(new SsoController(flow)).build();
  }

  @Test
  void startRedirectsToTheProviderAndSetsTheStateCookie() throws Exception {
    mvc.perform(get("/auth/sso/google/authorization").param("returnTo", "/trips"))
        .andExpect(status().isFound())
        .andExpect(
            header().string("Location", "https://accounts.google.com/o/oauth2/v2/auth?state=s"))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().string("Set-Cookie", matchesPattern(STATE_COOKIE)));
    assertCalls("start google /trips");
  }

  @Test
  void aKnownIdentityGetsASessionAndTheStateIsCleared() throws Exception {
    mvc.perform(
            get("/auth/sso/google/callback")
                .param("code", "synthetic-code")
                .param("state", "s")
                .cookie(new Cookie("rs_sso", "sealed-state"))
                .header("Sec-Fetch-Site", "same-origin"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().stringValues("Set-Cookie", hasItem(matchesPattern(CLEARED_STATE))))
        .andExpect(header().stringValues("Set-Cookie", hasItem(matchesPattern(REFRESH_COOKIE))))
        .andExpect(jsonPath("$.status").value("AUTHENTICATED"))
        .andExpect(jsonPath("$.accessToken").value("synthetic.jwe"))
        .andExpect(jsonPath("$.tokenType").value("Bearer"))
        .andExpect(jsonPath("$.expiresInSeconds").value(900))
        .andExpect(jsonPath("$.customer.customerId").value(ID.toString()))
        .andExpect(jsonPath("$.missingFields").doesNotExist());
    assertCalls("complete google synthetic-code s sealed-state");
  }

  @Test
  void aNewIdentityGetsTheMissingFieldsAndNoSession() throws Exception {
    completion =
        () ->
            new SsoService.RegistrationRequired(
                "sealed-registration-token", SsoService.MISSING_FIELDS);

    mvc.perform(
            get("/auth/sso/google/callback")
                .param("code", "c")
                .param("state", "s")
                .cookie(new Cookie("rs_sso", "x")))
        .andExpect(status().isOk())
        .andExpect(
            header().stringValues("Set-Cookie", not(hasItem(matchesPattern("rs_refresh.*")))))
        .andExpect(jsonPath("$.status").value("REGISTRATION_REQUIRED"))
        .andExpect(jsonPath("$.missingFields[0]").value("phone"))
        .andExpect(jsonPath("$.missingFields[1]").value("countryOfResidence"))
        .andExpect(jsonPath("$.missingFields[2]").value("birthday"))
        .andExpect(jsonPath("$.registrationToken").value("sealed-registration-token"))
        .andExpect(jsonPath("$.accessToken").doesNotExist());
  }

  @Test
  void aCrossSiteCallbackOrAMissingParameterIsRefusedBeforeTheCodeIsUsed() throws Exception {
    mvc.perform(
            get("/auth/sso/google/callback")
                .param("code", "c")
                .param("state", "s")
                .header("Sec-Fetch-Site", "cross-site"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[0].field").value("state"))
        .andExpect(header().string("Set-Cookie", matchesPattern(CLEARED_STATE)));
    mvc.perform(get("/auth/sso/google/callback").param("state", "s"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().string("Set-Cookie", matchesPattern(CLEARED_STATE)));
    assertCalls();
  }

  @Test
  void eachFailureHasTheContractStatus() throws Exception {
    expectFailure(SsoFailure.Kind.UNSUPPORTED_PROVIDER, 400, "provider");
    expectFailure(SsoFailure.Kind.UNSAFE_RETURN, 400, "returnTo");
    expectFailure(SsoFailure.Kind.INVALID_STATE, 400, "state");
    expectFailure(SsoFailure.Kind.DENIED, 401, null);
    expectFailure(SsoFailure.Kind.UNAVAILABLE, 503, null);
  }

  void expectFailure(SsoFailure.Kind kind, int code, String field) throws Exception {
    failure = new SsoFailure(kind);
    var result =
        mvc.perform(get("/auth/sso/google/callback").param("code", "c").param("state", "s"))
            .andExpect(status().is(code))
            .andExpect(jsonPath("$.traceId").exists())
            .andExpect(header().string("Set-Cookie", matchesPattern(CLEARED_STATE)));
    if (field != null) {
      result.andExpect(jsonPath("$.details[0].field").value(field));
    }
  }

  @Test
  void registrationCreatesTheAccountAndReturnsASession() throws Exception {
    mvc.perform(
            post("/auth/sso/registrations")
                .contentType("application/json")
                .content(
                    "{\"registrationToken\":\"sealed-registration-token\","
                        + "\"phone\":{\"dialCode\":\"+84\",\"number\":\"912345678\"},"
                        + "\"countryOfResidence\":\"VN\",\"birthday\":\"1998-04-12\"}"))
        .andExpect(status().isCreated())
        .andExpect(header().string("Set-Cookie", matchesPattern(REFRESH_COOKIE)))
        .andExpect(jsonPath("$.accessToken").value("synthetic.jwe"))
        .andExpect(jsonPath("$.customer.email").value("minh.nguyen@example.com"));
    var registration = registrations.getFirst();
    org.assertj.core.api.Assertions.assertThat(registration)
        .isEqualTo(
            new Registration(
                "sealed-registration-token", "+84", "912345678", "VN", "1998-04-12", null));
  }

  @Test
  void aCallbackWithATakenEmailIsAConflictWithoutASession() throws Exception {
    failure = new SsoFailure(SsoFailure.Kind.EMAIL_TAKEN);
    var response =
        mvc.perform(
                get("/auth/sso/google/callback")
                    .param("code", "c")
                    .param("state", "s")
                    .cookie(new Cookie("rs_sso", "sealed")))
            .andExpect(status().isConflict())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"))
            .andExpect(jsonPath("$.message").value(EMAIL_TAKEN))
            .andExpect(jsonPath("$.registrationToken").doesNotExist())
            .andExpect(jsonPath("$.accessToken").doesNotExist())
            .andReturn()
            .getResponse();
    // Only the attempt is cleared; no refresh cookie is set.
    org.assertj.core.api.Assertions.assertThat(response.getHeaders("Set-Cookie"))
        .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
        .startsWith("rs_sso=;")
        .contains("Max-Age=0");
  }

  @Test
  void registrationRefusesUnknownFieldsAndMapsConflicts() throws Exception {
    mvc.perform(
            post("/auth/sso/registrations")
                .contentType("application/json")
                .content("{\"registrationToken\":\"t\",\"password\":\"Synthetic1!\",\"phone\":1}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[0].field").value("password"))
        .andExpect(jsonPath("$.details[1].field").value("phone"));
    org.assertj.core.api.Assertions.assertThat(registrations).isEmpty();

    String body = "{\"registrationToken\":\"t\"}";
    failure = new RegistrationFailure(RegistrationFailure.Kind.EMAIL_TAKEN);
    register(body)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"))
        .andExpect(jsonPath("$.message").value(EMAIL_TAKEN));
    failure = new RegistrationFailure(RegistrationFailure.Kind.PHONE_TAKEN);
    register(body)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PHONE_TAKEN"));
    failure = new SsoFailure(SsoFailure.Kind.ALREADY_REGISTERED);
    register(body)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ACCOUNT_EXISTS"));
    failure = new SsoFailure(SsoFailure.Kind.INVALID_REGISTRATION);
    register(body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[0].field").value("registrationToken"));
    failure = new RegistrationPolicy.Invalid(List.of(new FieldIssue("birthday", "x")));
    register(body).andExpect(status().isBadRequest());
    failure = new RegistrationFailure(RegistrationFailure.Kind.UNAVAILABLE);
    register(body).andExpect(status().isServiceUnavailable());
  }

  org.springframework.test.web.servlet.ResultActions register(String body) throws Exception {
    return mvc.perform(
        post("/auth/sso/registrations").contentType("application/json").content(body));
  }

  void assertCalls(String... expected) {
    org.assertj.core.api.Assertions.assertThat(calls).containsExactly(expected);
  }
}
